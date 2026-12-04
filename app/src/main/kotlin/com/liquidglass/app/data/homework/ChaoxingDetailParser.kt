/*
 * Centralized Chaoxing (学习通) question, requirement, iframe, and attachment parser.
 * Isolated from UI layers so Chaoxing DOM changes only require edits in this parser.
 */
package com.liquidglass.app.data.homework

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI
import java.security.MessageDigest

/**
 * Multi-strategy HTML / iframe / embedded-JSON parser for Chaoxing assignment pages.
 *
 * Key guarantees:
 * - Semantic image filtering eliminates Chaoxing logos, site/nav/button icons, user avatars,
 *   decorative sprites, loading placeholders, and tracking pixels while preserving stem diagrams,
 *   formula PNG/SVGs, and option images.
 * - Option parsing operates strictly per DOM option container, keeping option label (`A`..`H`),
 *   option text, and all option images bound together (including pure image-only & multi-image options).
 * - Option images NEVER leak into stem `question.imageUrls`, and question images NEVER enter attachments.
 * - Attachment IDs remain stable across sync rounds (`oid:<objectId>` or canonical URL without volatile tokens).
 */
object ChaoxingDetailParser {

    private val FILE_EXTENSION_REGEX = Regex(
        """\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|7z|tar|gz|txt|md|csv|mp3|wav|m4a|mp4|mov|png|jpe?g|gif|webp|c|cpp|java|py|kt|js|html|wps)(?:$|[?#])""",
        RegexOption.IGNORE_CASE
    )

    private val DOWNLOAD_URL_HINTS = listOf(
        "download", "file/download", "cloud/file", "ananas/status",
        "ananas/modules/pub/preview.html", "preview.html",
        "objectid=", "objectId=", "attach", "fanya"
    )

    private val SCORE_INLINE_REGEX = Regex(
        """[（(]\s*(\d+(?:\.\d+)?)\s*分\s*[)）]|(\d+(?:\.\d+)?)\s*分"""
    )

    private val OPTION_PREFIX_REGEX = Regex("""^([A-Ha-h])\s*[.、:：)\]]\s*(.*)$""")
    private val OPTION_LABEL_ONLY_REGEX = Regex("""^([A-Ha-h])\s*[.、:：)\]]?$""")

    private val LEADING_INDEX_REGEX = Regex("""^\d+\s*[.、:：)\]]\s*""")

    private val IFRAME_QUESTION_HINTS = listOf(
        "doHomeWorkNew", "selectWorkQuestion", "work/view",
        "mooc-ans/work", "work/dowork"
    )

    private val SCRIPT_ATTACHMENT_JSON_REGEX = Regex(
        """(?:attachments?|attachList|fileList|files)\s*[:=]\s*(\[[\s\S]{2,8000}?])""",
        RegexOption.IGNORE_CASE
    )

    private val SCRIPT_QUESTION_JSON_REGEX = Regex(
        """(?:questionList|workQuestionList|topicList|questions)\s*[:=]\s*(\[[\s\S]{2,30000}?])""",
        RegexOption.IGNORE_CASE
    )

    private val OBJECT_ID_PREVIEW_URL_PREFIX = "https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid="

    private val OPTION_CONTAINER_SELECTORS = listOf(
        ".stem_answer .answerBg",
        ".mark_letter li",
        ".Zy_ulTop li",
        ".qtOption li",
        ".option-item",
        "ul.options li",
        ".stem_answer > div"
    )

    private val OPTION_CONTAINER_COMBINED_SELECTOR =
        ".stem_answer, .mark_letter, .Zy_ulTop, .qtOption, .option-item, ul.options"

    private val CHROME_ANCESTOR_SELECTOR =
        "header, footer, nav, .header, .footer, .nav, .navbar, .topbar, .sidebar, .toolbar, " +
            ".menu, .breadcrumb, .logo, .brand, .avatar, .user-info, .headimg, .action-bar, " +
            ".btn-group, .share, .qrcode, .watermark, .mark_score, .score, .attach, .attachNew, .file-item, .attachment"

    private val IRRELEVANT_CLASS_OR_ID_TOKENS = listOf(
        "logo", "brand", "favicon", "avatar", "headimg", "portrait", "user-photo", "userphoto",
        "nav-icon", "navicon", "menu-icon", "btn-icon", "icon-btn", "toolbar", "topbar",
        "breadcrumb", "share", "qrcode", "watermark", "loading", "spinner", "placeholder",
        "decor", "decoration", "ornament", "sprite", "arrow-icon", "back-icon", "close-icon"
    )

    private val IRRELEVANT_ALT_OR_TITLE_TOKENS = listOf(
        "logo", "favicon", "学习通", "超星", "头像", "图标", "返回", "关闭", "菜单",
        "导航", "加载中", "loading", "二维码", "qrcode", "分享", "收藏", "点赞", "展开", "收起"
    )

