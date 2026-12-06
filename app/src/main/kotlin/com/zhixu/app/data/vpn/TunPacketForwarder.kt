package com.zhixu.app.data.vpn

import com.zhixu.app.data.auth.PortalCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Lightweight, real-forwarding IPv4/IPv6 TCP + UDP TUN packet forwarder for [PortalCaptureVpnService].
 *
 * - Reads raw IP packets from the VPN TUN descriptor and forwards ALL traffic through
 *   `VpnService.protect()`-ed real OS sockets so unrelated apps, DNS, and HTTPS never lose connectivity.
 * - Passes ONLY candidate plaintext HTTP traffic matching [TargetTrafficFilter] (`portal.example.edu.cn:80`)
 *   to credential observation; all HTTPS/TLS, UDP, DNS, and non-target streams pass straight through
 *   with zero decryption and zero sensitive logging.
 * - Cleanly closes every forwarded socket and coroutine on shutdown.
 */
class TunPacketForwarder(
    private val tunInput: FileInputStream,
    private val tunOutput: FileOutputStream,
    private val protectSocket: (Socket) -> Boolean,
    private val protectDatagram: (DatagramSocket) -> Boolean,
    private val trafficFilter: TargetTrafficFilter,
    private val onTargetPacketObserved: (PortalCredentials) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val tunWriteLock = Any()

    private val tcpSessions = ConcurrentHashMap<FlowKey, TcpSession>()
    private val udpSessions = ConcurrentHashMap<FlowKey, UdpSession>()
    private val forwardedPackets = AtomicLong(0L)
    private val ipIdGenerator = AtomicInteger(Random.nextInt(1, 60000))

    private var readerJob: Job? = null

    val forwardedPacketCount: Long
        get() = forwardedPackets.get()

    fun start(scope: CoroutineScope) {
        if (!running.compareAndSet(false, true)) return
        readerJob = scope.launch(Dispatchers.IO) {
            val packet = ByteArray(MAX_PACKET_SIZE)
            try {
                while (isActive && running.get()) {
                    val len = try {
                        tunInput.read(packet)
                    } catch (_: Exception) {
                        break
                    }
                    if (len <= 0) {
                        if (!running.get()) break
                        continue
                    }
                    val copy = packet.copyOf(len)
                    handleIpPacket(scope, copy, len)
                }
            } finally {
                stop()
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        readerJob?.cancel()
        readerJob = null
        tcpSessions.values.forEach { it.closeQuietly() }
        tcpSessions.clear()
        udpSessions.values.forEach { it.closeQuietly() }
        udpSessions.clear()
    }

    private fun handleIpPacket(scope: CoroutineScope, data: ByteArray, len: Int) {
        if (len < 20) return
        val version = (data[0].toInt() ushr 4) and 0x0F
        when (version) {
            4 -> handleIpv4Packet(scope, data, len)
            6 -> handleIpv6Packet(scope, data, len)
        }
    }

    private fun handleIpv4Packet(scope: CoroutineScope, data: ByteArray, len: Int) {
        val ihl = (data[0].toInt() and 0x0F) * 4
        if (ihl < 20 || len < ihl) return
        val totalLen = readU16(data, 2).coerceAtMost(len)
        val protocol = data[9].toInt() and 0xFF
        val srcBytes = data.copyOfRange(12, 16)
        val dstBytes = data.copyOfRange(16, 20)

        when (protocol) {
            PROTO_UDP -> handleUdpSegment(scope, 4, srcBytes, dstBytes, data, ihl, totalLen - ihl)
            PROTO_TCP -> handleTcpSegment(scope, 4, srcBytes, dstBytes, data, ihl, totalLen - ihl)
        }
    }

    private fun handleIpv6Packet(scope: CoroutineScope, data: ByteArray, len: Int) {
        if (len < 40) return
        val payloadLen = readU16(data, 4).coerceAtMost(len - 40)
        val nextHeader = data[6].toInt() and 0xFF
        val srcBytes = data.copyOfRange(8, 24)
        val dstBytes = data.copyOfRange(24, 40)

        when (nextHeader) {
            PROTO_UDP -> handleUdpSegment(scope, 6, srcBytes, dstBytes, data, 40, payloadLen)
            PROTO_TCP -> handleTcpSegment(scope, 6, srcBytes, dstBytes, data, 40, payloadLen)
        }
    }

    // ==================== UDP (DNS & general UDP passthrough) ====================

    private fun handleUdpSegment(
        scope: CoroutineScope,
        ipVersion: Int,
        srcIp: ByteArray,
        dstIp: ByteArray,
        packet: ByteArray,
        offset: Int,
        segLen: Int
    ) {
        if (segLen < 8) return
        val srcPort = readU16(packet, offset)
        val dstPort = readU16(packet, offset + 2)
        val payloadLen = (readU16(packet, offset + 4) - 8).coerceIn(0, segLen - 8)
        val payload = packet.copyOfRange(offset + 8, offset + 8 + payloadLen)

        val key = FlowKey(ipVersion, InetAddress.getByAddress(srcIp).hostAddress.orEmpty(), srcPort, InetAddress.getByAddress(dstIp).hostAddress.orEmpty(), dstPort)
        val session = udpSessions.computeIfAbsent(key) {
            val sock = DatagramSocket().apply {
                soTimeout = UDP_IDLE_TIMEOUT_MS
            }
            protectDatagram(sock)
            val created = UdpSession(key, ipVersion, srcIp, srcPort, dstIp, dstPort, sock)
            scope.launch(Dispatchers.IO) {
                runUdpReader(created)
            }
            created
        }

        scope.launch(Dispatchers.IO) {
            try {
                val destAddr = InetAddress.getByAddress(dstIp)
                session.socket.send(DatagramPacket(payload, payload.size, destAddr, dstPort))
                forwardedPackets.incrementAndGet()
            } catch (_: Exception) {
                udpSessions.remove(key)?.closeQuietly()
            }
        }
    }

    private fun runUdpReader(session: UdpSession) {
        val recvBuf = ByteArray(MAX_PACKET_SIZE)
        try {
            while (running.get() && !session.socket.isClosed) {
                val dp = DatagramPacket(recvBuf, recvBuf.size)
                session.socket.receive(dp)
                val replyPayload = dp.data.copyOf(dp.length)
                val responsePacket = buildUdpIpPacket(
                    ipVersion = session.ipVersion,
                    srcIp = session.dstIp,
                    srcPort = session.dstPort,
                    dstIp = session.srcIp,
                    dstPort = session.srcPort,
                    payload = replyPayload,
                    ipId = ipIdGenerator.incrementAndGet() and 0xFFFF
                )
                writeToTun(responsePacket)
                forwardedPackets.incrementAndGet()
            }
        } catch (_: Exception) {
            // Normal idle timeout or socket close
        } finally {
            udpSessions.remove(session.key)?.closeQuietly()
        }
    }

    // ==================== TCP (Full passthrough + target plaintext HTTP observation) ====================

    private fun handleTcpSegment(
        scope: CoroutineScope,
        ipVersion: Int,
        srcIp: ByteArray,
        dstIp: ByteArray,
        packet: ByteArray,
        offset: Int,
        segLen: Int
    ) {
        if (segLen < 20) return
        val srcPort = readU16(packet, offset)
        val dstPort = readU16(packet, offset + 2)
        val seq = readU32(packet, offset + 4)
        val dataOffset = ((packet[offset + 12].toInt() ushr 4) and 0x0F) * 4
        if (dataOffset < 20 || dataOffset > segLen) return
        val flags = packet[offset + 13].toInt() and 0xFF
        val payloadLen = segLen - dataOffset

        val isSyn = (flags and TCP_SYN) != 0
        val isAck = (flags and TCP_ACK) != 0
        val isFin = (flags and TCP_FIN) != 0
        val isRst = (flags and TCP_RST) != 0

        val srcHost = InetAddress.getByAddress(srcIp).hostAddress.orEmpty()
        val dstHost = InetAddress.getByAddress(dstIp).hostAddress.orEmpty()
        val key = FlowKey(ipVersion, srcHost, srcPort, dstHost, dstPort)

        if (isRst) {
            tcpSessions.remove(key)?.closeQuietly()
            return
        }

        if (isSyn && !isAck) {
            // Replace any stale session on the same 4-tuple
            tcpSessions.remove(key)?.closeQuietly()
            val candidateHttp = trafficFilter.isCandidatePlaintextHttp(dstHost, dstPort)
            val session = TcpSession(
                key = key,
                ipVersion = ipVersion,
                srcIp = srcIp,
                srcPort = srcPort,
                dstIp = dstIp,
                dstPort = dstPort,
                clientSeq = (seq + 1L) and 0xFFFFFFFFL,
                serverSeq = (Random.nextLong(100_000L, 900_000_000L)) and 0xFFFFFFFFL,
                candidateTargetHttp = candidateHttp
            )
            tcpSessions[key] = session
            scope.launch(Dispatchers.IO) {
                connectAndServeTcp(session)
            }
            return
        }

        val session = tcpSessions[key] ?: run {
            // Unknown non-SYN segment -> send RST cleanly
            if (!isRst) {
                val rst = buildTcpIpPacket(
                    ipVersion = ipVersion,
                    srcIp = dstIp,
                    srcPort = dstPort,
                    dstIp = srcIp,
                    dstPort = srcPort,
                    seq = 0L,
                    ack = (seq + payloadLen.coerceAtLeast(1)) and 0xFFFFFFFFL,
                    flags = TCP_RST or TCP_ACK,
                    payload = ByteArray(0),
                    ipId = ipIdGenerator.incrementAndGet() and 0xFFFF
                )
                writeToTun(rst)
            }
            return
        }

        if (payloadLen > 0) {
            val payload = packet.copyOfRange(offset + dataOffset, offset + dataOffset + payloadLen)
            synchronized(session.lock) {
                // Only forward new in-order bytes; re-ACK retransmissions cleanly
                if (seq == session.clientSeq) {
                    session.clientSeq = (session.clientSeq + payloadLen) and 0xFFFFFFFFL
                    if (session.candidateTargetHttp) {
                        inspectOutboundHttpChunk(session, payload)
                    }
                    try {
                        session.socket?.getOutputStream()?.apply {
                            write(payload)
                            flush()
                        }
                        forwardedPackets.incrementAndGet()
                    } catch (_: Exception) {
                        sendTcpControl(session, TCP_RST or TCP_ACK)
                        tcpSessions.remove(key)?.closeQuietly()
                        return
                    }
                }
                sendTcpControl(session, TCP_ACK)
            }
        }

        if (isFin) {
            synchronized(session.lock) {
                if (seq + payloadLen == session.clientSeq || payloadLen == 0) {
                    session.clientSeq = (session.clientSeq + 1L) and 0xFFFFFFFFL
                }
                sendTcpControl(session, TCP_ACK)
                runCatching { session.socket?.shutdownOutput() }
            }
        }
    }

    private fun connectAndServeTcp(session: TcpSession) {
        val sock = Socket()
        try {
            protectSocket(sock)
            sock.soTimeout = TCP_READ_TIMEOUT_MS
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(InetAddress.getByAddress(session.dstIp), session.dstPort), TCP_CONNECT_TIMEOUT_MS)
            session.socket = sock

            // Send SYN+ACK to client on TUN
            synchronized(session.lock) {
                sendTcpControl(session, TCP_SYN or TCP_ACK)
                session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
            }

            // Stream upstream bytes back to TUN in MSS-sized chunks
            val inp = sock.getInputStream()
            val buf = ByteArray(TCP_MSS)
            while (running.get() && !sock.isClosed) {
                val n = inp.read(buf)
                if (n <= 0) break
                val chunk = buf.copyOf(n)

                if (session.candidateTargetHttp) {
                    inspectInboundHttpChunk(session, chunk)
                }

                synchronized(session.lock) {
                    val dataPkt = buildTcpIpPacket(
                        ipVersion = session.ipVersion,
                        srcIp = session.dstIp,
                        srcPort = session.dstPort,
                        dstIp = session.srcIp,
                        dstPort = session.srcPort,
                        seq = session.serverSeq,
                        ack = session.clientSeq,
                        flags = TCP_PSH or TCP_ACK,
                        payload = chunk,
                        ipId = ipIdGenerator.incrementAndGet() and 0xFFFF
                    )
                    session.serverSeq = (session.serverSeq + n) and 0xFFFFFFFFL
                    writeToTun(dataPkt)
                    forwardedPackets.incrementAndGet()
                }
            }

            // Graceful upstream EOF -> FIN+ACK
            synchronized(session.lock) {
                sendTcpControl(session, TCP_FIN or TCP_ACK)
                session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
            }
        } catch (_: Exception) {
            synchronized(session.lock) {
                sendTcpControl(session, TCP_RST or TCP_ACK)
            }
        } finally {
            tcpSessions.remove(session.key)?.closeQuietly()
        }
    }

    private fun inspectOutboundHttpChunk(session: TcpSession, payload: ByteArray) {
        if (payload.isEmpty()) return

        // If starting a fresh HTTP request on a keep-alive connection, reset header capture buffer
        if (!session.collectingReqHeader) {
            if (startsWithHttpMethod(payload)) {
                session.reqHeaderBuf.reset()
                session.collectingReqHeader = true
            } else {
                return
            }
        }

        val remaining = MAX_INSPECT_HEADER_BYTES - session.reqHeaderBuf.size()
        if (remaining > 0) {
            session.reqHeaderBuf.write(payload, 0, payload.size.coerceAtMost(remaining))
        }

        val buffered = session.reqHeaderBuf.toByteArray()
        val headerComplete = indexOfDoubleCrlf(buffered) >= 0 || buffered.size >= MAX_INSPECT_HEADER_BYTES
        if (headerComplete) {
            val inspection = trafficFilter.inspectHttpRequestDetailed(buffered, buffered.size)
            if (inspection.observedHost.isNotEmpty()) {
                session.observedHost = inspection.observedHost
            }
            if (inspection.hostMatched) {
                session.confirmedTargetPortal = true
            }
            inspection.credentials?.let { onTargetPacketObserved(it) }
            session.collectingReqHeader = false
            session.reqHeaderBuf.reset()
        }
    }

    private fun inspectInboundHttpChunk(session: TcpSession, payload: ByteArray) {
        if (payload.isEmpty()) return
        if (!session.confirmedTargetPortal && session.observedHost.isEmpty()) return

        if (!session.collectingRespHeader) {
            if (startsWithHttpResponse(payload)) {
                session.respHeaderBuf.reset()
                session.collectingRespHeader = true
            } else {
                return
            }
        }

        val remaining = MAX_INSPECT_HEADER_BYTES - session.respHeaderBuf.size()
        if (remaining > 0) {
            session.respHeaderBuf.write(payload, 0, payload.size.coerceAtMost(remaining))
        }

        val buffered = session.respHeaderBuf.toByteArray()
        val headerComplete = indexOfDoubleCrlf(buffered) >= 0 || buffered.size >= MAX_INSPECT_HEADER_BYTES
        if (headerComplete) {
            val observed = trafficFilter.inspectHttpResponse(
                payload = buffered,
                length = buffered.size,
                sessionHost = session.observedHost,
                alreadyConfirmedTarget = session.confirmedTargetPortal
            )
            if (observed != null) {
                session.confirmedTargetPortal = true
                onTargetPacketObserved(observed)
            }
            session.collectingRespHeader = false
            session.respHeaderBuf.reset()
        }
    }

    private fun startsWithHttpMethod(data: ByteArray): Boolean {
        if (data.size < 4) return false
        val prefix = String(data, 0, data.size.coerceAtMost(8), Charsets.ISO_8859_1)
        return prefix.startsWith("GET ") ||
            prefix.startsWith("POST ") ||
            prefix.startsWith("PUT ") ||
            prefix.startsWith("HEAD ") ||
            prefix.startsWith("OPTIONS ") ||
            prefix.startsWith("DELETE ") ||
            prefix.startsWith("PATCH ")
    }

    private fun startsWithHttpResponse(data: ByteArray): Boolean {
        if (data.size < 5) return false
        return data[0] == 'H'.code.toByte() &&
            data[1] == 'T'.code.toByte() &&
            data[2] == 'T'.code.toByte() &&
            data[3] == 'P'.code.toByte() &&
            data[4] == '/'.code.toByte()
    }

    private fun indexOfDoubleCrlf(data: ByteArray): Int {
        for (i in 0..(data.size - 4)) {
            if (data[i] == 13.toByte() && data[i + 1] == 10.toByte() &&
                data[i + 2] == 13.toByte() && data[i + 3] == 10.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun sendTcpControl(session: TcpSession, flags: Int) {
        val pkt = buildTcpIpPacket(
            ipVersion = session.ipVersion,
            srcIp = session.dstIp,
            srcPort = session.dstPort,
            dstIp = session.srcIp,
            dstPort = session.srcPort,
            seq = session.serverSeq,
            ack = session.clientSeq,
            flags = flags,
            payload = ByteArray(0),
            ipId = ipIdGenerator.incrementAndGet() and 0xFFFF
        )
        writeToTun(pkt)
    }

    private fun writeToTun(packet: ByteArray) {
        if (!running.get()) return
        synchronized(tunWriteLock) {
            runCatching { tunOutput.write(packet) }
        }
    }

    private data class FlowKey(
        val ipVersion: Int,
        val srcIp: String,
        val srcPort: Int,
        val dstIp: String,
        val dstPort: Int
    )

    private class UdpSession(
        val key: FlowKey,
        val ipVersion: Int,
        val srcIp: ByteArray,
        val srcPort: Int,
        val dstIp: ByteArray,
        val dstPort: Int,
        val socket: DatagramSocket
    ) {
        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    private class TcpSession(
        val key: FlowKey,
        val ipVersion: Int,
        val srcIp: ByteArray,
        val srcPort: Int,
        val dstIp: ByteArray,
        val dstPort: Int,
        var clientSeq: Long,
        var serverSeq: Long,
        val candidateTargetHttp: Boolean
    ) {
        val lock = Any()
        @Volatile var confirmedTargetPortal: Boolean = false
        @Volatile var observedHost: String = ""
        @Volatile var socket: Socket? = null
        val reqHeaderBuf = ByteArrayOutputStream(2048)
        val respHeaderBuf = ByteArrayOutputStream(2048)
        var collectingReqHeader: Boolean = false
        var collectingRespHeader: Boolean = false

        fun closeQuietly() {
            runCatching { socket?.close() }
            socket = null
        }
    }

    companion object {
        private const val MAX_PACKET_SIZE = 32768
        private const val MAX_INSPECT_HEADER_BYTES = 8192
        private const val TCP_MSS = 1360
        private const val TCP_CONNECT_TIMEOUT_MS = 8_000
        private const val TCP_READ_TIMEOUT_MS = 45_000
        private const val UDP_IDLE_TIMEOUT_MS = 25_000

        private const val PROTO_TCP = 6
        private const val PROTO_UDP = 17

        private const val TCP_FIN = 0x01
        private const val TCP_SYN = 0x02
        private const val TCP_RST = 0x04
        private const val TCP_PSH = 0x08
        private const val TCP_ACK = 0x10

        internal fun readU16(b: ByteArray, offset: Int): Int =
            ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

        internal fun readU32(b: ByteArray, offset: Int): Long =
            ((b[offset].toLong() and 0xFF) shl 24) or
                ((b[offset + 1].toLong() and 0xFF) shl 16) or
                ((b[offset + 2].toLong() and 0xFF) shl 8) or
                (b[offset + 3].toLong() and 0xFF)

        internal fun writeU16(b: ByteArray, offset: Int, v: Int) {
            b[offset] = ((v ushr 8) and 0xFF).toByte()
            b[offset + 1] = (v and 0xFF).toByte()
        }

        internal fun writeU32(b: ByteArray, offset: Int, v: Long) {
            b[offset] = ((v ushr 24) and 0xFF).toByte()
            b[offset + 1] = ((v ushr 16) and 0xFF).toByte()
            b[offset + 2] = ((v ushr 8) and 0xFF).toByte()
            b[offset + 3] = (v and 0xFF).toByte()
        }

        internal fun buildUdpIpPacket(
            ipVersion: Int,
            srcIp: ByteArray,
            srcPort: Int,
            dstIp: ByteArray,
            dstPort: Int,
            payload: ByteArray,
            ipId: Int
        ): ByteArray {
            val udpLen = 8 + payload.size
            val ipHeaderLen = if (ipVersion == 4) 20 else 40
            val out = ByteArray(ipHeaderLen + udpLen)

            writeIpHeader(out, ipVersion, PROTO_UDP, srcIp, dstIp, udpLen, ipId)
            writeU16(out, ipHeaderLen, srcPort)
            writeU16(out, ipHeaderLen + 2, dstPort)
            writeU16(out, ipHeaderLen + 4, udpLen)
            writeU16(out, ipHeaderLen + 6, 0)
            System.arraycopy(payload, 0, out, ipHeaderLen + 8, payload.size)

            val checksum = computeTransportChecksum(ipVersion, srcIp, dstIp, PROTO_UDP, out, ipHeaderLen, udpLen)
            writeU16(out, ipHeaderLen + 6, if (checksum == 0) 0xFFFF else checksum)
            return out
        }

        internal fun buildTcpIpPacket(
            ipVersion: Int,
            srcIp: ByteArray,
            srcPort: Int,
            dstIp: ByteArray,
            dstPort: Int,
            seq: Long,
            ack: Long,
            flags: Int,
            payload: ByteArray,
            ipId: Int
        ): ByteArray {
            val tcpLen = 20 + payload.size
            val ipHeaderLen = if (ipVersion == 4) 20 else 40
            val out = ByteArray(ipHeaderLen + tcpLen)

            writeIpHeader(out, ipVersion, PROTO_TCP, srcIp, dstIp, tcpLen, ipId)
            writeU16(out, ipHeaderLen, srcPort)
            writeU16(out, ipHeaderLen + 2, dstPort)
            writeU32(out, ipHeaderLen + 4, seq)
            writeU32(out, ipHeaderLen + 8, ack)
            out[ipHeaderLen + 12] = 0x50.toByte() // data offset = 5 (20 bytes)
            out[ipHeaderLen + 13] = (flags and 0xFF).toByte()
            writeU16(out, ipHeaderLen + 14, 65535) // receive window
            writeU16(out, ipHeaderLen + 16, 0) // checksum placeholder
            writeU16(out, ipHeaderLen + 18, 0) // urgent ptr
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, out, ipHeaderLen + 20, payload.size)
            }

            val checksum = computeTransportChecksum(ipVersion, srcIp, dstIp, PROTO_TCP, out, ipHeaderLen, tcpLen)
            writeU16(out, ipHeaderLen + 16, checksum)
            return out
        }

        private fun writeIpHeader(
            out: ByteArray,
            ipVersion: Int,
            protocol: Int,
            srcIp: ByteArray,
            dstIp: ByteArray,
            transportLen: Int,
            ipId: Int
        ) {
            if (ipVersion == 4) {
                val totalLen = 20 + transportLen
                out[0] = 0x45.toByte()
                out[1] = 0x00
                writeU16(out, 2, totalLen)
                writeU16(out, 4, ipId)
                writeU16(out, 6, 0x4000) // Don't Fragment
                out[8] = 64.toByte()
                out[9] = protocol.toByte()
                writeU16(out, 10, 0)
                System.arraycopy(srcIp, 0, out, 12, 4)
                System.arraycopy(dstIp, 0, out, 16, 4)
                val ipChecksum = onesComplementChecksum(out, 0, 20)
                writeU16(out, 10, ipChecksum)
            } else {
                out[0] = 0x60.toByte()
                out[1] = 0x00
                out[2] = 0x00
                out[3] = 0x00
                writeU16(out, 4, transportLen)
                out[6] = protocol.toByte()
                out[7] = 64.toByte()
                System.arraycopy(srcIp, 0, out, 8, 16)
                System.arraycopy(dstIp, 0, out, 24, 16)
            }
        }

        internal fun onesComplementChecksum(buf: ByteArray, offset: Int, length: Int): Int {
            var sum = 0L
            var i = offset
            val end = offset + length
            while (i + 1 < end) {
                sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < end) {
                sum += (buf[i].toInt() and 0xFF) shl 8
            }
            while ((sum ushr 16) != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return (sum.inv() and 0xFFFF).toInt()
        }

        internal fun computeTransportChecksum(
            ipVersion: Int,
            srcIp: ByteArray,
            dstIp: ByteArray,
            protocol: Int,
            packet: ByteArray,
            transportOffset: Int,
            transportLen: Int
        ): Int {
            var sum = 0L
            // Pseudo-header
            for (i in srcIp.indices step 2) {
                sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
            }
            for (i in dstIp.indices step 2) {
                sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
            }
            if (ipVersion == 4) {
                sum += protocol.toLong()
                sum += transportLen.toLong()
            } else {
                sum += (transportLen ushr 16).toLong()
                sum += (transportLen and 0xFFFF).toLong()
                sum += protocol.toLong()
            }

            var i = transportOffset
            val end = transportOffset + transportLen
            while (i + 1 < end) {
                sum += ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < end) {
                sum += (packet[i].toInt() and 0xFF) shl 8
            }
            while ((sum ushr 16) != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return (sum.inv() and 0xFFFF).toInt()
        }
    }
}
