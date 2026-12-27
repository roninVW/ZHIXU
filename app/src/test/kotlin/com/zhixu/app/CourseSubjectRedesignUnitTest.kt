package com.zhixu.app

import com.zhixu.app.data.schedule.ChaoxingLessonParser
import com.zhixu.app.data.schedule.ChaoxingWeekParseOutcome
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.SubjectCategorySource
import com.zhixu.app.data.schedule.YearMonth
import com.zhixu.app.data.schedule.ZxEventParser
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseSubjectRedesignUnitTest {

    @Test
    fun extractRemoteSubjectHint_supportsAcademicKeysNestedObjectsStringifiedExtendAndRemarks() {
        // 1. Generic placeholders are ignored
        val generic = JSONObject("""{"typeName":"课务类","courseType":"课程"}""")
        assertNull(CourseSubjectClassifier.extractRemoteSubjectHint(generic))

        // 2. Domestic academic-system keys (e.g., kclbmc / xkmc / subjectName)
        val zhengfangStyle = JSONObject("""{"kclbmc":"专业核心课","title":"数字图像处理"}""")
        assertEquals("专业核心课", CourseSubjectClassifier.extractRemoteSubjectHint(zhengfangStyle))

        // 3. Nested object inside `subject` / `course`
        val nested = JSONObject("""{"course":{"courseCategoryName":"通识拓展"}}""")
        assertEquals("通识拓展", CourseSubjectClassifier.extractRemoteSubjectHint(nested))

        // 4. Chaoxing `extend` stringified JSON carrying subject metadata
        val chaoxingExtend = JSONObject("""{"name":"专题研讨","extend":"{\"subjectName\":\"人工智能导论\"}"}""")
        assertEquals("人工智能导论", CourseSubjectClassifier.extractRemoteSubjectHint(chaoxingExtend))

        // 5. Campus portal multi-line remark structured subject extraction
        val remarkHint = CourseSubjectClassifier.extractRemoteSubjectHint(
            obj = JSONObject("""{"title":"实验课"}"""),
            notes = "第10周实验\n所属科目：数字图像处理\n请提前到场"
        )
        assertEquals("数字图像处理", remarkHint)
    }

    @Test
    fun parsers_preserveExplicitAcademicSubjectsWithoutFlatteningToOther() {
        val timeConfig = ScheduleTimeConfigState()

        // Campus Portal GetMyEvents with explicit `subject` alongside `title`
        val portalJson = """
            [
              {
                "eventId": "ev-subj-1",
                "title": "实验专题课",
                "subject": "数字图像处理",
                "location": "实验楼 201",
                "typeName": "课务类",
                "startDate": "2026-12-07",
                "endDate": "2026-12-07",
                "startTime": "08:00",
                "endTime": "09:40",
                "allDay": false
              },
              {
                "eventId": "ev-subj-2",
                "title": "形势讲座",
                "text": "第14周\n课程类别：创新实践",
                "location": "报告厅",
                "typeName": "课务类",
                "startDate": "2026-12-08",
                "endDate": "2026-12-08",
                "startTime": "14:00",
                "endTime": "15:40",
                "allDay": false
              }
            ]
        """.trimIndent()

        val portalCourses = ZxEventParser.parseMonthPayloadsWithSource(
            monthPayloads = listOf(YearMonth(2026, 12) to portalJson),
            timeConfig = timeConfig
        ).getOrThrow()

        assertEquals(2, portalCourses.size)
        val c1 = portalCourses.first { it.remoteId == "ev-subj-1" }
        assertEquals("实验专题课", c1.title)
        assertEquals("数字图像处理", c1.subjectCategory)

        val c2 = portalCourses.first { it.remoteId == "ev-subj-2" }
        assertEquals("创新实践", c2.subjectCategory)

        // Chaoxing getMyLessons with stringified JSON `extend` carrying subjectName
        val cxJson = """
            {
              "result": 1,
              "data": {
                "sysTime": 1796000000000,
                "curriculum": {
                  "maxWeek": 16,
                  "lessonTimeConfigArray": ["", "08:00-08:45", "08:55-09:40"]
                },
                "lessonArray": [
                  {
                    "lessonId": "L99",
                    "name": "综合研讨",
                    "teacherName": "陈教授",
                    "location": "A201",
                    "courseNo": "GEN101",
                    "beginNumber": 1,
                    "length": 2,
                    "dayOfWeek": 2,
                    "wholeDay": "2026-12-08",
                    "weeks": "1-16",
                    "extend": "{\"xkmc\":\"交叉学科\"}"
                  }
                ]
              }
            }
        """.trimIndent()

        val cxOutcome = ChaoxingLessonParser.parseWeekResponse(cxJson, 14, timeConfig)
        assertTrue(cxOutcome is ChaoxingWeekParseOutcome.Success)
        val cxLesson = (cxOutcome as ChaoxingWeekParseOutcome.Success).lessons.single()
        assertEquals("交叉学科", cxLesson.subjectCategory)

        // Existing persisted course re-extracts remote subject cleanly from extraRawJson
        val detailed = CourseSubjectClassifier.resolveDetailed(cxLesson)
        assertEquals("交叉学科", detailed.category)
        assertEquals(SubjectCategorySource.REMOTE_METADATA, detailed.source)
    }

    @Test
    fun resolveDetailed_respectsManualPriorityAndShortBadgeAvoidsBrokenTruncation() {
        val course = CourseItem(
            id = "c-cs",
            title = "操作系统原理",
            location = "A101",
            teacher = "王老师",
            dayOfWeek = 1,
            startMinute = 480,
            endMinute = 580,
            extraRawJson = """{"kclbmc":"专业核心课"}"""
        )
        val gk = CourseBackgroundIdentity.groupKey(course)

        // Without manual override -> REMOTE_METADATA wins over auto-inferred "计算机"
        val remote = CourseSubjectClassifier.resolveDetailed(course)
        assertEquals("专业核心课", remote.category)
        assertEquals(SubjectCategorySource.REMOTE_METADATA, remote.source)

        // With manual override -> MANUAL_OVERRIDE wins strictly
        val manual = CourseSubjectClassifier.resolveDetailed(
            course = course,
            persistedOverrides = mapOf(gk to "核心专业"),
            manualOverrideKeys = setOf(gk)
        )
        assertEquals("核心专业", manual.category)
        assertEquals(SubjectCategorySource.MANUAL_OVERRIDE, manual.source)

        // Short badges never produce broken truncations like "计算"
        assertEquals("计科", CourseSubjectClassifier.shortBadgeLabel("计算机", wide = false))
        assertEquals("电信", CourseSubjectClassifier.shortBadgeLabel("电子电气", wide = false))
        assertEquals("思政", CourseSubjectClassifier.shortBadgeLabel("思政通识", wide = false))
        assertEquals("计算机", CourseSubjectClassifier.shortBadgeLabel("计算机", wide = true))

        // Subject summary orders descending by count with "其他" always last
        val other = course.copy(id = "c-other", title = "未知神秘课", extraRawJson = null)
        val math1 = course.copy(id = "c-m1", title = "高等数学", extraRawJson = null)
        val math2 = course.copy(id = "c-m2", title = "线性代数", extraRawJson = null)
        val summary = CourseSubjectClassifier.summarizeSubjects(listOf(other, math1, math2))
        assertEquals(listOf("数学" to 2, "其他" to 1), summary)
    }
}
