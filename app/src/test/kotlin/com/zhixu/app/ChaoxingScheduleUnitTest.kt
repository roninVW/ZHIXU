package com.zhixu.app

import com.zhixu.app.data.schedule.ChaoxingLessonParser
import com.zhixu.app.data.schedule.ChaoxingScheduleRepository
import com.zhixu.app.data.schedule.ChaoxingSemesterSyncOutcome
import com.zhixu.app.data.schedule.ChaoxingTimeConfigParser
import com.zhixu.app.data.schedule.ChaoxingWeekCalculator
import com.zhixu.app.data.schedule.ChaoxingWeekParseOutcome
import com.zhixu.app.feature.schedule.components.extractAdvancedDataEntries
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ChaoxingScheduleUnitTest {

    private val sampleTimeArrayJson = """
        [
          "",
          "08:20-09:00",
          "09:05-09:45",
          "10:00-10:40",
          "10:45-11:25",
          "11:30-12:10",
          "14:00-14:40",
          "14:45-15:25",
          "15:40-16:20",
          "16:25-17:05",
          "17:10-17:50",
          "19:00-19:40",
          "19:45-20:25",
          "20:30-21:10"
        ]
    """.trimIndent()

    @Test
    fun timeConfigParser_usesExactIndex1LookupAcrossLunchDinnerGapsAndAppliesToState() {
        val parsed = ChaoxingTimeConfigParser.parseTimeArray(JSONArray(sampleTimeArrayJson))
        assertEquals(13, parsed.slots.size)
        assertEquals(8 * 60 + 20, parsed.slots.first().startMinute)
        assertEquals(21 * 60 + 10, parsed.slots.last().endMinute)

        val timeConfig = ScheduleTimeConfigState()
        assertTrue(timeConfig.applyRemoteSections(parsed.slots))
        assertEquals(13, timeConfig.sectionCount)
        assertEquals("08:20", timeConfig.sections[0].formattedStart)
        assertEquals("12:10", timeConfig.sections[4].formattedEnd)
        assertEquals("14:00", timeConfig.sections[5].formattedStart)
        assertEquals("21:10", timeConfig.sections[12].formattedEnd)
        // Boundaries must sit strictly inside lunch (12:10..14:00) and dinner (17:50..19:00)
        assertTrue(timeConfig.afternoonBoundaryMinute in (12 * 60 + 10)..(14 * 60))
        assertTrue(timeConfig.eveningBoundaryMinute in (17 * 60 + 50)..(19 * 60))

        // Cross-lunch lookup (section 5 + length 2 -> sections 5..6 => 11:30 to 14:40, NOT 11:30 + 2*40m!)
        val crossLunch = ChaoxingTimeConfigParser.resolveLessonTime(5, 2, parsed, timeConfig)
        assertEquals("11:30", crossLunch.startTimeStr)
        assertEquals("14:40", crossLunch.endTimeStr)
        assertEquals(5, crossLunch.startSection)
        assertEquals(6, crossLunch.endSection)
        assertEquals(null, crossLunch.warning)

        // Cross-dinner lookup (section 10 + length 2 -> sections 10..11 => 17:10 to 19:40)
        val crossDinner = ChaoxingTimeConfigParser.resolveLessonTime(10, 2, parsed, timeConfig)
        assertEquals("17:10", crossDinner.startTimeStr)
        assertEquals("19:40", crossDinner.endTimeStr)

        // Out-of-range section must retain lesson with warning instead of crashing or dropping
        val outOfRange = ChaoxingTimeConfigParser.resolveLessonTime(12, 5, parsed, timeConfig)
        assertNotNull(outOfRange.warning)
        assertTrue(outOfRange.endMinute > outOfRange.startMinute)
    }

    @Test
    fun weekCalculator_matchesBeijingTimeFormulaAndParsesComplexWeeksStrings() {
        // 2026-08-31 00:00:00 UTC+8 (Monday of Week 1) = 2026-08-30 16:00:00 UTC
        val firstWeekDateUtc8 = ChaoxingWeekCalculator.utcMidnightMillis(2026, 8, 31) - 8L * 3600_000L

        // Week 1 Monday (2026-08-31) and Sunday (2026-09-06)
        assertEquals(1, ChaoxingWeekCalculator.weekForDateBeijing(2026, 8, 31, firstWeekDateUtc8))
        assertEquals(1, ChaoxingWeekCalculator.weekForDateBeijing(2026, 9, 6, firstWeekDateUtc8))
        // Week 2 Monday (2026-09-07) — even at 00:30 Beijing Time (previous day 16:30 UTC!)
        assertEquals(2, ChaoxingWeekCalculator.weekForDateBeijing(2026, 9, 7, firstWeekDateUtc8))
        val week2Mon0030Beijing = firstWeekDateUtc8 + 7L * 86400_000L + 30L * 60_000L
        assertEquals(2, ChaoxingWeekCalculator.weekForTimestampBeijing(week2Mon0030Beijing, firstWeekDateUtc8))

        // Complex `weeks` string parsing (NEVER blind Number(weeks))
        assertEquals(listOf(14), ChaoxingWeekCalculator.parseWeeksString("14"))
        assertEquals((1..16).toList(), ChaoxingWeekCalculator.parseWeeksString("1-16"))
        assertEquals(listOf(1, 3, 5), ChaoxingWeekCalculator.parseWeeksString("1,3,5"))
        assertEquals(listOf(1, 2, 3, 5, 7, 9), ChaoxingWeekCalculator.parseWeeksString("1-3, 5, 7-9(单)"))
        assertEquals(listOf(2, 4, 6), ChaoxingWeekCalculator.parseWeeksString("1-6(双)"))
    }

    @Test
    fun lessonParser_mapsAllFieldsDedupesByLessonIdPreservesAdvancedDataAndChecksDayMismatch() {
        val firstWeekDate = ChaoxingWeekCalculator.utcMidnightMillis(2026, 8, 31) - 8L * 3600_000L
        val rawJson = """
            {
              "result": 1,
              "msg": "ok",
              "data": {
                "sysTime": ${firstWeekDate + 13L * 7L * 86400_000L + 3600_000L},
                "curriculum": {
                  "maxWeek": 20,
                  "firstWeekDate": $firstWeekDate,
                  "realCurrentWeek": 14,
                  "currentWeek": 14,
                  "lessonTimeConfigArray": $sampleTimeArrayJson
                },
                "lessonArray": [
                  {
                    "lessonId": "L_1001",
                    "courseId": 0,
                    "personId": null,
                    "classId": 0,
                    "name": "数据结构与算法",
                    "teacherName": "王教授",
                    "location": "A01教学楼 A01122",
                    "className": "软工2301;软工2302",
                    "courseNo": "CS302",
                    "beginNumber": 1,
                    "length": 2,
                    "dayOfWeek": 1,
                    "day": "11-30",
                    "wholeDay": "2026-11-30",
                    "weeks": "1-16",
                    "lessonConfigId": "CFG_1",
                    "lessonConfigUuid": "uuid-abc",
                    "weekType": 0,
                    "role": 3,
                    "hideConflict": false,
                    "conflictUuids": "",
                    "extend": "ext-val",
                    "pptObjectId": "ppt-99",
                    "teachLogType": 1,
                    "teachLogUseForm": 0
                  },
                  {
                    "lessonId": "L_1002",
                    "courseId": 0,
                    "personId": 0,
                    "classId": null,
                    "name": "数据结构与算法",
                    "teacherName": "王教授",
                    "location": "实验楼 B402",
                    "className": "软工2301",
                    "courseNo": "CS302",
                    "beginNumber": 6,
                    "length": 2,
                    "dayOfWeek": 4,
                    "wholeDay": "2026-12-02",
                    "weeks": "1,3,5,14",
                    "lessonConfigId": "CFG_2"
                  }
                ]
              }
            }
        """.trimIndent()

        val outcome = ChaoxingLessonParser.parseWeekResponse(rawJson, queriedWeek = 14, fallbackTimeConfig = ScheduleTimeConfigState())
        assertTrue(outcome is ChaoxingWeekParseOutcome.Success)
        val ok = outcome as ChaoxingWeekParseOutcome.Success
        assertEquals(20, ok.meta.maxWeek)
        assertEquals(13, ok.meta.sectionSlots.size)
        // Both lessons have courseId=0 & null/0 personId/classId -> MUST BOTH be retained via unique lessonId!
        assertEquals(2, ok.lessons.size)

        val l1 = ok.lessons.first { it.remoteId == "L_1001" }
        assertEquals("数据结构与算法", l1.title)
        assertEquals("王教授", l1.teacher)
        assertEquals("A01教学楼 A01122", l1.location)
        assertEquals("软工2301;软工2302", l1.classGroup)
        assertEquals("CS302", l1.courseNo)
        assertEquals("0", l1.remoteCourseId)
        assertEquals("CFG_1", l1.lessonConfigId)
        assertEquals("2026-11-30", l1.startDate)
        assertEquals("08:20", l1.startTimeRaw)
        assertEquals("09:45", l1.endTimeRaw)
        assertEquals(1, l1.startSection)
        assertEquals(2, l1.endSection)
        assertEquals((1..16).toList(), l1.activeWeeks)

        // Verify collapsible advanced data exposes all raw technical fields
        val advMap = extractAdvancedDataEntries(l1).toMap()
        assertEquals("L_1001", advMap["lessonId"])
        assertEquals("0", advMap["courseId"])
        assertEquals("CFG_1", advMap["lessonConfigId"])
        assertEquals("uuid-abc", advMap["lessonConfigUuid"])
        assertEquals("ppt-99", advMap["pptObjectId"])

        // Second lesson has wholeDay=2026-12-02 (Wednesday=3) vs dayOfWeek=4 -> preserved with warning!
        val l2 = ok.lessons.first { it.remoteId == "L_1002" }
        assertEquals("14:00", l2.startTimeRaw)
        assertEquals("15:25", l2.endTimeRaw)
        assertEquals(listOf(1, 3, 5, 14), l2.activeWeeks)
        assertTrue("dayOfWeek vs wholeDay mismatch must record warning", ok.warnings.any { it.contains("星期校验异常") })
        assertTrue(extractAdvancedDataEntries(l2).any { it.first == "_dayOfWeekWarning" })
    }

    @Test
    fun repository_traversesMaxWeekPreservesPartialFailuresHandles302AndCancellation() = runBlocking {
        val seenWeeks = CopyOnWriteArrayList<Int>()
        val seenCurTimes = CopyOnWriteArrayList<Long>()
        val seenCookies = CopyOnWriteArrayList<String>()
        val mode = AtomicInteger(0) // 0 = normal (week 2 fails), 1 = 302 login redirect, 2 = slow for cancel

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/pc/curriculum/getMyLessons") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            val params = query.split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx > 0) kv.substring(0, idx) to kv.substring(idx + 1) else null
            }.toMap()
            val week = params["week"]?.toIntOrNull() ?: 1
            val curTime = params["curTime"]?.toLongOrNull() ?: 0L
            seenWeeks.add(week)
            seenCurTimes.add(curTime)
            seenCookies.add(exchange.requestHeaders.getFirst("Cookie").orEmpty())

            when (mode.get()) {
                1 -> {
                    exchange.responseHeaders.add("Location", "https://passport2.chaoxing.com/login?newversion=true")
                    exchange.sendResponseHeaders(302, -1)
                    exchange.close()
                }
                2 -> {
                    Thread.sleep(250)
                    val body = """{"result":1,"data":{"sysTime":1790000000000,"curriculum":{"maxWeek":5,"lessonTimeConfigArray":$sampleTimeArrayJson},"lessonArray":[]}}""".toByteArray()
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                else -> {
                    if (week == 2) {
                        val err = """{"result":0,"msg":"第2周服务繁忙"}""".toByteArray(Charsets.UTF_8)
                        exchange.sendResponseHeaders(200, err.size.toLong())
                        exchange.responseBody.use { it.write(err) }
                    } else {
                        val dayStr = if (week == 1) "2026-08-31" else "2026-09-14"
                        val body = """
                            {
                              "result": 1,
                              "data": {
                                "sysTime": 1788134400000,
                                "curriculum": {
                                  "maxWeek": 3,
                                  "firstWeekDate": 1788105600000,
                                  "lessonTimeConfigArray": $sampleTimeArrayJson
                                },
                                "lessonArray": [
                                  {
                                    "lessonId": "LESSON_W$week",
                                    "courseId": 0,
                                    "name": "高等数学",
                                    "teacherName": "李教授",
                                    "location": "明理楼 101",
                                    "beginNumber": 1,
                                    "length": 2,
                                    "dayOfWeek": 1,
                                    "wholeDay": "$dayStr",
                                    "weeks": "$week"
                                  }
                                ]
                              }
                            }
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                        exchange.sendResponseHeaders(200, body.size.toLong())
                        exchange.responseBody.use { it.write(body) }
                    }
                }
            }
        }
        server.start()

        try {
            val url = "http://127.0.0.1:${server.address.port}/pc/curriculum/getMyLessons"
            val clockCounter = AtomicInteger(1)
            val repo = ChaoxingScheduleRepository(
                cookieProvider = { "_uid=12345; vc3=secret_session" },
                endpointBaseUrl = url,
                clockMillis = { 1_790_000_000_000L + clockCounter.getAndIncrement() * 100L },
                interRequestDelayMs = 10L
            )

            // 1. Full semester sync (maxWeek = 3): week 1 & 3 succeed, week 2 returns result=0 -> preserves weeks 1 & 3!
            val res = repo.syncWeeks(
                fallbackTimeConfig = ScheduleTimeConfigState(),
                probeWeek = 1,
                maxRetriesPerWeek = 0
            )
            assertTrue(res is ChaoxingSemesterSyncOutcome.Success)
            val ok = res as ChaoxingSemesterSyncOutcome.Success
            assertEquals(3, ok.maxWeek)
            assertEquals(setOf(1, 3), ok.succeededWeeks)
            assertEquals(setOf(2), ok.failedWeeks.keys)
            assertEquals("第2周服务繁忙", ok.failedWeeks[2])
            assertEquals(2, ok.courses.size)
            assertEquals(13, ok.syncedSections.size)
            assertTrue("Every request must use a fresh curTime", seenCurTimes.distinct().size == seenCurTimes.size)
            assertTrue("Cookie must be sent on every request", seenCookies.all { it.contains("_uid=12345") })

            // Verify partial-week merge does NOT wipe previously cached week 2 courses or manual/Portal courses!
            val uiState = ScheduleUiState(ScheduleTimeConfigState())
            uiState.addCourse(
                CourseItem("manual_1", "自习", "图书馆", "", 2, 19 * 60, 20 * 60, source = CourseSource.MANUAL)
            )
            uiState.mergeSyncedCourses(
                incoming = listOf(
                    CourseItem(
                        id = "sync_cx_w2_old",
                        title = "旧第2周课",
                        location = "B201",
                        teacher = "周老师",
                        dayOfWeek = 2,
                        startMinute = 8 * 60 + 20,
                        endMinute = 9 * 60 + 45,
                        usesCustomTime = true,
                        source = CourseSource.SYNCED,
                        remoteId = "LESSON_W2_OLD",
                        startDate = "2026-09-08",
                        endDate = "2026-09-08",
                        providerId = ScheduleSchoolSource.CHAOXING_KB.id,
                        sourceWeekNumber = 2
                    )
                ),
                succeededWeeks = setOf(2),
                fullRangeSucceeded = false,
                providerId = ScheduleSchoolSource.CHAOXING_KB.id
            )
            uiState.mergeSyncedCourses(
                incoming = ok.courses,
                succeededWeeks = ok.succeededWeeks, // Only {1, 3} succeeded!
                fullRangeSucceeded = false,
                providerId = ScheduleSchoolSource.CHAOXING_KB.id
            )
            assertTrue("Manual course preserved", uiState.courses.any { it.id == "manual_1" })
            assertTrue("Failed week 2 existing course MUST be preserved", uiState.courses.any { it.remoteId == "LESSON_W2_OLD" })
            assertTrue("Succeeded week 1 & 3 added", uiState.courses.any { it.remoteId == "LESSON_W1" } && uiState.courses.any { it.remoteId == "LESSON_W3" })

            // 2. HTTP 302 redirect to passport2.chaoxing.com/login -> AuthExpired immediately!
            mode.set(1)
            val expired = repo.syncWeeks(fallbackTimeConfig = ScheduleTimeConfigState(), maxRetriesPerWeek = 0)
            assertTrue("302 login redirect must classify as AuthExpired", expired is ChaoxingSemesterSyncOutcome.AuthExpired)

            // 3. Cancellation stops remaining week requests promptly
            mode.set(2)
            seenWeeks.clear()
            var cancelledCaught = false
            val job = launch {
                try {
                    repo.syncWeeks(
                        fallbackTimeConfig = ScheduleTimeConfigState(),
                        explicitWeeks = (1..10).toList(),
                        maxRetriesPerWeek = 0
                    )
                } catch (_: CancellationException) {
                    cancelledCaught = true
                }
            }
            delay(180)
            job.cancel()
            job.join()
            assertTrue("Cancellation should stop before fetching all 10 weeks", seenWeeks.size < 10)
            assertTrue(cancelledCaught || job.isCancelled)
        } finally {
            server.stop(0)
        }
    }
}
