package com.zhixu.app

import com.zhixu.app.data.schedule.ChaoxingTimeConfigParser
import com.zhixu.app.data.schedule.PortalTimeConfigMapper
import com.zhixu.app.feature.schedule.components.TimeInputValidator
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleTimelineLayout
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualSchoolTimeConfigUnitTest {

    private fun portalCourse(
        id: String,
        title: String,
        startH: Int,
        startM: Int,
        endH: Int,
        endM: Int,
        eventType: ScheduleEventType = ScheduleEventType.COURSE
    ): CourseItem = CourseItem(
        id = id,
        title = title,
        location = "明理楼 101",
        teacher = "张老师",
        dayOfWeek = 1,
        startMinute = startH * 60 + startM,
        endMinute = endH * 60 + endM,
        usesCustomTime = true,
        source = CourseSource.SYNCED,
        eventType = eventType,
        typeName = if (eventType == ScheduleEventType.EXAM) "考务类" else "课务类",
        startDate = "2026-12-07",
        endDate = "2026-12-07",
        startTimeRaw = "%02d:%02d".format(startH, startM),
        endTimeRaw = "%02d:%02d".format(endH, endM),
        providerId = ScheduleSchoolSource.CAMPUS_PORTAL.id
    )

    @Test
    fun portalMapper_splits100MinCoursesInto45Plus10Plus45RejectsOutliersAndIgnoresExams() {
        val courses = listOf(
            // Consensus 08:20-10:00 (appears 3x) -> 08:20-09:05 & 09:15-10:00
            portalCourse("c1", "高等数学", 8, 20, 10, 0),
            portalCourse("c2", "线性代数", 8, 20, 10, 0),
            portalCourse("c3", "大学英语", 8, 20, 10, 0),
            // Single overlapping outlier 08:30-10:10 (appears 1x) -> MUST be rejected by consensus!
            portalCourse("c_outlier", "临时调课", 8, 30, 10, 10),
            // Consensus 10:20-12:00 (2x) -> 10:20-11:05 & 11:15-12:00
            portalCourse("c4", "数据结构", 10, 20, 12, 0),
            portalCourse("c5", "计算机组成", 10, 20, 12, 0),
            // Afternoon 14:30-16:10 (2x) -> 14:30-15:15 & 15:25-16:10
            portalCourse("c6", "操作系统", 14, 30, 16, 10),
            portalCourse("c7", "软件工程", 14, 30, 16, 10),
            // Exam events (120 min & 150 min) -> MUST NEVER pollute 课务类 section timetable!
            portalCourse("e1", "高等数学期末考试", 9, 0, 11, 0, ScheduleEventType.EXAM),
            portalCourse("e2", "英语六级考试", 14, 0, 16, 30, ScheduleEventType.EXAM)
        )

        val mapped = PortalTimeConfigMapper.inferFromCourses(courses)
        assertNotNull(mapped)
        val sections = mapped!!.sections
        assertEquals(6, sections.size)

        // Exact 45 + 10 + 45 mapping without hardcoding 08:00!
        assertEquals("08:20", sections[0].formattedStart)
        assertEquals("09:05", sections[0].formattedEnd)
        assertEquals("09:15", sections[1].formattedStart)
        assertEquals("10:00", sections[1].formattedEnd)
        assertEquals("10:20", sections[2].formattedStart)
        assertEquals("11:05", sections[2].formattedEnd)
        assertEquals("11:15", sections[3].formattedStart)
        assertEquals("12:00", sections[3].formattedEnd)
        assertEquals("14:30", sections[4].formattedStart)
        assertEquals("15:15", sections[4].formattedEnd)
        assertEquals("15:25", sections[5].formattedStart)
        assertEquals("16:10", sections[5].formattedEnd)
        assertTrue("Outlier count should track rejected anomaly", mapped.ignoredOutlierCount >= 1)

        // Verify original courses & exams were NOT mutated or split
        val exam1 = courses.first { it.id == "e1" }
        assertEquals(9 * 60, exam1.startMinute)
        assertEquals(11 * 60, exam1.endMinute)
        assertEquals("09:00", exam1.startTimeRaw)
        assertEquals("11:00", exam1.endTimeRaw)
    }

    @Test
    fun examTimelineLayout_scalesProportionallyByTrueStartAndEndTime() {
        val state = ScheduleTimeConfigState()
        val portalCourses = listOf(
            portalCourse("a1", "高数", 8, 20, 10, 0),
            portalCourse("a2", "线代", 10, 20, 12, 0),
            portalCourse("a3", "OS", 14, 30, 16, 10),
            portalCourse("a4", "网络", 16, 30, 18, 10)
        )
        val mapped = PortalTimeConfigMapper.inferFromCourses(portalCourses)!!
        state.applySnapshot(mapped.toSnapshot())

        val timeline = ScheduleTimelineLayout.build(
            sections = state.sections.toList(),
            afternoonBoundaryMinute = state.afternoonBoundaryMinute,
            eveningBoundaryMinute = state.eveningBoundaryMinute
        )

        val h60 = timeline.yForMinute(10 * 60) - timeline.yForMinute(9 * 60)
        val h120 = timeline.yForMinute(11 * 60) - timeline.yForMinute(9 * 60)
        val h180 = timeline.yForMinute(17 * 60 + 30) - timeline.yForMinute(14 * 60 + 30)

        assertTrue("120-min exam must be taller than 60-min exam", h120 > h60)
        assertTrue("180-min exam must be taller than 120-min exam", h180 > h120)
        // Exact start top matches 09:00 (strictly inside Section 1: 08:20..09:05)
        assertTrue(timeline.yForMinute(9 * 60) > timeline.yForMinute(8 * 60 + 20))
        assertTrue(timeline.yForMinute(9 * 60) < timeline.yForMinute(9 * 60 + 5))
    }

    @Test
    fun dualSchoolSnapshots_remainCompletelyIndependentWhenSwitching() {
        val portalSnap = PortalTimeConfigMapper.inferFromCourses(
            listOf(
                portalCourse("p1", "高数", 8, 20, 10, 0),
                portalCourse("p2", "线代", 10, 20, 12, 0)
            )
        )!!.toSnapshot()

        val chaoxingTable = ChaoxingTimeConfigParser.parseTimeArray(
            JSONArray(
                listOf(
                    "",
                    "08:20-09:00", "09:05-09:45", "10:00-10:40", "10:45-11:25", "11:30-12:10",
                    "14:00-14:40", "14:45-15:25", "15:40-16:20", "16:25-17:05", "17:10-17:50",
                    "19:00-19:40", "19:45-20:25", "20:30-21:10"
                )
            )
        )
        val chaoxingSnap = SchoolTimeConfigSnapshot(
            schoolSource = ScheduleSchoolSource.CHAOXING_KB,
            sections = chaoxingTable.slots,
            origin = TimeConfigOrigin.AUTO_MAPPED
        )

        val liveConfig = ScheduleTimeConfigState()
        liveConfig.applySnapshot(portalSnap)
        assertEquals(4, liveConfig.sectionCount)
        assertEquals("09:05", liveConfig.sections[0].formattedEnd)

        liveConfig.applySnapshot(chaoxingSnap)
        assertEquals(13, liveConfig.sectionCount)
        assertEquals("09:00", liveConfig.sections[0].formattedEnd)
        assertEquals("21:10", liveConfig.sections[12].formattedEnd)

        // Switching back to Portal restores its untouched 4-section timetable
        liveConfig.applySnapshot(portalSnap)
        assertEquals(4, liveConfig.sectionCount)
        assertEquals("09:05", liveConfig.sections[0].formattedEnd)
    }

    @Test
    fun timeInputValidator_validatesStrictHHmmRangeAndOrder() {
        assertEquals(8 * 60 + 20, TimeInputValidator.parseClockMinute("08:20"))
        assertEquals("08:05", TimeInputValidator.normalizeIfValid("8:05"))
        assertEquals("09:15", TimeInputValidator.normalizeIfValid("09：15"))
        assertNull(TimeInputValidator.parseClockMinute("24:00"))
        assertNull(TimeInputValidator.parseClockMinute("12:60"))
        assertNull(TimeInputValidator.parseClockMinute("08:"))
        assertNull(TimeInputValidator.parseClockMinute("abcd"))

        val (validPair, validErr) = TimeInputValidator.validateRow("08:20", "09:05")
        assertNull(validErr)
        assertEquals(8 * 60 + 20 to 9 * 60 + 5, validPair)

        val (badOrderPair, badOrderErr) = TimeInputValidator.validateRow("10:00", "09:00")
        assertNull(badOrderPair)
        assertNotNull(badOrderErr)
    }
}
