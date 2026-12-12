package com.zhixu.app.data.schedule.background

import kotlin.math.max

/**
 * Pure-Kotlin standards-compliant GIF87a / GIF89a animated frame decoder.
 *
 * Designed specifically for lightweight course-block backgrounds across Android API 24–37:
 * - Properly handles global/local color tables, LZW variable-width decompression, interlacing,
 *   Graphic Control Extension transparency & disposal methods (`0/1`, `2`, `3`), and loop delays.
 * - Downscales oversized GIF frames during extraction (`maxEdgePx = 320`) and uniformly subsamples
 *   long/high-frame GIFs (`maxFrames = 40`) while accumulating skipped frame durations so total
 *   animation cadence remains natural without excessive memory or CPU usage.
 * - Zero Android framework dependencies so decoding, scaling, and frame-capping are unit-testable.
 */
data class DecodedGifRaw(
    val width: Int,
    val height: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val sourceFrameCount: Int,
    val framesArgb: List<IntArray>,
    val durationsMs: IntArray,
    val wasDownscaled: Boolean,
    val wasFrameCapped: Boolean,
    val wasFrameRateThrottled: Boolean
)

object GifFrameDecoder {

    const val DEFAULT_MAX_EDGE_PX = 320
    const val DEFAULT_MAX_FRAMES = 40
    const val MIN_NORMAL_FRAME_DELAY_MS = 50
    const val MIN_DEGRADED_FRAME_DELAY_MS = 70
    const val DEFAULT_FRAME_DELAY_MS = 100
    private const val MAX_DECODABLE_SOURCE_FRAMES = 400