    private val IRRELEVANT_URL_PATH_TOKENS = listOf(
        "/logo", "chaoxing_logo", "cx_logo", "mooc_logo", "site_logo", "favicon",
        "/images/common/", "/images/icon", "/images/nav", "/images/btn", "/img/icon",
        "/static/images/icon", "/static/img/logo", "/icons/", "/avatar", "/headimg",
        "/photo/head", "/loading.", "loading.gif", "spinner.", "spacer.gif", "blank.gif",
        "blank.png", "transparent.gif", "pixel.gif", "1x1.", "dot.gif",
        "hm.baidu.com", "cnzz.com", "analytics", "/track", "/beacon"
    )

    private val VOLATILE_QUERY_KEYS = setOf("t", "timestamp", "_", "rand", "r", "enc", "token", "ut")

    fun parse(
        taskKey: String,
        html: String,
        baseUrl: String = ChaoxingParsers.MOOC_API_BASE,
        nowMillis: Long = System.currentTimeMillis()
    ): ParsedTaskDetails {
        val doc = Jsoup.parse(html, baseUrl)
        val meta = ChaoxingParsers.detail(html, nowMillis)
        val answerUrl = ChaoxingParsers.extractAnswerUrl(html, extractOrigin(baseUrl))
        val iframes = extractQuestionIframes(doc, baseUrl)
        val requirements = extractRequirements(doc)

        val domQuestions = extractDomQuestions(taskKey, doc, baseUrl)
        val questions = if (domQuestions.isNotEmpty()) {
            domQuestions
        } else {
            extractJsonQuestions(taskKey, html, baseUrl)
        }

        val attachments = extractAttachments(taskKey, doc, html, baseUrl, source = "detail")

        return ParsedTaskDetails(
            requirementsSummary = requirements,
            questions = questions,
            attachments = attachments,
            iframeUrls = iframes,
            resolvedAnswerUrl = answerUrl,
            dueAt = meta.dueAt,
            startAt = meta.startAt,
            submittedAt = meta.submitAt,
            score = meta.score
        )
    }

    /**
     * Lightweight attachment extractor usable on list cards or overview pages.
     */
    fun extractAttachments(
        taskKey: String,
        html: String,
        baseUrl: String = ChaoxingParsers.MOOC_API_BASE,
        source: String = "list"
    ): List<HomeworkAttachment> {
        val doc = Jsoup.parse(html, baseUrl)
        return extractAttachments(taskKey, doc, html, baseUrl, source)
    }

    // ---------------------------------------------------------------- Semantic Image Filtering

    /**
     * Determines whether an `<img>` element represents genuine question content (diagram, formula,
     * illustration, or option graphic) rather than page chrome (logo, nav/button icon, avatar,
     * decorative image, loading placeholder, or tracking pixel).
     */
    fun isQuestionContentImage(img: Element, resolvedUrl: String): Boolean {
        val url = resolvedUrl.trim()
        if (url.isEmpty()) return false
        val lowerUrl = url.lowercase()

        if (lowerUrl.startsWith("javascript:") || lowerUrl == "about:blank") return false
        if (lowerUrl.startsWith("data:image/gif;base64,r0lgodlhaqab")) return false // 1x1 transparent gif
        if (lowerUrl.startsWith("data:image/svg+xml") && lowerUrl.length < 180) return false

        // Reject hidden elements
        val styleAttr = img.attr("style").lowercase().replace(" ", "")
        if (styleAttr.contains("display:none") || styleAttr.contains("visibility:hidden") || styleAttr.contains("opacity:0;")) {
            return false
        }
        if (img.hasAttr("hidden") || img.attr("aria-hidden").equals("true", ignoreCase = true)) {
            return false
        }

        // Reject 1x1 / 2x2 tracking pixels only (do NOT drop legitimate small formula images!)
        val wAttr = parsePxDimension(img.attr("width"))
        val hAttr = parsePxDimension(img.attr("height"))
        if ((wAttr != null && wAttr <= 2) || (hAttr != null && hAttr <= 2)) {
            return false
        }

        // Reject images inside UI chrome ancestors (header/nav/footer/toolbar/avatar/logo/attach)
        if (img.parents().any { parent ->
                parent.`is`(CHROME_ANCESTOR_SELECTOR) ||
                    hasIrrelevantClassOrId(parent)
            }
        ) {
            return false
        }

        // Reject if img itself carries chrome role/class/id
        val role = img.attr("role").lowercase()
        if (role == "presentation" || role == "none") return false
        if (hasIrrelevantClassOrId(img)) return false

        // Reject based on alt/title semantics
        val altTitle = "${img.attr("alt")} ${img.attr("title")}".lowercase()
        if (altTitle.isNotBlank() && IRRELEVANT_ALT_OR_TITLE_TOKENS.any { altTitle.contains(it) }) {
            return false
        }

        // Reject based on known Chaoxing / site chrome URL paths
        if (IRRELEVANT_URL_PATH_TOKENS.any { lowerUrl.contains(it) }) {
            return false
        }

        // Reject generic icon-only file names like `icon_back.png`, `btn_close.svg`, `logo.png`
        val fileName = runCatching { URI(url).path?.substringAfterLast('/')?.lowercase() }.getOrNull().orEmpty()
        if (fileName.startsWith("icon_") || fileName.startsWith("ic_") ||
            fileName.startsWith("btn_") || fileName.startsWith("nav_") ||
            fileName.startsWith("logo") || fileName.contains("_logo.") ||
            fileName.contains("avatar") || fileName.contains("favicon") ||
            fileName.contains("loading") || fileName.contains("placeholder")
        ) {
            return false
        }

        return true
    }

