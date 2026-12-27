package com.zhixu.app.data.schedule

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.feature.schedule.model.CourseItem
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import kotlin.math.abs

/**
 * Origin of a course's resolved subject classification so the UI can distinguish
 * academic-system metadata, user manual overrides, and automatic inference.
 */
enum class SubjectCategorySource(val label: String) {
    MANUAL_OVERRIDE("手动指定"),
    REMOTE_METADATA("教务数据"),
    AUTO_INFERRED("自动归类")
}

@Immutable
data class ResolvedCourseSubject(
    val category: String,
    val source: SubjectCategorySource,
    val rawRemoteHint: String? = null
)

/**
 * Automatic & deterministic course subject classifier shared by online schedule parsers,
 * local persistence, course cards, subject filter bars, background scope resolution, and
 * the desktop widget.
 *
 * Priority rules:
 * 1. User manual override persisted in `course_subject_categories` (`isManualOverride == 1`).
 * 2. Explicit subject / teaching-category metadata carried by the academic system API
 *    (top-level keys, nested `course`/`subject`/`extra` objects, stringified JSON `extend`,
 *    preserved `extraRawJson`, or structured remark lines such as `科目：xxx`).
 * 3. Enhanced academic subject classification from normalized course title, course number
 *    prefix, tags, and remarks.
 * 4. Safe fallback to [Subject.OTHER] ("其他").
 */
object CourseSubjectClassifier {

    val standardCategories: List<String> = Subject.entries.map { it.label }

    /**
     * Ordered academic-system subject/category JSON keys covering Campus Portal, Chaoxing,
     * Zhengfang, Jinzhi, Qingguo, and Shuwei schemas.
     */
    private val remoteSubjectKeys = listOf(
        "subjectName", "SubjectName", "subject", "Subject", "subjectTitle", "courseSubject",
        "xkmc", "xk", "kmmc", "km",
        "courseCategoryName", "courseCategory", "CourseCategory", "kclbmc", "kclb",
        "disciplineName", "discipline", "Discipline",
        "teachCategory", "catalogName", "courseGroupName",
        "courseTypeName", "courseType", "CourseType",
        "courseNatureName", "courseNature", "kcxzmc", "kcxz",
        "departmentName", "DepartmentName", "kkxymc", "kkxy",
        "collegeName", "academyName", "facultyName"
    )

    private val nestedContainerKeys = listOf(
        "extend", "Extend", "extra", "Extra", "course", "Course",
        "subjectInfo", "SubjectInfo", "detail", "Detail", "meta", "Meta"
    )

    private val remarkSubjectRegex = Regex(
        """(?:^|[\n\r;；|｜])\s*(?:所属科目|课程科目|科目|所属学科|学科|课程类别|课程分类|课程性质|开课学院|开课单位)\s*[:：]\s*([^\n\r;；|｜]{1,24})"""
    )

    /**
     * Strictly non-subject event/placeholder labels that must NEVER be mistaken for a subject.
     * Note: real academic-system categories like "专业必修", "通识选修", "法学", "线性代数" are
     * intentionally NOT discarded here.
     */
    private val genericNonSubjectValues = setOf(
        "课程", "课务类", "考务类", "其他事件", "事件", "日程", "正常", "默认",
        "必修", "选修", "限选", "任选", "公选", "专选", "专必", "通识",
        "理论", "理论课", "实验", "实验课", "实践", "实践课", "考查", "考试",
        "无", "暂无", "未知", "其他", "null", "none", "course", "normal", "default"
    )

    private val shortBadgeMap: Map<String, String> = mapOf(
        Subject.MATH.label to "数学",
        Subject.CS.label to "计科",
        Subject.EE.label to "电信",
        Subject.PHYSICS.label to "物理",
        Subject.CHEM.label to "化材",
        Subject.BIO.label to "生医",
        Subject.MECH.label to "机电",
        Subject.ENGLISH.label to "外语",
        Subject.POLITICS.label to "思政",
        Subject.ECON.label to "经管",
        Subject.ART.label to "人文",
        Subject.PE.label to "体育",
        Subject.CAREER.label to "实践",
        Subject.OTHER.label to "其他"
    )

