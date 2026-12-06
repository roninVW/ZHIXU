/*
 * Centralized Chaoxing (学习通) question, requirement, iframe, and attachment parser.
 * Isolated from UI layers so Chaoxing DOM changes only require edits in this parser.
 */
package com.zhixu.app.data.homework

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI
import java.net.URLEncoder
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

    private const val OBJECT_ID_PREVIEW_URL_PREFIX = "https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid="

    fun buildPreviewUrl(objectId: String): String {
        val clean = objectId.trim()
        require(clean.isNotEmpty()) { "objectid 不能为空" }
        return OBJECT_ID_PREVIEW_URL_PREFIX + URLEncoder.encode(clean, "UTF-8")
    }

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
            ".btn-group, .share, .qrcode, .watermark, .mark_score, .score, .attach, .attachNew, " +
            ".attach-iframe, .file-item, .attachment, .edui-toolbar, .work-head, .workHead, button, .btn"

    private val QUESTION_ROOT_SELECTORS = listOf(
        "form#form1",
        ".mark_table",
        "#ZyBottom",
        ".ZyBottom",
        ".questionList"
    )

    private val QUESTION_ITEM_SELECTORS = listOf(
        ".singleQuesId",
        ".TiMu.newTiMu",
        ".TiMu",
        ".questionLi",
        ".mark_item",
        "[data-questionid]",
        ".padBom50.questionItem"
    )

    private val NON_STEM_NOISE_SELECTOR =
        "header, footer, nav, .header, .footer, .nav, .navbar, .topbar, .sidebar, .toolbar, " +
            ".menu, .breadcrumb, .logo, .brand, .avatar, .user-info, .headimg, .action-bar, " +
            ".btn-group, .share, .qrcode, .watermark, .work-head, .workHead, .work-info, " +
            ".workRequire, .work-require, .work-time, .teacher-info, .class-info, .notice, " +
            ".tips, .ad, .advertisement, .page-stats, button, input[type=button], " +
            "input[type=submit], input[type=reset], input[type=hidden], .btn, .jb_btn, " +
            ".saveBtn, .submitBtn, .tempSave, .backBtn, .edui-editor, .edui-toolbar, " +
            ".upload, .addAttach, .mark_answer, .mark_key, .Py_answer, .Py_tk, .stuAnswer, " +
            ".myAnswer, .analysisDiv, .correctAnswer, .answerState, .mark_fill, " +
            ".score, .mark_score, .q_score, .colorShallow, .quesType, .qt_type, .topicNumber, " +
            ".attach, .attachNew, .attach-iframe, iframe.attach-iframe, .file-item, .attachment, " +
            "[hidden], [aria-hidden=true], .hide, .hidden"

    private val ISOLATED_UI_NOISE_LINES = setOf(
        "保存", "暂存", "提交", "提交作业", "返回", "上一题", "下一题",
        "未作答", "已作答", "待批阅", "已批阅", "查看解析", "收起解析",
        "点击上传", "上传附件", "添加附件", "我的答案", "正确答案"
    )

    private val IRRELEVANT_CLASS_OR_ID_TOKENS = listOf(
        "logo", "brand", "favicon", "avatar", "headimg", "portrait", "user-photo", "userphoto",
        "nav-icon", "navicon", "menu-icon", "btn-icon", "icon-btn", "toolbar", "topbar",
        "breadcrumb", "share", "qrcode", "watermark", "loading", "spinner", "placeholder",
        "decor", "decoration", "ornament", "sprite", "arrow-icon", "back-icon", "close-icon",
        "banner", "bg-img", "bgimg", "background-img"
    )

    private val IRRELEVANT_ALT_OR_TITLE_TOKENS = listOf(
        "logo", "favicon", "学习通", "超星", "头像", "图标", "返回", "关闭", "菜单",
        "导航", "加载中", "loading", "二维码", "qrcode", "分享", "收藏", "点赞", "展开", "收起",
        "背景", "装饰"
    )

    private val IRRELEVANT_URL_PATH_TOKENS = listOf(
        "/logo", "chaoxing_logo", "cx_logo", "mooc_logo", "site_logo", "favicon",
        "/images/common/", "/images/icon", "/images/nav", "/images/btn", "/img/icon",
        "/static/images/", "/static/img/", "/mooc-ans/images/", "/mooc2/images/", "/phone/images/",
        "/icons/", "/avatar", "/headimg", "/photo/head", "/loading.", "loading.gif", "spinner.",
        "spacer.gif", "blank.gif", "blank.png", "transparent.gif", "pixel.gif", "1x1.", "dot.gif",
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

        // Reject 1x1 / 2x2 tracking pixels, and tiny UI chrome icons (<= 24x24) unless it's a math formula image!
        val formulaImg = isFormulaImage(img, lowerUrl)
        val wAttr = parsePxDimension(img.attr("width"))
        val hAttr = parsePxDimension(img.attr("height"))
        if ((wAttr != null && wAttr <= 2) || (hAttr != null && hAttr <= 2)) {
            return false
        }
        if (!formulaImg && wAttr != null && hAttr != null && wAttr <= 24 && hAttr <= 24) {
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
        if (!formulaImg && hasIrrelevantClassOrId(img)) return false

        // Reject based on alt/title semantics
        val altTitle = "${img.attr("alt")} ${img.attr("title")}".lowercase()
        if (!formulaImg && altTitle.isNotBlank() && IRRELEVANT_ALT_OR_TITLE_TOKENS.any { altTitle.contains(it) }) {
            return false
        }

        // Reject based on known Chaoxing / site chrome URL paths (NEVER blanket-rejects `.png`!)
        if (!formulaImg && IRRELEVANT_URL_PATH_TOKENS.any { lowerUrl.contains(it) }) {
            return false
        }

        // Reject generic icon/decorative file names like `icon_back.png`, `bg_banner.png`, `checkbox.png`
        val fileName = runCatching { URI(url).path?.substringAfterLast('/')?.lowercase() }.getOrNull().orEmpty()
        if (!formulaImg && (
                fileName.startsWith("icon_") || fileName.startsWith("ic_") ||
                    fileName.startsWith("btn_") || fileName.startsWith("nav_") ||
                    fileName.startsWith("bg_") || fileName.contains("_bg.") ||
                    fileName.startsWith("logo") || fileName.contains("_logo.") ||
                    fileName.contains("avatar") || fileName.contains("favicon") ||
                    fileName.contains("loading") || fileName.contains("placeholder") ||
                    fileName.contains("checkbox") || fileName.contains("radio") ||
                    fileName.contains("sprite") || fileName.contains("banner") ||
                    fileName.contains("nodata") || fileName.contains("empty")
                )
        ) {
            return false
        }

        return true
    }

    private fun isFormulaImage(img: Element, lowerUrl: String): Boolean {
        val cls = "${img.className()} ${img.id()}".lowercase()
        return img.hasAttr("data-latex") ||
            cls.contains("formula") || cls.contains("latex") || cls.contains("math") || cls.contains("katex") ||
            lowerUrl.contains("latex") || lowerUrl.contains("formula") || lowerUrl.contains("codecogs") ||
            lowerUrl.contains("mathtype") || lowerUrl.contains("wiris")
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
        // Scope strictly inside real Chaoxing question root container first (excludes page header/nav/footer)
        val searchRoot: Element = QUESTION_ROOT_SELECTORS
            .firstNotNullOfOrNull { sel -> doc.selectFirst(sel) }
            ?: doc

        var nodes: List<Element> = emptyList()
        for (sel in QUESTION_ITEM_SELECTORS) {
            val matched = searchRoot.select(sel)
                .filter { el -> el.parents().none { p -> p != searchRoot && p.`is`(sel) } }
            if (matched.isNotEmpty()) {
                nodes = matched
                break
            }
        }
        if (nodes.isEmpty() && searchRoot != doc) {
            // Fallback search on full doc ONLY for exact Chaoxing question item classes (never body.text())
            for (sel in QUESTION_ITEM_SELECTORS) {
                val matched = doc.select(sel)
                    .filter { el -> el.parents().none { p -> p.`is`(sel) } }
                if (matched.isNotEmpty()) {
                    nodes = matched
                    break
                }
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

        val headerEl = el.selectFirst(".Zy_TItle, .mark_name, .stem, .question-title, .tit, h3, h4")
        val headerText = headerEl?.let { cleanFormattedText(it) }.orEmpty()
        val scoreText = extractScoreText(typeRaw) ?: extractScoreText(headerText)

        // 2. Parse options strictly inside THIS question element only (never crosses into sibling questions)
        val options = extractOptions(el, baseUrl)

        // 3. Build clean stem & stem-ONLY images (strip options, scores, buttons, status, hidden nodes & attachments)
        val stemContainer = el.selectFirst(".Zy_TItle .clearfix, .Zy_TItle, .mark_name, .stem, .question-stem, .qtContent, .tit")
        val stemClone = if (stemContainer != null) {
            stemContainer.clone().apply {
                removeHiddenElements(this)
                select(NON_STEM_NOISE_SELECTOR).remove()
                select(OPTION_CONTAINER_COMBINED_SELECTOR).remove()
            }
        } else {
            el.clone().apply {
                removeHiddenElements(this)
                select("ul, $OPTION_CONTAINER_COMBINED_SELECTOR").remove()
                select(NON_STEM_NOISE_SELECTOR).remove()
            }
        }

        val rawStemText = scrubIsolatedUiLines(cleanFormattedText(stemClone))
        val stem = cleanStemPrefix(rawStemText)
        val stemImages = extractScopedImages(stemClone, baseUrl)

        // Preserve unrecognized non-empty question fragments with explicit anomaly marker (never silently drop)
        if (stem.isBlank() && options.isEmpty() && stemImages.isEmpty()) {
            val fallbackClone = el.clone().apply {
                removeHiddenElements(this)
                select("script, style, noscript, button, input, .edui-editor, .edui-toolbar, .attach-iframe").remove()
            }
            val rawFragment = scrubIsolatedUiLines(cleanFormattedText(fallbackClone)).take(1500)
            if (rawFragment.isBlank()) return null
            return HomeworkQuestion(
                taskKey = taskKey,
                orderIndex = fallbackIndex,
                questionType = QuestionType.OTHER,
                typeLabel = "未识别题型",
                scoreText = scoreText,
                stem = rawFragment,
                options = emptyList(),
                imageUrls = emptyList(),
                extraHint = "题目结构解析异常（已保留原始题目片段）"
            )
        }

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

    private fun removeHiddenElements(root: Element) {
        val toRemove = mutableListOf<Element>()
        for (el in root.allElements) {
            if (el === root) continue
            val style = el.attr("style").lowercase().replace(" ", "")
            if (el.hasAttr("hidden") ||
                el.attr("aria-hidden").equals("true", ignoreCase = true) ||
                style.contains("display:none") ||
                style.contains("visibility:hidden")
            ) {
                toRemove.add(el)
            }
        }
        toRemove.forEach { it.remove() }
    }

    private fun scrubIsolatedUiLines(text: String): String {
        if (text.isBlank()) return ""
        return text.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    line !in ISOLATED_UI_NOISE_LINES &&
                    !Regex("""^(?:得分|分值|本题分值)\s*[:：]?\s*\d+(?:\.\d+)?\s*分?$""").matches(line)
            }
            .joinToString("\n")
            .trim()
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
            mimeType: String? = null,
            fileTypeHint: String? = null
        ) {
            val cleanOid = objectId?.trim()?.takeIf { it.isNotEmpty() }
                ?: extractObjectIdFromUrl(urlRaw)
            val resolvedUrl = when {
                !cleanOid.isNullOrBlank() -> buildPreviewUrl(cleanOid)
                urlRaw.isNotBlank() -> resolveUrl(urlRaw, baseUrl)
                else -> return
            }
            if (resolvedUrl.startsWith("javascript:", ignoreCase = true) || resolvedUrl == "#") return
            val cleanName = cleanAttachmentName(nameRaw, resolvedUrl, cleanOid)
            val stableId = stableAttachmentId(cleanOid, resolvedUrl)
            val existing = dedup[stableId]
            val inferredType = inferAttachmentFileType(cleanName, mimeType, fileTypeHint)
            val candidate = HomeworkAttachment(
                id = stableId,
                taskKey = taskKey,
                name = cleanName,
                url = resolvedUrl,
                objectId = cleanOid,
                fileType = inferredType,
                sizeText = sizeText?.takeIf { it.isNotBlank() } ?: existing?.sizeText,
                mimeType = mimeType?.takeIf { it.isNotBlank() } ?: fileTypeHint?.takeIf { it.isNotBlank() } ?: existing?.mimeType,
                source = source
            )
            if (existing == null || (existing.name.startsWith("学习通附件") && !candidate.name.startsWith("学习通附件"))) {
                dedup[stableId] = candidate
            }
        }

        // Strategy 0: Standard Chaoxing homework attachment iframes
        // `<iframe class="attach-iframe" module="insertAttach" objectid="..." filename="..." filetype="...">`
        for (iframe in doc.select("iframe.attach-iframe, iframe[module=insertAttach], iframe[objectid]")) {
            val oid = iframe.attr("objectid").trim()
                .ifEmpty { iframe.attr("data-objectid").trim() }
            if (oid.isEmpty()) continue
            val filename = iframe.attr("filename").trim()
                .ifEmpty { iframe.attr("data-name").trim() }
                .ifEmpty { iframe.attr("name").trim() }
                .ifEmpty { iframe.attr("title").trim() }
            val fileTypeHint = iframe.attr("filetype").trim()
                .ifEmpty { iframe.attr("data-filetype").trim() }
                .ifEmpty { iframe.attr("type").trim() }
                .ifEmpty { null }
            val sizeText = iframe.attr("filesize").trim()
                .ifEmpty { iframe.attr("data-size").trim() }
                .ifEmpty { null }
            addAttachment(
                nameRaw = filename,
                urlRaw = buildPreviewUrl(oid),
                objectId = oid,
                sizeText = sizeText,
                fileTypeHint = fileTypeHint
            )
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

    private fun inferAttachmentFileType(
        fileName: String,
        mimeType: String?,
        fileTypeHint: String?
    ): AttachmentFileType {
        val fromName = AttachmentFileType.fromFileNameOrMime(fileName, mimeType)
        if (fromName != AttachmentFileType.OTHER) return fromName
        val hint = fileTypeHint?.trim()?.trimStart('.')?.lowercase().orEmpty()
        if (hint.isEmpty()) return AttachmentFileType.OTHER
        return AttachmentFileType.fromFileNameOrMime("file.$hint", hint)
    }

    private fun isLikelyAttachmentLink(href: String, name: String): Boolean {
        val lowerHref = href.lowercase()
        if (lowerHref.contains("dohomeworknew") || lowerHref.contains("task-work") || lowerHref.contains("exam/test")) {
            return false
        }
        // Strictly reject page chrome / decorative image assets from being mistaken for homework attachments
        if (IRRELEVANT_URL_PATH_TOKENS.any { lowerHref.contains(it) }) {
            return false
        }
        val pathOnly = lowerHref.substringBefore('?').substringBefore('#')
        val isImageExt = pathOnly.endsWith(".png") || pathOnly.endsWith(".jpg") ||
            pathOnly.endsWith(".jpeg") || pathOnly.endsWith(".gif") || pathOnly.endsWith(".webp")
        if (isImageExt && !lowerHref.contains("objectid=") && !lowerHref.contains("download")) {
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
     * Converts HTML nodes to readable structured text with ZERO raw tags while preserving:
     * - Intentional line breaks (`<br>`, `<p>`, `<div>`, `<li>`)
     * - Math formulas (`<script type="math/tex">`, `data-latex`, `<sup>`, `<sub>`)
     * - Structured tables (`<table>`, `<tr>`, `<th>`, `<td>` formatted with ` | `)
     * - Skipping hidden nodes (`display:none`, `visibility:hidden`, `hidden`).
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
                    val style = node.attr("style").lowercase().replace(" ", "")
                    if (node.hasAttr("hidden") ||
                        node.attr("aria-hidden").equals("true", ignoreCase = true) ||
                        style.contains("display:none") ||
                        style.contains("visibility:hidden")
                    ) {
                        return
                    }
                    if (tag == "script") {
                        // Preserve MathJax TeX script blocks while discarding JS
                        val scriptType = node.attr("type").lowercase()
                        if (scriptType.contains("math/tex") || scriptType.contains("math/asciimath")) {
                            val tex = node.data().trim()
                            if (tex.isNotEmpty()) sb.append(' ').append(tex).append(' ')
                        }
                        return
                    }
                    if (tag in setOf("style", "noscript")) return
                    if (tag == "img") {
                        // Preserve inline formula LaTeX/alt text when present on formula images
                        val latex = node.attr("data-latex").trim()
                            .ifEmpty {
                                val cls = node.className().lowercase()
                                if (cls.contains("formula") || cls.contains("latex") || cls.contains("math")) {
                                    node.attr("alt").trim()
                                } else {
                                    ""
                                }
                            }
                        if (latex.isNotEmpty()) {
                            sb.append(' ').append(latex).append(' ')
                        }
                        return
                    }
                    when (tag) {
                        "br" -> sb.append('\n')
                        "table" -> {
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                            for (row in node.select("tr")) {
                                val cells = row.select("> th, > td").map { cell ->
                                    val cellSb = StringBuilder()
                                    cell.childNodes().forEach { child ->
                                        val piece = if (child is Element) cleanFormattedText(child) else (child as? TextNode)?.text().orEmpty()
                                        if (piece.isNotBlank()) {
                                            if (cellSb.isNotEmpty()) cellSb.append(' ')
                                            cellSb.append(piece.trim())
                                        }
                                    }
                                    cellSb.toString().replace('\n', ' ').trim()
                                }.filter { it.isNotEmpty() }
                                if (cells.isNotEmpty()) {
                                    sb.append(cells.joinToString(" | ")).append('\n')
                                }
                            }
                        }
                        "p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6" -> {
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                            node.childNodes().forEach(::walk)
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        }
                        "sup" -> {
                            val inner = node.text().trim()
                            if (inner.isNotEmpty()) {
                                if (inner.length == 1) sb.append('^').append(inner)
                                else sb.append("^{").append(inner).append('}')
                            }
                        }
                        "sub" -> {
                            val inner = node.text().trim()
                            if (inner.isNotEmpty()) {
                                if (inner.length == 1) sb.append('_').append(inner)
                                else sb.append("_{").append(inner).append('}')
                            }
                        }
                        "td", "th" -> {
                            node.childNodes().forEach(::walk)
                            sb.append(" | ")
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