    private fun hasIrrelevantClassOrId(el: Element): Boolean {
        val signature = "${el.className()} ${el.id()}".lowercase()
        if (signature.isBlank()) return false
        return IRRELEVANT_CLASS_OR_ID_TOKENS.any { signature.contains(it) }
    }

    private fun parsePxDimension(raw: String): Int? {
        val cleaned = raw.trim().lowercase().removeSuffix("px")
        return cleaned.toIntOrNull()
    }

    private fun extractRawImageUrl(img: Element): String =
        img.attr("data-original").trim()
            .ifEmpty { img.attr("data-src").trim() }
            .ifEmpty { img.attr("src").trim() }

    private fun extractScopedImages(container: Element, baseUrl: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (img in container.select("img[src], img[data-original], img[data-src]")) {
            val raw = extractRawImageUrl(img)
            if (raw.isEmpty()) continue
            val resolved = resolveUrl(raw, baseUrl)
            if (isQuestionContentImage(img, resolved)) {
                seen.add(canonicalizeImageUrl(resolved))
            }
        }
        return seen.toList()
    }

    fun canonicalizeImageUrl(url: String): String {
        val trimmed = url.trim().replace("&amp;", "&")
        return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    }

    // ---------------------------------------------------------------- Nested Iframes

    private fun extractQuestionIframes(doc: Document, baseUrl: String): List<String> {
        val found = LinkedHashSet<String>()
        for (iframe in doc.select("iframe[src], iframe[data-src]")) {
            val raw = iframe.attr("src").trim().ifEmpty { iframe.attr("data-src").trim() }
            if (raw.isEmpty() || raw.startsWith("javascript:", ignoreCase = true) || raw == "about:blank") {
                continue
            }
            if (IFRAME_QUESTION_HINTS.any { raw.contains(it, ignoreCase = true) }) {
                found.add(resolveUrl(raw, baseUrl))
            }
        }
        return found.toList()
    }

    // ---------------------------------------------------------------- Requirements

    private fun extractRequirements(doc: Document): String {
        val selectors = listOf(
            ".workRequire", ".work-require", ".task-desc", ".workDesc",
            ".mark_title_desc", ".ZyTop .desc", ".notice-content",
            "[class*=require]", "[class*=instruction]", ".explain"
        )
        for (sel in selectors) {
            val el = doc.selectFirst(sel) ?: continue
            val clean = cleanFormattedText(el)
            if (clean.length in 4..2000) {
                return clean
            }
        }
        return ""
    }

    // ---------------------------------------------------------------- Questions (DOM)

    private fun extractDomQuestions(
        taskKey: String,
        doc: Document,
        baseUrl: String
    ): List<HomeworkQuestion> {
        val candidateSelectors = listOf(
            ".questionLi",
            ".TiMu",
            ".mark_item",
            ".singleQuesId",
            "[data-questionid]",
            ".padBom50.questionItem"
        )

        var nodes: List<Element> = emptyList()
        for (sel in candidateSelectors) {
            val matched = doc.select(sel)
                .filter { el -> el.parents().none { p -> p.`is`(sel) } }
            if (matched.isNotEmpty()) {
                nodes = matched
                break
            }
        }
        if (nodes.isEmpty()) return emptyList()

        val results = mutableListOf<HomeworkQuestion>()
        nodes.forEachIndexed { idx, el ->
            parseQuestionElement(taskKey, idx + 1, el, baseUrl)?.let { results.add(it) }
        }
        return results
    }

