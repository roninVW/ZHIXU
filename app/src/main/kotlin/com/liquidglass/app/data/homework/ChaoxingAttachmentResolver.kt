/*
 * Unified Chaoxing (学习通) attachment preview-page & real download-resource resolver.
 * Never hardcodes sample objectIds or assumes every objectId shares a single fixed download URL.
 * Never saves preview HTML pages as attachment files.
 */
package com.liquidglass.app.data.homework

import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder

sealed class AttachmentResolveResult {
    data class Downloadable(
        val downloadUrl: String,
        val referer: String,
        val suggestedFileName: String,
        val mimeType: String? = null,
        val expectedSizeBytes: Long = -1L,
        val objectId: String? = null
    ) : AttachmentResolveResult()

    data class PreviewOnly(val reason: String) : AttachmentResolveResult()
    data class AuthRequired(val reason: String) : AttachmentResolveResult()
    data class Error(val reason: String) : AttachmentResolveResult()
}

/**
 * Extensible preview-page strategy interface so new Chaoxing preview templates (office, pdf,
 * audio/video, cloud drive, etc.) can be added cleanly without modifying downloader logic.
 */
interface AttachmentPreviewStrategy {
    fun extractCandidates(
        html: String,
        pageUrl: String,
        objectId: String?
    ): PreviewPageInspection
}

data class PreviewPageInspection(
    val directDownloadUrls: List<String> = emptyList(),
    val statusJsonUrls: List<String> = emptyList(),
    val nestedPreviewOrIframeUrls: List<String> = emptyList(),
    val suggestedName: String? = null,
    val suggestedSizeBytes: Long = -1L,
    val suggestedMime: String? = null
)

