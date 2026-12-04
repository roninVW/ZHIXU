package com.liquidglass.app

import com.liquidglass.app.data.auth.PortalCredentials
import com.liquidglass.app.data.schedule.CqjtuApiClient
import com.liquidglass.app.data.schedule.CqjtuCurriculumParser
import com.liquidglass.app.data.schedule.CqjtuFetchOutcome
import com.liquidglass.app.data.schedule.CqjtuScheduleProvider
import com.liquidglass.app.data.schedule.ScheduleProviderOutcome
import com.liquidglass.app.data.schedule.ScheduleSyncRequest
import com.liquidglass.app.feature.schedule.model.CalendarDayInfo
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.model.CourseSource
import com.liquidglass.app.feature.schedule.model.ScheduleSchoolSource
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import com.liquidglass.app.feature.schedule.model.ScheduleUiState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference

class CqjtuScheduleUnitTest {

    @Test
    fun parseCurriculum_mapsAllDocumentedFieldsPreservesExtrasAndPrioritizesWeekDetails() {
        val timeConfig = ScheduleTimeConfigState()
        val sampleJson = """
            {
              "code": "1",
              "Msg": "success",
              "data": [
                {
                  "courses": [
                    {
                      "jx0408id": "202520262001001",
                      "kch": "CS302",
                      "courseName": "数据结构与算法分析",
                      "teacherName": "王教授",
                      "weekDay": 1,
                      "classWeek": "4-15",
                      "classWeekDetails": ",4,6,8,10,12,14,",
                      "classTime": "10102",
                      "startTime": "08:20",
                      "endTIme": "10:00",
                      "buildingName": "A01教学楼",
                      "classroomName": "A01122",
                      "location": "南岸校区旧字段",
                      "ktmc": "软件工程2301;软件工程2302;计算机2301",
                      "khfs": "考试",
                      "coursesNote": "上机请自带笔记本电脑"
                    },
                    {
                      "jx0408id": "202520262001001",
                      "courseName": "数据结构与算法分析",
                      "teacherName": "王教授",
                      "weekDay": 3,
                      "classWeek": "4-15",
                      "classWeekDetails": ",4,5,6,7,8,9,10,11,12,13,14,15,",
                      "classTime": "301020304",
                      "startTime": "08:20",
                      "endTIme": "11:55",
                      "buildingName": "",
                      "classroomName": "",
                      "location": "双福实验中心 B402",
                      "ktmc": "软件工程2301",
                      "khfs": "考查",
                      "coursesNote": ""
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = CqjtuCurriculumParser.parseCurriculumStrict(sampleJson, timeConfig)
        assertTrue("Valid CQJTU payload must succeed", result.isSuccess)
        val courses = result.getOrThrow()
        assertEquals("Two slots sharing same jx0408id must both be retained", 2, courses.size)

        val mon = courses.first { it.dayOfWeek == 1 }
        assertEquals("数据结构与算法分析", mon.title)
        assertEquals("王教授", mon.teacher)
        assertEquals("A01教学楼 A01122", mon.location)
        assertEquals("A01教学楼", mon.buildingName)
        assertEquals("A01122", mon.classroomName)
        assertEquals("软件工程2301;软件工程2302;计算机2301", mon.classGroup)
        assertEquals("考试", mon.assessmentMethod)
        assertEquals("上机请自带笔记本电脑", mon.notes)
        assertEquals(ScheduleSchoolSource.CQJTU.id, mon.providerId)
        assertEquals(1, mon.startSection)
        assertEquals(2, mon.endSection)
        assertEquals(8 * 60 + 20, mon.startMinute)
        assertEquals(10 * 60, mon.endMinute)
        assertEquals("08:20", mon.startTimeRaw)
        assertEquals("10:00", mon.endTimeRaw)
        assertEquals(listOf(4, 6, 8, 10, 12, 14), mon.activeWeeks)
        // Must strictly follow classWeekDetails (even weeks only), NOT full 4..15 range
        assertTrue(mon.isActiveInWeek(4))
        assertFalse(mon.isActiveInWeek(5))
        assertTrue(mon.isActiveInWeek(14))
        assertFalse(mon.isActiveInWeek(15))
        // Extra fields preserved verbatim in extraRawJson
        assertNotNull(mon.extraRawJson)
        val extras = JSONObject(mon.extraRawJson!!)
        assertEquals("202520262001001", extras.optString("jx0408id"))
        assertEquals("CS302", extras.optString("kch"))

        val wed = courses.first { it.dayOfWeek == 3 }
        assertEquals("Missing building/classroom must fall back to location", "双福实验中心 B402", wed.location)
        assertEquals(1, wed.startSection)
        assertEquals(4, wed.endSection)
        assertEquals("1-4 节", wed.sectionLabel(timeConfig))
        assertEquals(8 * 60 + 20, wed.startMinute)
        assertEquals(11 * 60 + 55, wed.endMinute)
        assertEquals((4..15).toList(), wed.activeWeeks)
    }

    @Test
    fun parseClassTimeAndFallback_handlesEdgeCasesWithoutDroppingCourse() {
        val timeConfig = ScheduleTimeConfigState()

        // Standard Qiangzhi encodings
        val p1 = CqjtuCurriculumParser.parseClassTimeCode("10102", expectedWeekDay = 1)
        assertEquals(1, p1?.embeddedWeekDay)
        assertEquals(listOf(1, 2), p1?.sections)

        val p2 = CqjtuCurriculumParser.parseClassTimeCode("5091011", expectedWeekDay = 5)
        assertEquals(5, p2?.embeddedWeekDay)
        assertEquals(listOf(9, 10, 11), p2?.sections)

        val p3 = CqjtuCurriculumParser.parseClassTimeCode("0304", expectedWeekDay = 2)
        assertNull(p3?.embeddedWeekDay)
        assertEquals(listOf(3, 4), p3?.sections)

        // Clock string must NEVER be parsed as section numbers
        assertNull(CqjtuCurriculumParser.parseClassTimeCode("08:20-10:00", expectedWeekDay = 1))

        // Corrupt classTime with valid startTime + endTIme MUST keep course on timeline
        val fallbackJson = """
            {
              "courses": [
                {
                  "courseName": "工程实训",
                  "teacherName": "李老师",
                  "weekDay": 2,
                  "classWeek": "1-8(单)",
                  "classWeekDetails": "",
                  "classTime": "INVALID_CODE",
                  "startTime": "14:00",
                  "endTIme": "17:30",
                  "buildingName": "实训楼",
                  "classroomName": "实训楼205",
                  "ktmc": "机械2301",
                  "khfs": "考查"
                }
              ]
            }
        """.trimIndent()

        val parsed = CqjtuCurriculumParser.parseCurriculumStrict(fallbackJson, timeConfig).getOrThrow()
        assertEquals(1, parsed.size)
        val c = parsed.first()
        assertNull("Unparseable classTime leaves startSection null", c.startSection)
        assertNull("Unparseable classTime leaves endSection null", c.endSection)
        assertTrue(c.usesCustomTime)
        assertEquals(14 * 60, c.startMinute)
        assertEquals(17 * 60 + 30, c.endMinute)
        assertEquals("Duplicate building prefix must not be repeated", "实训楼205", c.location)
        assertEquals("Empty classWeekDetails falls back to classWeek odd range", listOf(1, 3, 5, 7), c.activeWeeks)
    }

    @Test
    fun scheduleState_schoolIsolationAndCustomTeachingWeekFilterWorkWithoutDataLoss() {
        val timeConfig = ScheduleTimeConfigState()
        val state = ScheduleUiState(timeConfig)

        // 1. Add user manual course
        val manual = CourseItem(
            id = "manual_study",
            title = "考研自习",
            location = "图书馆 3F",
            teacher = "",
            dayOfWeek = 1,
            startMinute = 19 * 60,
            endMinute = 21 * 60,
            startWeek = 1,
            endWeek = 20,
            source = CourseSource.MANUAL
        )
        state.addCourse(manual)

        // 2. Sync PZHU course (dated 2026-12-07 Monday)
        val pzhuCourse = CourseItem(
            id = "sync_pzhu_1",
            title = "高等数学",
            location = "明理楼 101",
            teacher = "张老师",
            dayOfWeek = 1,
            startMinute = 8 * 60,
            endMinute = 9 * 60 + 40,
            usesCustomTime = true,
            source = CourseSource.SYNCED,
            remoteId = "same_id_100",
            startDate = "2026-12-07",
            endDate = "2026-12-07",
            sourceMonthKey = "2026-12",
            providerId = ScheduleSchoolSource.PZHU_ZHIXING.id
        )
        state.mergeSyncedCourses(
            incoming = listOf(pzhuCourse),
            succeededMonthKeys = setOf("2026-12"),
            fullRangeSucceeded = true,
            providerId = ScheduleSchoolSource.PZHU_ZHIXING.id
        )

        // 3. Switch to CQJTU and sync CQJTU course with the SAME title and remoteId
        state.selectSchoolSource(ScheduleSchoolSource.CQJTU)
        val cqjtuCourse = CourseItem(
            id = "sync_cqjtu_1",
            title = "高等数学",
            location = "A01教学楼 A01122",
            teacher = "赵教授",
            dayOfWeek = 1,
            startMinute = 8 * 60 + 20,
            endMinute = 10 * 60,
            startSection = 1,
            endSection = 2,
            usesCustomTime = true,
            startWeek = 4,
            endWeek = 6,
            activeWeeks = listOf(4, 6), // Week 5 skipped!
            source = CourseSource.SYNCED,
            remoteId = "same_id_100",
            providerId = ScheduleSchoolSource.CQJTU.id
        )
        state.mergeSyncedCourses(
            incoming = listOf(cqjtuCourse),
            fullRangeSucceeded = true,
            providerId = ScheduleSchoolSource.CQJTU.id,
            replaceAllForProvider = true
        )

        val monday = CalendarDayInfo(2026, 12, 7, dayOfWeek = 1, isToday = false)

        // Set user teaching week = 4 -> CQJTU course + manual course visible; PZHU course isolated!
        state.applyBaseTeachingWeek(4)
        assertEquals(4, state.currentWeekNumber)
        val week4Titles = state.occurrencesForDay(monday).map { "${it.course.title}@${it.course.location}" }
        assertEquals(listOf("高等数学@A01教学楼 A01122", "考研自习@图书馆 3F"), week4Titles)

        // Switch user teaching week = 5 -> CQJTU course NOT active in week 5; manual course still visible!
        state.applyBaseTeachingWeek(5)
        assertEquals(5, state.currentWeekNumber)
        val week5Titles = state.occurrencesForDay(monday).map { it.course.title }
        assertEquals(listOf("考研自习"), week5Titles)

        // Switch back to PZHU -> PZHU course and manual course both intact; CQJTU course isolated!
        state.selectSchoolSource(ScheduleSchoolSource.PZHU_ZHIXING)
        val pzhuDayTitles = state.occurrencesForDay(monday).map { "${it.course.title}@${it.course.location}" }
        assertEquals(listOf("高等数学@明理楼 101", "考研自习@图书馆 3F"), pzhuDayTitles)

        // Failed / empty CQJTU sync must NEVER wipe existing courses
        val mergedEmpty = state.mergeSyncedCourses(
            incoming = emptyList(),
            fullRangeSucceeded = true,
            providerId = ScheduleSchoolSource.CQJTU.id,
            replaceAllForProvider = true
        )
        assertEquals(0, mergedEmpty)
        assertEquals(3, state.courses.size)
    }

    @Test
    fun cqjtuApiClientAndProvider_handlesReal401EnvelopeAndSuccessEndToEnd() = runBlocking {
        val capturedAuth = AtomicReference<String?>(null)
        val capturedToken = AtomicReference<String?>(null)
        val capturedCookie = AtomicReference<String?>(null)
        val responseMode = AtomicReference("REAL_401_500")

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/njwhd/student/curriculum") { exchange ->
            capturedAuth.set(exchange.requestHeaders.getFirst("Authorization"))
            capturedToken.set(exchange.requestHeaders.getFirst("token"))
            capturedCookie.set(exchange.requestHeaders.getFirst("Cookie"))
            exchange.responseHeaders.add("Content-Type", "application/json;charset=UTF-8")

            val (status, body) = when (responseMode.get()) {
                "REAL_401_500" -> 500 to """{"code":"401","Msg":"非法访问：/student/curriculum","data":""}"""
                else -> 200 to """
                    {
                      "code": "1",
                      "Msg": "success",
                      "data": {
                        "courses": [
                          {
                            "courseName": "桥梁工程",
                            "teacherName": "周教授",
                            "weekDay": 2,
                            "classWeek": "1-12",
                            "classWeekDetails": ",1,2,3,4,5,6,7,8,9,10,11,12,",
                            "classTime": "20304",
                            "startTime": "10:20",
                            "endTIme": "12:00",
                            "buildingName": "第一教学楼",
                            "classroomName": "10305",
                            "ktmc": "土木工程2301;土木工程2302",
                            "khfs": "考试",
                            "coursesNote": "携带规范手册"
                          }
                        ]
                      }
                    }
                """.trimIndent()
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val url = "http://127.0.0.1:${server.address.port}/njwhd/student/curriculum?week=&kbjcmsid="
            val client = CqjtuApiClient(endpointUrl = url)
            val provider = CqjtuScheduleProvider(client)
            val creds = PortalCredentials(
                cookieHeader = "JSESSIONID=test_cookie",
                bearerToken = "test_wecom_token"
            )

            // 1. Real CQJTU unauthenticated response (HTTP 500 + {"code":"401","Msg":"非法访问..."}) -> SessionExpired
            val unauth = provider.fetchAndParse(
                ScheduleSyncRequest(
                    credentials = creds,
                    timeConfig = ScheduleTimeConfigState(),
                    monthCount = 5,
                    maxRetries = 0
                )
            )
            assertTrue("HTTP 500 with code=401 must map to SessionExpired", unauth is ScheduleProviderOutcome.SessionExpired)
            assertEquals("Bearer test_wecom_token", capturedAuth.get())
            assertEquals("test_wecom_token", capturedToken.get())
            assertEquals("JSESSIONID=test_cookie", capturedCookie.get())

            // 2. Valid response -> Success with parsed CQJTU course
            responseMode.set("OK")
            val ok = provider.fetchAndParse(
                ScheduleSyncRequest(
                    credentials = creds,
                    timeConfig = ScheduleTimeConfigState(),
                    monthCount = 5,
                    maxRetries = 0
                )
            )
            assertTrue("Valid CQJTU JSON must succeed", ok is ScheduleProviderOutcome.Success)
            val success = ok as ScheduleProviderOutcome.Success
            assertTrue(success.replaceAllForProvider)
            assertEquals(1, success.courses.size)
            val course = success.courses.first()
            assertEquals("桥梁工程", course.title)
            assertEquals("第一教学楼 10305", course.location)
            assertEquals("土木工程2301;土木工程2302", course.classGroup)
            assertEquals("考试", course.assessmentMethod)
            assertEquals(3, course.startSection)
            assertEquals(4, course.endSection)

            // 3. Direct CqjtuApiClient check against missing credentials fails fast
            val missing = client.fetchCurriculumOnce(PortalCredentials(cookieHeader = "", bearerToken = ""))
            assertTrue(missing is CqjtuFetchOutcome.SessionExpired)
        } finally {
            server.stop(0)
        }
    }
}