    private fun parseQuestionElement(
        taskKey: String,
        fallbackIndex: Int,
        el: Element,
        baseUrl: String
    ): HomeworkQuestion? {
        // 1. Identify type label & score
        val typeRaw = el.attr("typename").trim()
            .ifEmpty { el.attr("data-type").trim() }
            .ifEmpty {
                el.selectFirst(".colorShallow, .newZy_TItle, .type_tit, .mark_name span, .quesType, .qt_type")
                    ?.text()?.trim().orEmpty()
            }

        val headerEl = el.selectFirst(".mark_name, .Zy_TItle, .stem, .question-title, .tit, h3, h4")
        val headerText = headerEl?.let { cleanFormattedText(it) }.orEmpty()
        val scoreText = extractScoreText(typeRaw) ?: extractScoreText(headerText)

        // 2. Parse options strictly per real option DOM container (keeps text + multi-image aligned with A/B/C/D!)
        val options = extractOptions(el, baseUrl)

        // 3. Build clean stem & stem-ONLY images (option containers & UI chrome removed before image scan!)
        val stemContainer = el.selectFirst(".mark_name, .Zy_TItle .clearfix, .Zy_TItle, .stem, .question-stem, .qtContent, .tit")
        val stemClone = if (stemContainer != null) {
            stemContainer.clone().apply {
                select(".colorShallow, .quesType, .qt_type, .score, .mark_score").remove()
                select(OPTION_CONTAINER_COMBINED_SELECTOR).remove()
                select(CHROME_ANCESTOR_SELECTOR).remove()
            }
        } else {
            el.clone().apply {
                select("ul, $OPTION_CONTAINER_COMBINED_SELECTOR").remove()
                select(CHROME_ANCESTOR_SELECTOR).remove()
            }
        }

        val stem = cleanStemPrefix(cleanFormattedText(stemClone))
        val stemImages = extractScopedImages(stemClone, baseUrl)

        if (stem.isBlank() && options.isEmpty() && stemImages.isEmpty()) return null

        val inferredType = classifyQuestionType(typeRaw, headerText, el, options)
        val cleanTypeLabel = normalizeTypeLabel(typeRaw, inferredType)

        val extraHint = when (inferredType) {
            QuestionType.FILL_BLANK -> {
                val blankCount = el.select("input[type=text], .blankInput, .fillBlank, .tiankong").size
                    .takeIf { it > 0 }
                    ?: Regex("""_{3,}|（\s*）|\(\s*\)""").findAll(stem).count()
                if (blankCount > 0) "共 $blankCount 空" else "填空作答"
            }
            QuestionType.SHORT_ANSWER -> "主观作答（可前往学习通提交）"
            else -> null
        }

        return HomeworkQuestion(
            taskKey = taskKey,
            orderIndex = fallbackIndex,
            questionType = inferredType,
            typeLabel = cleanTypeLabel,
            scoreText = scoreText,
            stem = stem.ifBlank { if (stemImages.isNotEmpty()) "（见题干图片）" else "" },
            options = options,
            imageUrls = stemImages,
            extraHint = extraHint
        )
    }

    /**
     * Parses each option strictly from its own real DOM container so option label (`A`..`H`),
     * option text, and ALL images inside that option stay tightly grouped even when the option
     * contains zero text (image-only option) or multiple nested tags/images.
     */
    private fun extractOptions(el: Element, baseUrl: String): List<QuestionOption> {
        var optionNodes: List<Element> = emptyList()
        for (selector in OPTION_CONTAINER_SELECTORS) {
            val matched = el.select(selector)
                .filter { node -> node.parents().none { p -> p.`is`(selector) } }
            if (matched.isNotEmpty()) {
                optionNodes = matched
                break
            }
        }
        if (optionNodes.isEmpty()) return emptyList()

        val options = mutableListOf<QuestionOption>()
        optionNodes.forEachIndexed { idx, node ->
            val labelEl = node.selectFirst(".num_option, .num_option_dx, .option-label, i.fl, span.fl, em, .choice-label")
            val explicitLabel = labelEl?.text()?.trim()?.trimEnd('.', '、', ':', '：').orEmpty()
                .ifEmpty { node.selectFirst("input[type=radio], input[type=checkbox]")?.attr("value")?.trim().orEmpty() }
                .ifEmpty { node.attr("data-option").trim() }
                .ifEmpty { node.attr("data-label").trim() }

            // Collect ALL content images strictly inside this single option DOM container
            val contentEl = node.selectFirst(".answer_p, .option-content, a.fl, div.fl")
            val optionImages = if (contentEl != null && contentEl != labelEl) {
                extractScopedImages(contentEl, baseUrl).ifEmpty { extractScopedImages(node, baseUrl) }
            } else {
                extractScopedImages(node, baseUrl)
            }

            // Extract text cleanly without duplicating label element
            val rawText = if (contentEl != null && contentEl != labelEl) {
                cleanFormattedText(contentEl)
            } else {
                val clone = node.clone()
                if (labelEl != null) {
                    clone.selectFirst(".num_option, .num_option_dx, .option-label, i.fl, span.fl, em, .choice-label")?.remove()
                }
                cleanFormattedText(clone)
            }

            var finalLabel = explicitLabel.uppercase()
            var finalContent = rawText.trim()

            if (finalLabel.isEmpty()) {
                val fullText = cleanFormattedText(node)
                val prefixMatch = OPTION_PREFIX_REGEX.find(fullText)
                val labelOnlyMatch = OPTION_LABEL_ONLY_REGEX.find(fullText)
                when {
                    prefixMatch != null -> {
                        finalLabel = prefixMatch.groupValues[1].uppercase()
                        finalContent = prefixMatch.groupValues[2].trim()
                    }
                    labelOnlyMatch != null -> {
                        finalLabel = labelOnlyMatch.groupValues[1].uppercase()
                        finalContent = ""
                    }
                    fullText in setOf("对", "错", "正确", "错误", "True", "False", "√", "×") -> {
                        finalLabel = if (fullText in setOf("对", "正确", "True", "√")) "对" else "错"
                        finalContent = fullText
                    }
                    optionImages.isNotEmpty() -> {
                        // Pure image option without explicit text label -> preserve sequential A/B/C/D order
                        finalLabel = ('A' + idx).toString()
                        finalContent = ""
                    }
                }
            } else if (finalContent.startsWith(finalLabel, ignoreCase = true)) {
                val stripped = finalContent.substring(finalLabel.length)
                if (stripped.isEmpty() || stripped[0] in charArrayOf('.', '、', ':', '：', ')', ']', ' ')) {
                    finalContent = stripped.trimStart('.', '、', ':', '：', ')', ']', ' ')
                }
            }

            if (finalLabel.isNotEmpty() && (finalContent.isNotEmpty() || optionImages.isNotEmpty())) {
                options.add(
                    QuestionOption(
                        label = finalLabel,
                        content = finalContent,
                        imageUrls = optionImages
                    )
                )
            }
        }

        return options.distinctBy { "${it.label}|${it.content}|${it.imageUrls.joinToString(",")}" }
    }

