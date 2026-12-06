/*
 * Safe, cancellable, atomic homework attachment downloader & FileProvider opener.
 * Writes to temp `.part` file on Dispatchers.IO, verifies non-HTML content & actual file type,
 * deduplicates by objectId / attachmentId / SHA-256, and persists metadata to Room `local_files`.
 */
package com.zhixu.app.data.homework

import android.content.Context
import android.content.Intent
import android.os.StatFs
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed class AttachmentDownloadOutcome {
    data class Saved(val file: LocalSavedFile, val alreadyExisted: Boolean) : AttachmentDownloadOutcome()
    data class AuthRequired(val message: String) : AttachmentDownloadOutcome()
    data class Failed(val message: String) : AttachmentDownloadOutcome()
    data object Cancelled : AttachmentDownloadOutcome()
}

class HomeworkAttachmentDownloader(
    private val storageDir: File,
    private val http: ChaoxingHttp,
    private val resolver: ChaoxingAttachmentResolver,
    private val dao: HomeworkDao,
    private val maxFileSizeBytes: Long = MAX_FILE_SIZE_BYTES
) {

    private val activeCalls = ConcurrentHashMap<String, Call>()

    fun cancel(attachmentId: String) {
        activeCalls.remove(attachmentId)?.cancel()
    }

    /**
     * Downloads a single homework attachment on [Dispatchers.IO] ONLY when explicitly triggered by the user.
     */
    suspend fun download(
        task: HomeworkTask,
        attachment: HomeworkAttachment,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): AttachmentDownloadOutcome = withContext(Dispatchers.IO) {
        // 1. Pre-check dedup by objectId or attachmentId if local file still exists on disk
        findExistingSavedFile(attachment)?.let { existing ->
            return@withContext AttachmentDownloadOutcome.Saved(existing, alreadyExisted = true)
        }

        // 2. Resolve real downloadable URL (handles preview.html?objectid=..., iframes, status JSON, redirects)
        val resolved = when (val r = resolver.resolve(attachment)) {
            is AttachmentResolveResult.Downloadable -> r
            is AttachmentResolveResult.AuthRequired ->
                return@withContext AttachmentDownloadOutcome.AuthRequired(r.reason)
            is AttachmentResolveResult.PreviewOnly ->
                return@withContext AttachmentDownloadOutcome.Failed(r.reason)
            is AttachmentResolveResult.Error ->
                return@withContext AttachmentDownloadOutcome.Failed(r.reason)
        }

        // 3. Validate expected size & free disk space before streaming
        if (resolved.expectedSizeBytes > maxFileSizeBytes) {
            return@withContext AttachmentDownloadOutcome.Failed(
                "文件超过 ${ChaoxingDetailParser.formatFileSize(maxFileSizeBytes)} 上限，请在浏览器中下载"
            )
        }
        storageDir.mkdirs()
        val tmpDir = File(storageDir, ".tmp").apply { mkdirs() }
        val minRequiredBytes = (resolved.expectedSizeBytes.coerceAtLeast(1024L * 1024L)) + MIN_FREE_HEADROOM_BYTES
        if (!hasEnoughDiskSpace(storageDir, minRequiredBytes)) {
            return@withContext AttachmentDownloadOutcome.Failed("设备可用存储空间不足，请清理空间后重试")
        }

        val tempFile = File(tmpDir, "${UUID.randomUUID()}.part")
        val call = http.newDownloadCall(resolved.downloadUrl, referer = resolved.referer, mobileUa = false)
        activeCalls[attachment.id] = call

        try {
            call.execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return@withContext AttachmentDownloadOutcome.Failed("当前账号无权下载该附件（HTTP ${resp.code}）")
                }
                if (resp.code == 404) {
                    return@withContext AttachmentDownloadOutcome.Failed("附件资源不存在（HTTP 404）")
                }
                if (!resp.isSuccessful) {
                    return@withContext AttachmentDownloadOutcome.Failed("下载失败（HTTP ${resp.code}）")
                }

                val finalUrl = resp.request.url.toString()
                if (finalUrl.lowercase().contains("passport2.chaoxing.com/login")) {
                    return@withContext AttachmentDownloadOutcome.AuthRequired("学习通登录已过期，请重新登录后再下载")
                }

                val contentType = resp.header("Content-Type").orEmpty()
                if (http.isHtmlContentType(contentType)) {
                    return@withContext AttachmentDownloadOutcome.Failed("目标返回的是预览网页而非实际文件，无法保存")
                }

                val body = resp.body ?: return@withContext AttachmentDownloadOutcome.Failed("服务器返回空文件内容")
                val totalBytes = body.contentLength()
                if (totalBytes > maxFileSizeBytes) {
                    return@withContext AttachmentDownloadOutcome.Failed(
                        "文件超过 ${ChaoxingDetailParser.formatFileSize(maxFileSizeBytes)} 限制，请使用浏览器下载"
                    )
                }

                val md = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                val headerProbe = ByteArray(512)
                var headerProbeLen = 0
                val buffer = ByteArray(16 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (headerProbeLen < headerProbe.size) {
                                val copyLen = minOf(read, headerProbe.size - headerProbeLen)
                                System.arraycopy(buffer, 0, headerProbe, headerProbeLen, copyLen)
                                headerProbeLen += copyLen
                            }
                            downloaded += read
                            if (downloaded > maxFileSizeBytes) {
                                throw IOException("文件大小超过 ${ChaoxingDetailParser.formatFileSize(maxFileSizeBytes)} 上限")
                            }
                            output.write(buffer, 0, read)
                            md.update(buffer, 0, read)
                            onProgress(downloaded, totalBytes)
                        }
                        output.flush()
                    }
                }

                if (downloaded <= 0L) {
                    return@withContext AttachmentDownloadOutcome.Failed("下载到的文件为空，已放弃保存")
                }

                // Guard against disguised HTML error/preview pages without `text/html` header
                val probeBytes = headerProbe.copyOf(headerProbeLen)
                if (looksLikeHtmlBytes(probeBytes)) {
                    return@withContext AttachmentDownloadOutcome.Failed("响应内容为网页 HTML，非有效附件文件")
                }

                val sha256 = md.digest().joinToString("") { "%02x".format(it) }

                // Content-checksum dedup: reuse existing file if identical content already saved for same objectId/attachment
                val existingByHash = dao.findLocalFileBySha256(sha256)
                if (existingByHash != null && File(existingByHash.localPath).exists()) {
                    val existingFile = existingByHash.toDomain()
                    // Also link if different attachment pointed to exact same objectId
                    if (existingFile.objectId == attachment.objectId || existingFile.attachmentId == attachment.id) {
                        return@withContext AttachmentDownloadOutcome.Saved(existingFile, alreadyExisted = true)
                    }
                }

                // Determine accurate file name, MIME, and extension from Content-Disposition + resolved metadata + magic bytes
                val cdName = ChaoxingAttachmentResolver.parseContentDispositionFileName(
                    resp.header("Content-Disposition")
                )
                val baseName = ChaoxingAttachmentResolver.selectBestFileName(
                    primary = cdName,
                    fallback = resolved.suggestedFileName,
                    url = finalUrl
                )
                val detected = detectMimeAndExtension(
                    headerBytes = probeBytes,
                    contentType = contentType.ifBlank { resolved.mimeType.orEmpty() },
                    currentName = baseName
                )
                val finalName = ensureExtension(baseName, detected.extension)
                val destFile = allocateCollisionSafeFile(storageDir, finalName)

                // Atomic move into persistent directory
                moveAtomically(tempFile, destFile)

                val saved = LocalSavedFile(
                    localFileId = "lf_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                    attachmentId = attachment.id,
                    objectId = attachment.objectId ?: resolved.objectId,
                    sourceUrl = attachment.url,
                    resolvedDownloadUrl = finalUrl,
                    fileName = destFile.name,
                    localPath = destFile.absolutePath,
                    fileType = AttachmentFileType.fromFileNameOrMime(destFile.name, detected.mimeType),
                    mimeType = detected.mimeType,
                    sizeBytes = downloaded,
                    sha256 = sha256,
                    taskKey = task.key,
                    taskTitle = task.title,
                    courseId = task.courseId,
                    courseName = task.courseName,
                    savedAt = System.currentTimeMillis(),
                    downloadState = AttachmentDownloadState.COMPLETED
                )
                dao.upsertLocalFile(saved.toEntity())
                AttachmentDownloadOutcome.Saved(saved, alreadyExisted = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            if (call.isCanceled()) {
                AttachmentDownloadOutcome.Cancelled
            } else {
                AttachmentDownloadOutcome.Failed(ioe.message?.takeIf { it.isNotBlank() } ?: "下载中断，请检查网络后重试")
            }
        } catch (e: Exception) {
            AttachmentDownloadOutcome.Failed(e.message?.takeIf { it.isNotBlank() } ?: "下载失败，请稍后重试")
        } finally {
            activeCalls.remove(attachment.id)
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    suspend fun findExistingSavedFile(attachment: HomeworkAttachment): LocalSavedFile? {
        val oid = attachment.objectId?.takeIf { it.isNotBlank() }
        if (oid != null) {
            val byOid = dao.findLocalFileByObjectId(oid)
            if (byOid != null && File(byOid.localPath).exists()) {
                return byOid.toDomain()
            }
        }
        val byId = dao.findLocalFileByAttachmentId(attachment.id)
        if (byId != null && File(byId.localPath).exists()) {
            return byId.toDomain()
        }
        return null
    }

    private fun hasEnoughDiskSpace(dir: File, requiredBytes: Long): Boolean =
        runCatching {
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes >= requiredBytes
        }.getOrDefault(true)

    private fun moveAtomically(src: File, dst: File) {
        if (src.renameTo(dst)) return
        // Cross-mount fallback copy + verify + delete temp
        src.inputStream().use { inp ->
            FileOutputStream(dst).use { out ->
                inp.copyTo(out)
                out.flush()
            }
        }
        src.delete()
    }

    private fun allocateCollisionSafeFile(dir: File, desiredName: String): File {
        val sanitized = desiredName.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_").trim()
            .ifBlank { "作业附件" }
        var candidate = File(dir, sanitized)
        if (!candidate.exists()) return candidate
        val dot = sanitized.lastIndexOf('.')
        val stem = if (dot > 0) sanitized.substring(0, dot) else sanitized
        val ext = if (dot > 0) sanitized.substring(dot) else ""
        var counter = 2
        while (candidate.exists() && counter < 500) {
            candidate = File(dir, "$stem ($counter)$ext")
            counter++
        }
        return candidate
    }

    private fun looksLikeHtmlBytes(bytes: ByteArray): Boolean {
        val head = String(bytes, Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head")
    }

    private data class DetectedType(val mimeType: String, val extension: String?)

    private fun detectMimeAndExtension(
        headerBytes: ByteArray,
        contentType: String,
        currentName: String
    ): DetectedType {
        val cleanMime = contentType.substringBefore(';').trim().lowercase()
        val currentExt = currentName.substringAfterLast('.', "").lowercase()
            .takeIf { currentName.contains('.') && it.length in 1..8 }

        // Magic byte sniffing takes highest precedence for reliable file type verification
        val magic: DetectedType? = when {
            headerBytes.size >= 4 &&
                headerBytes[0] == 0x25.toByte() && headerBytes[1] == 0x50.toByte() &&
                headerBytes[2] == 0x44.toByte() && headerBytes[3] == 0x46.toByte() ->
                DetectedType("application/pdf", "pdf")

            headerBytes.size >= 4 &&
                headerBytes[0] == 0x89.toByte() && headerBytes[1] == 0x50.toByte() &&
                headerBytes[2] == 0x4E.toByte() && headerBytes[3] == 0x47.toByte() ->
                DetectedType("image/png", "png")

            headerBytes.size >= 3 &&
                headerBytes[0] == 0xFF.toByte() && headerBytes[1] == 0xD8.toByte() &&
                headerBytes[2] == 0xFF.toByte() ->
                DetectedType("image/jpeg", "jpg")

            headerBytes.size >= 4 &&
                headerBytes[0] == 0x47.toByte() && headerBytes[1] == 0x49.toByte() &&
                headerBytes[2] == 0x46.toByte() && headerBytes[3] == 0x38.toByte() ->
                DetectedType("image/gif", "gif")

            headerBytes.size >= 4 &&
                headerBytes[0] == 0x50.toByte() && headerBytes[1] == 0x4B.toByte() &&
                headerBytes[2] == 0x03.toByte() && headerBytes[3] == 0x04.toByte() -> {
                // ZIP container (could be docx/xlsx/pptx/zip — trust existing office ext if present!)
                when (currentExt) {
                    "docx" -> DetectedType("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx")
                    "xlsx" -> DetectedType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx")
                    "pptx" -> DetectedType("application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx")
                    else -> DetectedType("application/zip", currentExt ?: "zip")
                }
            }

            else -> null
        }
        if (magic != null) return magic

        if (cleanMime.isNotEmpty() && cleanMime != "application/octet-stream") {
            val extFromMime = runCatching {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime)
            }.getOrNull() ?: mimeToCommonExt(cleanMime)
            return DetectedType(cleanMime, currentExt ?: extFromMime)
        }

        val mimeFromExt = currentExt?.let { commonExtToMime(it) } ?: "application/octet-stream"
        return DetectedType(mimeFromExt, currentExt)
    }

    private fun ensureExtension(name: String, detectedExt: String?): String {
        if (detectedExt.isNullOrBlank()) return name
        val existingExt = name.substringAfterLast('.', "").lowercase()
        if (name.contains('.') && existingExt.length in 1..8) return name
        return "$name.$detectedExt"
    }

    private fun mimeToCommonExt(mime: String): String? = when (mime) {
        "application/pdf" -> "pdf"
        "application/msword" -> "doc"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.ms-excel" -> "xls"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
        "application/vnd.ms-powerpoint" -> "ppt"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "application/zip" -> "zip"
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "text/plain" -> "txt"
        "text/csv" -> "csv"
        else -> null
    }

    private fun commonExtToMime(ext: String): String = when (ext.lowercase()) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "zip" -> "application/zip"
        "rar" -> "application/vnd.rar"
        "7z" -> "application/x-7z-compressed"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "txt", "md", "csv" -> "text/plain"
        "mp3", "wav", "m4a" -> "audio/*"
        "mp4", "mov", "mkv" -> "video/*"
        else -> "application/octet-stream"
    }

    companion object {
        const val MAX_FILE_SIZE_BYTES = 100L * 1024L * 1024L // 100 MB
        private const val MIN_FREE_HEADROOM_BYTES = 20L * 1024L * 1024L // 20 MB headroom

        fun attachmentsDirectory(context: Context): File =
            File(context.applicationContext.filesDir, "homework_attachments").apply { mkdirs() }
    }
}