    fun isGifHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    fun decode(
        data: ByteArray,
        maxEdgePx: Int = DEFAULT_MAX_EDGE_PX,
        maxFrames: Int = DEFAULT_MAX_FRAMES
    ): DecodedGifRaw? {
        if (!isGifHeader(data) || data.size < 14) return null
        val reader = ByteReader(data)
        reader.pos = 6 // skip GIF87a/GIF89a

        val srcWidth = reader.readU16()
        val srcHeight = reader.readU16()
        if (srcWidth <= 0 || srcHeight <= 0 || srcWidth > 4096 || srcHeight > 4096) return null

        val packed = reader.readU8()
        val hasGct = (packed and 0x80) != 0
        val gctSize = 1 shl ((packed and 0x07) + 1)
        val bgColorIndex = reader.readU8()
        reader.readU8() // pixel aspect ratio

        val gct: IntArray? = if (hasGct) readColorTable(reader, gctSize) else null
        val bgColor = if (gct != null && bgColorIndex in gct.indices) gct[bgColorIndex] else 0x00000000

        // Target output dimensions (scaled down cleanly if oversized)
        val safeMaxEdge = maxEdgePx.coerceAtLeast(32)
        val maxSrcEdge = max(srcWidth, srcHeight)
        val wasDownscaled = maxSrcEdge > safeMaxEdge
        val outWidth: Int
        val outHeight: Int
        if (wasDownscaled) {
            val scale = safeMaxEdge.toFloat() / maxSrcEdge.toFloat()
            outWidth = (srcWidth * scale).toInt().coerceAtLeast(1)
            outHeight = (srcHeight * scale).toInt().coerceAtLeast(1)
        } else {
            outWidth = srcWidth
            outHeight = srcHeight
        }

        // First lightweight pass: count frames so we can pick a uniform temporal stride without keeping 200 frames in RAM
        val savedPos = reader.pos
        val totalSourceFrames = countFramesQuickly(data, savedPos).coerceIn(1, MAX_DECODABLE_SOURCE_FRAMES)
        val safeMaxFrames = maxFrames.coerceAtLeast(1)
        val wasFrameCapped = totalSourceFrames > safeMaxFrames
        val frameStride = if (wasFrameCapped) {
            (totalSourceFrames.toFloat() / safeMaxFrames.toFloat()).coerceAtLeast(1f)
        } else {
            1f
        }

        val canvasPixels = IntArray(srcWidth * srcHeight)
        var previousCanvasCopy: IntArray? = null

        val outputFrames = ArrayList<IntArray>(minOf(totalSourceFrames, safeMaxFrames))
        val outputDurations = ArrayList<Int>(minOf(totalSourceFrames, safeMaxFrames))

        var gceDelayMs = DEFAULT_FRAME_DELAY_MS
        var gceTransparentFlag = false
        var gceTransparentIdx = -1
        var gceDisposal = 0

        var frameIndex = 0
        var nextKeepFloat = 0f
        var accumulatedDelayMs = 0
        var wasThrottled = false

        reader.pos = savedPos
        while (reader.hasRemaining() && frameIndex < MAX_DECODABLE_SOURCE_FRAMES) {
            val blockId = reader.readU8()
            when (blockId) {
                0x21 -> { // Extension block
                    if (!reader.hasRemaining()) break
                    val label = reader.readU8()
                    if (label == 0xF9) { // Graphic Control Extension
                        val size = reader.readU8()
                        if (size >= 4 && reader.remaining() >= size) {
                            val gcePacked = reader.readU8()
                            gceDisposal = (gcePacked ushr 2) and 0x07
                            gceTransparentFlag = (gcePacked and 0x01) != 0
                            val delayCs = reader.readU16()
                            gceDelayMs = if (delayCs <= 0) DEFAULT_FRAME_DELAY_MS else delayCs * 10
                            gceTransparentIdx = reader.readU8()
                            if (size > 4) reader.skip(size - 4)
                            skipSubBlocks(reader)
                        } else {
                            skipSubBlocks(reader)
                        }
                    } else {
                        skipSubBlocks(reader)
                    }
                }

                0x2C -> { // Image Descriptor
                    if (reader.remaining() < 9) break
                    val ix = reader.readU16()
                    val iy = reader.readU16()
                    val iw = reader.readU16()
                    val ih = reader.readU16()
                    val imgPacked = reader.readU8()
                    val hasLct = (imgPacked and 0x80) != 0
                    val interlaced = (imgPacked and 0x40) != 0
                    val lctSize = 1 shl ((imgPacked and 0x07) + 1)
                    val colorTable = if (hasLct) readColorTable(reader, lctSize) else gct

                    if (gceDisposal == 3) {
                        previousCanvasCopy = canvasPixels.copyOf()
                    }

                    val minCodeSize = reader.readU8()
                    val compressed = readSubBlocksConcat(reader)
                    if (colorTable != null && iw > 0 && ih > 0) {
                        val indices = decodeLzw(compressed, minCodeSize, iw * ih)
                        blitFrame(
                            canvas = canvasPixels,
                            canvasW = srcWidth,
                            canvasH = srcHeight,
                            ix = ix,
                            iy = iy,
                            iw = iw,
                            ih = ih,
                            interlaced = interlaced,
                            indices = indices,
                            colorTable = colorTable,
                            transparentFlag = gceTransparentFlag,
                            transparentIdx = gceTransparentIdx
                        )
                    }

                    val rawDelay = gceDelayMs.coerceAtLeast(20)
                    accumulatedDelayMs += rawDelay

                    val shouldKeep = frameIndex == 0 ||
                        (outputFrames.size < safeMaxFrames && frameIndex.toFloat() >= nextKeepFloat - 1e-3f)
                    if (shouldKeep) {
                        val minDelay = if (wasFrameCapped || wasDownscaled) {
                            MIN_DEGRADED_FRAME_DELAY_MS
                        } else {
                            MIN_NORMAL_FRAME_DELAY_MS
                        }
                        if (accumulatedDelayMs < minDelay) {
                            wasThrottled = true
                        }
                        val effectiveDelay = accumulatedDelayMs.coerceIn(minDelay, 4000)
                        val scaledPixels = if (wasDownscaled) {
                            scaleNearestOrBox(canvasPixels, srcWidth, srcHeight, outWidth, outHeight)
                        } else {
                            canvasPixels.copyOf()
                        }
                        outputFrames.add(scaledPixels)
                        outputDurations.add(effectiveDelay)
                        accumulatedDelayMs = 0
                        nextKeepFloat += frameStride
                    }

                    // Apply disposal method AFTER capturing this frame
                    when (gceDisposal) {
                        2 -> {
                            val clearColor = if (gceTransparentFlag) 0x00000000 else bgColor
                            val xEnd = (ix + iw).coerceAtMost(srcWidth)
                            val yEnd = (iy + ih).coerceAtMost(srcHeight)
                            for (y in iy.coerceAtLeast(0) until yEnd) {
                                val rowOff = y * srcWidth
                                for (x in ix.coerceAtLeast(0) until xEnd) {
                                    canvasPixels[rowOff + x] = clearColor
                                }
                            }
                        }

                        3 -> {
                            val prev = previousCanvasCopy
                            if (prev != null) {
                                prev.copyInto(canvasPixels)
                            }
                        }
                    }

                    // Reset GCE state for next frame
                    gceDelayMs = DEFAULT_FRAME_DELAY_MS
                    gceTransparentFlag = false
                    gceTransparentIdx = -1
                    gceDisposal = 0
                    frameIndex++
                }

                0x3B -> break // GIF Trailer
                else -> {
                    // Tolerate trailing zero padding or unknown bytes gracefully
                    if (blockId == 0) continue else break
                }
            }
        }

        // Add any trailing skipped-frame duration onto the final kept frame to preserve loop timing
        if (accumulatedDelayMs > 0 && outputDurations.isNotEmpty()) {
            val lastIdx = outputDurations.lastIndex
            outputDurations[lastIdx] = (outputDurations[lastIdx] + accumulatedDelayMs).coerceAtMost(4000)
        }

        if (outputFrames.isEmpty()) return null
        return DecodedGifRaw(
            width = outWidth,
            height = outHeight,
            sourceWidth = srcWidth,
            sourceHeight = srcHeight,
            sourceFrameCount = frameIndex.coerceAtLeast(outputFrames.size),
            framesArgb = outputFrames,
            durationsMs = outputDurations.toIntArray(),
            wasDownscaled = wasDownscaled,
            wasFrameCapped = wasFrameCapped,
            wasFrameRateThrottled = wasThrottled
        )
    }