    private val exactAliasToSubject: Map<String, Subject> = mapOf(
        "数学类" to Subject.MATH,
        "理学-数学" to Subject.MATH,
        "计算机科学" to Subject.CS,
        "计算机类" to Subject.CS,
        "计算机科学与技术" to Subject.CS,
        "软件工程" to Subject.CS,
        "电子信息" to Subject.EE,
        "电子信息类" to Subject.EE,
        "电气工程" to Subject.EE,
        "物理学" to Subject.PHYSICS,
        "物理类" to Subject.PHYSICS,
        "化学" to Subject.CHEM,
        "化学类" to Subject.CHEM,
        "材料类" to Subject.CHEM,
        "生物科学" to Subject.BIO,
        "医学" to Subject.BIO,
        "机械类" to Subject.MECH,
        "土木工程" to Subject.MECH,
        "外国语" to Subject.ENGLISH,
        "大学外语" to Subject.ENGLISH,
        "英语" to Subject.ENGLISH,
        "思政" to Subject.POLITICS,
        "思想政治" to Subject.POLITICS,
        "经济学" to Subject.ECON,
        "管理学" to Subject.ECON,
        "法学" to Subject.ECON,
        "艺术学" to Subject.ART,
        "文学" to Subject.ART,
        "体育学" to Subject.PE,
        "大学体育" to Subject.PE
    )

    private val extraKeywordRules: List<Pair<Subject, List<String>>> = listOf(
        Subject.MATH to listOf("微积分", "线代", "高数", "数分", "数学分析", "高等代数", "解析几何", "复变函数", "数理方程", "离散数学", "概率论", "计算方法", "数理统计"),
        Subject.CS to listOf("面向对象", "编译原理", "计网", "计算机网络", "计组", "软件工程", "linux", "android", "ios", "rust", "golang", "kotlin", "sql", "单片机原理", "数据结构", "数据库", "人工智能", "机器学习", "java", "python", "c++", "c语言"),
        Subject.EE to listOf("模电", "数电", "电路分析", "信号与系统", "数字信号", "通信原理", "微机原理", "自动控制", "电力电子", "电磁场", "模拟电子", "数字电子", "嵌入式", "单片机"),
        Subject.PHYSICS to listOf("大学物理", "大物", "理论力学", "材料力学", "工程力学", "电动力学", "热力学", "光学实验", "物理实验"),
        Subject.CHEM to listOf("无机化学", "有机化学", "分析化学", "物理化学", "化工原理", "材料科学", "高分子"),
        Subject.BIO to listOf("分子生物", "细胞生物", "生物化学", "微生物", "遗传学", "药理学", "解剖学", "生理学"),
        Subject.MECH to listOf("工程图学", "画法几何", "机械设计", "机械原理", "金工实习", "工程训练", "热工", "传热", "液压", "工程制图", "机电"),
        Subject.ENGLISH to listOf("大学英语", "大英", "视听说", "读写译", "学术英语", "综合英语", "二外", "日语", "德语", "法语", "俄语", "韩语"),
        Subject.POLITICS to listOf("毛中特", "习思想", "习概", "马原", "思修", "史纲", "形势与政策", "中国近现代史", "马克思主义", "军事理论", "军训", "国家安全", "习近平新时代"),
        Subject.ECON to listOf("微观经济", "宏观经济", "管理学", "会计学", "财务管理", "金融学", "市场营销", "商法", "民法", "刑法", "宪法", "经济法"),
        Subject.ART to listOf("大学语文", "欣赏", "鉴赏", "戏剧", "舞蹈", "摄影", "平面设计", "工业设计", "美学", "心理学", "社会学", "伦理学"),
        Subject.PE to listOf("大学体育", "形体", "体测", "健身", "散打", "跆拳道", "定向越野", "健美操", "拉丁舞", "轮滑", "羽毛球", "篮球", "足球", "乒乓球", "游泳"),
        Subject.CAREER to listOf("职业规划", "创新创业", "大学生涯", "劳动教育", "毕业设计", "毕业论文", "课程设计", "认识实习", "生产实习", "金工实训")
    )