    // ---------------------------------------------------------------- Questions (Embedded JSON Fallback)

    private fun extractJsonQuestions(
        taskKey: String,
        html: String,
        baseUrl: String
    ): List<HomeworkQuestion> {
        val match = SCRIPT_QUESTION_JSON_REGEX.find(html) ?: return emptyList()
        val rawArray = match.groupValues[1]
        val arr = runCatching { JSONArray(rawArray) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<HomeworkQuestion>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawTitle = obj.optString("title")
                .ifEmpty { obj.optString("content") }
                .ifEmpty { obj.optString("stem") }
                .ifEmpty { obj.optString("description") }
            if (rawTitle.isBlank()) continue
            val stemDoc = Jsoup.parseBodyFragment(rawTitle, baseUrl)
            val stem = cleanStemPrefix(cleanFormattedText(stemDoc.body()))
            val images = extractScopedImages(stemDoc.body(), baseUrl)
            val typeRaw = obj.optString("typeName")
                .ifEmpty { obj.optString("questionTypeName") }
                .ifEmpty { obj.optString("type") }
            val scoreVal = obj.optString("score").takeIf { it.isNotBlank() && it != "0" }
                ?.let { "${it.removeSuffix("分")}分" }

            val options = mutableListOf<QuestionOption>()
            val optsArr = obj.optJSONArray("options") ?: obj.optJSONArray("choices")
            if (optsArr != null) {
                for (j in 0 until optsArr.length()) {
                    val opt = optsArr.opt(j)
                    when (opt) {
                        is JSONObject -> {
                            val l = opt.optString("name").ifEmpty { opt.optString("label") }
                                .ifEmpty { ('A' + j).toString() }.uppercase()
                            val rawHtmlOpt = opt.optString("description")
                                .ifEmpty { opt.optString("content") }
                                .ifEmpty { opt.optString("text") }
                            val optDoc = Jsoup.parseBodyFragment(rawHtmlOpt, baseUrl)
                            val c = cleanFormattedText(optDoc.body())
                            val optImgs = LinkedHashSet<String>()
                            optImgs.addAll(extractScopedImages(optDoc.body(), baseUrl))
                            val imgsArr = opt.optJSONArray("images") ?: opt.optJSONArray("imageUrls")
                            if (imgsArr != null) {
                                for (k in 0 until imgsArr.length()) {
                                    val u = imgsArr.optString(k, "").trim()
                                    if (u.isNotEmpty()) optImgs.add(canonicalizeImageUrl(resolveUrl(u, baseUrl)))
                                }
                            }
                            if (c.isNotBlank() || optImgs.isNotEmpty()) {
                                options.add(QuestionOption(label = l, content = c, imageUrls = optImgs.toList()))
                            }
                        }
                        is String -> {
                            val optDoc = Jsoup.parseBodyFragment(opt, baseUrl)
                            val optImgs = extractScopedImages(optDoc.body(), baseUrl)
                            val clean = cleanFormattedText(optDoc.body())
                            val m = OPTION_PREFIX_REGEX.find(clean)
                            if (m != null) {
                                options.add(
                                    QuestionOption(
                                        label = m.groupValues[1].uppercase(),
                                        content = m.groupValues[2].trim(),
                                        imageUrls = optImgs
                                    )
                                )
                            } else if (clean.isNotBlank() || optImgs.isNotEmpty()) {
                                options.add(
                                    QuestionOption(
                                        label = ('A' + j).toString(),
                                        content = clean,
                                        imageUrls = optImgs
                                    )
                                )
                            }
                        }
                    }
                }
            }

            val qType = classifyQuestionType(typeRaw, "", null, options)
            out.add(
                HomeworkQuestion(
                    taskKey = taskKey,
                    orderIndex = i + 1,
                    questionType = qType,
                    typeLabel = normalizeTypeLabel(typeRaw, qType),
                    scoreText = scoreVal,
                    stem = stem.ifBlank { if (images.isNotEmpty()) "（见题干图片）" else "" },
                    options = options,
                    imageUrls = images
                )
            )
        }
        return out
    }

