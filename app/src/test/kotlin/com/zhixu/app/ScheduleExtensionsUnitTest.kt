package com.zhixu.app

import com.zhixu.app.data.homework.CalendarExportEventEntity
import com.zhixu.app.data.homework.ChaoxingCourseEntity
import com.zhixu.app.data.homework.CollectionAttachmentEntity
import com.zhixu.app.data.homework.CollectionPreviewPageEntity
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.HomeworkAttachmentEntity
import com.zhixu.app.data.homework.HomeworkCollectionEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkQuestionEntity
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskEntity
import com.zhixu.app.data.homework.LocalFileEntity
import com.zhixu.app.data.homework.ScheduleWidgetStateEntity
import com.zhixu.app.data.homework.ScheduledCourseAlarmEntity
import com.zhixu.app.data.homework.StatusHistoryEntity
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.TriggeredCourseReminderEntity
import com.zhixu.app.data.schedule.PersistedScheduleBundle
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.data.schedule.calendar.CalendarEventPayload
import com.zhixu.app.data.schedule.calendar.DeviceCalendarInfo
import com.zhixu.app.data.schedule.calendar.SystemCalendarGateway
import com.zhixu.app.data.schedule.calendar.SystemCalendarSyncManager
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggCharacter
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggGenerator
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggSettings
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.SectionSlot
import com.zhixu.app.feature.homework.widget.HomeworkWidgetProvider
import com.zhixu.app.feature.homework.widget.HomeworkWidgetSettings
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.WidgetCourseVisualStatus
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import com.zhixu.app.feature.schedule.widget.WidgetRefreshTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ScheduleExtensionsUnitTest {

    private val testTz = TimeZone.getTimeZone("Asia/Shanghai")

    private fun epochOf(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long {
        return Calendar.getInstance(testTz).apply {
            clear()
            set(y, m - 1, d, h, min, 0)
        }.timeInMillis
    }

    private fun buildSampleBundle(
        source: ScheduleSchoolSource = ScheduleSchoolSource.CHAOXING_KB,
        courses: List<CourseItem>,
        schoolConfigs: Map<ScheduleSchoolSource, SchoolTimeConfigSnapshot> = ScheduleSchoolSource.entries.associateWith {
            SchoolTimeConfigSnapshot.defaultFor(it)
        },
        baseWeek: Int = 1,
        anchoredMondayIso: String = "2026-09-07"
    ): PersistedScheduleBundle = PersistedScheduleBundle(
        courses = courses,
        sections = schoolConfigs[source]?.sections.orEmpty(),
        defaultBreakMinutes = 10,
        afternoonBoundaryMinute = 13 * 60,
        eveningBoundaryMinute = 18 * 60,
        lastSyncTimeMillis = 0L,
        demoCoursesCleared = true,
        syncMonthCount = 5,
        syncMonthCountCustomized = false,
        userTitleColors = emptyMap(),
        autoTitleColors = emptyMap(),
        activeSchoolSource = source,
        baseTeachingWeek = baseWeek,
        baseTeachingWeekAnchoredMondayIso = anchoredMondayIso,
        semesterFirstWeekDateMillis = epochOf(2026, 9, 7, 0, 0),
        semesterMaxWeek = 16,
        schoolTimeConfigs = schoolConfigs
    )

    @Test
    fun occurrenceResolver_respectsDiscontinuousWeeksIndependentTimeConfigsAndWeekRollover() {
        val customSectionsA = listOf(
            SectionSlot(1, 8 * 60, 8 * 60 + 45),
            SectionSlot(2, 8 * 60 + 55, 9 * 60 + 40)
        )
        val customSectionsB = listOf(
            SectionSlot(1, 8 * 60 + 30, 9 * 60 + 15),
            SectionSlot(2, 9 * 60 + 25, 10 * 60 + 10)
        )
        val configs = mapOf(
            ScheduleSchoolSource.CAMPUS_PORTAL to SchoolTimeConfigSnapshot(
                schoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
                sections = customSectionsA,
                defaultBreakMinutes = 10,
                afternoonBoundaryMinute = 13 * 60,
                eveningBoundaryMinute = 18 * 60
            ),
            ScheduleSchoolSource.CHAOXING_KB to SchoolTimeConfigSnapshot(
                schoolSource = ScheduleSchoolSource.CHAOXING_KB,
                sections = customSectionsB,
                defaultBreakMinutes = 10,
                afternoonBoundaryMinute = 13 * 60,
                eveningBoundaryMinute = 18 * 60
            )
        )

        val oddWeeksCourse = CourseItem(
            id = "c_odd",
            title = "离散数学",
            location = "A201",
            teacher = "李老师",
            dayOfWeek = 1,
            startMinute = 8 * 60,
            endMinute = 9 * 60 + 40,
            startSection = 1,
            endSection = 2,
            usesCustomTime = false,
            startWeek = 1,
            endWeek = 6,
            activeWeeks = listOf(1, 3, 5),
            source = CourseSource.MANUAL
        )

        // Source A uses 08:00-09:40; Source B uses 08:30-10:10 independently
        val snapA = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(ScheduleSchoolSource.CAMPUS_PORTAL, listOf(oddWeeksCourse), configs),
            nowMillis = epochOf(2026, 9, 7, 7, 0)
        )
        val snapB = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(ScheduleSchoolSource.CHAOXING_KB, listOf(oddWeeksCourse), configs),
            nowMillis = epochOf(2026, 9, 7, 7, 0)
        )

        val allA = ScheduleOccurrenceResolver.resolveAllSemesterOccurrences(snapA, epochOf(2026, 9, 7, 7, 0), testTz)
        val allB = ScheduleOccurrenceResolver.resolveAllSemesterOccurrences(snapB, epochOf(2026, 9, 7, 7, 0), testTz)

        // Discontinuous activeWeeks [1, 3, 5] -> strictly 3 occurrences, ZERO non-teaching weeks (2, 4, 6)
        assertEquals(3, allA.size)
        assertEquals(listOf(1, 3, 5), allA.map { it.teachingWeek })
        assertEquals(listOf("2026-09-07", "2026-09-21", "2026-10-05"), allA.map { it.day.isoDate })

        assertEquals("08:00-09:40", allA.first().formattedTimeRange)
        assertEquals("08:30-10:10", allB.first().formattedTimeRange)
        assertNotEquals(allA.first().startMillis, allB.first().startMillis)

        // Teaching week automatically advances when moving to Week 2 Monday (2026-09-14)
        val week2Monday = CalendarDayInfo(2026, 9, 14, dayOfWeek = 1, isToday = false)
        assertEquals(2, ScheduleOccurrenceResolver.teachingWeekForDay(snapA, week2Monday))
        assertTrue(
            "Even week 2 must have zero occurrences for odd-week course",
            ScheduleOccurrenceResolver.resolveOccurrencesForDay(snapA, week2Monday, timeZone = testTz).isEmpty()
        )
    }

    @Test
    fun reminderPlanner_deduplicatesAndSeparatesSimultaneousConflictingCourses() {
        val course1 = CourseItem(
            id = "c_conf_1",
            title = "软件工程",
            location = "东301",
            teacher = "王老师",
            dayOfWeek = 1,
            startMinute = 10 * 60 + 10,
            endMinute = 11 * 60 + 50,
            startSection = 3,
            endSection = 4,
            usesCustomTime = false,
            startWeek = 1,
            endWeek = 4,
            source = CourseSource.MANUAL
        )
        val course2 = CourseItem(
            id = "c_conf_2",
            title = "创新实验",
            location = "实验楼B2",
            teacher = "赵老师",
            dayOfWeek = 1,
            startMinute = 10 * 60 + 10,
            endMinute = 11 * 60 + 50,
            startSection = 3,
            endSection = 4,
            usesCustomTime = false,
            startWeek = 1,
            endWeek = 4,
            source = CourseSource.MANUAL
        )
        val now = epochOf(2026, 9, 7, 8, 0)
        val snap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(course1, course2)),
            nowMillis = now
        )
        val upcoming = ScheduleOccurrenceResolver.resolveUpcomingOccurrences(snap, fromMillis = now, horizonDays = 1, timeZone = testTz)
        assertEquals(2, upcoming.size)

        val plan = CourseReminderScheduler.planAlarms(
            occurrences = upcoming,
            leadMinutes = 15,
            nowMillis = now,
            alreadyTriggeredKeys = emptySet()
        )
        assertEquals(2, plan.size)
        // Exact 15-minute lead time before 10:10 -> 09:55
        assertEquals(epochOf(2026, 9, 7, 9, 55), plan[0].second)
        assertEquals(epochOf(2026, 9, 7, 9, 55), plan[1].second)

        // Simultaneous courses MUST get distinct request codes and notification IDs
        val req1 = CourseReminderScheduler.stableRequestCode(plan[0].first.instanceKey)
        val req2 = CourseReminderScheduler.stableRequestCode(plan[1].first.instanceKey)
        val nid1 = CourseReminderScheduler.stableNotificationId(plan[0].first.instanceKey)
        val nid2 = CourseReminderScheduler.stableNotificationId(plan[1].first.instanceKey)
        assertNotEquals(req1, req2)
        assertNotEquals(nid1, nid2)

        // Already triggered instance is strictly skipped (zero duplicate firing)
        val planAfterFirstFired = CourseReminderScheduler.planAlarms(
            occurrences = upcoming,
            leadMinutes = 15,
            nowMillis = now,
            alreadyTriggeredKeys = setOf(plan[0].first.instanceKey)
        )
        assertEquals(1, planAfterFirstFired.size)
        assertEquals(plan[1].first.instanceKey, planAfterFirstFired[0].first.instanceKey)
    }

    @Test
    fun systemCalendarSync_isIdempotentUpdatesInPlaceAndDeletesStrictlyByExactEventId() = runBlocking {
        val dao = FakeScheduleDao()
        val gateway = FakeCalendarGateway()
        val targetCalendar = DeviceCalendarInfo(
            id = 42L,
            displayName = "学习日历",
            accountName = "local",
            accountType = "LOCAL",
            colorInt = 0xFF3A82F6.toInt(),
            isPrimary = true
        )

        // Pre-existing user personal event with the EXACT SAME title & time as a course — must NEVER be touched!
        val personalEventId = gateway.seedExternalUserEvent(
            calendarId = 42L,
            payload = CalendarEventPayload(
                title = "编译原理",
                location = "图书馆",
                description = "个人自习安排",
                startMillis = epochOf(2026, 9, 7, 8, 0),
                endMillis = epochOf(2026, 9, 7, 9, 40),
                timeZoneId = testTz.id,
                isAllDay = false
            )
        )

        val course = CourseItem(
            id = "c_comp",
            title = "编译原理",
            location = "主楼 401",
            teacher = "孙教授",
            dayOfWeek = 1,
            startMinute = 8 * 60,
            endMinute = 9 * 60 + 40,
            startSection = 1,
            endSection = 2,
            usesCustomTime = false,
            startWeek = 1,
            endWeek = 4,
            activeWeeks = listOf(1, 3),
            source = CourseSource.MANUAL
        )
        val now = epochOf(2026, 9, 7, 7, 0)
        val snap1 = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(course)),
            nowMillis = now
        )

        // 1. Initial export -> inserts exactly 2 active occurrences (weeks 1 and 3)
        val res1 = SystemCalendarSyncManager.exportOccurrences(targetCalendar, snap1, dao, gateway, now, testTz)
        assertEquals(2, res1.totalOccurrences)
        assertEquals(2, res1.insertedCount)
        assertEquals(0, res1.updatedCount)
        assertEquals(0, res1.skippedCount)
        assertEquals(0, res1.failedCount)
        assertEquals(2, dao.allCalendarExportEvents().size)
        assertEquals(3, gateway.events.size) // 1 personal + 2 ZHIXU

        // Verify privacy: description has no school/domain/cookie strings
        val exportedPayloads = gateway.events.filterKeys { it != personalEventId }.values
        assertTrue(exportedPayloads.all { it.description.contains("由知序课表写入") })
        assertTrue(exportedPayloads.none { it.description.contains("chaoxing", ignoreCase = true) })

        // 2. Repeat export with identical schedule -> 0 inserted, 0 updated, 2 skipped (ZERO duplicates!)
        val res2 = SystemCalendarSyncManager.exportOccurrences(targetCalendar, snap1, dao, gateway, now + 1000, testTz)
        assertEquals(0, res2.insertedCount)
        assertEquals(0, res2.updatedCount)
        assertEquals(2, res2.skippedCount)
        assertEquals(3, gateway.events.size)

        // 3. Edit course location -> updates BOTH existing events in-place preserving exact Event IDs
        val originalIds = dao.allCalendarExportEvents().map { it.calendarEventId }.toSet()
        val updatedCourse = course.copy(location = "新教 502")
        val snap2 = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(updatedCourse)),
            nowMillis = now
        )
        val res3 = SystemCalendarSyncManager.exportOccurrences(targetCalendar, snap2, dao, gateway, now + 2000, testTz)
        assertEquals(0, res3.insertedCount)
        assertEquals(2, res3.updatedCount)
        assertEquals(0, res3.skippedCount)
        assertEquals(originalIds, dao.allCalendarExportEvents().map { it.calendarEventId }.toSet())
        assertTrue(originalIds.all { gateway.events[it]?.location == "新教 502" })

        // 4. Simulate user manually deleting one ZHIXU event in system calendar + failing deletion on the other once
        val records = dao.allCalendarExportEvents()
        gateway.events.remove(records[0].calendarEventId)
        gateway.failDeleteForId = records[1].calendarEventId

        val delPartial = SystemCalendarSyncManager.deleteRecordedEvents(dao, gateway)
        assertEquals(0, delPartial.deletedCount)
        assertEquals(1, delPartial.alreadyGoneCount)
        assertEquals(1, delPartial.failedCount)
        // Failed row MUST remain in Room for safe retry; already-gone row MUST be cleaned up
        assertEquals(1, dao.allCalendarExportEvents().size)
        assertEquals(records[1].calendarEventId, dao.allCalendarExportEvents().first().calendarEventId)

        // 5. Retry delete after clearing fault -> deletes remaining ZHIXU event, leaves personal event 100% untouched!
        gateway.failDeleteForId = null
        val delFinal = SystemCalendarSyncManager.deleteRecordedEvents(dao, gateway)
        assertEquals(1, delFinal.deletedCount)
        assertEquals(0, delFinal.alreadyGoneCount)
        assertEquals(0, delFinal.failedCount)
        assertEquals(0, dao.allCalendarExportEvents().size)
        assertTrue("Personal user calendar event MUST remain untouched", gateway.eventExists(personalEventId))
        assertEquals(1, gateway.events.size)
    }

    @Test
    fun widgetCourseStatusClassifier_onlyMarksSingleNearestImminentTodayCourse() {
        val c1 = CourseItem("w1", "早八课程", "A101", "", 1, 8 * 60, 9 * 60 + 40, 1, 2, false, 1, 16, source = CourseSource.MANUAL)
        val c2 = CourseItem("w2", "上午课程", "B202", "", 1, 10 * 60 + 10, 11 * 60 + 50, 3, 4, false, 1, 16, source = CourseSource.MANUAL)
        val c3 = CourseItem("w3", "下午课程", "C303", "", 1, 14 * 60, 15 * 60 + 40, 5, 6, false, 1, 16, source = CourseSource.MANUAL)
        val c4 = CourseItem("w4", "晚间课程", "D404", "", 1, 19 * 60, 20 * 60 + 40, 9, 10, false, 1, 16, source = CourseSource.MANUAL)

        val today = CalendarDayInfo(2026, 9, 7, dayOfWeek = 1, isToday = true)
        val snap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(c1, c2, c3, c4)),
            nowMillis = epochOf(2026, 9, 7, 7, 0)
        )
        val occs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, today, teachingWeek = 1, timeZone = testTz)
        assertEquals(4, occs.size)

        // 06:30 -> 08:00 is 90m away (> 60m window): NEVER blindly highlight first course
        val at0630 = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 6, 30), testTz)
        assertTrue(at0630.values.all { it == WidgetCourseVisualStatus.UPCOMING_LATER })

        // 07:30 -> 08:00 is 30m away: ONLY c1 is UPCOMING_NEXT
        val at0730 = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 7, 30), testTz)
        assertEquals(WidgetCourseVisualStatus.UPCOMING_NEXT, at0730[occs[0].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at0730[occs[1].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at0730[occs[2].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at0730[occs[3].instanceKey])

        // 10:30 -> c1 ended, c2 ongoing, c3 is 3h30m away (too far -> UPCOMING_LATER, NOT UPCOMING_NEXT)
        val at1030 = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 10, 30), testTz)
        assertEquals(WidgetCourseVisualStatus.ENDED, at1030[occs[0].instanceKey])
        assertEquals(WidgetCourseVisualStatus.ONGOING, at1030[occs[1].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at1030[occs[2].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at1030[occs[3].instanceKey])

        // 13:15 -> c1 & c2 ended, c3 is 45m away -> ONLY c3 is UPCOMING_NEXT, c4 remains UPCOMING_LATER
        val at1315 = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 13, 15), testTz)
        assertEquals(WidgetCourseVisualStatus.ENDED, at1315[occs[0].instanceKey])
        assertEquals(WidgetCourseVisualStatus.ENDED, at1315[occs[1].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_NEXT, at1315[occs[2].instanceKey])
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, at1315[occs[3].instanceKey])

        // 21:00 -> all today's courses ended -> ZERO UPCOMING_NEXT
        val at2100 = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 21, 0), testTz)
        assertTrue(at2100.values.all { it == WidgetCourseVisualStatus.ENDED })

        // Ongoing class + imminent next class + conflicting same-start class:
        // Ongoing stays ONGOING; strictly ONLY ONE unstarted class gets UPCOMING_NEXT
        val ongoingC = CourseItem("o1", "进行中", "A1", "", 1, 10 * 60, 11 * 60 + 40, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val nextA = CourseItem("n1", "实验A", "B1", "", 1, 12 * 60, 13 * 60, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val nextB = CourseItem("n2", "实验B", "B2", "", 1, 12 * 60, 13 * 60, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val nextC = CourseItem("n3", "实验C", "B3", "", 1, 12 * 60 + 20, 13 * 60 + 20, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val conflictSnap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(ongoingC, nextA, nextB, nextC)),
            nowMillis = epochOf(2026, 9, 7, 11, 30)
        )
        val conflictOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(conflictSnap, today, teachingWeek = 1, timeZone = testTz)
        val conflictStatuses = ScheduleWidgetProvider.classifyCourseStatuses(conflictOccs, epochOf(2026, 9, 7, 11, 30), testTz)
        assertEquals(WidgetCourseVisualStatus.ONGOING, conflictStatuses[conflictOccs.first { it.course.id == "o1" }.instanceKey])
        assertEquals(1, conflictStatuses.values.count { it == WidgetCourseVisualStatus.UPCOMING_NEXT })
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, conflictStatuses[conflictOccs.first { it.course.id == "n3" }.instanceKey])

        // Verify next week (weekOffset = 1) date calculation advances exactly +7 days cleanly
        val curWeek = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(epochOf(2026, 9, 7, 10, 30), weekOffset = 0, timeZone = testTz)
        val nextWeek = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(epochOf(2026, 9, 7, 10, 30), weekOffset = 1, timeZone = testTz)
        assertEquals("2026-09-07", curWeek.first().isoDate)
        assertEquals("2026-09-14", nextWeek.first().isoDate)
        assertEquals("2026-09-20", nextWeek.last().isoDate)
    }

    @Test
    fun widgetCourseStatusClassifier_neverHighlightsFutureDaysOrCrossDayNextClass() {
        val tueEarly = CourseItem("t1", "周二凌晨实验", "E101", "", 2, 0 * 60 + 15, 1 * 60 + 15, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val tueMorning = CourseItem("t2", "周二早八", "E102", "", 2, 8 * 60, 9 * 60 + 40, 1, 2, false, 1, 16, source = CourseSource.MANUAL)
        val nextMon = CourseItem("nm1", "下周一早八", "F101", "", 1, 8 * 60, 9 * 60 + 40, 1, 2, false, 2, 16, source = CourseSource.MANUAL)

        val mondayNight2330 = epochOf(2026, 9, 7, 23, 30)
        val snap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(tueEarly, tueMorning, nextMon)),
            nowMillis = mondayNight2330
        )

        // Even at Monday 23:30 (only 45 min before Tuesday 00:15!), Tuesday's class MUST NOT be UPCOMING_NEXT
        val tuesday = CalendarDayInfo(2026, 9, 8, dayOfWeek = 2, isToday = false)
        val tueOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, tuesday, teachingWeek = 1, timeZone = testTz)
        assertEquals(2, tueOccs.size)
        val tueStatuses = ScheduleWidgetProvider.classifyCourseStatuses(tueOccs, mondayNight2330, testTz)
        assertTrue(tueStatuses.values.none { it == WidgetCourseVisualStatus.UPCOMING_NEXT })
        assertTrue(tueStatuses.values.all { it == WidgetCourseVisualStatus.UPCOMING_LATER })

        // Next week Monday viewed on current week Monday -> ZERO UPCOMING_NEXT
        val nextWeekMon = CalendarDayInfo(2026, 9, 14, dayOfWeek = 1, isToday = false)
        val nextMonOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, nextWeekMon, teachingWeek = 2, timeZone = testTz)
        assertEquals(1, nextMonOccs.size)
        val nextMonStatuses = ScheduleWidgetProvider.classifyCourseStatuses(nextMonOccs, mondayNight2330, testTz)
        assertEquals(WidgetCourseVisualStatus.UPCOMING_LATER, nextMonStatuses[nextMonOccs.first().instanceKey])
    }

    @Test
    fun widgetBaseSelection_rollsOverAcrossDayAndWeekWhilePreservingSameDaySelection() {
        val monMorning = epochOf(2026, 9, 7, 9, 0)
        val monAfternoon = epochOf(2026, 9, 7, 15, 0)
        val tueMorning = epochOf(2026, 9, 8, 8, 0)
        val nextMonMorning = epochOf(2026, 9, 14, 8, 0)

        // User manually selected Wednesday on Monday morning
        val stateFromMon = ScheduleWidgetStateEntity(
            appWidgetId = 7,
            selectedDayOfWeek = 3,
            anchoredWeekMondayIso = "2026-09-07",
            lastDirection = 1,
            weekOffset = 0,
            updatedAt = monMorning
        )

        // Same day refresh -> preserves Wednesday
        val sameDay = ScheduleWidgetProvider.resolveBaseSelection(
            prevState = stateFromMon,
            currentMondayIso = "2026-09-07",
            todayInfo = CalendarDayInfo(2026, 9, 7, dayOfWeek = 1, isToday = true),
            nowMillis = monAfternoon,
            timeZone = testTz
        )
        assertEquals(0, sameDay.weekOffset)
        assertEquals(3, sameDay.dayOfWeek)
        assertFalse(sameDay.didAutoRollover)

        // Cross-day within the SAME week (Tuesday arrives) -> rolls over to Today (Tuesday)
        val crossDay = ScheduleWidgetProvider.resolveBaseSelection(
            prevState = stateFromMon,
            currentMondayIso = "2026-09-07",
            todayInfo = CalendarDayInfo(2026, 9, 8, dayOfWeek = 2, isToday = true),
            nowMillis = tueMorning,
            timeZone = testTz
        )
        assertEquals(0, crossDay.weekOffset)
        assertEquals(2, crossDay.dayOfWeek)
        assertTrue(crossDay.didAutoRollover)

        // Cross-week (next Monday arrives) -> rolls over to Current Week + Monday
        val stateViewingNextWeek = stateFromMon.copy(weekOffset = 1, selectedDayOfWeek = 5)
        val crossWeek = ScheduleWidgetProvider.resolveBaseSelection(
            prevState = stateViewingNextWeek,
            currentMondayIso = "2026-09-14",
            todayInfo = CalendarDayInfo(2026, 9, 14, dayOfWeek = 1, isToday = true),
            nowMillis = nextMonMorning,
            timeZone = testTz
        )
        assertEquals(0, crossWeek.weekOffset)
        assertEquals(1, crossWeek.dayOfWeek)
        assertTrue(crossWeek.didAutoRollover)
    }

    @Test
    fun widgetRefreshCoordinator_computesExactTransitionsAndDebouncesRedundantBursts() {
        val c1 = CourseItem("t_c1", "早八", "A1", "", 1, 8 * 60, 9 * 60 + 40, 1, 2, false, 1, 16, source = CourseSource.MANUAL)
        val tueVeryEarly = CourseItem("t_c2", "周二零点半", "A2", "", 2, 0 * 60 + 30, 1 * 60 + 30, null, null, true, 1, 16, source = CourseSource.MANUAL)
        val snap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(c1, tueVeryEarly)),
            nowMillis = epochOf(2026, 9, 7, 6, 30)
        )
        val mon = CalendarDayInfo(2026, 9, 7, dayOfWeek = 1, isToday = true)
        val tue = CalendarDayInfo(2026, 9, 8, dayOfWeek = 2, isToday = false)
        val monOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, mon, teachingWeek = 1, timeZone = testTz)
        val tueOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, tue, teachingWeek = 1, timeZone = testTz)

        // 06:30 -> imminent window starts at 07:00
        assertEquals(
            epochOf(2026, 9, 7, 7, 0),
            ScheduleWidgetRefreshCoordinator.computeNextTransitionMillis(monOccs, tueOccs, epochOf(2026, 9, 7, 6, 30), testTz)
        )
        // 07:30 -> class starts at 08:00
        assertEquals(
            epochOf(2026, 9, 7, 8, 0),
            ScheduleWidgetRefreshCoordinator.computeNextTransitionMillis(monOccs, tueOccs, epochOf(2026, 9, 7, 7, 30), testTz)
        )
        // 08:30 -> class ends at 09:40
        assertEquals(
            epochOf(2026, 9, 7, 9, 40),
            ScheduleWidgetRefreshCoordinator.computeNextTransitionMillis(monOccs, tueOccs, epochOf(2026, 9, 7, 8, 30), testTz)
        )
        // 23:20 with a 00:30 class tomorrow -> clamped to tomorrow 00:00:00 (NOT 23:30 today!)
        assertEquals(
            epochOf(2026, 9, 8, 0, 0),
            ScheduleWidgetRefreshCoordinator.computeNextTransitionMillis(monOccs, tueOccs, epochOf(2026, 9, 7, 23, 20), testTz)
        )

        // Minute-tick guard: idle minute returns false; crossing boundary or changing date/store/theme returns true
        assertFalse(
            ScheduleWidgetRefreshCoordinator.shouldTriggerMinuteTickRefresh(
                nowMillis = 10_000L,
                currentTodayIso = "2026-09-07",
                lastRenderedDateIso = "2026-09-07",
                currentStoreModifiedMillis = 5_000L,
                lastRenderedStoreModifiedMillis = 5_000L,
                nextScheduledBoundaryMillis = 20_000L,
                currentNightMode = 16,
                lastRenderedNightMode = 16
            )
        )
        assertTrue(
            ScheduleWidgetRefreshCoordinator.shouldTriggerMinuteTickRefresh(
                nowMillis = 20_000L,
                currentTodayIso = "2026-09-07",
                lastRenderedDateIso = "2026-09-07",
                currentStoreModifiedMillis = 5_000L,
                lastRenderedStoreModifiedMillis = 5_000L,
                nextScheduledBoundaryMillis = 20_000L,
                currentNightMode = 16,
                lastRenderedNightMode = 16
            )
        )
        assertTrue(
            ScheduleWidgetRefreshCoordinator.shouldTriggerMinuteTickRefresh(
                nowMillis = 10_000L,
                currentTodayIso = "2026-09-07",
                lastRenderedDateIso = "2026-09-07",
                currentStoreModifiedMillis = 9_999L,
                lastRenderedStoreModifiedMillis = 5_000L,
                nextScheduledBoundaryMillis = 20_000L,
                currentNightMode = 16,
                lastRenderedNightMode = 16
            )
        )

        // Debounce: suppresses duplicate non-forced burst within 1200ms, never suppresses forced or changed state
        assertTrue(
            ScheduleWidgetRefreshCoordinator.shouldSkipDebouncedRefresh(
                force = false,
                nowMillis = 10_500L,
                lastRefreshCompletedAtMillis = 10_000L,
                hasStateOrDataChange = false
            )
        )
        assertFalse(
            ScheduleWidgetRefreshCoordinator.shouldSkipDebouncedRefresh(
                force = true,
                nowMillis = 10_500L,
                lastRefreshCompletedAtMillis = 10_000L,
                hasStateOrDataChange = false
            )
        )
        assertFalse(
            ScheduleWidgetRefreshCoordinator.shouldSkipDebouncedRefresh(
                force = false,
                nowMillis = 10_500L,
                lastRefreshCompletedAtMillis = 10_000L,
                hasStateOrDataChange = true
            )
        )
        assertFalse(
            ScheduleWidgetRefreshCoordinator.shouldSkipDebouncedRefresh(
                force = false,
                nowMillis = 11_300L,
                lastRefreshCompletedAtMillis = 10_000L,
                hasStateOrDataChange = false
            )
        )
    }

    @Test
    fun homeworkWidget_filtersCompletedExamsRetainsOverdueAndSortsByDueTimeWithUndatedLast() {
        val now = epochOf(2026, 9, 7, 14, 0)
        fun mkTask(
            key: String,
            title: String,
            courseName: String = "数据结构",
            type: TaskType = TaskType.WORK,
            status: TaskStatus = TaskStatus.TODO,
            dueAt: Long? = null
        ) = HomeworkTask(
            key = key,
            courseId = "cid_$key",
            courseName = courseName,
            clazzId = "clz_1",
            subject = Subject.CS,
            type = type,
            title = title,
            status = status,
            statusText = status.label,
            dueAt = dueAt
        )

        val soon = mkTask("k_soon", "第2章栈与队列作业", dueAt = epochOf(2026, 9, 7, 18, 0))
        val later = mkTask("k_later", "第3章二叉树实验", dueAt = epochOf(2026, 9, 10, 23, 59))
        val undated = mkTask("k_undated", "开放思考题", dueAt = null)
        val justOverdueTodo = mkTask("k_overdue_recent", "第1章链表作业", status = TaskStatus.TODO, dueAt = epochOf(2026, 9, 7, 12, 0))
        val oldOverdue = mkTask("k_overdue_old", "导论预习作业", status = TaskStatus.EXPIRED, dueAt = epochOf(2026, 9, 2, 23, 59))
        val ancientOverdue = mkTask("k_overdue_ancient", "两周前逾期作业", status = TaskStatus.EXPIRED, dueAt = epochOf(2026, 8, 29, 10, 0))
        val submitted = mkTask("k_sub", "已提交作业", status = TaskStatus.SUBMITTED, dueAt = epochOf(2026, 9, 7, 16, 0))
        val graded = mkTask("k_grad", "已批改作业", status = TaskStatus.GRADED, dueAt = epochOf(2026, 9, 6, 16, 0))
        val exam = mkTask("k_exam", "期中考试", type = TaskType.EXAM, status = TaskStatus.TODO, dueAt = epochOf(2026, 9, 7, 15, 0))

        // Default 7-day window hides >7d overdue (`ancientOverdue`), retains <=7d overdue (`oldOverdue` = 4d, `justOverdueTodo` = 2h)
        val selected = HomeworkWidgetProvider.selectTasksForWidget(
            tasks = listOf(undated, oldOverdue, ancientOverdue, submitted, later, exam, graded, justOverdueTodo, soon),
            nowMillis = now,
            timeZone = testTz
        )

        // Completed works, exams & >7d overdue removed; active nearest-first -> <=7d overdue recent-first -> undated last
        assertEquals(
            listOf("k_soon", "k_later", "k_overdue_recent", "k_overdue_old", "k_undated"),
            selected.map { it.task.key }
        )

        // Configurable window: 0 days hides ALL overdue; 14 days & unlimited (-1) include ancientOverdue
        val hideAllOverdue = HomeworkWidgetProvider.selectTasksForWidget(
            tasks = listOf(undated, oldOverdue, ancientOverdue, justOverdueTodo, soon),
            nowMillis = now,
            timeZone = testTz,
            overdueRetentionDays = 0
        )
        assertEquals(listOf("k_soon", "k_undated"), hideAllOverdue.map { it.task.key })

        val show14Days = HomeworkWidgetProvider.selectTasksForWidget(
            tasks = listOf(oldOverdue, ancientOverdue, justOverdueTodo, soon),
            nowMillis = now,
            timeZone = testTz,
            overdueRetentionDays = 14
        )
        assertEquals(listOf("k_soon", "k_overdue_recent", "k_overdue_old", "k_overdue_ancient"), show14Days.map { it.task.key })

        val showAll = HomeworkWidgetProvider.selectTasksForWidget(
            tasks = listOf(ancientOverdue),
            nowMillis = now,
            timeZone = testTz,
            overdueRetentionDays = HomeworkWidgetSettings.OVERDUE_WINDOW_UNLIMITED
        )
        assertEquals(listOf("k_overdue_ancient"), showAll.map { it.task.key })

        // Transition scheduler wakes up when an overdue task ages past the 7-day cutoff
        val expiringSoonOverdue = mkTask("k_exp_cut", "即将满7天逾期", status = TaskStatus.EXPIRED, dueAt = epochOf(2026, 8, 31, 16, 0))
        assertEquals(
            epochOf(2026, 9, 7, 16, 0) + 1_000L,
            HomeworkWidgetProvider.computeNextTransitionMillis(listOf(expiringSoonOverdue), now, testTz, overdueRetentionDays = 7)
        )
        assertFalse(selected[0].isOverdue)
        assertTrue(selected[0].isUrgent)
        assertEquals("未完成", selected[0].statusLabel)
        assertEquals("4小时", selected[0].countdownLabel)
        assertEquals("今天 18:00", selected[0].formattedDueTime)

        assertFalse(selected[1].isOverdue)
        assertFalse(selected[1].isUrgent)
        assertEquals("3天9时", selected[1].countdownLabel)
        assertEquals("9/10 23:59", selected[1].formattedDueTime)

        // Secondary expiration check promotes overdue TODO to EXPIRED & explicitly marks overdue
        assertTrue(selected[2].isOverdue)
        assertEquals(TaskStatus.EXPIRED, selected[2].effectiveStatus)
        assertEquals("已逾期", selected[2].statusLabel)
        assertEquals("已逾期 2小时", selected[2].countdownLabel)
        assertEquals("今天 12:00", selected[2].formattedDueTime)

        assertTrue(selected[3].isOverdue)
        assertEquals("已逾期", selected[3].statusLabel)
        assertEquals("已逾期 4天", selected[3].countdownLabel)

        assertFalse(selected[4].isOverdue)
        assertEquals("未完成", selected[4].statusLabel)
        assertEquals("未设置", selected[4].countdownLabel)
        assertEquals("未设置", selected[4].formattedDueTime)

        // All completed -> clean empty state list
        val allDone = HomeworkWidgetProvider.selectTasksForWidget(listOf(submitted, graded, exam), now, testTz)
        assertTrue(allDone.isEmpty())
    }

    @Test
    fun homeworkWidget_adaptsCapacityComputesTransitionsAndSharesCoordinatorCleanly() {
        val now = epochOf(2026, 9, 7, 14, 0)

        // Countdown formatting: upcoming, imminent, cross-day, overdue, and undated
        assertEquals("未设置", HomeworkWidgetProvider.formatCountdown(null, false, now))
        assertEquals("不足1分钟", HomeworkWidgetProvider.formatCountdown(now + 30_000L, false, now))
        assertEquals("35分钟", HomeworkWidgetProvider.formatCountdown(now + 35L * 60_000L, false, now))
        assertEquals("4小时", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 7, 18, 0), false, now))
        assertEquals("5时20分", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 7, 19, 20), false, now))
        assertEquals("2天5时", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 9, 19, 0), false, now))
        assertEquals("3天", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 10, 14, 0), false, now))
        assertEquals("已逾期 1分钟内", HomeworkWidgetProvider.formatCountdown(now - 20_000L, true, now))
        assertEquals("已逾期 30分钟", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 7, 13, 30), true, now))
        assertEquals("已逾期 2小时", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 7, 12, 0), true, now))
        assertEquals("已逾期 2天", HomeworkWidgetProvider.formatCountdown(epochOf(2026, 9, 5, 10, 0), true, now))

        // Cross-midnight boundary: 23:45 -> next day 00:15 stays strictly positive ("30分钟"), never negative
        val lateNight = epochOf(2026, 9, 7, 23, 45)
        val afterMidnight = epochOf(2026, 9, 8, 0, 15)
        assertEquals("30分钟", HomeworkWidgetProvider.formatCountdown(afterMidnight, false, lateNight))
        assertEquals("明天 00:15", HomeworkWidgetProvider.formatDueTime(afterMidnight, false, lateNight, testTz))
        assertEquals("已逾期 30分钟", HomeworkWidgetProvider.formatCountdown(lateNight, true, afterMidnight))
        assertEquals("昨天 23:45", HomeworkWidgetProvider.formatDueTime(lateNight, true, afterMidnight, testTz))

        // Due date/time formatting across relative & absolute windows
        assertEquals("未设置", HomeworkWidgetProvider.formatDueTime(null, false, now, testTz))
        assertEquals("今天 23:59", HomeworkWidgetProvider.formatDueTime(epochOf(2026, 9, 7, 23, 59), false, now, testTz))
        assertEquals("明天 18:00", HomeworkWidgetProvider.formatDueTime(epochOf(2026, 9, 8, 18, 0), false, now, testTz))
        assertEquals("9/12 10:00", HomeworkWidgetProvider.formatDueTime(epochOf(2026, 9, 12, 10, 0), false, now, testTz))

        // Adaptive slot counts never overflow across compact to large widget heights
        assertEquals(0 to 0, HomeworkWidgetProvider.computeVisibleCapacity(0, 180))
        assertEquals(1 to 0, HomeworkWidgetProvider.computeVisibleCapacity(1, 110))
        assertEquals(1 to 3, HomeworkWidgetProvider.computeVisibleCapacity(4, 110))
        assertEquals(3 to 0, HomeworkWidgetProvider.computeVisibleCapacity(3, 180))
        assertEquals(2 to 3, HomeworkWidgetProvider.computeVisibleCapacity(5, 180))
        assertEquals(6 to 0, HomeworkWidgetProvider.computeVisibleCapacity(6, 320))
        assertEquals(5 to 3, HomeworkWidgetProvider.computeVisibleCapacity(8, 320))

        // Timeline transition picks nearest overdue/urgent boundary or midnight rollover
        val dueAt1600 = HomeworkTask(
            key = "h_tr_1",
            courseId = "c1",
            courseName = "高数",
            clazzId = "cl1",
            subject = Subject.MATH,
            type = TaskType.WORK,
            title = "积分练习",
            status = TaskStatus.TODO,
            statusText = "未交",
            dueAt = epochOf(2026, 9, 7, 16, 0)
        )
        assertEquals(
            epochOf(2026, 9, 7, 16, 0),
            HomeworkWidgetProvider.computeNextTransitionMillis(listOf(dueAt1600), now, testTz)
        )
        // Countdown tick for <24h upcoming aligns to next minute; >=24h upcoming aligns to next hour change
        assertEquals(
            now + 60_000L,
            HomeworkWidgetProvider.computeNextCountdownTickMillis(listOf(dueAt1600), now, testTz)
        )
        val dueIn2Days = dueAt1600.copy(key = "h_tr_2", dueAt = epochOf(2026, 9, 9, 10, 0))
        // Midnight (2026-09-08 00:00:02) comes before 2026-09-08 10:00 (24h before due)
        assertEquals(
            epochOf(2026, 9, 8, 0, 0) + 2_000L,
            HomeworkWidgetProvider.computeNextTransitionMillis(listOf(dueIn2Days), now, testTz)
        )
        assertEquals(
            now + 3_600_000L,
            HomeworkWidgetProvider.computeNextCountdownTickMillis(listOf(dueIn2Days), now, testTz)
        )
        val overdue2h = dueAt1600.copy(key = "h_tr_3", dueAt = epochOf(2026, 9, 7, 12, 0))
        assertEquals(
            epochOf(2026, 9, 7, 15, 0),
            HomeworkWidgetProvider.computeNextCountdownTickMillis(listOf(overdue2h), now, testTz)
        )

        // Shared coordinator merges targets & picks earliest combined alarm boundary without duplication
        assertEquals(WidgetRefreshTarget.ALL, WidgetRefreshTarget.SCHEDULE_ONLY.merge(WidgetRefreshTarget.HOMEWORK_ONLY))
        assertEquals(WidgetRefreshTarget.HOMEWORK_ONLY, WidgetRefreshTarget.HOMEWORK_ONLY.merge(WidgetRefreshTarget.HOMEWORK_ONLY))
        assertEquals(15_000L, ScheduleWidgetRefreshCoordinator.combineNextBoundaries(20_000L, 15_000L))
        assertEquals(20_000L, ScheduleWidgetRefreshCoordinator.combineNextBoundaries(20_000L, 0L))
        assertEquals(15_000L, ScheduleWidgetRefreshCoordinator.combineNextBoundaries(0L, 15_000L))
        assertTrue(
            ScheduleWidgetRefreshCoordinator.shouldTriggerMinuteTickRefresh(
                nowMillis = 10_000L,
                currentTodayIso = "2026-09-07",
                lastRenderedDateIso = "2026-09-07",
                currentStoreModifiedMillis = 5_000L,
                lastRenderedStoreModifiedMillis = 5_000L,
                nextScheduledBoundaryMillis = 20_000L,
                currentNightMode = 16,
                lastRenderedNightMode = 16,
                currentHomeworkVersion = 2L,
                lastRenderedHomeworkVersion = 1L
            )
        )

        // Unified background job delay & fingerprint-skip policy
        assertEquals(null, ScheduleWidgetRefreshCoordinator.computeBoundaryJobDelayMs(0L, now))
        assertEquals(
            60_000L + 1_500L,
            ScheduleWidgetRefreshCoordinator.computeBoundaryJobDelayMs(now + 60_000L, now)
        )
        assertEquals(
            5_000L,
            ScheduleWidgetRefreshCoordinator.computeBoundaryJobDelayMs(now - 10_000L, now)
        )
        assertFalse(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.APPWIDGET_UPDATE))
        assertFalse(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.BOOT_OR_RESTORE))
        assertFalse(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.CONFIG_CHANGED))
        assertTrue(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.BACKGROUND_JOB))
        assertTrue(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.TIMELINE_TICK))
        assertTrue(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.MINUTE_TICK))
        assertTrue(ScheduleWidgetRefreshCoordinator.shouldAllowFingerprintSkip(WidgetRefreshReason.SCREEN_ON))

        // Render-fingerprint diffing: unchanged state skips RemoteViews redraw; status/countdown change forces redraw
        val course = CourseItem("fp_1", "操作系统", "A301", "", 1, 10 * 60, 11 * 60 + 40, 3, 4, false, 1, 16, source = CourseSource.MANUAL)
        val snap = ScheduleOccurrenceResolver.fromBundle(
            buildSampleBundle(courses = listOf(course)),
            nowMillis = epochOf(2026, 9, 7, 8, 30)
        )
        val today = CalendarDayInfo(2026, 9, 7, dayOfWeek = 1, isToday = true)
        val occs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(snap, today, teachingWeek = 1, timeZone = testTz)
        val fp0830 = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 1,
            todayIso = "2026-09-07",
            selectedDayIso = "2026-09-07",
            occurrences = occs,
            statusMap = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 8, 30), testTz),
            minHeightDp = 180,
            isDark = false,
            targetPage = 0
        )
        val fp0845 = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 1,
            todayIso = "2026-09-07",
            selectedDayIso = "2026-09-07",
            occurrences = occs,
            statusMap = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 8, 45), testTz),
            minHeightDp = 180,
            isDark = false,
            targetPage = 0
        )
        val fp0930Imminent = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 1,
            todayIso = "2026-09-07",
            selectedDayIso = "2026-09-07",
            occurrences = occs,
            statusMap = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 9, 30), testTz),
            minHeightDp = 180,
            isDark = false,
            targetPage = 0
        )
        val fp1015Ongoing = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 1,
            todayIso = "2026-09-07",
            selectedDayIso = "2026-09-07",
            occurrences = occs,
            statusMap = ScheduleWidgetProvider.classifyCourseStatuses(occs, epochOf(2026, 9, 7, 10, 15), testTz),
            minHeightDp = 180,
            isDark = false,
            targetPage = 0
        )
        assertEquals("No status change between 08:30 and 08:45 -> skip redundant redraw", fp0830, fp0845)
        assertTrue("Entering UPCOMING_NEXT must invalidate fingerprint", fp0845 != fp0930Imminent)
        assertTrue("Entering ONGOING must invalidate fingerprint", fp0930Imminent != fp1015Ongoing)

        val hwFp1400 = HomeworkWidgetProvider.computeRenderFingerprint(
            appWidgetId = 2,
            entries = HomeworkWidgetProvider.selectTasksForWidget(listOf(dueAt1600), now, testTz),
            minHeightDp = 180,
            isDark = false
        )
        val hwFp1401 = HomeworkWidgetProvider.computeRenderFingerprint(
            appWidgetId = 2,
            entries = HomeworkWidgetProvider.selectTasksForWidget(listOf(dueAt1600), now + 60_000L, testTz),
            minHeightDp = 180,
            isDark = false
        )
        assertTrue("Countdown tick (2小时 -> 1时59分) must invalidate homework fingerprint", hwFp1400 != hwFp1401)
    }

    @Test
    fun scheduleEasterEggGenerator_respects1PercentRateStabilityZeroOverlapAndCharacterAssets() {
        assertEquals(0.01, ScheduleEasterEggGenerator.SPAWN_PROBABILITY, 1e-9)
        val sections = listOf(
            SectionSlot(1, 8 * 60, 8 * 60 + 45),
            SectionSlot(2, 8 * 60 + 55, 9 * 60 + 40),
            SectionSlot(3, 10 * 60 + 10, 10 * 60 + 55),
            SectionSlot(4, 11 * 60 + 5, 11 * 60 + 50),
            SectionSlot(5, 14 * 60, 14 * 60 + 45),
            SectionSlot(6, 14 * 60 + 55, 15 * 60 + 40),
            SectionSlot(7, 16 * 60, 16 * 60 + 45),
            SectionSlot(8, 16 * 60 + 55, 17 * 60 + 40),
            SectionSlot(9, 19 * 60, 19 * 60 + 45),
            SectionSlot(10, 19 * 60 + 55, 20 * 60 + 40)
        )
        fun periodForMinute(min: Int): Int = when {
            min < 12 * 60 -> 0
            min < 18 * 60 -> 1
            else -> 2
        }

        // 1. Distinct character image & audio resources for Taffy and Naiwa
        assertNotEquals(ScheduleEasterEggCharacter.TAFFY.drawableRes, ScheduleEasterEggCharacter.NAIWA.drawableRes)
        assertNotEquals(ScheduleEasterEggCharacter.TAFFY.soundRes, ScheduleEasterEggCharacter.NAIWA.soundRes)

        // 2. Disabled switch immediately returns emptyList
        val sampleDay = CalendarDayInfo(2026, 9, 7, dayOfWeek = 1, isToday = true)
        assertTrue(
            ScheduleEasterEggGenerator.generateForDay(
                day = sampleDay,
                sections = sections,
                periodForMinute = ::periodForMinute,
                dayTimedOccurrences = emptyList(),
                enabled = false,
                seed = 12345L
            ).isEmpty()
        )

        // 3. Strictly NEVER overlaps real courses across 500 independent seeds
        val occupiedCourse = CourseItem(
            id = "egg_occ_1",
            title = "高等数学",
            location = "A101",
            teacher = "王老师",
            dayOfWeek = 1,
            startMinute = 8 * 60,
            endMinute = 9 * 60 + 40,
            startSection = 1,
            endSection = 2,
            usesCustomTime = false,
            startWeek = 1,
            endWeek = 16,
            source = CourseSource.MANUAL
        )
        val occupiedOccurrence = DayCourseOccurrence(
            course = occupiedCourse,
            day = sampleDay,
            startMinuteOnDay = 8 * 60,
            endMinuteOnDay = 9 * 60 + 40,
            renderAsAllDay = false
        )
        for (s in 1L..500L) {
            val eggs = ScheduleEasterEggGenerator.generateForDay(
                day = sampleDay,
                sections = sections,
                periodForMinute = ::periodForMinute,
                dayTimedOccurrences = listOf(occupiedOccurrence),
                enabled = true,
                seed = s
            )
            eggs.forEach { egg ->
                assertFalse(
                    "Easter egg must NEVER overlap real course slot",
                    egg.startMinute < occupiedOccurrence.endMinuteOnDay && egg.endMinute > occupiedOccurrence.startMinuteOnDay
                )
            }
        }

        // 4. Deterministic stability: repeated generation for same date & seed produces identical results
        val firstRun = ScheduleEasterEggGenerator.generateForDay(
            day = sampleDay,
            sections = sections,
            periodForMinute = ::periodForMinute,
            dayTimedOccurrences = emptyList(),
            enabled = true,
            seed = 987654321L
        )
        val secondRun = ScheduleEasterEggGenerator.generateForDay(
            day = sampleDay,
            sections = sections,
            periodForMinute = ::periodForMinute,
            dayTimedOccurrences = emptyList(),
            enabled = true,
            seed = 987654321L
        )
        assertEquals(firstRun, secondRun)

        // 5. Empirical probability check over 4,000 days (20,000 candidate blank slots -> ~1% spawn, ~50/50 chars)
        var totalSlots = 0
        var totalSpawned = 0
        var taffyCount = 0
        var naiwaCount = 0
        for (d in 0 until 4000) {
            val year = 2026 + (d / 336)
            val month = ((d % 336) / 28) + 1
            val dayOfMonth = (d % 28) + 1
            val day = CalendarDayInfo(year, month, dayOfMonth, (d % 7) + 1, false)
            val candidates = ScheduleEasterEggGenerator.buildCandidateBlankSlots(sections, ::periodForMinute, emptyList())
            assertEquals(5, candidates.size) // 1-2, 3-4, 5-6, 7-8, 9-10 (never crossing periods)
            totalSlots += candidates.size
            val eggs = ScheduleEasterEggGenerator.generateForDay(
                day = day,
                sections = sections,
                periodForMinute = ::periodForMinute,
                dayTimedOccurrences = emptyList(),
                enabled = true,
                seed = 20261207L
            )
            totalSpawned += eggs.size
            taffyCount += eggs.count { it.character == ScheduleEasterEggCharacter.TAFFY }
            naiwaCount += eggs.count { it.character == ScheduleEasterEggCharacter.NAIWA }
        }
        val spawnRate = totalSpawned.toDouble() / totalSlots.toDouble()
        assertTrue("Expected spawn rate near 1%, got $spawnRate ($totalSpawned/$totalSlots)", spawnRate in 0.007..0.014)
        assertTrue(
            "Both characters should appear in balanced proportions: taffy=$taffyCount, naiwa=$naiwaCount",
            taffyCount > 60 && naiwaCount > 60
        )

        // 6. Per-refresh reroll produces distinct seeds every time while enabled
        val rolled1 = ScheduleEasterEggSettings.reroll()
        val rolled2 = ScheduleEasterEggSettings.reroll()
        val rolled3 = ScheduleEasterEggSettings.reroll()
        assertNotEquals(rolled1, rolled2)
        assertNotEquals(rolled2, rolled3)
        assertEquals(rolled3, ScheduleEasterEggSettings.state.value.seed)
    }

    private class FakeCalendarGateway : SystemCalendarGateway {
        private var nextId = 100L
        val events = LinkedHashMap<Long, CalendarEventPayload>()
        var failDeleteForId: Long? = null

        fun seedExternalUserEvent(calendarId: Long, payload: CalendarEventPayload): Long {
            val id = nextId++
            events[id] = payload
            return id
        }

        override fun eventExists(eventId: Long): Boolean = eventId in events

        override fun insertEvent(calendarId: Long, payload: CalendarEventPayload): Long {
            val id = nextId++
            events[id] = payload
            return id
        }

        override fun updateEvent(eventId: Long, payload: CalendarEventPayload): Boolean {
            if (eventId !in events) return false
            events[eventId] = payload
            return true
        }

        override fun deleteEventById(eventId: Long): Boolean {
            if (failDeleteForId == eventId) return false
            return events.remove(eventId) != null
        }
    }

    private class FakeScheduleDao : HomeworkDao {
        private var reminderConfig: CourseReminderConfigEntity? = null
        private val triggered = LinkedHashMap<String, TriggeredCourseReminderEntity>()
        private val alarms = LinkedHashMap<String, ScheduledCourseAlarmEntity>()
        private val widgets = LinkedHashMap<Int, ScheduleWidgetStateEntity>()
        private val exports = LinkedHashMap<String, CalendarExportEventEntity>()

        override fun observeCourses(): Flow<List<ChaoxingCourseEntity>> = MutableStateFlow(emptyList())
        override suspend fun allCourses(): List<ChaoxingCourseEntity> = emptyList()
        override suspend fun upsertCourses(list: List<ChaoxingCourseEntity>) = Unit
        override fun observeTasks(): Flow<List<HomeworkTaskEntity>> = MutableStateFlow(emptyList())
        override suspend fun allTasks(): List<HomeworkTaskEntity> = emptyList()
        override suspend fun getTask(key: String): HomeworkTaskEntity? = null
        override suspend fun upsertTasks(list: List<HomeworkTaskEntity>) = Unit
        override suspend fun deletePreviewDemoTasks() = Unit
        override suspend fun pruneOrphanQuestions() = Unit
        override suspend fun pruneOrphanAttachments() = Unit
        override suspend fun deleteStaleTasksInCourse(courseId: String, keepKeys: List<String>) = Unit
        override suspend fun deleteAllTasksInCourse(courseId: String) = Unit
        override suspend fun addHistory(entry: StatusHistoryEntity) = Unit
        override suspend fun historyForTask(taskKey: String): List<StatusHistoryEntity> = emptyList()
        override fun observeAllQuestions(): Flow<List<HomeworkQuestionEntity>> = MutableStateFlow(emptyList())
        override suspend fun getQuestionsForTask(taskKey: String): List<HomeworkQuestionEntity> = emptyList()
        override suspend fun deleteQuestionsForTask(taskKey: String) = Unit
        override suspend fun upsertQuestions(list: List<HomeworkQuestionEntity>) = Unit
        override fun observeAllAttachments(): Flow<List<HomeworkAttachmentEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAttachmentsForTask(taskKey: String): List<HomeworkAttachmentEntity> = emptyList()
        override suspend fun upsertAttachments(list: List<HomeworkAttachmentEntity>) = Unit
        override fun observeLocalFiles(): Flow<List<LocalFileEntity>> = MutableStateFlow(emptyList())
        override suspend fun allLocalFiles(): List<LocalFileEntity> = emptyList()
        override suspend fun getLocalFile(localFileId: String): LocalFileEntity? = null
        override suspend fun findLocalFileByObjectId(objectId: String): LocalFileEntity? = null
        override suspend fun findLocalFilesByObjectId(objectId: String): List<LocalFileEntity> = emptyList()
        override suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity? = null
        override suspend fun findLocalFilesByAttachmentId(attachmentId: String): List<LocalFileEntity> = emptyList()
        override suspend fun findLocalFileByContentUri(contentUri: String): LocalFileEntity? = null
        override suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity? = null
        override suspend fun upsertLocalFile(entity: LocalFileEntity) = Unit
        override suspend fun upsertLocalFiles(entities: List<LocalFileEntity>) = Unit
        override suspend fun updateLocalFileAssociations(localFileId: String, courseId: String, courseName: String, linkedCourseKey: String, subjectCode: String, taskKey: String, taskTitle: String) = Unit
        override suspend fun updateLocalFileCourseAssociation(localFileId: String, courseId: String, courseName: String, linkedCourseKey: String) = Unit
        override suspend fun updateTaskWorkParams(key: String, cpi: String, workId: String, workAnswerId: String, oldWorkId: String, workEnc: String, answerUrl: String, updatedAt: Long) = Unit
        override suspend fun deleteLocalFileById(localFileId: String) = Unit
        override suspend fun deleteLocalFilesByIds(localFileIds: List<String>) = Unit
        override fun observeHomeworkCollections(): Flow<List<HomeworkCollectionEntity>> = MutableStateFlow(emptyList())
        override suspend fun allHomeworkCollections(): List<HomeworkCollectionEntity> = emptyList()
        override suspend fun getHomeworkCollectionByTaskKey(taskKey: String): HomeworkCollectionEntity? = null
        override suspend fun getHomeworkCollectionById(collectionId: String): HomeworkCollectionEntity? = null
        override suspend fun upsertHomeworkCollection(collection: HomeworkCollectionEntity) = Unit
        override suspend fun deleteHomeworkCollectionById(collectionId: String) = Unit
        override fun observeAllCollectionAttachments(): Flow<List<CollectionAttachmentEntity>> = MutableStateFlow(emptyList())
        override suspend fun getCollectionAttachments(collectionId: String): List<CollectionAttachmentEntity> = emptyList()
        override suspend fun getCollectionAttachmentById(collectionAttachmentId: String): CollectionAttachmentEntity? = null
        override suspend fun findCollectionAttachmentByObjectId(collectionId: String, objectId: String): CollectionAttachmentEntity? = null
        override suspend fun findCollectionAttachmentByAttachmentId(collectionId: String, attachmentId: String): CollectionAttachmentEntity? = null
        override suspend fun upsertCollectionAttachment(attachment: CollectionAttachmentEntity) = Unit
        override suspend fun deleteCollectionAttachmentById(collectionAttachmentId: String) = Unit
        override suspend fun deleteCollectionAttachmentsForCollection(collectionId: String) = Unit
        override fun observeAllCollectionPreviewPages(): Flow<List<CollectionPreviewPageEntity>> = MutableStateFlow(emptyList())
        override suspend fun getPagesForCollectionAttachment(collectionAttachmentId: String): List<CollectionPreviewPageEntity> = emptyList()
        override suspend fun getPagesForCollection(collectionId: String): List<CollectionPreviewPageEntity> = emptyList()
        override suspend fun upsertCollectionPreviewPages(pages: List<CollectionPreviewPageEntity>) = Unit
        override suspend fun deleteCollectionPreviewPageById(pageId: String) = Unit
        override suspend fun deleteCollectionPreviewPagesForAttachment(collectionAttachmentId: String) = Unit
        override suspend fun deleteCollectionPreviewPagesForCollection(collectionId: String) = Unit
        override fun observeReminderConfig(): Flow<CourseReminderConfigEntity?> = MutableStateFlow(reminderConfig)
        override suspend fun getReminderConfig(): CourseReminderConfigEntity? = reminderConfig
        override suspend fun upsertReminderConfig(config: CourseReminderConfigEntity) { reminderConfig = config }
        override suspend fun hasTriggeredReminder(instanceKey: String): Boolean = instanceKey in triggered
        override suspend fun markReminderTriggered(entry: TriggeredCourseReminderEntity) { triggered[entry.instanceKey] = entry }
        override suspend fun pruneOldTriggeredReminders(olderThanMillis: Long) { triggered.entries.removeIf { it.value.startTimeMillis < olderThanMillis } }
        override suspend fun allScheduledAlarms(): List<ScheduledCourseAlarmEntity> = alarms.values.toList()
        override suspend fun upsertScheduledAlarms(alarms: List<ScheduledCourseAlarmEntity>) { alarms.forEach { this.alarms[it.instanceKey] = it } }
        override suspend fun clearAllScheduledAlarms() { alarms.clear() }
        override suspend fun getWidgetState(appWidgetId: Int): ScheduleWidgetStateEntity? = widgets[appWidgetId]
        override suspend fun upsertWidgetState(state: ScheduleWidgetStateEntity) { widgets[state.appWidgetId] = state }
        override suspend fun deleteWidgetState(appWidgetId: Int) { widgets.remove(appWidgetId) }
        override fun observeCalendarExportEvents(): Flow<List<CalendarExportEventEntity>> = MutableStateFlow(exports.values.sortedBy { it.startTimeMillis })
        override suspend fun allCalendarExportEvents(): List<CalendarExportEventEntity> = exports.values.sortedBy { it.startTimeMillis }
        override suspend fun getCalendarExportEvent(instanceKey: String): CalendarExportEventEntity? = exports[instanceKey]
        override suspend fun upsertCalendarExportEvent(event: CalendarExportEventEntity) { exports[event.instanceKey] = event }
        override suspend fun upsertCalendarExportEvents(events: List<CalendarExportEventEntity>) { events.forEach { exports[it.instanceKey] = it } }
        override suspend fun deleteCalendarExportEvent(instanceKey: String) { exports.remove(instanceKey) }
        override suspend fun clearAllCalendarExportEvents() { exports.clear() }
        override suspend fun clearAllTasks() = Unit
        override suspend fun clearAllCourses() = Unit
        override suspend fun clearAllQuestions() = Unit
        override suspend fun clearAllAttachments() = Unit
    }
}