    private fun countFramesQuickly(data: ByteArray, startPos: Int): Int {
        val r = ByteReader(data).apply { pos = startPos }
        var count = 0
        while (r.hasRemaining() && count < MAX_DECODABLE_SOURCE_FRAMES) {
            when (r.readU8()) {
                0x21 -> {
                    if (!r.hasRemaining()) break
                    r.readU8()
                    skipSubBlocks(r)
                }

                0x2C -> {
                    if (r.remaining() < 9) break
                    r.skip(8)
                    val packed = r.readU8()
                    if ((packed and 0x80) != 0) {
                        val lctSize = 1 shl ((packed and 0x07) + 1)
                        r.skip(lctSize * 3)
                    }
                    if (!r.hasRemaining()) break
                    r.readU8() // LZW min code size
                    skipSubBlocks(r)
                    count++
                }

                0x3B -> break
                0x00 -> continue
                else -> break
            }
        }
        return count
    }

    private fun readColorTable(reader: ByteReader, count: Int): IntArray {
        val table = IntArray(count)
        for (i in 0 until count) {
            if (reader.remaining() < 3) break
            val r = reader.readU8()
            val g = reader.readU8()
            val b = reader.readU8()
            table[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return table
    }

    private fun skipSubBlocks(reader: ByteReader) {
        while (reader.hasRemaining()) {
            val len = reader.readU8()
            if (len <= 0) break
            reader.skip(len)
        }
    }

    private fun readSubBlocksConcat(reader: ByteReader): ByteArray {
        val chunks = ArrayList<ByteArray>(8)
        var total = 0
        while (reader.hasRemaining()) {
            val len = reader.readU8()
            if (len <= 0) break
            val actual = len.coerceAtMost(reader.remaining())
            val slice = reader.data.copyOfRange(reader.pos, reader.pos + actual)
            reader.pos += actual
            chunks.add(slice)
            total += actual
        }
        val out = ByteArray(total)
        var offset = 0
        for (c in chunks) {
            c.copyInto(out, offset)
            offset += c.size
        }
        return out
    }

    private fun decodeLzw(compressed: ByteArray, minCodeSize: Int, pixelCount: Int): ByteArray {
        val pixels = ByteArray(pixelCount)
        if (minCodeSize < 2 || minCodeSize > 11 || compressed.isEmpty()) return pixels

        val maxStack = 4096
        val prefix = IntArray(maxStack)
        val suffix = ByteArray(maxStack)
        val stack = ByteArray(maxStack + 1)

        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var available = clearCode + 2
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var oldCode = -1

        for (i in 0 until clearCode) {
            prefix[i] = 0
            suffix[i] = i.toByte()
        }

        var bitBuf = 0
        var bitsInBuf = 0
        var bytePos = 0
        var outPos = 0
        var first = 0
        var top = 0

        while (outPos < pixelCount) {
            if (top == 0) {
                while (bitsInBuf < codeSize) {
                    if (bytePos >= compressed.size) return pixels
                    bitBuf = bitBuf or ((compressed[bytePos++].toInt() and 0xFF) shl bitsInBuf)
                    bitsInBuf += 8
                }
                val code = bitBuf and codeMask
                bitBuf = bitBuf ushr codeSize
                bitsInBuf -= codeSize

                if (code == eoiCode) break
                if (code == clearCode) {
                    codeSize = minCodeSize + 1
                    codeMask = (1 shl codeSize) - 1
                    available = clearCode + 2
                    oldCode = -1
                    continue
                }
                if (oldCode == -1) {
                    if (code < clearCode) {
                        pixels[outPos++] = suffix[code]
                        oldCode = code
                        first = code
                    }
                    continue
                }

                val inCode = code
                var curCode = code
                if (curCode >= available) {
                    if (curCode > available) break
                    stack[top++] = first.toByte()
                    curCode = oldCode
                }
                while (curCode >= clearCode && top < maxStack) {
                    stack[top++] = suffix[curCode]
                    curCode = prefix[curCode]
                }
                first = suffix[curCode].toInt() and 0xFF
                if (top < maxStack) {
                    stack[top++] = first.toByte()
                }

                if (available < maxStack) {
                    prefix[available] = oldCode
                    suffix[available] = first.toByte()
                    available++
                    if ((available and codeMask) == 0 && available < maxStack) {
                        codeSize++
                        codeMask = (1 shl codeSize) - 1
                    }
                }
                oldCode = inCode
            }

            if (top > 0) {
                pixels[outPos++] = stack[--top]
            }
        }
        return pixels
    }

    private fun blitFrame(
        canvas: IntArray,
        canvasW: Int,
        canvasH: Int,
        ix: Int,
        iy: Int,
        iw: Int,
        ih: Int,
        interlaced: Boolean,
        indices: ByteArray,
        colorTable: IntArray,
        transparentFlag: Boolean,
        transparentIdx: Int
    ) {
        var pass = 1
        var inc = 8
        var iline = 0

        for (y in 0 until ih) {
            var line = y
            if (interlaced) {
                if (iline >= ih) {
                    pass++
                    when (pass) {
                        2 -> iline = 4
                        3 -> {
                            iline = 2
                            inc = 4
                        }
                        4 -> {
                            iline = 1
                            inc = 2
                        }
                    }
                }
                line = iline
                iline += inc
            }
            val dstY = iy + line
            if (dstY !in 0 until canvasH) continue
            val dstRow = dstY * canvasW
            val srcRow = y * iw
            for (x in 0 until iw) {
                val dstX = ix + x
                if (dstX !in 0 until canvasW) continue
                val idx = indices[srcRow + x].toInt() and 0xFF
                if (transparentFlag && idx == transparentIdx) continue
                if (idx in colorTable.indices) {
                    canvas[dstRow + dstX] = colorTable[idx]
                }
            }
        }
    }

    private fun scaleNearestOrBox(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): IntArray {
        val dst = IntArray(dstW * dstH)
        val scaleX = srcW.toFloat() / dstW.toFloat()
        val scaleY = srcH.toFloat() / dstH.toFloat()
        for (y in 0 until dstH) {
            val sy = (y * scaleY).toInt().coerceIn(0, srcH - 1)
            val srcRow = sy * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = (x * scaleX).toInt().coerceIn(0, srcW - 1)
                dst[dstRow + x] = src[srcRow + sx]
            }
        }
        return dst
    }

    private class ByteReader(val data: ByteArray) {
        var pos: Int = 0
        fun remaining(): Int = (data.size - pos).coerceAtLeast(0)
        fun hasRemaining(): Boolean = pos < data.size
        fun readU8(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
        fun readU16(): Int {
            val lo = readU8()
            val hi = readU8()
            return lo or (hi shl 8)
        }
        fun skip(n: Int) {
            pos = (pos + n).coerceAtMost(data.size)
        }
    }
}