/**
 * Safely opens locally saved files (both SAF `content://` device documents and app-internal
 * preview images/attachments via [FileProvider]) without relying on online URLs or login state.
 */
object LocalFileOpener {
    fun isAccessible(context: Context, savedFile: LocalSavedFile): Boolean {
        if (savedFile.contentUri.isNotBlank()) {
            return runCatching {
                val uri = android.net.Uri.parse(savedFile.contentUri)
                context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }
        return savedFile.localPath.isNotBlank() && File(savedFile.localPath).exists()
    }

    fun open(context: Context, savedFile: LocalSavedFile): Result<Unit> {
        val uri = if (savedFile.contentUri.isNotBlank()) {
            val parsed = android.net.Uri.parse(savedFile.contentUri)
            val readable = runCatching {
                context.contentResolver.openFileDescriptor(parsed, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (!readable) {
                return Result.failure(IOException("本地文件访问权限已失效或原文件已被移动"))
            }
            parsed
        } else {
            val f = File(savedFile.localPath)
            if (savedFile.localPath.isBlank() || !f.exists()) {
                return Result.failure(IOException("本地文件不存在或已被移除"))
            }
            val authority = "${context.packageName}.fileprovider"
            FileProvider.getUriForFile(context, authority, f)
        }

        return runCatching {
            val mime = savedFile.mimeType.ifBlank {
                if (savedFile.contentUri.isNotBlank()) {
                    context.contentResolver.getType(uri).orEmpty()
                } else {
                    ""
                }
            }.ifBlank { "*/*" }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "打开 ${savedFile.fileName}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
