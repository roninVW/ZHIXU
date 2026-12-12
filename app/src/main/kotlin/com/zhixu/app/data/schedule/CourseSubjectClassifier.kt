package com.zhixu.app.data.schedule

import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.feature.schedule.model.CourseItem
import org.json.JSONObject
import java.util.Locale

/**
 * Automatic & deterministic course subject classifier shared by online schedule parsers,
 * local persistence, course cards, background scope resolution, and the desktop widget.
 *
 * Priority rules:
 * 1. Explicit subject / teaching-category metadata present in online curriculum data.
 * 2. Academic subject classification using course title, course number prefix, and keywords.
 * 3. Safe fallback to [Subject.OTHER] ("其他").
 */
object CourseSubjectClassifier {

    val standardCategories: List<String> = Subject.entries.map { it.label }

    private val remoteSubjectKeys = listOf(
        "subjectName", "subject", "Subject", "SubjectName",
        "courseSubject", "courseCategoryName", "courseCategory", "CourseCategory",
        "disciplineName", "discipline", "Discipline",
        "teachCategory", "courseTypeName", "courseType", "CourseType",
        "departmentName", "collegeName", "academyName", "facultyName"
    )

    private val genericNonSubjectValues = setOf(
        "课程", "课务类", "考务类", "其他事件", "事件",
        "必修", "选修", "限选", "任选", "公选", "专选", "专必", "通识",
        "理论", "理论课", "实验", "实验课", "实践", "实践课",
        "考查", "考试", "正常", "默认", "无", "null", "none", "course"
    )

    private val extraKeywordRules: List<Pair<Subject, List<String>>> = listOf(
        Subject.MATH to listOf("微积分", "线代", "高数", "数分", "数学分析", "高等代数", "解析几何", "复变函数", "数理方程", "离散数学", "概率论"),
        Subject.CS to listOf("面向对象", "编译原理", "计网", "计算机网络", "计组", "软件工程", "linux", "android", "ios", "rust", "golang", "kotlin", "sql", "单片机原理"),
        Subject.EE to listOf("模电", "数电", "电路分析", "信号与系统", "数字信号", "通信原理", "微机原理", "自动控制", "电力电子", "电磁场"),
        Subject.PHYSICS to listOf("大学物理", "大物", "理论力学", "材料力学", "工程力学", "电动力学", "热力学", "光学实验"),
        Subject.CHEM to listOf("无机化学", "有机化学", "分析化学", "物理化学", "化工原理", "材料科学"),
        Subject.BIO to listOf("分子生物", "细胞生物", "生物化学", "微生物", "遗传学", "药理学", "解剖学", "生理学"),
        Subject.MECH to listOf("工程图学", "画法几何", "机械设计", "机械原理", "金工实习", "工程训练", "热工", "传热", "液压"),
        Subject.ENGLISH to listOf("大学英语", "大英", "视听说", "读写译", "学术英语", "综合英语", "二外", "日语", "德语", "法语"),
        Subject.POLITICS to listOf("毛中特", "习思想", "习概", "马原", "思修", "史纲", "形势与政策", "中国近现代史", "马克思主义", "军事理论", "军训", "国家安全"),
        Subject.ECON to listOf("微观经济", "宏观经济", "管理学", "会计学", "财务管理", "金融学", "市场营销", "商法", "民法", "刑法", "宪法", "经济法"),
        Subject.ART to listOf("大学语文", "欣赏", "鉴赏", "戏剧", "舞蹈", "摄影", "平面设计", "工业设计", "美学", "心理学", "社会学", "伦理学"),
        Subject.PE to listOf("大学体育", "形体", "体测", "健身", "散打", "跆拳道", "定向越野", "健美操", "拉丁舞", "轮滑"),
        Subject.CAREER to listOf("职业规划", "创新创业", "大学生涯", "劳动教育", "毕业设计", "毕业论文", "课程设计", "认识实习", "生产实习")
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
     * skipping generic non-subject placeholders like "课程" / "必修" / "课务类".
     */
    fun extractRemoteSubjectHint(obj: JSONObject): String? {
        for (key in remoteSubjectKeys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val raw = obj.optString(key).trim()
            if (isMeaningfulSubjectHint(raw)) {
                return raw
            }
        }
        return null
    }

    private fun isMeaningfulSubjectHint(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.US)
        if (lower in genericNonSubjectValues) return false
        if (clean.all { it.isDigit() || it == '-' || it == '_' || it == '.' }) return false
        return true
    }

    /**
     * Normalizes an explicit subject label into one of our canonical [Subject] labels whenever a
     * clear academic match exists; otherwise preserves concise explicit discipline labels (e.g. "法学"
     * or custom school department categories) cleaned of excess whitespace.
     */
    fun normalizeSubjectLabel(raw: String?): String {
        val clean = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (!isMeaningfulSubjectHint(clean)) return ""
        Subject.entries.firstOrNull {
            it.label.equals(clean, ignoreCase = true) || it.code.equals(clean, ignoreCase = true)
        }?.let { return it.label }

        val mapped = classifyTextToSubject(clean)
        if (mapped != Subject.OTHER) {
            return mapped.label
        }
        // Keep clean explicit discipline/department names from online systems (strip trailing "学院"/"系"/"类")
        val concise = clean
            .removeSuffix("学院")
            .removeSuffix("学部")
            .removeSuffix("教学部")
            .trim()
        return if (concise.length in 2..10 && !genericNonSubjectValues.contains(concise.lowercase(Locale.US))) {
            concise
        } else {
            ""
        }
    }

    private fun classifyTextToSubject(text: String): Subject {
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
     * Classifies a course into a stable subject category string.
     * Prioritizes explicit online subject metadata, then falls back to title / courseNo / tag / notes.
     */
    fun classifyCourse(
        title: String,
        explicitRemoteSubject: String? = null,
        courseNo: String = "",
        tag: String = "",
        notes: String = ""
    ): String {
        val explicitNorm = normalizeSubjectLabel(explicitRemoteSubject)
        if (explicitNorm.isNotEmpty()) {
            return explicitNorm
        }

        val byTitle = classifyTextToSubject(title)
        if (byTitle != Subject.OTHER) {
            return byTitle.label
        }

        val cleanNo = courseNo.trim()
        if (cleanNo.isNotEmpty()) {
            for ((regex, subject) in courseNoPrefixRules) {
                if (regex.containsMatchIn(cleanNo)) {
                    return subject.label
                }
            }
        }

        val byTag = classifyTextToSubject(tag)
        if (byTag != Subject.OTHER) {
            return byTag.label
        }

        val byNotes = classifyTextToSubject(notes)
        if (byNotes != Subject.OTHER) {
            return byNotes.label
        }

        return Subject.OTHER.label
    }

    /**
     * Resolves the authoritative subject category for [course], honoring:
     * 1. Independent persisted subject mapping ([persistedOverrides] keyed by `groupKey`).
     * 2. Explicit [CourseItem.subjectCategory] saved on the course item.
     * 3. Deterministic automatic classification via [classifyCourse].
     */
    fun resolveCategory(
        course: CourseItem,
        persistedOverrides: Map<String, String> = emptyMap()
    ): String {
        if (persistedOverrides.isNotEmpty()) {
            val gk = CourseBackgroundIdentity.groupKey(course)
            persistedOverrides[gk]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val onItem = course.subjectCategory.trim()
        if (onItem.isNotEmpty()) {
            return onItem
        }
        return classifyCourse(
            title = course.title,
            explicitRemoteSubject = null,
            courseNo = course.courseNo,
            tag = course.tag,
            notes = course.notes
        )
    }
}
