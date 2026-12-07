package com.zhixu.app.data.update

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

sealed class ApkDownloadOutcome {
    data class Success(val apkFile: File, val reusedExisting: Boolean = false) : ApkDownloadOutcome()
    data object Cancelled : ApkDownloadOutcome()
    data class Failed(val message: String) : ApkDownloadOutcome()
}

/**
 * Streaming OkHttp APK downloader running strictly on [Dispatchers.IO].
 * - Never loads the entire APK into RAM; copies in 16KB chunks to a temp `.part` file.
 * - Moves atomically into `<cacheDir>/apk_updates/` upon completion and deletes `.part` on any error/cancel.
 * - Reuses an already-downloaded file for the exact same `apkAssetName` + expected size without duplicating.
 */
class ApkDownloader(
    private val updatesDir: File,
    private val client: OkHttpClient = defaultClient(),
    private val requireHttps: Boolean = true
) {
    private val activeCall = AtomicReference<Call?>(null)

    fun cancel() {
        activeCall.getAndSet(null)?.cancel()
    }

    fun targetApkFile(update: VerifiedUpdatePackage): File {
        val safeName = update.metadata.apkAssetName
            .replace(Regex("""[\\/:*?"<>|\r\n]"""), "_")
            .ifBlank { "ZHIXU-${update.metadata.versionName}.apk" }
        return File(updatesDir, safeName)
    }

    suspend fun download(
        update: VerifiedUpdatePackage,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedBytesPerSec: Long) -> Unit
    ): ApkDownloadOutcome = withContext(Dispatchers.IO) {
        updatesDir.mkdirs()
        val destFile = targetApkFile(update)
        val expectedSize = update.apkAsset.size

        // Reuse existing intact file for the same version (ApkVerifier will still re-verify SHA-256!)
        if (destFile.exists() && destFile.length() > 0L && (expectedSize <= 0L || destFile.length() == expectedSize)) {
            onProgress(destFile.length(), destFile.length(), 0L)
            return@withContext ApkDownloadOutcome.Success(destFile, reusedExisting = true)
        }

        // Clean stale APKs from older version attempts so cache stays tidy
        val requiredSpace = (expectedSize.coerceAtLeast(10L * 1024L * 1024L)) + MIN_DISK_HEADROOM_BYTES
        if (!hasEnoughSpace(updatesDir, requiredSpace)) {
            return@withContext ApkDownloadOutcome.Failed("设备存储空间不足，请清理空间后重试")
        }

        val downloadUrl = update.apkAsset.browserDownloadUrl.trim()
        if (requireHttps && !downloadUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext ApkDownloadOutcome.Failed("安装包下载地址非安全 HTTPS 链接，已禁止下载")
        }

        val tmpDir = File(updatesDir, ".tmp").apply { mkdirs() }
        val tempFile = File(tmpDir, "${UUID.randomUUID()}.part")
        val req = Request.Builder()
            .url(downloadUrl)
            .header("Accept", "application/octet-stream,*/*")
            .header("User-Agent", "ZHIXU-Android-Updater")
            .build()
        val call = client.newCall(req)
        activeCall.set(call)

        try {
            call.execute().use { resp ->
                if (requireHttps && !resp.request.url.isHttps) {
                    return@withContext ApkDownloadOutcome.Failed("下载重定向目标非安全 HTTPS 链接，已中止下载")
                }
                if (!resp.isSuccessful) {
                    return@withContext ApkDownloadOutcome.Failed("下载 APK 失败（HTTP ${resp.code}）")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    return@withContext ApkDownloadOutcome.Failed("下载地址返回了网页而非 APK 文件")
                }
                val body = resp.body ?: return@withContext ApkDownloadOutcome.Failed("服务器返回空响应体")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedSize

                val buffer = ByteArray(16 * 1024)
                var downloaded = 0L
                var lastReportTime = System.currentTimeMillis()
                var lastReportBytes = 0L

                onProgress(0L, totalBytes, 0L)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            val dt = now - lastReportTime
                            if (dt >= PROGRESS_THROTTLE_MS) {
                                val deltaBytes = downloaded - lastReportBytes
                                val speed = if (dt > 0L) (deltaBytes * 1000L) / dt else 0L
                                onProgress(downloaded, totalBytes, speed)
                                lastReportTime = now
                                lastReportBytes = downloaded
                            }
                        }
                        output.flush()
                    }
                }

                if (downloaded <= 0L) {
                    return@withContext ApkDownloadOutcome.Failed("下载的 APK 文件为空")
                }
                if (expectedSize > 0L && downloaded != expectedSize) {
                    return@withContext ApkDownloadOutcome.Failed(
                        "下载文件大小不完整（已下载 $downloaded 字节，预期 $expectedSize 字节）"
                    )
                }

                onProgress(downloaded, totalBytes.coerceAtLeast(downloaded), 0L)

                if (destFile.exists()) destFile.delete()
                moveAtomically(tempFile, destFile)
                ApkDownloadOutcome.Success(destFile, reusedExisting = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            if (call.isCanceled()) {
                ApkDownloadOutcome.Cancelled
            } else {
                ApkDownloadOutcome.Failed(ioe.message?.takeIf { it.isNotBlank() } ?: "下载中断，请检查网络后重试")
            }
        } catch (e: Exception) {
            ApkDownloadOutcome.Failed(e.message?.takeIf { it.isNotBlank() } ?: "下载失败，请稍后重试")
        } finally {
            activeCall.compareAndSet(call, null)
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun moveAtomically(src: File, dst: File) {
        if (src.renameTo(dst)) return
        src.inputStream().use { inp ->
            FileOutputStream(dst).use { out ->
                inp.copyTo(out)
                out.flush()
            }
        }
        src.delete()
    }

    private fun hasEnoughSpace(dir: File, requiredBytes: Long): Boolean = runCatching {
        StatFs(dir.absolutePath).availableBytes >= requiredBytes
    }.getOrDefault(true)

    companion object {
        private const val PROGRESS_THROTTLE_MS = 120L
        private const val MIN_DISK_HEADROOM_BYTES = 30L * 1024L * 1024L

        fun updatesDirectory(context: Context): File =
            File(context.applicationContext.cacheDir, "apk_updates").apply { mkdirs() }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