    // ---------------------------------------------------------------- Attachments (Multi-Strategy)

    private fun extractAttachments(
        taskKey: String,
        doc: Document,
        rawHtml: String,
        baseUrl: String,
        source: String
    ): List<HomeworkAttachment> {
        val dedup = LinkedHashMap<String, HomeworkAttachment>()

        fun addAttachment(
            nameRaw: String,
            urlRaw: String,
            objectId: String? = null,
            sizeText: String? = null,
            mimeType: String? = null
        ) {
            val cleanOid = objectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: extractObjectIdFromUrl(urlRaw)
            val resolvedUrl = when {
                urlRaw.isNotBlank() -> resolveUrl(urlRaw, baseUrl)
                !cleanOid.isNullOrBlank() -> "$OBJECT_ID_PREVIEW_URL_PREFIX$cleanOid"
                else -> return
            }
            if (resolvedUrl.startsWith("javascript:", ignoreCase = true) || resolvedUrl == "#") return
            val cleanName = cleanAttachmentName(nameRaw, resolvedUrl, cleanOid)
            val stableId = stableAttachmentId(cleanOid, resolvedUrl)
            val existing = dedup[stableId]
            val candidate = HomeworkAttachment(
                id = stableId,
                taskKey = taskKey,
                name = cleanName,
                url = resolvedUrl,
                objectId = cleanOid,
                fileType = AttachmentFileType.fromFileNameOrMime(cleanName, mimeType),
                sizeText = sizeText?.takeIf { it.isNotBlank() } ?: existing?.sizeText,
                mimeType = mimeType?.takeIf { it.isNotBlank() } ?: existing?.mimeType,
                source = source
            )
            if (existing == null || (existing.name.startsWith("学习通附件") && !candidate.name.startsWith("学习通附件"))) {
                dedup[stableId] = candidate
            }
        }

        // Strategy 1: Chaoxing rich-editor attachment iframes (`<iframe class="ans-attach-online" data='{"objectid":"...","name":"...","size":...}'>`)
        for (iframe in doc.select("iframe[data], div[data-attach], span[data-attach]")) {
            val rawData = iframe.attr("data").ifEmpty { iframe.attr("data-attach") }.trim()
            if (!rawData.startsWith("{")) continue
            runCatching {
                val obj = JSONObject(rawData)
                val oid = obj.optString("objectid").ifEmpty { obj.optString("objectId") }
                val name = obj.optString("name").ifEmpty { obj.optString("filename") }
                val url = obj.optString("url").ifEmpty { obj.optString("downloadUrl") }
                val sizeBytes = obj.optLong("size", -1L)
                val sizeStr = if (sizeBytes > 0L) formatFileSize(sizeBytes) else obj.optString("sizeStr").ifEmpty { null }
                val mime = obj.optString("type").ifEmpty { null }
                if (oid.isNotBlank() || url.isNotBlank()) {
                    addAttachment(name, url, oid, sizeStr, mime)
                }
            }
        }

        // Strategy 2: Elements with objectid / data-objectid or attachment container classes
        for (node in doc.select("[objectid], [data-objectid], .attach, .attachNew, .file-item, .attachment, .fileList li, .work-attach a")) {
            val oid = node.attr("objectid").trim()
                .ifEmpty { node.attr("data-objectid").trim() }
                .ifEmpty {
                    node.selectFirst("[objectid],[data-objectid]")?.let {
                        it.attr("objectid").ifEmpty { it.attr("data-objectid") }
                    }.orEmpty()
                }
            val linkEl = if (node.tagName().equals("a", ignoreCase = true)) node else node.selectFirst("a[href]")
            val href = linkEl?.attr("href")?.trim().orEmpty()
                .ifEmpty { node.attr("data-url").trim() }
                .ifEmpty { node.attr("data-href").trim() }
            val name = node.attr("data-name").trim()
                .ifEmpty { node.attr("filename").trim() }
                .ifEmpty { node.attr("title").trim() }
                .ifEmpty { linkEl?.attr("title")?.trim().orEmpty() }
                .ifEmpty { node.selectFirst(".file-name, .fileName, .name, span")?.text()?.trim().orEmpty() }
                .ifEmpty { linkEl?.text()?.trim().orEmpty() }
            val sizeText = node.attr("data-size").trim().ifEmpty {
                node.selectFirst(".file-size, .fileSize, .size")?.text()?.trim().orEmpty()
            }.ifEmpty { null }

            if (oid.isNotBlank() || (href.isNotBlank() && isLikelyAttachmentLink(href, name))) {
                addAttachment(name, href, oid.ifBlank { extractObjectIdFromUrl(href) }, sizeText)
            }
        }

        // Strategy 3: General `<a href>` links matching file extensions, preview.html?objectid=..., or download paths
        for (a in doc.select("a[href]")) {
            val href = a.attr("href").trim()
            if (href.isEmpty() || href.startsWith("javascript:", ignoreCase = true) || href == "#") continue
            val name = a.attr("download").trim()
                .ifEmpty { a.attr("title").trim() }
                .ifEmpty { a.text().trim() }
            if (isLikelyAttachmentLink(href, name) || a.hasAttr("download")) {
                addAttachment(name, href, extractObjectIdFromUrl(href))
            }
        }

        // Strategy 4: Embedded script JSON attachment arrays
        for (match in SCRIPT_ATTACHMENT_JSON_REGEX.findAll(rawHtml)) {
            val arr = runCatching { JSONArray(match.groupValues[1]) }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val oid = obj.optString("objectId").ifEmpty { obj.optString("objectid") }
                val url = obj.optString("url").ifEmpty { obj.optString("downloadUrl") }
                    .ifEmpty { obj.optString("href") }
                val name = obj.optString("name").ifEmpty { obj.optString("fileName") }
                    .ifEmpty { obj.optString("title") }
                val sizeBytes = obj.optLong("size", -1L)
                val sizeText = if (sizeBytes > 0L) formatFileSize(sizeBytes) else obj.optString("sizeText").ifEmpty { null }
                val mime = obj.optString("mimeType").ifEmpty { obj.optString("type") }.ifEmpty { null }
                if (oid.isNotBlank() || url.isNotBlank()) {
                    addAttachment(name, url, oid.ifBlank { extractObjectIdFromUrl(url) }, sizeText, mime)
                }
            }
        }

