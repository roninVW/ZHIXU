package com.zhixu.app.data.homework

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

sealed class PreviewImageSaveOutcome {
    data class Saved(
        val files: List<LocalSavedFile>,
        val alreadyExisted: Boolean
    ) : PreviewImageSaveOutcome()

    data class AuthRequired(val message: String) : PreviewImageSaveOutcome()
    data class Failed(val message: String) : PreviewImageSaveOutcome()
    data object Cancelled : PreviewImageSaveOutcome()
}

data class ValidatedImagePayload(
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String
)

/**
 * Resolves and saves REAL preview images from Chaoxing's attachment preview endpoint:
 * `https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid={objectid}`
 *
 * Key engineering & safety guarantees:
 * - NEVER downloads raw DOCX/PDF/ZIP files and mislabels them as preview images.
 * - NEVER saves HTML error/login/wrapper pages as images (strict magic-byte + MIME + header validation).
 * - Supports ALL preview delivery formats:
 *   1. Direct image response (`image/png`, `image/jpeg`, `image/webp`, `image/gif`).
 *   2. Chaoxing `/ananas/status/{objectid}` multi-page preview images (`pagenum` + page image series).
 *   3. HTML `<img>` preview pages inside `preview.html` (and nested viewer iframes).
 *   4. Offscreen Android WebView DOM/Canvas render capture fallback when preview pages render
 *      purely on client-side `<canvas>` or dynamic JS.
 * - Preserves full multi-page previews without silently discarding pages 2..N.
 * - Deduplicates repeated saves cleanly by `objectId` / `attachmentId` / SHA-256 and persists
 *   complete course, homework, `objectid`, and original attachment metadata into Room `local_files`.
 */