    private val courseNoPrefixRules: List<Pair<Regex, Subject>> = listOf(
        Regex("^(math|ma|calc)", RegexOption.IGNORE_CASE) to Subject.MATH,
        Regex("^(cs|comp|se|soft|ai|ds|it)", RegexOption.IGNORE_CASE) to Subject.CS,
        Regex("^(ee|ece|el|auto|comm)", RegexOption.IGNORE_CASE) to Subject.EE,
        Regex("^(phys|phy)", RegexOption.IGNORE_CASE) to Subject.PHYSICS,
        Regex("^(chem|ch|mat)", RegexOption.IGNORE_CASE) to Subject.CHEM,
        Regex("^(bio|med|pharm)", RegexOption.IGNORE_CASE) to Subject.BIO,
        Regex("^(me|mech|ce|civil|arch|aero)", RegexOption.IGNORE_CASE) to Subject.MECH,
        Regex("^(eng|en|fl|jp|fr|de)", RegexOption.IGNORE_CASE) to Subject.ENGLISH,
        Regex("^(pol|marx|ide|mil)", RegexOption.IGNORE_CASE) to Subject.POLITICS,
        Regex("^(econ|ec|fin|acc|mgt|bus|law)", RegexOption.IGNORE_CASE) to Subject.ECON,
        Regex("^(art|mus|hum|lit|his|phil|des)", RegexOption.IGNORE_CASE) to Subject.ART,
        Regex("^(pe|sport|fit)", RegexOption.IGNORE_CASE) to Subject.PE
    )

    /**
     * Extracts explicit subject or teaching-category metadata from an online schedule JSON item,
     * scanning:
     * 1. Direct top-level subject/category keys (both strings and nested `{name/title/label}` objects).
     * 2. Nested extension containers (`extend`, `extra`, `course`, `detail`, `meta`) including
     *    JSON-stringified `extend` payloads returned by Chaoxing `getMyLessons`.
     * 3. Structured remark lines inside [notes] (e.g. `科目：线性代数` / `课程类别：专业必修`).
     */
    fun extractRemoteSubjectHint(
        obj: JSONObject,
        notes: String = "",
        excludeSameAsTitle: String? = null
    ): String? {
        val excluded = excludeSameAsTitle?.trim().orEmpty()

        // 1. Direct top-level subject/category keys
        extractFromObjectKeys(obj, excluded)?.let { return it }

        // 2. Nested container objects or stringified JSON extensions (e.g. Chaoxing `extend`)
        for (containerKey in nestedContainerKeys) {
            if (!obj.has(containerKey) || obj.isNull(containerKey)) continue
            val raw = obj.opt(containerKey) ?: continue
            val nestedObj: JSONObject? = when (raw) {
                is JSONObject -> raw
                is String -> parseEmbeddedJsonObject(raw)
                else -> null
            }
            if (nestedObj != null) {
                extractFromObjectKeys(nestedObj, excluded)?.let { return it }
            }
        }

        // 3. Structured remark lines in `text` / `notes`
        extractRemoteSubjectFromNotes(notes)?.let { hint ->
            if (hint.isNotEmpty() && !hint.equals(excluded, ignoreCase = true)) {
                return hint
            }
        }
        return null
    }

    /**
     * Re-inspects an already persisted [CourseItem]'s `extraRawJson`, `notes`, and non-generic
     * `typeName` so previously synced courses immediately benefit from improved subject extraction
     * without requiring a manual re-sync.
     */
    fun extractRemoteSubjectHintFromCourse(course: CourseItem): String? {
        val rawExtra = course.extraRawJson?.trim().orEmpty()
        if (rawExtra.startsWith("{")) {
            val extraObj = parseEmbeddedJsonObject(rawExtra)
            if (extraObj != null) {
                extractRemoteSubjectHint(
                    obj = extraObj,
                    notes = course.notes,
                    excludeSameAsTitle = course.title
                )?.let { return it }
            }
        }
        extractRemoteSubjectFromNotes(course.notes)?.let { return it }
        val rawType = course.typeName.trim()
        if (isMeaningfulSubjectHint(rawType) && !rawType.equals(course.title.trim(), ignoreCase = true)) {
            return rawType
        }
        return null
    }

    fun extractRemoteSubjectFromNotes(notes: String): String? {
        if (notes.isBlank()) return null
        val match = remarkSubjectRegex.find(notes) ?: return null
        val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
        return candidate.takeIf { isMeaningfulSubjectHint(it) }
    }