class ChaoxingAttachmentResolver(
    private val http: ChaoxingHttp,
    private val strategies: List<AttachmentPreviewStrategy> = listOf(
        AnanasPreviewHtmlStrategy(),
        GenericIframeAndLinkStrategy()
    )
) {

    fun isPreviewPageUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/ananas/modules/pub/preview.html") ||
            lower.contains("preview.html") ||
            lower.contains("/ananas/modules/") ||
            lower.contains("officeonline") ||
            lower.contains("pdfviewer")
    }

    /**
     * Resolves an attachment entry (which may be a `preview.html?objectid=...` page,
     * a redirect chain, or a direct file link) into a verified binary download URL + metadata.
     */
    suspend fun resolve(attachment: HomeworkAttachment): AttachmentResolveResult {
        val initialUrl = attachment.url.trim()
        if (initialUrl.isBlank()) {
            return AttachmentResolveResult.Error("附件地址为空，无法下载")
        }
        val objectId = attachment.objectId?.takeIf { it.isNotBlank() }
            ?: ChaoxingDetailParser.extractObjectIdFromUrl(initialUrl)

        return resolveInternal(
            url = initialUrl,
            referer = ChaoxingParsers.MOOC_WEB_BASE + "/",
            fallbackName = attachment.name,
            objectId = objectId,
            depth = 0,
            visited = mutableSetOf()
        )
    }

    private suspend fun resolveInternal(
        url: String,
        referer: String,
        fallbackName: String,
        objectId: String?,
        depth: Int,
        visited: MutableSet<String>
    ): AttachmentResolveResult {
        if (depth > MAX_RESOLVE_DEPTH) {
            return AttachmentResolveResult.PreviewOnly("该附件仅支持在线预览，未找到直接下载地址")
        }
        if (!visited.add(url)) {
            return AttachmentResolveResult.PreviewOnly("该附件仅支持在线预览，未找到可用下载资源")
        }

        // 1. If URL is NOT obviously a preview HTML page, probe first to see if it's already a real binary file
        if (!isPreviewPageUrl(url)) {
            val probe = runCatching { http.probe(url, referer = referer) }.getOrNull()
                ?: return AttachmentResolveResult.Error("网络请求失败，请检查网络后重试")

            if (isAuthRedirect(probe)) {
                return AttachmentResolveResult.AuthRequired("学习通登录已过期，请重新登录后再下载")
            }
            if (probe.code == 401 || probe.code == 403) {
                return AttachmentResolveResult.Error("当前账号无权下载该附件（HTTP ${probe.code}）")
            }
            if (probe.code == 404) {
                return AttachmentResolveResult.Error("附件文件不存在或已被移除（HTTP 404）")
            }
            if (probe.code >= 400) {
                return AttachmentResolveResult.Error("获取附件失败（HTTP ${probe.code}）")
            }

            if (!http.isHtmlContentType(probe.contentType) && !looksLikeHtmlBody(probe.body)) {
                val cdName = parseContentDispositionFileName(probe.contentDisposition)
                val finalName = selectBestFileName(cdName, fallbackName, probe.finalUrl)
                return AttachmentResolveResult.Downloadable(
                    downloadUrl = probe.finalUrl,
                    referer = referer,
                    suggestedFileName = finalName,
                    mimeType = probe.contentType.substringBefore(';').trim().ifBlank { null },
                    expectedSizeBytes = probe.contentLength,
                    objectId = objectId
                )
            }
            // Otherwise the URL returned HTML (e.g. a preview wrapper) -> inspect HTML below
            return inspectHtmlPage(
                html = probe.body.ifBlank { http.get(probe.finalUrl, referer = referer, mobileUa = false).body },
                pageUrl = probe.finalUrl,
                fallbackName = fallbackName,
                objectId = objectId ?: ChaoxingDetailParser.extractObjectIdFromUrl(probe.finalUrl),
                depth = depth,
                visited = visited
            )
        }

        // 2. Preview HTML page: fetch with authenticated Cookie + Referer and inspect HTML/JS/iframe/status endpoints
        val pageResp = runCatching {
            http.get(url, referer = referer, mobileUa = false)
        }.getOrNull() ?: return AttachmentResolveResult.Error("请求预览页面失败，请检查网络连接")

        if (isAuthRedirect(pageResp)) {
            return AttachmentResolveResult.AuthRequired("学习通登录已过期，请重新登录后再下载")
        }
        if (pageResp.code == 401 || pageResp.code == 403) {
            return AttachmentResolveResult.Error("当前账号无权访问该附件预览页（HTTP ${pageResp.code}）")
        }
        if (pageResp.code == 404) {
            return AttachmentResolveResult.Error("附件预览资源不存在（HTTP 404）")
        }
        if (pageResp.code >= 400) {
            return AttachmentResolveResult.Error("加载附件预览页失败（HTTP ${pageResp.code}）")
        }

        // Edge case: server redirected preview URL directly to a binary file
        if (!http.isHtmlContentType(pageResp.contentType) && !looksLikeHtmlBody(pageResp.body)) {
            val cdName = parseContentDispositionFileName(pageResp.contentDisposition)
            val finalName = selectBestFileName(cdName, fallbackName, pageResp.finalUrl)
            return AttachmentResolveResult.Downloadable(
                downloadUrl = pageResp.finalUrl,
                referer = referer,
                suggestedFileName = finalName,
                mimeType = pageResp.contentType.substringBefore(';').trim().ifBlank { null },
                expectedSizeBytes = pageResp.contentLength,
                objectId = objectId
            )
        }

        return inspectHtmlPage(
            html = pageResp.body,
            pageUrl = pageResp.finalUrl,
            fallbackName = fallbackName,
            objectId = objectId ?: ChaoxingDetailParser.extractObjectIdFromUrl(pageResp.finalUrl),
            depth = depth,
            visited = visited
        )
    }

    private suspend fun inspectHtmlPage(
        html: String,
        pageUrl: String,
        fallbackName: String,
        objectId: String?,
        depth: Int,
        visited: MutableSet<String>
    ): AttachmentResolveResult {
        if (looksLikeLoginHtml(html)) {
            return AttachmentResolveResult.AuthRequired("学习通登录已过期，请重新登录后再下载")
        }

        val mergedDirect = LinkedHashSet<String>()
        val mergedStatus = LinkedHashSet<String>()
        val mergedIframes = LinkedHashSet<String>()
        var bestName: String? = null
        var bestSize = -1L
        var bestMime: String? = null

        for (strategy in strategies) {
            val res = strategy.extractCandidates(html, pageUrl, objectId)
            mergedDirect.addAll(res.directDownloadUrls)
            mergedStatus.addAll(res.statusJsonUrls)
            mergedIframes.addAll(res.nestedPreviewOrIframeUrls)
            if (bestName.isNullOrBlank() && !res.suggestedName.isNullOrBlank()) bestName = res.suggestedName
            if (bestSize <= 0L && res.suggestedSizeBytes > 0L) bestSize = res.suggestedSizeBytes
            if (bestMime.isNullOrBlank() && !res.suggestedMime.isNullOrBlank()) bestMime = res.suggestedMime
        }

        val effectiveName = selectBestFileName(bestName, fallbackName, pageUrl)

        // Priority A: Query discovered status/metadata JSON endpoints (e.g. `/ananas/status/<objectid>` referenced in preview JS)
        for (statusUrl in mergedStatus) {
            val statusResp = runCatching {
                http.get(statusUrl, referer = pageUrl, mobileUa = false)
            }.getOrNull() ?: continue
            if (isAuthRedirect(statusResp)) {
                return AttachmentResolveResult.AuthRequired("学习通登录已过期，请重新登录后再下载")
            }
            if (statusResp.code !in 200..299) continue
            val parsedJson = parseStatusJson(statusResp.body, statusResp.finalUrl)
            if (parsedJson != null) {
                val jsonName = selectBestFileName(parsedJson.fileName, effectiveName, parsedJson.downloadUrl)
                val verified = verifyDownloadCandidate(
                    candidateUrl = parsedJson.downloadUrl,
                    referer = pageUrl,
                    suggestedName = jsonName,
                    suggestedSize = if (parsedJson.sizeBytes > 0L) parsedJson.sizeBytes else bestSize,
                    suggestedMime = parsedJson.mimeType ?: bestMime,
                    objectId = objectId
                )
                if (verified != null) return verified
            }
        }

        // Priority B: Verify direct download URLs found inside preview HTML/JS
        for (candidate in mergedDirect) {
            if (candidate == pageUrl || isPreviewPageUrl(candidate)) continue
            val verified = verifyDownloadCandidate(
                candidateUrl = candidate,
                referer = pageUrl,
                suggestedName = effectiveName,
                suggestedSize = bestSize,
                suggestedMime = bestMime,
                objectId = objectId
            )
            if (verified != null) return verified
        }

        // Priority C: Follow nested iframe / dynamic preview URLs recursively
        for (iframeUrl in mergedIframes) {
            val nested = resolveInternal(
                url = iframeUrl,
                referer = pageUrl,
                fallbackName = effectiveName,
                objectId = objectId,
                depth = depth + 1,
                visited = visited
            )
            if (nested is AttachmentResolveResult.Downloadable || nested is AttachmentResolveResult.AuthRequired) {
                return nested
            }
        }

        return AttachmentResolveResult.PreviewOnly("该附件可以在线预览，但暂未提供可保存的原始文件下载地址")
    }

    private suspend fun verifyDownloadCandidate(
        candidateUrl: String,
        referer: String,
        suggestedName: String,
        suggestedSize: Long,
        suggestedMime: String?,
        objectId: String?
    ): AttachmentResolveResult? {
        val probe = runCatching { http.probe(candidateUrl, referer = referer) }.getOrNull() ?: return null
        if (isAuthRedirect(probe)) {
            return AttachmentResolveResult.AuthRequired("学习通登录已过期，请重新登录后再下载")
        }
        if (probe.code == 401 || probe.code == 403 || probe.code == 404 || probe.code >= 400) {
            return null
        }
        // Reject HTML responses — NEVER save a preview/error HTML page as the attachment!
        if (http.isHtmlContentType(probe.contentType) || looksLikeHtmlBody(probe.body)) {
            return null
        }
        val cdName = parseContentDispositionFileName(probe.contentDisposition)
        val finalName = selectBestFileName(cdName, suggestedName, probe.finalUrl)
        return AttachmentResolveResult.Downloadable(
            downloadUrl = probe.finalUrl,
            referer = referer,
            suggestedFileName = finalName,
            mimeType = probe.contentType.substringBefore(';').trim().ifBlank { suggestedMime },
            expectedSizeBytes = if (probe.contentLength > 0L) probe.contentLength else suggestedSize,
            objectId = objectId
        )
    }

    private data class StatusJsonMetadata(
        val downloadUrl: String,
        val fileName: String?,
        val sizeBytes: Long,
        val mimeType: String?
    )

    private fun parseStatusJson(body: String, baseUrl: String): StatusJsonMetadata? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val rawUrl = obj.optString("download").trim()
                .ifEmpty { obj.optString("http").trim() }
                .ifEmpty { obj.optString("httphd").trim() }
                .ifEmpty { obj.optString("pdf").trim() }
                .ifEmpty { obj.optString("url").trim() }
                .ifEmpty { obj.optString("fileUrl").trim() }
            if (rawUrl.isEmpty()) return null
            val resolved = ChaoxingDetailParser.resolveUrl(rawUrl, baseUrl)
            val fileName = obj.optString("filename").trim()
                .ifEmpty { obj.optString("name").trim() }
                .ifEmpty { null }
            val size = obj.optLong("size", -1L)
            val mime = obj.optString("type").trim().ifEmpty { null }
            StatusJsonMetadata(
                downloadUrl = resolved,
                fileName = fileName,
                sizeBytes = size,
                mimeType = mime
            )
        }.getOrNull()
    }

    private fun isAuthRedirect(resp: ChaoxingHttpResponse): Boolean {
        val u = resp.finalUrl.lowercase()
        return u.contains("passport2.chaoxing.com/login") || u.contains("/login?") || looksLikeLoginHtml(resp.body)
    }

    private fun looksLikeLoginHtml(body: String): Boolean {
        if (body.length > 60_000) return false
        return body.contains("passport2.chaoxing.com/login", ignoreCase = true) &&
            (body.contains("手机号/超星号") || body.contains("登录学习通") || body.contains("pwdLogin"))
    }

    private fun looksLikeHtmlBody(body: String): Boolean {
        val head = body.take(256).trimStart().lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head")
    }

    companion object {
        private const val MAX_RESOLVE_DEPTH = 3

        fun parseContentDispositionFileName(header: String?): String? {
            if (header.isNullOrBlank()) return null
            // RFC 5987 UTF-8 encoded filename*=UTF-8''...
            val extMatch = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;\r\n]+)""").find(header)
            if (extMatch != null) {
                return runCatching {
                    URLDecoder.decode(extMatch.groupValues[1].trim().trim('"'), "UTF-8")
                }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            val quotedMatch = Regex("""filename\s*=\s*"([^"]+)"""").find(header)
            if (quotedMatch != null) {
                val raw = quotedMatch.groupValues[1].trim()
                val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrElse { raw }
                if (decoded.isNotBlank()) return decoded
            }
            val plainMatch = Regex("""filename\s*=\s*([^;\r\n]+)""").find(header)
            if (plainMatch != null) {
                val raw = plainMatch.groupValues[1].trim().trim('"')
                val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrElse { raw }
                if (decoded.isNotBlank()) return decoded
            }
            return null
        }

        fun selectBestFileName(primary: String?, fallback: String, url: String): String {
            fun valid(s: String?): String? {
                val clean = s?.trim()?.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_")?.trim()
                if (clean.isNullOrBlank()) return null
                if (clean.equals("preview.html", ignoreCase = true)) return null
                return clean
            }
            valid(primary)?.let { return it }
            val fb = valid(fallback)
            if (fb != null && !fb.startsWith("学习通附件_") && fb != "作业附件") {
                return fb
            }
            val urlPathName = runCatching {
                val seg = URI(url).path?.substringAfterLast('/')?.trim().orEmpty()
                URLDecoder.decode(seg, "UTF-8")
            }.getOrNull()
            valid(urlPathName)?.takeIf { it.contains('.') }?.let { return it }
            return fb ?: "作业附件"
        }
    }
}

/**
 * Strategy 1: Inspects Chaoxing `ananas/modules/pub/preview.html` HTML/JS for:
 * - Status API paths referenced in preview scripts (`/ananas/status/` + `objectid`)
 * - Embedded JSON / JS fields (`download`, `downloadUrl`, `http`, `httphd`, `pdf`, `fileUrl`, `filename`, `size`)
 * - Dynamic viewer iframes / PDF.js `file=` parameters.
 */
class AnanasPreviewHtmlStrategy : AttachmentPreviewStrategy {

    private val STATUS_API_PATTERN = Regex(
        """['"]([^'"]*/ananas/status/[^'"]*)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val JSON_DOWNLOAD_FIELD = Regex(
        """"(?:download|downloadUrl|fileUrl|http|httphd|pdf|originalUrl)"\s*:\s*"(https?:\\?/\\?/[^"]+|\\?/[^"]+)"""",
        RegexOption.IGNORE_CASE
    )
    private val JS_VAR_URL = Regex(
        """(?:downloadUrl|fileUrl|pdfUrl|attUrl|mediaUrl)\s*=\s*['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val JSON_FILENAME = Regex(
        """"(?:filename|fileName|name)"\s*:\s*"([^"]{1,160})""""
    )
    private val JSON_SIZE = Regex(
        """"(?:size|fileSize)"\s*:\s*(\d+)"""
    )

    override fun extractCandidates(
        html: String,
        pageUrl: String,
        objectId: String?
    ): PreviewPageInspection {
        val direct = LinkedHashSet<String>()
        val statusUrls = LinkedHashSet<String>()
        val iframes = LinkedHashSet<String>()

        // 1. Discover status API endpoint referenced in preview JS/HTML (never blindly assumed without page evidence!)
        for (m in STATUS_API_PATTERN.findAll(html)) {
            val prefix = m.groupValues[1].replace("\\/", "/").trim()
            val full = when {
                !objectId.isNullOrBlank() && prefix.endsWith("/") -> "$prefix$objectId"
                !objectId.isNullOrBlank() && !prefix.contains(objectId) -> "$prefix/$objectId"
                else -> prefix
            }
            statusUrls.add(ChaoxingDetailParser.resolveUrl(full, pageUrl))
        }
        // Also detect JS concatenation like `'/ananas/status/' + objectid`
        if (!objectId.isNullOrBlank() && html.contains("/ananas/status/", ignoreCase = true) && statusUrls.isEmpty()) {
            statusUrls.add(ChaoxingDetailParser.resolveUrl("/ananas/status/$objectId", pageUrl))
        }

        // 2. Discover JSON/JS embedded file URLs
        for (m in JSON_DOWNLOAD_FIELD.findAll(html)) {
            val raw = m.groupValues[1].replace("\\/", "/").replace("&amp;", "&").trim()
            if (raw.isNotEmpty() && !raw.endsWith(".js", ignoreCase = true) && !raw.endsWith(".css", ignoreCase = true)) {
                direct.add(ChaoxingDetailParser.resolveUrl(raw, pageUrl))
            }
        }
        for (m in JS_VAR_URL.findAll(html)) {
            val raw = m.groupValues[1].replace("\\/", "/").replace("&amp;", "&").trim()
            if (raw.isNotEmpty()) {
                direct.add(ChaoxingDetailParser.resolveUrl(raw, pageUrl))
            }
        }

        // 3. Check viewer iframe `file=` query parameter (e.g. pdfjs viewer?file=https%3A%2F%2F...)
        val doc = Jsoup.parse(html, pageUrl)
        for (frame in doc.select("iframe[src], iframe[data-src], embed[src], object[data]")) {
            val raw = frame.attr("src").ifEmpty { frame.attr("data-src") }.ifEmpty { frame.attr("data") }.trim()
            if (raw.isEmpty() || raw.startsWith("javascript:", ignoreCase = true) || raw == "about:blank") continue
            val resolved = ChaoxingDetailParser.resolveUrl(raw, pageUrl)
            val embeddedFileParam = Regex("""[?&]file=([^&]+)""").find(resolved)?.groupValues?.get(1)
            if (!embeddedFileParam.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(embeddedFileParam, "UTF-8") }.getOrNull()
                if (!decoded.isNullOrBlank()) {
                    direct.add(ChaoxingDetailParser.resolveUrl(decoded, resolved))
                }
            }
            iframes.add(resolved)
        }

        val name = JSON_FILENAME.find(html)?.groupValues?.get(1)?.trim()
        val size = JSON_SIZE.find(html)?.groupValues?.get(1)?.toLongOrNull() ?: -1L

        return PreviewPageInspection(
            directDownloadUrls = direct.toList(),
            statusJsonUrls = statusUrls.toList(),
            nestedPreviewOrIframeUrls = iframes.toList(),
            suggestedName = name,
            suggestedSizeBytes = size
        )
    }
}

/**
 * Strategy 2: Generic HTML download link / `<a download>` / preview image fallback strategy.
 */
class GenericIframeAndLinkStrategy : AttachmentPreviewStrategy {

    private val FILE_EXT = Regex(
        """\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|7z|tar|gz|txt|md|csv|mp3|wav|m4a|mp4|mov|png|jpe?g|gif|webp)(?:$|[?#])""",
        RegexOption.IGNORE_CASE
    )

    override fun extractCandidates(
        html: String,
        pageUrl: String,
        objectId: String?
    ): PreviewPageInspection {
        val doc = Jsoup.parse(html, pageUrl)
        val direct = LinkedHashSet<String>()
        var suggestedName: String? = null

        for (a in doc.select("a[href]")) {
            val href = a.attr("href").trim()
            if (href.isEmpty() || href.startsWith("javascript:", ignoreCase = true) || href == "#") continue
            val text = a.text().trim()
            val isDownloadBtn = a.hasAttr("download") ||
                href.contains("download", ignoreCase = true) ||
                FILE_EXT.containsMatchIn(href) ||
                text.contains("下载") || text.contains("原文件")
            if (isDownloadBtn) {
                direct.add(ChaoxingDetailParser.resolveUrl(href, pageUrl))
                if (suggestedName.isNullOrBlank()) {
                    suggestedName = a.attr("download").trim()
                        .ifEmpty { a.attr("title").trim() }
                        .ifEmpty { text.takeIf { it.contains('.') } }
                }
            }
        }

        // Single main preview image page (e.g. previewing an image attachment directly)
        val mainImgs = doc.select("img[src]")
            .mapNotNull { img ->
                val src = img.attr("src").trim()
                if (src.isEmpty()) return@mapNotNull null
                val resolved = ChaoxingDetailParser.resolveUrl(src, pageUrl)
                if (ChaoxingDetailParser.isQuestionContentImage(img, resolved)) resolved else null
            }
        if (direct.isEmpty() && mainImgs.size == 1) {
            direct.add(mainImgs.first())
        }

        val docTitle = doc.title().trim().takeIf {
            it.isNotBlank() && it.contains('.') && !it.contains("学习通") && !it.equals("preview.html", ignoreCase = true)
        }
        return PreviewPageInspection(
            directDownloadUrls = direct.toList(),
            suggestedName = suggestedName ?: docTitle
        )
    }
}