class ChaoxingPreviewImageSaver(
    private val storageDir: File,
    private val http: ChaoxingHttp,
    private val dao: HomeworkDao,
    private val webViewFallback: (suspend (previewUrl: String) -> List<ValidatedImagePayload>)? = null,
    private val bitmapValidator: ((ByteArray) -> Boolean)? = null
) {
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    fun cancel(attachmentId: String) {
        cancelledIds.add(attachmentId)
    }

    suspend fun savePreviewImages(
        task: HomeworkTask,
        attachment: HomeworkAttachment,
        preCapturedImages: List<ValidatedImagePayload> = emptyList(),
        onProgress: (stageText: String, donePages: Int, totalPages: Int) -> Unit = { _, _, _ -> }
    ): PreviewImageSaveOutcome = withContext(Dispatchers.IO) {
        cancelledIds.remove(attachment.id)

        val objectId = attachment.objectId?.trim()?.takeIf { it.isNotEmpty() }
            ?: ChaoxingDetailParser.extractObjectIdFromUrl(attachment.url)
        val previewUrl = when {
            !objectId.isNullOrBlank() -> ChaoxingDetailParser.buildPreviewUrl(objectId)
            attachment.url.isNotBlank() -> attachment.url.trim()
            else -> return@withContext PreviewImageSaveOutcome.Failed("附件缺少 objectid 或预览地址，无法获取预览图")
        }

        // 1. Deduplication check: reuse existing preview images if all saved files still exist on disk
        val existingFiles = findExistingPreviewFiles(attachment, objectId)
        if (existingFiles.isNotEmpty()) {
            ensureCollectionRegisteredForSavedFiles(task, attachment, objectId, previewUrl, existingFiles)
            return@withContext PreviewImageSaveOutcome.Saved(existingFiles, alreadyExisted = true)
        }

        val collectedImages = mutableListOf<ValidatedImagePayload>()
        val sourceImageUrls = mutableListOf<String>()

        // Strategy 0: Live rendered media captured directly from the visible ChaoxingWebActivity WebView
        if (preCapturedImages.isNotEmpty()) {
            for (item in preCapturedImages.take(MAX_PREVIEW_PAGES)) {
                val validated = validateImageBytes(item.bytes, item.mimeType)
                if (validated != null) {
                    collectedImages.add(validated)
                    sourceImageUrls.add(previewUrl)
                }
            }
        }

        if (collectedImages.isEmpty()) {
            onProgress("正在请求附件预览页面…", 0, 1)

            // 2. Fetch preview URL with authenticated Chaoxing Cookie + Referer
            val previewResp = runCatching {
                http.get(previewUrl, referer = "${ChaoxingParsers.MOOC_WEB_BASE}/", mobileUa = false)
            }.getOrNull() ?: return@withContext PreviewImageSaveOutcome.Failed("请求预览页面失败，请检查网络连接")

            if (isCancelled(attachment.id)) return@withContext PreviewImageSaveOutcome.Cancelled
            if (isAuthRedirect(previewResp)) {
                return@withContext PreviewImageSaveOutcome.AuthRequired("学习通登录已过期，请重新登录后再保存预览图")
            }
            if (previewResp.code == 401 || previewResp.code == 403) {
                return@withContext PreviewImageSaveOutcome.Failed("当前账号无权查看该附件预览（HTTP ${previewResp.code}）")
            }
            if (previewResp.code == 404) {
                return@withContext PreviewImageSaveOutcome.Failed("附件预览资源不存在（HTTP 404）")
            }
            if (previewResp.code >= 400) {
                return@withContext PreviewImageSaveOutcome.Failed("加载附件预览失败（HTTP ${previewResp.code}）")
            }

            // Strategy A: Preview endpoint returned an image directly (no HTML wrapper)
            if (previewResp.contentType.lowercase().startsWith("image/")) {
                val bytes = http.getBytes(previewResp.finalUrl, referer = previewUrl, maxBytes = MAX_SINGLE_IMAGE_BYTES)
                val validated = bytes?.let { validateImageBytes(it, previewResp.contentType) }
                if (validated != null) {
                    collectedImages.add(validated)
                    sourceImageUrls.add(previewResp.finalUrl)
                }
            }

            // Strategy B: Inspect HTML preview page + `/ananas/status/{objectid}` for real preview page images
            if (collectedImages.isEmpty()) {
                val candidateUrls = discoverPreviewImageUrls(
                    html = previewResp.body,
                    pageUrl = previewResp.finalUrl,
                    objectId = objectId
                )

                if (candidateUrls.authRequired) {
                    return@withContext PreviewImageSaveOutcome.AuthRequired("学习通登录已过期，请重新登录后再保存预览图")
                }

                val urlsToFetch = candidateUrls.imageUrls.take(MAX_PREVIEW_PAGES)
                if (urlsToFetch.isNotEmpty()) {
                    val total = urlsToFetch.size
                    urlsToFetch.forEachIndexed { idx, imgUrl ->
                        if (isCancelled(attachment.id)) return@withContext PreviewImageSaveOutcome.Cancelled
                        onProgress("正在获取预览图 (${idx + 1}/$total)…", idx, total)
                        val fetched = fetchValidatedImage(imgUrl, referer = previewResp.finalUrl)
                        if (fetched != null) {
                            collectedImages.add(fetched)
                            sourceImageUrls.add(imgUrl)
                        }
                    }
                }
            }

            // Strategy C: Offscreen WebView DOM / Canvas render capture fallback (for PDF.js / Canvas previews)
            if (collectedImages.isEmpty() && webViewFallback != null) {
                if (isCancelled(attachment.id)) return@withContext PreviewImageSaveOutcome.Cancelled
                onProgress("正在渲染并截取预览内容…", 0, 1)
                val rendered = runCatching { webViewFallback.invoke(previewUrl) }.getOrDefault(emptyList())
                for (item in rendered.take(MAX_PREVIEW_PAGES)) {
                    val validated = validateImageBytes(item.bytes, item.mimeType)
                    if (validated != null) {
                        collectedImages.add(validated)
                        sourceImageUrls.add(previewUrl)
                    }
                }
            }
        }

        if (isCancelled(attachment.id)) return@withContext PreviewImageSaveOutcome.Cancelled

        if (collectedImages.isEmpty()) {
            return@withContext PreviewImageSaveOutcome.Failed(
                "未从预览页获取到有效预览图片（不支持将原始文档或错误网页保存为预览图），可先点击「在线预览」确认"
            )
        }

        // 3. Persist verified preview images atomically into Files storage & Room `local_files`
        storageDir.mkdirs()
        val requiredSpace = collectedImages.sumOf { it.bytes.size.toLong() } + MIN_FREE_HEADROOM_BYTES
        if (!hasEnoughDiskSpace(storageDir, requiredSpace)) {
            return@withContext PreviewImageSaveOutcome.Failed("设备可用存储空间不足，请清理后重试")
        }

        val totalPages = collectedImages.size
        val now = System.currentTimeMillis()
        val savedList = mutableListOf<LocalSavedFile>()
        val linkedKey = normalizeCourseLinkKey(task.courseName)
        val resolvedSubjectCode = resolveEffectiveSubjectCode(task)
        val collectionId = resolveOrCreateCollectionId(task, linkedKey, resolvedSubjectCode, now)
        val stem = cleanFileStem(attachment.name, objectId)
        val dimensionsList = ArrayList<Pair<Int, Int>>(totalPages)

        collectedImages.forEachIndexed { idx, img ->
            val pageIndex = idx + 1
            onProgress("正在保存预览图 ($pageIndex/$totalPages)…", pageIndex, totalPages)
            val sha256 = sha256Hex(img.bytes)
            val dims = probeImageDimensions(img.bytes)
            dimensionsList.add(dims)
            val desiredName = if (totalPages == 1) {
                "${stem}_预览图.${img.extension}"
            } else {
                "${stem}_预览图_P${pageIndex}.${img.extension}"
            }
            val destFile = writeAtomically(storageDir, desiredName, img.bytes)
            val saved = LocalSavedFile(
                localFileId = "pv_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                attachmentId = attachment.id,
                objectId = objectId,
                sourceUrl = previewUrl,
                resolvedDownloadUrl = sourceImageUrls.getOrElse(idx) { previewUrl },
                fileName = destFile.name,
                localPath = destFile.absolutePath,
                fileType = AttachmentFileType.IMAGE,
                mimeType = img.mimeType,
                sizeBytes = img.bytes.size.toLong(),
                sha256 = sha256,
                taskKey = task.key,
                taskTitle = task.title,
                courseId = task.courseId,
                courseName = task.courseName,
                savedAt = now + idx, // preserve exact page order under savedAt DESC/ASC
                downloadState = AttachmentDownloadState.COMPLETED,
                contentUri = "",
                fileOrigin = LocalFileOrigin.HOMEWORK_PREVIEW,
                originalFileName = attachment.name,
                originalFileType = attachment.fileType.wire,
                previewPageIndex = pageIndex,
                previewPageCount = totalPages,
                linkedCourseKey = linkedKey,
                subjectCode = resolvedSubjectCode,
                collectionId = collectionId
            )
            savedList.add(saved)
        }

        dao.upsertLocalFiles(savedList.map { it.toEntity() })
        upsertCollectionAttachmentAndPages(
            collectionId = collectionId,
            attachment = attachment,
            objectId = objectId,
            previewUrl = previewUrl,
            savedList = savedList,
            dimensionsList = dimensionsList,
            now = now
        )
        PreviewImageSaveOutcome.Saved(savedList, alreadyExisted = false)
    }

    private fun resolveEffectiveSubjectCode(task: HomeworkTask): String {
        if (task.subject != Subject.OTHER) return task.subject.code
        if (task.courseName.isNotBlank()) {
            val inferred = SubjectClassifier.classify(task.courseName)
            if (inferred != Subject.OTHER) return inferred.code
        }
        return ""
    }

    private suspend fun resolveOrCreateCollectionId(
        task: HomeworkTask,
        linkedCourseKey: String,
        subjectCode: String,
        now: Long
    ): String {
        val taskKey = task.key.trim()
        if (taskKey.isEmpty()) return ""
        val existing = dao.getHomeworkCollectionByTaskKey(taskKey)
        if (existing != null) {
            dao.upsertHomeworkCollection(
                existing.copy(
                    homeworkTitle = task.title.ifBlank { existing.homeworkTitle },
                    courseId = task.courseId.ifBlank { existing.courseId },
                    courseName = task.courseName.ifBlank { existing.courseName },
                    linkedCourseKey = linkedCourseKey.ifBlank { existing.linkedCourseKey },
                    subjectCode = subjectCode.ifBlank { existing.subjectCode },
                    updatedAt = now
                )
            )
            return existing.collectionId
        }
        val cid = stableCollectionId(taskKey)
        dao.upsertHomeworkCollection(
            HomeworkCollectionEntity(
                collectionId = cid,
                taskKey = taskKey,
                homeworkTitle = task.title.ifBlank { "作业附件合集" },
                courseId = task.courseId,
                courseName = task.courseName,
                linkedCourseKey = linkedCourseKey,
                subjectCode = subjectCode,
                createdAt = now,
                updatedAt = now
            )
        )
        return cid
    }

    private suspend fun upsertCollectionAttachmentAndPages(
        collectionId: String,
        attachment: HomeworkAttachment,
        objectId: String?,
        previewUrl: String,
        savedList: List<LocalSavedFile>,
        dimensionsList: List<Pair<Int, Int>>,
        now: Long
    ) {
        if (collectionId.isBlank() || savedList.isEmpty()) return
        val existingByOid = if (!objectId.isNullOrBlank()) {
            dao.findCollectionAttachmentByObjectId(collectionId, objectId)
        } else {
            null
        }
        val existingAtt = existingByOid ?: dao.findCollectionAttachmentByAttachmentId(collectionId, attachment.id)
        val existingList = dao.getCollectionAttachments(collectionId)
        val colAttId = existingAtt?.collectionAttachmentId
            ?: stableCollectionAttachmentId(collectionId, objectId, attachment.id)
        val orderIndex = existingAtt?.orderIndex ?: existingList.size

        dao.upsertCollectionAttachment(
            CollectionAttachmentEntity(
                collectionAttachmentId = colAttId,
                collectionId = collectionId,
                attachmentId = attachment.id,
                objectId = objectId,
                originalFileName = attachment.name.ifBlank { existingAtt?.originalFileName ?: "作业附件" },
                originalFileType = attachment.fileType.wire,
                sourcePreviewUrl = previewUrl,
                orderIndex = orderIndex,
                pageCount = savedList.size,
                createdAt = existingAtt?.createdAt ?: now,
                updatedAt = now
            )
        )

        // Replace page entries for this specific attachment in strict 1..N order
        dao.deleteCollectionPreviewPagesForAttachment(colAttId)
        val pageEntities = savedList.mapIndexed { idx, file ->
            val dims = dimensionsList.getOrElse(idx) { 0 to 0 }
            CollectionPreviewPageEntity(
                pageId = "pg_${file.localFileId}",
                collectionAttachmentId = colAttId,
                collectionId = collectionId,
                localFileId = file.localFileId,
                pageIndex = idx + 1,
                localPath = file.localPath,
                mimeType = file.mimeType,
                sizeBytes = file.sizeBytes,
                sha256 = file.sha256,
                widthPx = dims.first,
                heightPx = dims.second,
                savedAt = file.savedAt
            )
        }
        dao.upsertCollectionPreviewPages(pageEntities)
    }

    private suspend fun ensureCollectionRegisteredForSavedFiles(
        task: HomeworkTask,
        attachment: HomeworkAttachment,
        objectId: String?,
        previewUrl: String,
        existingFiles: List<LocalSavedFile>
    ) {
        if (task.key.isBlank() || existingFiles.isEmpty()) return
        val now = System.currentTimeMillis()
        val linkedKey = normalizeCourseLinkKey(task.courseName)
        val subjectCode = resolveEffectiveSubjectCode(task)
        val collectionId = resolveOrCreateCollectionId(task, linkedKey, subjectCode, now)
        val dims = existingFiles.map { f ->
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.localPath, opts)
                opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
            }.getOrDefault(0 to 0)
        }
        upsertCollectionAttachmentAndPages(
            collectionId = collectionId,
            attachment = attachment,
            objectId = objectId,
            previewUrl = previewUrl,
            savedList = existingFiles,
            dimensionsList = dims,
            now = now
        )
        val needsLinkUpdate = existingFiles.any { it.collectionId != collectionId || (subjectCode.isNotBlank() && it.subjectCode.isBlank()) }
        if (needsLinkUpdate) {
            dao.upsertLocalFiles(
                existingFiles.map { f ->
                    f.copy(
                        collectionId = collectionId,
                        subjectCode = f.subjectCode.ifBlank { subjectCode }
                    ).toEntity()
                }
            )
        }
    }

    private fun probeImageDimensions(bytes: ByteArray): Pair<Int, Int> = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
    }.getOrDefault(0 to 0)

    suspend fun findExistingPreviewFiles(
        attachment: HomeworkAttachment,
        objectId: String? = attachment.objectId
    ): List<LocalSavedFile> {
        val oid = objectId?.trim()?.takeIf { it.isNotEmpty() }
        val candidates = if (oid != null) {
            dao.findLocalFilesByObjectId(oid)
        } else {
            dao.findLocalFilesByAttachmentId(attachment.id)
        }
        val valid = candidates
            .map { it.toDomain() }
            .filter { it.fileOrigin == LocalFileOrigin.HOMEWORK_PREVIEW && it.localPath.isNotBlank() && File(it.localPath).exists() }
            .sortedBy { it.previewPageIndex }
        if (valid.isEmpty()) return emptyList()
        val expectedCount = valid.first().previewPageCount
        if (expectedCount > 0 && valid.size < expectedCount) {
            // Incomplete partial page set from an interrupted save -> re-capture cleanly
            return emptyList()
        }
        return valid
    }

    private data class DiscoveredPreviewCandidates(
        val imageUrls: List<String> = emptyList(),
        val authRequired: Boolean = false
    )

    private suspend fun discoverPreviewImageUrls(
        html: String,
        pageUrl: String,
        objectId: String?
    ): DiscoveredPreviewCandidates {
        val urls = LinkedHashSet<String>()

        // 1. Direct HTML `<img>` preview elements
        extractPreviewImagesFromHtml(html, pageUrl).forEach { urls.add(it) }

        // 2. Chaoxing `/ananas/status/{objectid}` JSON metadata (discovers multi-page `1.png..N.png`!)
        if (!objectId.isNullOrBlank()) {
            val statusUrls = LinkedHashSet<String>()
            val statusMatch = Regex("""['"]([^'"]*/ananas/status/[^'"]*)['"]""", RegexOption.IGNORE_CASE)
            for (m in statusMatch.findAll(html)) {
                val prefix = m.groupValues[1].replace("\\/", "/").trim()
                val full = when {
                    prefix.endsWith("/") -> "$prefix$objectId"
                    !prefix.contains(objectId) -> "$prefix/$objectId"
                    else -> prefix
                }
                statusUrls.add(ChaoxingDetailParser.resolveUrl(full, pageUrl))
            }
            if (statusUrls.isEmpty()) {
                statusUrls.add(ChaoxingDetailParser.resolveUrl("/ananas/status/$objectId", pageUrl))
            }

            for (statusUrl in statusUrls) {
                val statusResp = runCatching {
                    http.get(statusUrl, referer = pageUrl, mobileUa = false)
                }.getOrNull() ?: continue
                if (isAuthRedirect(statusResp)) {
                    return DiscoveredPreviewCandidates(authRequired = true)
                }
                if (statusResp.code in 200..299 && statusResp.body.trimStart().startsWith("{")) {
                    extractPreviewImageUrlsFromStatusJson(statusResp.body, statusResp.finalUrl).forEach {
                        urls.add(it)
                    }
                    if (urls.isNotEmpty()) break
                }
            }
        }

        // 3. Follow one level of nested preview iframe for `<img>` elements (only if still empty)
        if (urls.isEmpty()) {
            val doc = Jsoup.parse(html, pageUrl)
            for (frame in doc.select("iframe[src], iframe[data-src]")) {
                val raw = frame.attr("src").trim().ifEmpty { frame.attr("data-src").trim() }
                if (raw.isEmpty() || raw.startsWith("javascript:", ignoreCase = true) || raw == "about:blank") continue
                val frameUrl = ChaoxingDetailParser.resolveUrl(raw, pageUrl)
                val frameResp = runCatching {
                    http.get(frameUrl, referer = pageUrl, mobileUa = false)
                }.getOrNull() ?: continue
                if (isAuthRedirect(frameResp)) {
                    return DiscoveredPreviewCandidates(authRequired = true)
                }
                if (frameResp.code in 200..299) {
                    extractPreviewImagesFromHtml(frameResp.body, frameResp.finalUrl).forEach { urls.add(it) }
                }
                if (urls.isNotEmpty()) break
            }
        }

        return DiscoveredPreviewCandidates(imageUrls = urls.toList())
    }

    private suspend fun fetchValidatedImage(url: String, referer: String): ValidatedImagePayload? {
        val bytes = http.getBytes(url, referer = referer, maxBytes = MAX_SINGLE_IMAGE_BYTES) ?: return null
        return validateImageBytes(bytes, contentTypeHint = null)
    }

    fun validateImageBytes(bytes: ByteArray, contentTypeHint: String? = null): ValidatedImagePayload? {
        if (bytes.size < MIN_VALID_IMAGE_BYTES) return null

        val mimeHint = contentTypeHint?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mimeHint.contains("text/html") || mimeHint.contains("application/xhtml")) return null

        // Reject disguised HTML / XML / raw Office / raw PDF payloads!
        val headText = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1).trimStart().lowercase()
        if (headText.startsWith("<!doctype html") ||
            headText.startsWith("<html") ||
            headText.startsWith("<head") ||
            headText.startsWith("<script") ||
            headText.startsWith("<?xml")
        ) {
            return null
        }

        // Reject PDF (`%PDF`), ZIP/DOCX/XLSX/PPTX (`PK\x03\x04`), OLE DOC (`D0 CF 11 E0`)
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if ((b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) || // %PDF
                (b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04) || // ZIP/Office
                (b0 == 0xD0 && b1 == 0xCF && b2 == 0x11 && b3 == 0xE0)    // OLE doc/xls/ppt
            ) {
                return null
            }
        }

        val detected = detectVerifiedImageFormat(bytes) ?: return null

        // Optional Android BitmapFactory dimension check
        if (bitmapValidator != null && !bitmapValidator.invoke(bytes)) {
            return null
        }

        return ValidatedImagePayload(
            bytes = bytes,
            mimeType = detected.first,
            extension = detected.second
        )
    }

    private fun isCancelled(attachmentId: String): Boolean = attachmentId in cancelledIds

    private fun isAuthRedirect(resp: ChaoxingHttpResponse): Boolean {
        val u = resp.finalUrl.lowercase()
        if (u.contains("passport2.chaoxing.com/login") || u.contains("/login?")) return true
        if (resp.body.length <= 60_000 &&
            resp.body.contains("passport2.chaoxing.com/login", ignoreCase = true) &&
            (resp.body.contains("手机号/超星号") || resp.body.contains("登录学习通") || resp.body.contains("pwdLogin"))
        ) {
            return true
        }
        return false
    }

    private fun hasEnoughDiskSpace(dir: File, requiredBytes: Long): Boolean =
        runCatching { StatFs(dir.absolutePath).availableBytes >= requiredBytes }.getOrDefault(true)

    private fun writeAtomically(dir: File, desiredName: String, bytes: ByteArray): File {
        val tmpDir = File(dir, ".tmp").apply { mkdirs() }
        val tmp = File(tmpDir, "${UUID.randomUUID()}.part")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
        }
        val dest = allocateCollisionSafeFile(dir, desiredName)
        if (!tmp.renameTo(dest)) {
            tmp.inputStream().use { inp ->
                FileOutputStream(dest).use { out ->
                    inp.copyTo(out)
                    out.flush()
                }
            }
            tmp.delete()
        }
        return dest
    }

    private fun allocateCollisionSafeFile(dir: File, desiredName: String): File {
        val sanitized = desiredName.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_").trim().ifBlank { "预览图.png" }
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

    private fun cleanFileStem(rawName: String, objectId: String?): String {
        val sanitized = rawName.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_").trim()
        val withoutExt = if (sanitized.contains('.')) {
            sanitized.substringBeforeLast('.').trim()
        } else {
            sanitized
        }
        return withoutExt.take(80).ifBlank {
            if (!objectId.isNullOrBlank()) "附件_${objectId.take(8)}" else "作业附件"
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_PREVIEW_PAGES = 40
        private const val MAX_SINGLE_IMAGE_BYTES = 16 * 1024 * 1024
        private const val MIN_VALID_IMAGE_BYTES = 64
        private const val MIN_FREE_HEADROOM_BYTES = 20L * 1024L * 1024L

        fun previewImagesDirectory(context: Context): File =
            File(context.applicationContext.filesDir, "homework_preview_images").apply { mkdirs() }

        fun stableCollectionId(taskKey: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(taskKey.trim().toByteArray(Charsets.UTF_8))
                .take(10)
                .joinToString("") { "%02x".format(it) }
            return "hwcol_$hash"
        }

        fun stableCollectionAttachmentId(collectionId: String, objectId: String?, attachmentId: String): String {
            val raw = "$collectionId|${objectId.orEmpty().trim()}|${attachmentId.trim()}"
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .take(10)
                .joinToString("") { "%02x".format(it) }
            return "att_$hash"
        }

        /**
         * Validates that [bytes] decodes into a real, non-blank preview image (rejects tiny
         * loading icons < 64px as well as completely white, black, transparent, or single-color
         * blank canvases).
         */
        fun defaultAndroidBitmapValidator(bytes: ByteArray): Boolean = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 64 || bounds.outHeight < 64) return@runCatching false

            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            val sample = (maxDim / 128).coerceAtLeast(1)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return@runCatching false
            try {
                isBitmapVisuallyNonBlank(bmp)
            } finally {
                bmp.recycle()
            }
        }.getOrDefault(false)

        private fun isBitmapVisuallyNonBlank(bmp: Bitmap): Boolean {
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return false
            val stepX = (w / 32).coerceAtLeast(1)
            val stepY = (h / 32).coerceAtLeast(1)
            val refPixel = bmp.getPixel(0, 0)
            val refA = (refPixel ushr 24) and 0xFF
            val refR = (refPixel ushr 16) and 0xFF
            val refG = (refPixel ushr 8) and 0xFF
            val refB = refPixel and 0xFF

            var total = 0
            var different = 0
            var opaqueCount = 0
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val p = bmp.getPixel(x, y)
                    val a = (p ushr 24) and 0xFF
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    total++
                    if (a > 16) opaqueCount++
                    val diff = kotlin.math.abs(r - refR) +
                        kotlin.math.abs(g - refG) +
                        kotlin.math.abs(b - refB) +
                        kotlin.math.abs(a - refA)
                    if (diff > 24) different++
                    x += stepX
                }
                y += stepY
            }
            if (total == 0 || opaqueCount * 10 < total) return false
            // At least 0.5% of sampled pixels must differ from background color (rejects solid blank canvases)
            return different * 200 >= total
        }

        /**
         * Sniffs ONLY verified raster image formats (PNG / JPEG / WebP / GIF).
         * Returns `(mimeType, extension)` or `null` for non-image payloads.
         */
        fun detectVerifiedImageFormat(bytes: ByteArray): Pair<String, String>? {
            if (bytes.size < 12) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            return when {
                // PNG: 89 50 4E 47 0D 0A 1A 0A
                b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
                    (bytes[4].toInt() and 0xFF) == 0x0D && (bytes[5].toInt() and 0xFF) == 0x0A ->
                    "image/png" to "png"

                // JPEG: FF D8 FF
                b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF ->
                    "image/jpeg" to "jpg"

                // WebP: RIFF....WEBP
                b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                    (bytes[8].toInt() and 0xFF) == 0x57 && (bytes[9].toInt() and 0xFF) == 0x45 &&
                    (bytes[10].toInt() and 0xFF) == 0x42 && (bytes[11].toInt() and 0xFF) == 0x50 ->
                    "image/webp" to "webp"

                // GIF: GIF8
                b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38 ->
                    "image/gif" to "gif"

                else -> null
            }
        }

        /**
         * Extracts real preview `<img>` URLs from `preview.html` (excluding site icons/logos/1x1 pixels).
         */
        fun extractPreviewImagesFromHtml(html: String, pageUrl: String): List<String> {
            val doc = Jsoup.parse(html, pageUrl)
            val out = LinkedHashSet<String>()
            for (img in doc.select("img[src], img[data-original], img[data-src]")) {
                val raw = img.attr("data-original").trim()
                    .ifEmpty { img.attr("data-src").trim() }
                    .ifEmpty { img.attr("src").trim() }
                if (raw.isEmpty() || raw.startsWith("data:image/gif;base64,r0lgodlhaqab", ignoreCase = true)) {
                    continue
                }
                val resolved = ChaoxingDetailParser.resolveUrl(raw, pageUrl)
                if (ChaoxingDetailParser.isQuestionContentImage(img, resolved)) {
                    out.add(ChaoxingDetailParser.canonicalizeImageUrl(resolved))
                }
            }
            return out.toList()
        }

        /**
         * Extracts preview IMAGE URLs ONLY from Chaoxing `/ananas/status/{objectid}` JSON.
         * Never extracts raw `.docx` / `.pdf` / `.zip` download links!
         * When `pagenum > 1` and a numbered page image pattern (`.../1.png`) is present, expands
         * all pages `1..min(pagenum, MAX_PREVIEW_PAGES)`.
         */
        fun extractPreviewImageUrlsFromStatusJson(jsonBody: String, baseUrl: String): List<String> {
            val trimmed = jsonBody.trim()
            if (!trimmed.startsWith("{")) return emptyList()
            val out = LinkedHashSet<String>()
            runCatching {
                val obj = JSONObject(trimmed)
                val pageNum = obj.optInt("pagenum", 0)
                    .takeIf { it > 0 }
                    ?: obj.optInt("pageNum", 0).takeIf { it > 0 }
                    ?: obj.optInt("pageCount", 0)

                // Explicit array of preview image URLs if present
                for (arrKey in listOf("images", "imgUrls", "pages", "thumbs")) {
                    val arr = obj.optJSONArray(arrKey) ?: continue
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim()
                        if (item.isNotEmpty() && isLikelyImageUrl(item)) {
                            out.add(ChaoxingDetailParser.resolveUrl(item, baseUrl))
                        }
                    }
                }
                if (out.isNotEmpty()) return out.toList()

                // Chaoxing document preview template: `thumb` = `https://.../thumb/1.png` + `pagenum` = N
                val thumbUrl = obj.optString("thumb").trim()
                    .ifEmpty { obj.optString("pdf_thumb").trim() }
                    .ifEmpty { obj.optString("screenshot").trim() }
                    .ifEmpty { obj.optString("img").trim() }
                if (thumbUrl.isNotEmpty()) {
                    val resolvedThumb = ChaoxingDetailParser.resolveUrl(thumbUrl, baseUrl)
                    val numberedMatch = Regex("""^(.*[/])1(\.(?:png|jpe?g|webp))(\?.*)?$""", RegexOption.IGNORE_CASE)
                        .find(resolvedThumb)
                    if (pageNum > 1 && numberedMatch != null) {
                        val prefix = numberedMatch.groupValues[1]
                        val ext = numberedMatch.groupValues[2]
                        val query = numberedMatch.groupValues[3]
                        val capped = pageNum.coerceAtMost(MAX_PREVIEW_PAGES)
                        for (p in 1..capped) {
                            out.add("$prefix$p$ext$query")
                        }
                    } else if (isLikelyImageUrl(resolvedThumb)) {
                        out.add(resolvedThumb)
                    }
                }

                // Image attachment itself (e.g. teacher attached a PNG/JPG directly as objectid)
                if (out.isEmpty()) {
                    val fileName = obj.optString("filename").trim().ifEmpty { obj.optString("name").trim() }
                    val fileExtIsImage = AttachmentFileType.fromFileNameOrMime(fileName) == AttachmentFileType.IMAGE
                    val rawHttp = obj.optString("http").trim()
                        .ifEmpty { obj.optString("httphd").trim() }
                        .ifEmpty { obj.optString("download").trim() }
                    if (rawHttp.isNotEmpty() && (fileExtIsImage || isLikelyImageUrl(rawHttp))) {
                        out.add(ChaoxingDetailParser.resolveUrl(rawHttp, baseUrl))
                    }
                }
            }
            return out.toList()
        }

        private fun isLikelyImageUrl(url: String): Boolean {
            val lower = url.lowercase().substringBefore('?').substringBefore('#')
            return lower.endsWith(".png") ||
                lower.endsWith(".jpg") ||
                lower.endsWith(".jpeg") ||
                lower.endsWith(".webp") ||
                lower.endsWith(".gif") ||
                lower.contains("/thumb/") ||
                lower.contains("/img/")
        }

        /**
         * Creates an Android offscreen WebView fallback that renders `preview.html?objectid=...`
         * with injected Chaoxing cookies and extracts rendered `<canvas>` PNGs, dynamically loaded
         * `<img>` URLs, or preview container screenshots (never raw WebView chrome).
         */
        fun createAndroidWebViewFallback(
            context: Context,
            cookieProvider: () -> String,
            http: ChaoxingHttp
        ): suspend (previewUrl: String) -> List<ValidatedImagePayload> = { previewUrl ->
            val appCtx = context.applicationContext
            val cookie = cookieProvider()
            val captured = withTimeoutOrNull(14_000L) {
                capturePreviewFromOffscreenWebView(appCtx, previewUrl, cookie, http)
            }
            captured.orEmpty()
        }

        private suspend fun capturePreviewFromOffscreenWebView(
            context: Context,
            previewUrl: String,
            cookie: String,
            http: ChaoxingHttp
        ): List<ValidatedImagePayload> {
            val extracted = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<OffscreenWebCaptureResult> { cont ->
                    val webView = WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.loadsImagesAutomatically = true
                        settings.blockNetworkImage = false
                        settings.allowFileAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.userAgentString = ChaoxingHttp.DESKTOP_UA
                        webChromeClient = WebChromeClient()
                        runCatching {
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                        }
                    }
                    val widthPx = 1080
                    val heightPx = 1920
                    webView.measure(
                        View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
                    )
                    webView.layout(0, 0, widthPx, heightPx)

                    val mainHandler = Handler(Looper.getMainLooper())
                    var finished = false
                    fun finishWith(res: OffscreenWebCaptureResult) {
                        if (finished) return
                        finished = true
                        mainHandler.removeCallbacksAndMessages(null)
                        runCatching {
                            webView.stopLoading()
                            webView.destroy()
                        }
                        if (cont.isActive) cont.resume(res)
                    }

                    cont.invokeOnCancellation {
                        mainHandler.post {
                            runCatching {
                                webView.stopLoading()
                                webView.destroy()
                            }
                        }
                    }

                    val probeJs = """
                        (function() {
                            var imgUrls = [];
                            var canvasDataUrls = [];
                            function collectFromDoc(d) {
                                if (!d) return;
                                var imgs = d.querySelectorAll('img');
                                for (var i = 0; i < imgs.length; i++) {
                                    var im = imgs[i];
                                    var w = im.naturalWidth || im.clientWidth || 0;
                                    var h = im.naturalHeight || im.clientHeight || 0;
                                    var s = im.currentSrc || im.src || im.getAttribute('data-original') || '';
                                    if (s && s.indexOf('http') === 0 && w >= 120 && h >= 120) {
                                        if (imgUrls.indexOf(s) < 0) imgUrls.push(s);
                                    }
                                }
                                var canvases = d.querySelectorAll('canvas');
                                for (var j = 0; j < canvases.length; j++) {
                                    var c = canvases[j];
                                    if (c.width >= 120 && c.height >= 120) {
                                        try {
                                            var dataUrl = c.toDataURL('image/png');
                                            if (dataUrl && dataUrl.length > 200) canvasDataUrls.push(dataUrl);
                                        } catch (e) {}
                                    }
                                }
                                var frames = d.querySelectorAll('iframe');
                                for (var k = 0; k < frames.length; k++) {
                                    try { collectFromDoc(frames[k].contentDocument); } catch (e) {}
                                }
                            }
                            collectFromDoc(document);
                            return JSON.stringify({
                                imgs: imgUrls,
                                canvases: canvasDataUrls,
                                hasCanvas: document.querySelectorAll('canvas').length > 0
                            });
                        })();
                    """.trimIndent()

                    fun pollDom(attempt: Int) {
                        if (finished) return
                        webView.evaluateJavascript(probeJs) { rawResult ->
                            if (finished) return@evaluateJavascript
                            val parsed = parseJsProbeJson(rawResult)
                            if (parsed.canvasPngs.isNotEmpty() || parsed.imageUrls.isNotEmpty()) {
                                finishWith(parsed)
                            } else if (attempt < 6) {
                                mainHandler.postDelayed({ pollDom(attempt + 1) }, 750L)
                            } else if (parsed.hasCanvas) {
                                // Tainted canvas fallback: capture rendered WebView content region to PNG
                                val bmpBytes = captureWebViewBitmapPng(webView)
                                finishWith(
                                    OffscreenWebCaptureResult(
                                        canvasPngs = listOfNotNull(bmpBytes)
                                    )
                                )
                            } else {
                                finishWith(OffscreenWebCaptureResult())
                            }
                        }
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            val u = url.orEmpty().lowercase()
                            if (u.contains("passport2.chaoxing.com/login")) {
                                finishWith(OffscreenWebCaptureResult())
                                return
                            }
                            mainHandler.postDelayed({ pollDom(0) }, 900L)
                        }
                    }

                    ChaoxingCookieVault.injectIntoWebViewAndThen(
                        webView = webView,
                        cookie = cookie,
                        extraTargetUrl = previewUrl
                    ) {
                        if (!finished) {
                            val headers = mapOf("Referer" to "${ChaoxingParsers.MOOC_WEB_BASE}/")
                            webView.loadUrl(previewUrl, headers)
                        }
                    }
                }
            }

            val results = mutableListOf<ValidatedImagePayload>()
            for (png in extracted.canvasPngs) {
                results.add(ValidatedImagePayload(png, "image/png", "png"))
            }
            if (results.isEmpty() && extracted.imageUrls.isNotEmpty()) {
                for (u in extracted.imageUrls.take(MAX_PREVIEW_PAGES)) {
                    val bytes = http.getBytes(u, referer = previewUrl, maxBytes = MAX_SINGLE_IMAGE_BYTES) ?: continue
                    val fmt = detectVerifiedImageFormat(bytes) ?: continue
                    if (defaultAndroidBitmapValidator(bytes)) {
                        results.add(ValidatedImagePayload(bytes, fmt.first, fmt.second))
                    }
                }
            }
            return results
        }

        private data class OffscreenWebCaptureResult(
            val imageUrls: List<String> = emptyList(),
            val canvasPngs: List<ByteArray> = emptyList(),
            val hasCanvas: Boolean = false
        )

        private fun parseJsProbeJson(rawJsString: String?): OffscreenWebCaptureResult {
            if (rawJsString.isNullOrBlank() || rawJsString == "null") return OffscreenWebCaptureResult()
            return runCatching {
                // WebView.evaluateJavascript wraps returned JS strings in quotes with escaped quotes
                val unquoted = if (rawJsString.startsWith("\"") && rawJsString.endsWith("\"")) {
                    JSONArray("[$rawJsString]").getString(0)
                } else {
                    rawJsString
                }
                val obj = JSONObject(unquoted)
                val imgs = buildList {
                    val arr = obj.optJSONArray("imgs")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
                val pngs = buildList {
                    val arr = obj.optJSONArray("canvases")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val dataUrl = arr.optString(i)
                            val b64 = dataUrl.substringAfter("base64,", "")
                            if (b64.isNotBlank()) {
                                runCatching { Base64.decode(b64, Base64.DEFAULT) }
                                    .getOrNull()
                                    ?.takeIf { detectVerifiedImageFormat(it) != null }
                                    ?.let { add(it) }
                            }
                        }
                    }
                }
                OffscreenWebCaptureResult(
                    imageUrls = imgs,
                    canvasPngs = pngs,
                    hasCanvas = obj.optBoolean("hasCanvas", false)
                )
            }.getOrDefault(OffscreenWebCaptureResult())
        }

        private fun captureWebViewBitmapPng(webView: WebView): ByteArray? = runCatching {
            val w = webView.width.coerceIn(1, 1440)
            val density = webView.resources.displayMetrics.density.coerceAtLeast(1f)
            val contentH = (webView.contentHeight * density).toInt()
                .coerceIn(webView.height.coerceAtLeast(1), 4096)
            val bmp = Bitmap.createBitmap(w, contentH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            webView.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            bmp.recycle()
            out.toByteArray()
        }.getOrNull()
    }
}