        return dedup.values.toList()
    }

    /**
     * Generates a deterministic, cross-sync-stable attachment ID:
     * prefers `oid:<objectId>`; otherwise hashes the canonicalized URL without volatile query params.
     */
    fun stableAttachmentId(objectId: String?, url: String): String {
        if (!objectId.isNullOrBlank()) {
            return "oid_${objectId.trim().lowercase()}"
        }
        val canonical = canonicalizeUrlForStableId(url)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return "url_$digest"
    }

    private fun canonicalizeUrlForStableId(url: String): String = runCatching {
        val u = URI(url)
        val filteredQuery = u.rawQuery
            ?.split("&")
            ?.filter { part ->
                val k = part.substringBefore('=').lowercase()
                k.isNotEmpty() && k !in VOLATILE_QUERY_KEYS
            }
            ?.sorted()
            ?.joinToString("&")
            .orEmpty()
        val host = u.host?.lowercase().orEmpty()
        val path = u.path.orEmpty()
        if (filteredQuery.isNotEmpty()) "$host$path?$filteredQuery" else "$host$path"
    }.getOrElse { url.substringBefore('#') }

    // ---------------------------------------------------------------- Helpers

    private fun isLikelyAttachmentLink(href: String, name: String): Boolean {
        val lowerHref = href.lowercase()
        if (lowerHref.contains("dohomeworknew") || lowerHref.contains("task-work") || lowerHref.contains("exam/test")) {
            return false
        }
        return FILE_EXTENSION_REGEX.containsMatchIn(href) ||
            FILE_EXTENSION_REGEX.containsMatchIn(name) ||
            DOWNLOAD_URL_HINTS.any { lowerHref.contains(it.lowercase()) }
    }

    fun extractObjectIdFromUrl(url: String): String? {
        val m = Regex("""[?&](?:objectid|objectId)=([a-zA-Z0-9_-]{8,64})""").find(url)
            ?: Regex("""/(?:download|status)/([a-zA-Z0-9_-]{8,64})""").find(url)
        return m?.groupValues?.get(1)
    }

    private fun cleanAttachmentName(rawName: String, url: String, objectId: String?): String {
        val cleaned = rawName.replace(Regex("""\s+"""), " ").trim()
        if (cleaned.isNotEmpty() && cleaned !in setOf("下载", "查看", "预览", "点击下载", "打开")) {
            return cleaned
        }
        val pathSeg = runCatching {
            URI(url).path?.substringAfterLast('/')?.trim()
        }.getOrNull().orEmpty()
        if (pathSeg.isNotEmpty() &&
            pathSeg.contains('.') &&
            !pathSeg.equals("preview.html", ignoreCase = true) &&
            pathSeg.length <= 120
        ) {
            return pathSeg
        }
        return if (!objectId.isNullOrBlank()) "学习通附件_${objectId.take(6)}" else "作业附件"
    }

    private fun classifyQuestionType(
        typeRaw: String,
        headerText: String,
        el: Element?,
        options: List<QuestionOption>
    ): QuestionType {
        val probe = "$typeRaw $headerText".lowercase()
        return when {
            probe.contains("单选") || probe.contains("single") -> QuestionType.SINGLE_CHOICE
            probe.contains("多选") || probe.contains("不定项") || probe.contains("multi") -> QuestionType.MULTI_CHOICE
            probe.contains("判断") || probe.contains("是非") || probe.contains("true") -> QuestionType.TRUE_FALSE
            probe.contains("填空") || probe.contains("fill") -> QuestionType.FILL_BLANK
            probe.contains("简答") || probe.contains("论述") || probe.contains("问答") ||
                probe.contains("计算") || probe.contains("编程") || probe.contains("作文") ||
                probe.contains("主观") || probe.contains("名词解释") || probe.contains("short") -> QuestionType.SHORT_ANSWER
            el != null && el.select("input[type=checkbox]").isNotEmpty() -> QuestionType.MULTI_CHOICE
            el != null && el.select("input[type=radio]").isNotEmpty() -> {
                if (options.size == 2 && options.any { it.label in setOf("对", "错") }) {
                    QuestionType.TRUE_FALSE
                } else {
                    QuestionType.SINGLE_CHOICE
                }
            }
            el != null && el.select("textarea, .edui-editor").isNotEmpty() -> QuestionType.SHORT_ANSWER
            options.size == 2 && options.any { it.label in setOf("对", "错") } -> QuestionType.TRUE_FALSE
            options.size >= 2 -> QuestionType.SINGLE_CHOICE
            else -> QuestionType.OTHER
        }
    }

    private fun normalizeTypeLabel(raw: String, type: QuestionType): String {
        val cleaned = raw
            .replace(SCORE_INLINE_REGEX, "")
            .replace(Regex("""[【】\[\]()（）]"""), "")
            .trim()
        return cleaned.takeIf { it.length in 2..10 } ?: type.label
    }

    private fun extractScoreText(text: String): String? {
        val m = SCORE_INLINE_REGEX.find(text) ?: return null
        val num = m.groupValues[1].ifEmpty { m.groupValues[2] }
        return if (num.isNotEmpty()) "${num}分" else null
    }

    private fun cleanStemPrefix(raw: String): String {
        var s = raw.trim()
        s = LEADING_INDEX_REGEX.replaceFirst(s, "")
        s = Regex("""^[【\[（(](?:单选题?|多选题?|判断题?|填空题?|简答题?|论述题?|计算题?|主观题?|问答题?|不定项选择题?)(?:\s*[,，]\s*\d+(?:\.\d+)?\s*分)?[】\]）)]\s*""")
            .replaceFirst(s, "")
        return s.trim()
    }

    /**
     * Converts HTML nodes to readable plain text with ZERO raw tags while preserving intentional
     * line breaks (`<br>`, `<p>`, `<div>`, `<li>`) and readable superscript/subscript formulas.
     */
    fun cleanFormattedText(root: Element): String {
        val sb = StringBuilder()
        fun walk(node: Node) {
            when (node) {
                is TextNode -> {
                    val t = node.text()
                    if (t.isNotEmpty()) sb.append(t)
                }
                is Element -> {
                    val tag = node.tagName().lowercase()
                    if (tag in setOf("script", "style", "noscript", "img")) return
                    when (tag) {
                        "br" -> sb.append('\n')
                        "p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6" -> {
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                            node.childNodes().forEach(::walk)
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        }
                        "sup" -> {
                            sb.append('^')
                            node.childNodes().forEach(::walk)
                        }
                        "sub" -> {
                            sb.append('_')
                            node.childNodes().forEach(::walk)
                        }
                        "td", "th" -> {
                            node.childNodes().forEach(::walk)
                            sb.append(' ')
                        }
                        else -> node.childNodes().forEach(::walk)
                    }
                }
            }
        }
        walk(root)
        return sb.toString()
            .replace('\u00A0', ' ')
            .lines()
            .map { it.replace(Regex("""[ \t]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    fun resolveUrl(raw: String, baseUrl: String): String {
        val trimmed = raw.trim().replace("&amp;", "&")
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        return runCatching {
            URI(baseUrl).resolve(trimmed).toString()
        }.getOrElse {
            ChaoxingParsers.normalizeUrl(trimmed, extractOrigin(baseUrl))
        }
    }

    private fun extractOrigin(baseUrl: String): String =
        runCatching {
            val u = URI(baseUrl)
            val portPart = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$portPart"
        }.getOrElse { ChaoxingParsers.MOOC_API_BASE }

    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024L -> "${bytes}B"
        bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