    private fun extractFromObjectKeys(obj: JSONObject, excludedTitle: String): String? {
        for (key in remoteSubjectKeys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val rawVal = obj.opt(key) ?: continue
            val extracted = when (rawVal) {
                is JSONObject -> firstNonBlankKey(rawVal, "name", "Name", "title", "Title", "label", "Label", "text", "value")
                is String -> rawVal.trim()
                else -> rawVal.toString().trim()
            }.orEmpty()
            if (isMeaningfulSubjectHint(extracted) &&
                (excludedTitle.isEmpty() || !extracted.equals(excludedTitle, ignoreCase = true))
            ) {
                return extracted
            }
        }
        return null
    }

    private fun parseEmbeddedJsonObject(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        return runCatching { JSONTokener(trimmed).nextValue() as? JSONObject }.getOrNull()
    }

    private fun firstNonBlankKey(obj: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.optString(k).trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) return v
        }
        return null
    }

    private fun isMeaningfulSubjectHint(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.US)
        if (lower in genericNonSubjectValues) return false
        if (clean.all { it.isDigit() || it == '-' || it == '_' || it == '.' || it == '/' }) return false
        return true
    }

    /**
     * Normalizes an explicit subject label from an academic system:
     * - Exact matches or known aliases of canonical [Subject] names map to the clean standard label.
     * - Other explicit academic-system labels (e.g. "软件工程", "专业核心课", "马克思主义理论",
     *   "信息工程") are PRESERVED cleanly (1..16 chars) instead of being discarded or flattened
     *   into "其他".
     */
    fun normalizeSubjectLabel(raw: String?): String {
        val clean = raw?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.trim('【', '】', '[', ']', '(', ')', '（', '）')
            ?.trim()
            .orEmpty()
        if (!isMeaningfulSubjectHint(clean)) return ""

        // 1. Exact canonical Subject label or code match
        Subject.entries.firstOrNull {
            it.label.equals(clean, ignoreCase = true) || it.code.equals(clean, ignoreCase = true)
        }?.let { return it.label }

        // 2. Exact known alias match (e.g., "计算机科学" -> "计算机", "大学体育" -> "体育")
        exactAliasToSubject.entries.firstOrNull {
            it.key.equals(clean, ignoreCase = true)
        }?.let { return it.value.label }

        // 3. Department/college suffix cleanup: if a school returns "数学与统计学院", strip suffix
        //    and map if clearly one of our academic disciplines; otherwise keep concise cleaned name!
        val hadOrgSuffix = clean.endsWith("学院") || clean.endsWith("学部") || clean.endsWith("教学部")
        val concise = clean
            .removeSuffix("学院")
            .removeSuffix("学部")
            .removeSuffix("教学部")
            .trim()
        if (!isMeaningfulSubjectHint(concise)) return ""

        if (hadOrgSuffix) {
            val mappedOrg = classifyTextToSubject(concise)
            if (mappedOrg != Subject.OTHER) return mappedOrg.label
        }

        // Preserve explicit academic-system subject/category names cleanly up to 16 chars
        return if (concise.length <= 16) concise else concise.take(16).trim()
    }

    /**
     * Maps any subject text into one of the 14 canonical [Subject] enum values (used by homework
     * classification and fallback inference when no explicit remote subject label is provided).
     */
    fun classifyTextToSubject(text: String): Subject {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Subject.OTHER
        val primary = SubjectClassifier.classify(trimmed)
        if (primary != Subject.OTHER) return primary
        val lower = trimmed.lowercase(Locale.US)
        for ((subject, keywords) in extraKeywordRules) {
            if (keywords.any { lower.contains(it) }) return subject
        }
        return Subject.OTHER
    }

    /**
     * Classifies a course and returns both the category and its provenance ([SubjectCategorySource]).
     */
    fun classifyCourseDetailed(
        title: String,
        explicitRemoteSubject: String? = null,
        courseNo: String = "",
        tag: String = "",
        notes: String = ""
    ): ResolvedCourseSubject {
        val explicitNorm = normalizeSubjectLabel(explicitRemoteSubject)
        if (explicitNorm.isNotEmpty()) {
            return ResolvedCourseSubject(
                category = explicitNorm,
                source = SubjectCategorySource.REMOTE_METADATA,
                rawRemoteHint = explicitRemoteSubject?.trim()
            )
        }

        val cleanedTitle = stripCourseTitleNoise(title)
        val byTitle = classifyTextToSubject(cleanedTitle).takeIf { it != Subject.OTHER }
            ?: classifyTextToSubject(title)
        if (byTitle != Subject.OTHER) {
            return ResolvedCourseSubject(byTitle.label, SubjectCategorySource.AUTO_INFERRED)
        }

        val cleanNo = courseNo.trim()
        if (cleanNo.isNotEmpty()) {
            for ((regex, subject) in courseNoPrefixRules) {
                if (regex.containsMatchIn(cleanNo)) {
                    return ResolvedCourseSubject(subject.label, SubjectCategorySource.AUTO_INFERRED)
                }
            }
        }

        val byTag = classifyTextToSubject(tag)
        if (byTag != Subject.OTHER) {
            return ResolvedCourseSubject(byTag.label, SubjectCategorySource.AUTO_INFERRED)
        }

        val byNotes = classifyTextToSubject(notes)
        if (byNotes != Subject.OTHER) {
            return ResolvedCourseSubject(byNotes.label, SubjectCategorySource.AUTO_INFERRED)
        }

        return ResolvedCourseSubject(Subject.OTHER.label, SubjectCategorySource.AUTO_INFERRED)
    }

    /**
     * Classifies a course into a stable subject category string.
     * Prioritizes explicit online subject metadata, then falls back to title / courseNo / tag / notes.
     */
    fun classifyCourse(
        title: String,
        explicitRemoteSubject: String? = null,
        courseNo: String = "",
        tag: String = "",
        notes: String = ""
    ): String = classifyCourseDetailed(
        title = title,
        explicitRemoteSubject = explicitRemoteSubject,
        courseNo = courseNo,
        tag = tag,
        notes = notes
    ).category

    /**
     * Resolves the authoritative [ResolvedCourseSubject] for [course], honoring:
     * 1. Manual persisted override (`groupKey in manualOverrideKeys`).
     * 2. Explicit remote subject metadata extracted from `extraRawJson` / `notes` / `typeName`.
     * 3. Non-manual persisted mapping or explicit [CourseItem.subjectCategory].
     * 4. Deterministic automatic classification via [classifyCourseDetailed].
     */
    fun resolveDetailed(
        course: CourseItem,
        persistedOverrides: Map<String, String> = emptyMap(),
        manualOverrideKeys: Set<String> = emptySet()
    ): ResolvedCourseSubject {
        val gk = CourseBackgroundIdentity.groupKey(course)
        val persistedVal = persistedOverrides[gk]?.trim().orEmpty()
        val remoteHint = extractRemoteSubjectHintFromCourse(course)

        if (persistedVal.isNotEmpty() && gk in manualOverrideKeys) {
            return ResolvedCourseSubject(
                category = persistedVal,
                source = SubjectCategorySource.MANUAL_OVERRIDE,
                rawRemoteHint = remoteHint
            )
        }

        if (!remoteHint.isNullOrBlank()) {
            val normalizedRemote = normalizeSubjectLabel(remoteHint)
            if (normalizedRemote.isNotEmpty()) {
                return ResolvedCourseSubject(
                    category = normalizedRemote,
                    source = SubjectCategorySource.REMOTE_METADATA,
                    rawRemoteHint = remoteHint
                )
            }
        }

        if (persistedVal.isNotEmpty()) {
            val src = if (manualOverrideKeys.isEmpty()) {
                // Backward-compatible caller didn't pass manual keys
                SubjectCategorySource.AUTO_INFERRED
            } else {
                SubjectCategorySource.AUTO_INFERRED
            }
            return ResolvedCourseSubject(
                category = persistedVal,
                source = src,
                rawRemoteHint = null
            )
        }

        val onItem = course.subjectCategory.trim()
        if (onItem.isNotEmpty()) {
            return ResolvedCourseSubject(
                category = onItem,
                source = SubjectCategorySource.AUTO_INFERRED,
                rawRemoteHint = null
            )
        }

        return classifyCourseDetailed(
            title = course.title,
            explicitRemoteSubject = null,
            courseNo = course.courseNo,
            tag = course.tag,
            notes = course.notes
        )
    }

    /**
     * Resolves the authoritative subject category string for [course].
     */
    fun resolveCategory(
        course: CourseItem,
        persistedOverrides: Map<String, String> = emptyMap(),
        manualOverrideKeys: Set<String> = emptySet()
    ): String {
        val gk = CourseBackgroundIdentity.groupKey(course)
        if (persistedOverrides.isNotEmpty()) {
            val persisted = persistedOverrides[gk]?.trim().orEmpty()
            if (persisted.isNotEmpty() && (manualOverrideKeys.isEmpty() || gk in manualOverrideKeys)) {
                return persisted
            }
        }
        return resolveDetailed(course, persistedOverrides, manualOverrideKeys).category
    }

    /**
     * Returns a clean, never-awkwardly-truncated badge label for compact weekly calendar cells.
     * Example: "计算机" -> "计科" (never "计算"), "电子电气" -> "电信".
     */
    fun shortBadgeLabel(category: String, wide: Boolean = false): String {
        val clean = category.trim()
        if (clean.isEmpty()) return ""
        if (wide) {
            return if (clean.length <= 4) clean else shortBadgeMap[clean] ?: clean.take(4)
        }
        shortBadgeMap[clean]?.let { return it }
        return if (clean.length <= 3) clean else clean.take(2)
    }

    /**
     * Curated semantic accent color per subject (light & dark tuned) for filter chips and badges.
     */
    fun accentColorFor(category: String, isDark: Boolean): Color {
        val clean = category.trim()
        return when (clean) {
            Subject.MATH.label -> if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
            Subject.CS.label -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
            Subject.EE.label -> if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
            Subject.PHYSICS.label -> if (isDark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
            Subject.CHEM.label -> if (isDark) Color(0xFF2DD4BF) else Color(0xFF0D9488)
            Subject.BIO.label -> if (isDark) Color(0xFF4ADE80) else Color(0xFF16A34A)
            Subject.MECH.label -> if (isDark) Color(0xFFFB923C) else Color(0xFFEA580C)
            Subject.ENGLISH.label -> if (isDark) Color(0xFFF472B6) else Color(0xFFDB2777)
            Subject.POLITICS.label -> if (isDark) Color(0xFFF87171) else Color(0xFFDC2626)
            Subject.ECON.label -> if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
            Subject.ART.label -> if (isDark) Color(0xFFE879F9) else Color(0xFFC026D3)
            Subject.PE.label -> if (isDark) Color(0xFF34D399) else Color(0xFF059669)
            Subject.CAREER.label -> if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)
            Subject.OTHER.label -> if (isDark) Color(0xFF9CA3AF) else Color(0xFF6B7280)
            else -> {
                val customPalette = if (isDark) {
                    listOf(
                        Color(0xFF60A5FA), Color(0xFF34D399), Color(0xFFFBBF24),
                        Color(0xFFA78BFA), Color(0xFFF472B6), Color(0xFF2DD4BF), Color(0xFFFB923C)
                    )
                } else {
                    listOf(
                        Color(0xFF2563EB), Color(0xFF059669), Color(0xFFD97706),
                        Color(0xFF7C3AED), Color(0xFFDB2777), Color(0xFF0D9488), Color(0xFFEA580C)
                    )
                }
                customPalette[abs(clean.hashCode()) % customPalette.size]
            }
        }
    }

    /**
     * Summarizes distinct subject categories present in [courses], sorted by descending course count
     * with "其他" always ordered last.
     */
    fun summarizeSubjects(
        courses: List<CourseItem>,
        persistedOverrides: Map<String, String> = emptyMap(),
        manualOverrideKeys: Set<String> = emptySet()
    ): List<Pair<String, Int>> {
        if (courses.isEmpty()) return emptyList()
        val counts = LinkedHashMap<String, Int>()
        for (course in courses) {
            val cat = resolveCategory(course, persistedOverrides, manualOverrideKeys)
            counts[cat] = (counts[cat] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(
                compareBy<Map.Entry<String, Int>> { it.key == Subject.OTHER.label }
                    .thenByDescending { it.value }
                    .thenBy { it.key }
            )
            .map { it.key to it.value }
    }

    private fun stripCourseTitleNoise(title: String): String {
        return title.trim()
            .replace(Regex("""[\(（\[【][^\)）\]】]{1,10}[\)）\]】]"""), "")
            .replace(Regex("""\b[IⅠⅡⅢⅣA-D1-4]+\b"""), "")
            .trim()
    }
}
