package com.zhixu.app

import com.zhixu.app.data.auth.PacketCaptureManager
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.schedule.PortalBatchFetchOutcome
import com.zhixu.app.data.schedule.PortalFetchOutcome
import com.zhixu.app.data.schedule.PzhZhixingScheduleProvider
import com.zhixu.app.data.schedule.YearMonth
import com.zhixu.app.data.schedule.ZxEventParser
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.vpn.PortalCaptureVpnService
import com.zhixu.app.data.vpn.TargetTrafficFilter
import com.zhixu.app.domain.auth.AuthErrorCategory
import com.zhixu.app.domain.auth.JwtInspector
import com.zhixu.app.domain.auth.LocalCaptureProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.Calendar

class AuthAndSyncUnitTest {

    private fun buildSampleJwt(expEpochSec: Long, iatEpochSec: Long = 1_700_000_000L): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
        val payload = enc.encodeToString(
            """{"sub":"student01","iat":$iatEpochSec,"exp":$expEpochSec}""".toByteArray(Charsets.UTF_8)
        )
        return "$header.$payload.dummySignaturePart"
    }

    @Test
    fun portalCredentials_parsesProxyCaptureFormatAndRedactsSecrets() {
        val secretCookie = ".ASPXAUTH=SUPER_SECRET_COOKIE_XYZ; ASP.NET_SessionId=SESS_998877"
        val secretBearer = buildSampleJwt(expEpochSec = 2_000_000_000L)
        val rawJson = """
            {
              "captured_at": "2026-12-02 20:30:00",
              "host": "zx.campus-demo.test",
              "header": "$secretCookie",
              "authorization": "$secretBearer",
              "auth_scheme": "Bearer",
              "auth_seen_on": "/api/Sch/GetMyEvents"
            }
        """.trimIndent()

        val parsed = PortalCredentials.parseFromJson(rawJson).getOrThrow()
        assertEquals(secretCookie, parsed.cookieHeader)
        assertEquals(secretBearer, parsed.bearerToken)
        assertEquals("zx.campus-demo.test", parsed.host)
        assertTrue(parsed.hasCookie)
        assertTrue(parsed.hasBearer)
        assertTrue(parsed.hasValidHost)
        assertTrue(parsed.isUsableForApi)

        // Strict security check: toString() and toSafeMetadata() must never expose raw secrets
        val redacted = parsed.toString()
        assertFalse("toString must not leak cookie", redacted.contains("SUPER_SECRET_COOKIE_XYZ"))
        assertFalse("toString must not leak bearer", redacted.contains("dummySignaturePart"))

        val meta = parsed.toSafeMetadata(nowMillis = 1_800_000_000_000L)
        assertTrue(meta.hasAspxAuthCookie)
        assertTrue(meta.hasSessionIdCookie)
        assertEquals(2, meta.cookieCount)
        assertTrue(meta.isJwtBearer)
        assertEquals("HS256", meta.jwtAlgorithm)
        assertFalse(meta.isLocallyExpired)
        assertFalse("metadata must not leak secrets", meta.toString().contains("SUPER_SECRET_COOKIE_XYZ"))
        assertFalse("metadata must not leak bearer", meta.toString().contains("dummySignaturePart"))
    }

    @Test
    fun portalCredentials_parsesCookieEditorArrayFormat() {
        val arrJson = """
            [
              {"name": ".ASPXAUTH", "value": "ABC123"},
              {"name": "ASP.NET_SessionId", "value": "DEF456"}
            ]
        """.trimIndent()

        val parsed = PortalCredentials.parseFromJson(arrJson).getOrThrow()
        assertEquals(".ASPXAUTH=ABC123; ASP.NET_SessionId=DEF456", parsed.cookieHeader)
        assertFalse(parsed.hasBearer)
        assertFalse(parsed.isUsableForApi)
    }

    @Test
    fun jwtInspector_detectsValidExpiredAndOpaqueTokens() {
        val nowMs = 1_800_000_000_000L
        val validJwt = buildSampleJwt(expEpochSec = 1_800_007_200L) // +2h
        val expiredJwt = buildSampleJwt(expEpochSec = 1_799_990_000L) // past

        val validInfo = JwtInspector.inspect("Bearer $validJwt", nowMs)
        assertNotNull(validInfo)
        assertFalse(validInfo!!.isExpired)
        assertEquals("HS256", validInfo.algorithm)
        assertTrue(validInfo.remainingText!!.contains("剩余"))

        val expiredInfo = JwtInspector.inspect(expiredJwt, nowMs)
        assertNotNull(expiredInfo)
        assertTrue(expiredInfo!!.isExpired)
        assertEquals("已过期", expiredInfo.remainingText)

        assertNull(JwtInspector.inspect("not-a-jwt-opaque-token", nowMs))
    }

    @Test
    fun apiClient_recentMonthsHandlesCenteredFiveMonthWindowAndYearBoundary() {
        val client = ZxPortalApiClient()
        assertEquals(5, ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT)

        // Default 5-month window for 2026-12: Oct, Nov, Dec 2026 + Jan, Feb 2027
        val dec2026 = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 4)
        }
        assertEquals(
            listOf(
                YearMonth(2026, 10),
                YearMonth(2026, 11),
                YearMonth(2026, 12),
                YearMonth(2027, 1),
                YearMonth(2027, 2)
            ),
            client.recentMonths(baseCalendar = dec2026)
        )
        assertEquals("2026年10月 - 2027年2月", client.formatRangeSummary(5, dec2026))

        // Cross-year boundary centered on Jan 2027
        val jan2027 = Calendar.getInstance().apply {
            clear()
            set(2027, Calendar.JANUARY, 15)
        }
        assertEquals(
            listOf(
                YearMonth(2026, 11),
                YearMonth(2026, 12),
                YearMonth(2027, 1),
                YearMonth(2027, 2),
                YearMonth(2027, 3)
            ),
            client.recentMonths(baseCalendar = jan2027, count = 5)
        )
        assertEquals(
            listOf(YearMonth(2026, 12), YearMonth(2027, 1), YearMonth(2027, 2)),
            client.recentMonths(baseCalendar = jan2027, count = 3)
        )
    }

    @Test
    fun eventParser_parsesNestedBareAspNetDatesAndDeduplicates() {
        val timeConfig = ScheduleTimeConfigState()
        // 2026-12-07 is a Monday
        val mondayMorningCal = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 7, 8, 0, 0)
        }
        val mondayMorningEndCal = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 7, 9, 40, 0)
        }

        val payload1 = """
            {
              "code": 0,
              "data": [
                {
                  "id": "evt-100",
                  "title": "编译原理",
                  "location": "明理楼 302",
                  "teacher": "李老师",
                  "start": "/Date(${mondayMorningCal.timeInMillis})/",
                  "end": "/Date(${mondayMorningEndCal.timeInMillis})/"
                },
                {
                  "id": "evt-200",
                  "title": "创新实验讲座",
                  "room": "学术报告厅",
                  "start": "2026-12-09 14:30:00",
                  "end": "2026-12-09 16:00:00"
                }
              ]
            }
        """.trimIndent()

        // Duplicate evt-100 in overlapping month payload + bare array format
        val payload2 = """
            [
              {
                "id": "evt-100",
                "title": "编译原理",
                "location": "明理楼 302",
                "start": "/Date(${mondayMorningCal.timeInMillis})/",
                "end": "/Date(${mondayMorningEndCal.timeInMillis})/"
              }
            ]
        """.trimIndent()

        val emptyPayload = """{"code":0,"data":null}"""

        val courses = ZxEventParser.parseMonthlyPayloads(listOf(payload1, payload2, emptyPayload), timeConfig)
        assertEquals(2, courses.size)

        val compiler = courses.first { it.remoteId == "evt-100" }
        assertEquals("编译原理", compiler.title)
        assertEquals("明理楼 302", compiler.location)
        assertEquals(1, compiler.dayOfWeek)
        assertEquals(8 * 60, compiler.startMinute)
        assertEquals(9 * 60 + 40, compiler.endMinute)
        assertEquals("08:00", compiler.startTimeRaw)
        assertEquals("09:40", compiler.endTimeRaw)
        assertTrue("Synced remote times always override default section timings", compiler.usesCustomTime)
        assertEquals(CourseSource.SYNCED, compiler.source)

        val lecture = courses.first { it.remoteId == "evt-200" }
        assertEquals(3, lecture.dayOfWeek) // 2026-12-09 is Wednesday
        assertTrue(lecture.usesCustomTime)
        assertEquals(14 * 60 + 30, lecture.startMinute)
        assertEquals(16 * 60, lecture.endMinute)
    }

    @Test
    fun scheduleState_mergeSyncedCoursesIsIdempotentAndPreservesManualCourses() {
        val state = ScheduleUiState(ScheduleTimeConfigState())
        // Initially has demo courses
        assertTrue(state.courses.any { it.source == CourseSource.DEMO })

        // User adds a manual course
        val manual = CourseItem(
            id = "manual_1",
            title = "自习打卡",
            location = "图书馆 4F",
            teacher = "",
            dayOfWeek = 5,
            startMinute = 9 * 60,
            endMinute = 11 * 60,
            startSection = null,
            endSection = null,
            usesCustomTime = true,
            startWeek = 1,
            endWeek = 18,
            tag = "自习",
            colorIndex = 2,
            source = CourseSource.MANUAL
        )
        state.addCourse(manual)

        // Incoming synced list replaces DEMO placeholders but preserves MANUAL
        val syncedBatch = listOf(
            CourseItem(
                id = "sync_a",
                title = "软件工程",
                location = "教二 105",
                teacher = "王教授",
                dayOfWeek = 2,
                startMinute = 8 * 60,
                endMinute = 9 * 60 + 40,
                startSection = 1,
                endSection = 2,
                usesCustomTime = false,
                startWeek = 1,
                endWeek = 16,
                tag = "必修",
                colorIndex = 1,
                source = CourseSource.SYNCED,
                remoteId = "r-softeng"
            )
        )

        state.mergeSyncedCourses(syncedBatch)
        assertEquals(2, state.courses.size)
        assertTrue(state.courses.none { it.source == CourseSource.DEMO })
        assertTrue(state.courses.any { it.id == "manual_1" && it.source == CourseSource.MANUAL })
        assertTrue(state.courses.any { it.remoteId == "r-softeng" && it.source == CourseSource.SYNCED })

        // Repeated merge is 100% idempotent (zero duplicates)
        state.mergeSyncedCourses(syncedBatch)
        assertEquals(2, state.courses.size)

        // Empty incoming response must NEVER wipe existing courses
        val count = state.mergeSyncedCourses(emptyList())
        assertEquals(0, count)
        assertEquals(2, state.courses.size)
        assertTrue(state.demoCoursesCleared)
    }

    @Test
    fun scheduleState_demoCoursesOnlyClearedAfterValidSyncAndNeverRegenerate() {
        val state = ScheduleUiState(ScheduleTimeConfigState())
        val initialCount = state.courses.size
        assertTrue(initialCount >= 15)
        assertFalse(state.demoCoursesCleared)

        // Add user manual course before first sync
        val manual = CourseItem(
            id = "manual_keep",
            title = "考研英语复习",
            location = "图书馆 3F",
            teacher = "",
            dayOfWeek = 3,
            startMinute = 18 * 60,
            endMinute = 19 * 60 + 30,
            startSection = null,
            endSection = null,
            usesCustomTime = true,
            startWeek = 1,
            endWeek = 20,
            tag = "自习",
            colorIndex = 3,
            source = CourseSource.MANUAL
        )
        state.addCourse(manual)

        // 1. Empty or malformed sync MUST NOT clear demo or manual courses
        assertEquals(0, state.mergeSyncedCourses(emptyList()))
        assertFalse(state.demoCoursesCleared)
        assertEquals(initialCount + 1, state.courses.size)

        val invalidCourse = manual.copy(id = "bad_1", title = "   ", source = CourseSource.SYNCED)
        assertEquals(0, state.mergeSyncedCourses(listOf(invalidCourse)))
        assertFalse(state.demoCoursesCleared)
        assertEquals(initialCount + 1, state.courses.size)

        // Strict parser rejects malformed non-JSON payloads
        assertTrue(ZxEventParser.parseMonthlyPayloadsStrict(listOf("<<<INVALID>>>"), ScheduleTimeConfigState()).isFailure)

        // 2. First verified valid sync clears ALL preset demo courses across ALL weeks while preserving MANUAL
        val realSynced = listOf(
            CourseItem(
                id = "sync_real_1",
                title = "数据库系统",
                location = "博学楼 201",
                teacher = "林教授",
                dayOfWeek = 1,
                startMinute = 8 * 60,
                endMinute = 9 * 60 + 40,
                startSection = 1,
                endSection = 2,
                usesCustomTime = false,
                startWeek = 1,
                endWeek = 16,
                tag = "同步",
                colorIndex = 0,
                source = CourseSource.SYNCED,
                remoteId = "portal-db-01"
            )
        )
        assertEquals(1, state.mergeSyncedCourses(realSynced))
        assertTrue(state.demoCoursesCleared)
        assertTrue("ALL preset DEMO courses must be removed across all weeks", state.courses.none { it.source == CourseSource.DEMO })
        assertEquals(2, state.courses.size)
        assertTrue(state.courses.any { it.id == "manual_keep" && it.source == CourseSource.MANUAL })
        assertTrue(state.courses.any { it.remoteId == "portal-db-01" && it.source == CourseSource.SYNCED })

        // 3. Simulated restart / persistence restore MUST NOT regenerate demo courses even if saved list is empty or has stale demo
        val restartedState = ScheduleUiState(ScheduleTimeConfigState())
        restartedState.replaceFromPersistence(emptyList(), demoCleared = true)
        assertTrue(restartedState.demoCoursesCleared)
        assertTrue(restartedState.courses.isEmpty())

        val restartedWithStaleDemo = ScheduleUiState(ScheduleTimeConfigState())
        val strayDemo = CourseItem("c1", "高等数学 A", "教三", "张", 1, 480, 580, 1, 2, false, 1, 18, "必修", 0, CourseSource.DEMO)
        restartedWithStaleDemo.replaceFromPersistence(listOf(strayDemo, manual), demoCleared = true)
        assertEquals(1, restartedWithStaleDemo.courses.size)
        assertTrue(restartedWithStaleDemo.courses.none { it.source == CourseSource.DEMO })
        assertEquals("manual_keep", restartedWithStaleDemo.courses.first().id)
    }

    @Test
    fun apiClient_distinguishesSuccessExpiredRedirectHtmlAndServerError() {
        var mode = "json"
        var lastAuthHeader: String? = null
        var lastCookieHeader: String? = null
        var lastUaHeader: String? = null

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/Sch/GetMyEvents") { exchange ->
            lastAuthHeader = exchange.requestHeaders.getFirst("Authorization")
            lastCookieHeader = exchange.requestHeaders.getFirst("Cookie")
            lastUaHeader = exchange.requestHeaders.getFirst("User-Agent")

            when (mode) {
                "json" -> {
                    val bytes = """{"code":0,"data":[{"id":"1","title":"算法设计","start":"2026-12-07 08:00:00","end":"2026-12-07 09:40:00"}]}"""
                        .toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }

                "401" -> {
                    exchange.responseHeaders.add("WWW-Authenticate", "Bearer")
                    exchange.sendResponseHeaders(401, -1)
                }

                "302" -> {
                    exchange.responseHeaders.add("Location", "/Login/Index")
                    exchange.sendResponseHeaders(302, -1)
                }

                "html" -> {
                    val bytes = "<html><body>请在企业微信中打开</body></html>".toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }

                "500" -> {
                    val bytes = "Internal Server Error".toByteArray(Charsets.UTF_8)
                    exchange.sendResponseHeaders(500, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()

        try {
            val port = server.address.port
            val client = ZxPortalApiClient(
                baseUrl = "http://127.0.0.1:$port",
                connectTimeoutMs = 3000,
                readTimeoutMs = 3000,
                interRequestDelayMs = 0L
            )
            val cred = PortalCredentials(
                cookieHeader = ".ASPXAUTH=TEST_AUTH",
                bearerToken = "TEST_BEARER_TOKEN"
            )
            val ym = YearMonth(2026, 12)

            // 1. 200 JSON -> Success + verify headers sent
            mode = "json"
            val ok = client.fetchSingleMonth(cred, ym)
            assertTrue(ok is PortalFetchOutcome.Success)
            assertEquals("Bearer TEST_BEARER_TOKEN", lastAuthHeader)
            assertEquals(".ASPXAUTH=TEST_AUTH", lastCookieHeader)
            assertTrue(lastUaHeader.orEmpty().contains("wxwork"))

            // 2. 401 -> SessionExpired
            mode = "401"
            assertTrue(client.fetchSingleMonth(cred, ym) is PortalFetchOutcome.SessionExpired)

            // 3. 302 -> SessionExpired (must NOT follow redirects)
            mode = "302"
            assertTrue(client.fetchSingleMonth(cred, ym) is PortalFetchOutcome.SessionExpired)

            // 4. 200 HTML -> SessionExpired
            mode = "html"
            assertTrue(client.fetchSingleMonth(cred, ym) is PortalFetchOutcome.SessionExpired)

            // 5. 500 -> ServerError (must NOT be misclassified as SessionExpired!)
            mode = "500"
            val err = client.fetchSingleMonth(cred, ym)
            assertTrue(err is PortalFetchOutcome.ServerError)
            assertEquals(500, (err as PortalFetchOutcome.ServerError).statusCode)

            // 6. Missing Bearer -> immediate SessionExpired without sending request
            val noBearer = PortalCredentials(cookieHeader = ".ASPXAUTH=ONLY_COOKIE", bearerToken = "")
            assertTrue(client.fetchSingleMonth(noBearer, ym) is PortalFetchOutcome.SessionExpired)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun eventParser_mapsExactGetMyEventsSchemaTypesMultilineTextAndFallbackDedup() {
        val timeConfig = ScheduleTimeConfigState()
        val payload = """
            [
              {
                "eventId": "ev-course-1",
                "title": "数据结构与算法",
                "location": "博学楼 305",
                "text": "第12周课程\n请携带实验手册",
                "typeId": "1",
                "typeName": "课务类",
                "startDate": "2026-12-07",
                "endDate": "2026-12-07",
                "startTime": "08:05",
                "endTime": "09:45",
                "allDay": false,
                "recurring": null,
                "color": "#E53935",
                "status": "normal",
                "userId": "u1001",
                "isBusinessEvent": true,
                "userName": "张三",
                "receivers": ["u1001"],
                "shareFromUserId": null
              },
              {
                "eventId": "ev-exam-2",
                "title": "操作系统期末考试",
                "location": "二教 101 考场",
                "text": "闭卷考试\n携带学生证与身份证",
                "typeId": "2",
                "typeName": "考务类",
                "startDate": "2026-12-08",
                "endDate": "2026-12-08",
                "startTime": "14:00",
                "endTime": "16:00",
                "allDay": false,
                "recurring": false,
                "color": "#3A82F6",
                "status": "confirmed",
                "userId": "u1001",
                "isBusinessEvent": true
              },
              {
                "eventId": null,
                "title": "学科竞赛全天集训",
                "location": "创新中心",
                "text": "全天开放机房",
                "typeId": "9",
                "typeName": "科研竞赛",
                "startDate": "2026-12-09",
                "endDate": "2026-12-09",
                "startTime": "",
                "endTime": "",
                "allDay": true,
                "color": "#149E92",
                "userId": "u1001",
                "isBusinessEvent": false
              },
              {
                "eventId": null,
                "title": "学科竞赛全天集训",
                "location": "创新中心",
                "text": "全天开放机房",
                "typeId": "9",
                "typeName": "科研竞赛",
                "startDate": "2026-12-09",
                "endDate": "2026-12-09",
                "startTime": "",
                "endTime": "",
                "allDay": true,
                "color": "#149E92",
                "userId": "u1001",
                "isBusinessEvent": false
              }
            ]
        """.trimIndent()

        val parsed = ZxEventParser.parseMonthPayloadsWithSource(
            monthPayloads = listOf(YearMonth(2026, 12) to payload),
            timeConfig = timeConfig
        ).getOrThrow()

        // Duplicate null-eventId item must be deduplicated cleanly via fallback composite key
        assertEquals(3, parsed.size)

        // 1. 课务类 with red color must STILL classify as COURSE (never judge solely by color!)
        val course = parsed.first { it.remoteId == "ev-course-1" }
        assertEquals(ScheduleEventType.COURSE, course.eventType)
        assertEquals("课务类", course.displayTypeName)
        assertEquals("第12周课程\n请携带实验手册", course.notes)
        assertEquals("2026-12-07", course.startDate)
        assertEquals("2026-12-07", course.endDate)
        assertEquals("08:05", course.startTimeRaw)
        assertEquals("09:45", course.endTimeRaw)
        assertEquals("2026-12", course.sourceMonthKey)
        assertEquals(true, course.isBusinessEvent)
        assertTrue(course.extraRawJson.orEmpty().contains("userName"))

        // Remote actual time overrides user default section timings even if Section 1 changes!
        timeConfig.sections[0] = timeConfig.sections[0].copy(
            startMinute = 8 * 60 + 30,
            endMinute = 9 * 60 + 15
        )
        assertEquals(8 * 60 + 5 to 9 * 60 + 45, course.resolvedTimeRange(timeConfig))

        // 2. 考务类 with blue color must STILL classify as EXAM (independent of color!)
        val exam = parsed.first { it.remoteId == "ev-exam-2" }
        assertEquals(ScheduleEventType.EXAM, exam.eventType)
        assertEquals("考务类", exam.displayTypeName)
        assertEquals("闭卷考试\n携带学生证与身份证", exam.notes)
        assertEquals("#3A82F6", CoursePalette.normalizeHex(exam.remoteColorHex))

        // 3. Unknown typeName preserves raw typeName with OTHER type and allDay = true
        val other = parsed.first { it.title == "学科竞赛全天集训" }
        assertNull(other.remoteId)
        assertEquals(ScheduleEventType.OTHER, other.eventType)
        assertEquals("科研竞赛", other.displayTypeName)
        assertTrue(other.isAllDay)
    }

    @Test
    fun courseProjection_handlesMultiDayCrossDayAndAllDayAccurately() {
        val timeConfig = ScheduleTimeConfigState()
        val multiDayEvent = CourseItem(
            id = "md-1",
            title = "金工实习",
            location = "工程训练中心",
            teacher = "",
            dayOfWeek = 1,
            startMinute = 13 * 60 + 30,
            endMinute = 11 * 60 + 30,
            usesCustomTime = true,
            source = CourseSource.SYNCED,
            remoteId = "ev-md-1",
            typeName = "课务类",
            startDate = "2026-12-07",
            endDate = "2026-12-09",
            startTimeRaw = "13:30",
            endTimeRaw = "11:30",
            isAllDay = false
        )

        val mon = CalendarDayInfo(2026, 12, 7, 1, false)
        val tue = CalendarDayInfo(2026, 12, 8, 2, false)
        val wed = CalendarDayInfo(2026, 12, 9, 3, false)
        val thu = CalendarDayInfo(2026, 12, 10, 4, false)

        val monOcc = multiDayEvent.projectOntoDay(mon, 14, timeConfig)
        assertNotNull(monOcc)
        assertFalse(monOcc!!.renderAsAllDay)
        assertEquals(13 * 60 + 30, monOcc.startMinuteOnDay)
        assertEquals("跨天开始", monOcc.spanPositionLabel)

        val tueOcc = multiDayEvent.projectOntoDay(tue, 14, timeConfig)
        assertNotNull(tueOcc)
        assertTrue("Middle day of multi-day span renders in All-Day strip", tueOcc!!.renderAsAllDay)
        assertEquals("跨天持续", tueOcc.spanPositionLabel)

        val wedOcc = multiDayEvent.projectOntoDay(wed, 14, timeConfig)
        assertNotNull(wedOcc)
        assertFalse(wedOcc!!.renderAsAllDay)
        assertEquals(11 * 60 + 30, wedOcc.endMinuteOnDay)
        assertEquals("跨天结束", wedOcc.spanPositionLabel)

        assertNull("Day outside endDate must not render event", multiDayEvent.projectOntoDay(thu, 14, timeConfig))
    }

    @Test
    fun apiClient_resilientBatchPreservesFailedMonthDataOnPartialFailure() {
        val capturedQueries = mutableListOf<String>()
        val capturedReferers = mutableListOf<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/Sch/GetMyEvents") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            capturedQueries.add(query)
            capturedReferers.add(exchange.requestHeaders.getFirst("Referer").orEmpty())

            when {
                query.contains("month=10") -> {
                    val bytes = """[{"eventId":"oct-1","title":"十月课程","location":"A101","typeName":"课务类","startDate":"2026-10-12","endDate":"2026-10-12","startTime":"08:00","endTime":"09:40","allDay":false}]"""
                        .toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }

                query.contains("month=11") -> {
                    val bytes = "Temporary 500".toByteArray(Charsets.UTF_8)
                    exchange.sendResponseHeaders(500, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }

                query.contains("month=12") -> {
                    val bytes = """[{"eventId":"dec-1","title":"十二月考试","location":"考场B","typeName":"考务类","startDate":"2026-12-08","endDate":"2026-12-08","startTime":"14:00","endTime":"16:00","allDay":false}]"""
                        .toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }

                else -> {
                    val bytes = """[]""".toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()

        try {
            val port = server.address.port
            val client = ZxPortalApiClient(
                baseUrl = "http://127.0.0.1:$port",
                connectTimeoutMs = 3000,
                readTimeoutMs = 3000,
                interRequestDelayMs = 0L
            )
            val dec2026 = Calendar.getInstance().apply {
                clear()
                set(2026, Calendar.DECEMBER, 4)
            }
            assertEquals("2026年10月 - 2027年2月", client.formatRangeSummary(5, dec2026))

            val cred = PortalCredentials(cookieHeader = ".ASPXAUTH=OK", bearerToken = "TOK")
            val outcome = runBlocking {
                client.fetchRecentMonthsResilient(
                    credentials = cred,
                    monthCount = 5,
                    perMonthRetries = 0,
                    baseCalendar = dec2026
                )
            }

            assertTrue(outcome is PortalBatchFetchOutcome.BatchResult)
            val batch = outcome as PortalBatchFetchOutcome.BatchResult
            assertTrue(batch.isPartialFailure)
            assertEquals(4, batch.succeededMonths.size)
            assertEquals(1, batch.failedMonths.size)
            assertEquals(YearMonth(2026, 11), batch.failedMonths.first().first)
            assertTrue(capturedQueries.all { it.contains("showRejectEvent=false") })
            assertTrue(capturedReferers.all { it.endsWith("/Schedule/Schedule/MyCalendar") })

            // Verify partial merge preserves existing November synced course while adding Oct + Dec
            val timeConfig = ScheduleTimeConfigState()
            val state = ScheduleUiState(timeConfig)
            val existingNov = CourseItem(
                id = "sync_nov_old",
                title = "十一月保留课程",
                location = "旧教室",
                teacher = "",
                dayOfWeek = 2,
                startMinute = 10 * 60,
                endMinute = 11 * 60 + 40,
                usesCustomTime = true,
                source = CourseSource.SYNCED,
                remoteId = "nov-old-1",
                startDate = "2026-11-10",
                endDate = "2026-11-10",
                sourceMonthKey = "2026-11"
            )
            state.mergeSyncedCourses(listOf(existingNov), setOf("2026-11"), fullRangeSucceeded = true)

            val parsed = ZxEventParser.parseMonthPayloadsWithSource(batch.succeededMonths, timeConfig).getOrThrow()
            state.mergeSyncedCourses(
                incoming = parsed,
                succeededMonthKeys = batch.succeededMonths.map { it.first.key }.toSet(),
                fullRangeSucceeded = !batch.isPartialFailure
            )

            assertEquals(3, state.courses.size)
            assertTrue("Old November course must be preserved on partial failure", state.courses.any { it.remoteId == "nov-old-1" })
            assertTrue(state.courses.any { it.remoteId == "oct-1" })
            assertTrue(state.courses.any { it.remoteId == "dec-1" && it.eventType == ScheduleEventType.EXAM })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun courseColorSystem_sharesColorByTitleDistinguishesDifferentTitlesAndSurvivesSync() {
        val state = ScheduleUiState(ScheduleTimeConfigState())
        val mathMon = CourseItem(
            id = "m1", title = "高等数学", location = "博学楼 201", teacher = "张",
            dayOfWeek = 1, startMinute = 480, endMinute = 580, source = CourseSource.SYNCED,
            remoteId = "r-m1", remoteColorHex = "#3A82F6", startDate = "2026-12-07", endDate = "2026-12-07"
        )
        val mathWed = CourseItem(
            id = "m2", title = "高等数学", location = "博学楼 305", teacher = "张",
            dayOfWeek = 3, startMinute = 480, endMinute = 580, source = CourseSource.SYNCED,
            remoteId = "r-m2", remoteColorHex = "#EC8020", startDate = "2026-12-09", endDate = "2026-12-09"
        )
        val osTue = CourseItem(
            id = "o1", title = "操作系统", location = "明理楼 108", teacher = "陈",
            dayOfWeek = 2, startMinute = 610, endMinute = 710, source = CourseSource.SYNCED,
            remoteId = "r-o1", startDate = "2026-12-08", endDate = "2026-12-08"
        )

        state.mergeSyncedCourses(listOf(mathMon, mathWed, osTue))

        // Same title across different days gets the exact same color; different title gets a distinct color
        val mathColorInitial = state.resolveColorHexFor(mathMon)
        assertEquals(mathColorInitial, state.resolveColorHexFor(mathWed))
        assertFalse("Different course titles must get distinct colors", mathColorInitial == state.resolveColorHexFor(osTue))

        // User customizes color for "高等数学" -> immediately updates ALL same-title courses
        val customHex = "#A855F7"
        state.setUserColorForTitle("高等数学", customHex)
        assertTrue(state.hasUserCustomColor("高等数学"))
        assertEquals(customHex, state.resolveColorHexFor(mathMon))
        assertEquals(customHex, state.resolveColorHexFor(mathWed))

        // Subsequent remote sync with a different remote color MUST NOT overwrite user custom color!
        val resyncedMath = mathMon.copy(remoteColorHex = "#2CA858")
        state.mergeSyncedCourses(listOf(resyncedMath, mathWed, osTue))
        assertEquals(customHex, state.resolveColorHexFor(resyncedMath))
        assertEquals(customHex, state.resolveColorHexFor(mathWed))

        // Simulated restart restore preserves user custom color
        val restored = ScheduleUiState(ScheduleTimeConfigState())
        restored.replaceFromPersistence(
            saved = state.courses.toList(),
            demoCleared = true,
            savedUserColors = state.userTitleColors.toMap(),
            savedAutoColors = state.autoTitleColors.toMap()
        )
        assertEquals(customHex, restored.resolveColorHexFor(resyncedMath))
        assertEquals(state.resolveColorHexFor(osTue), restored.resolveColorHexFor(osTue))
    }

    @Test
    fun portalCredentials_rejectsPlaceholderHostAndExtractsCookieEditorDomain() {
        assertFalse(PortalCredentials.isUsableHost(""))
        assertFalse(PortalCredentials.isUsableHost("portal.example.edu.cn"))
        assertFalse(PortalCredentials.isUsableHost("http://portal.example.edu.cn/Schedule"))
        assertTrue(PortalCredentials.isUsableHost("https://zx.campus-demo.test/Schedule/MyCalendar"))
        assertEquals("zx.campus-demo.test", PortalCredentials.normalizeHost("http://ZX.Campus-Demo.Test/api/Sch/GetMyEvents"))

        val cookieEditorArr = """
            [
              {"name": ".ASPXAUTH", "value": "AUTH_VAL", "domain": ".zx.campus-demo.test"},
              {"name": "ASP.NET_SessionId", "value": "SESS_VAL", "domain": ".zx.campus-demo.test"}
            ]
        """.trimIndent()
        val parsed = PortalCredentials.parseFromJson(cookieEditorArr).getOrThrow()
        assertEquals("zx.campus-demo.test", parsed.host)
        assertTrue(parsed.hasValidHost)

        val provider = PzhZhixingScheduleProvider(ZxPortalApiClient())
        val badHostCred = PortalCredentials(
            cookieHeader = ".ASPXAUTH=OK",
            bearerToken = buildSampleJwt(expEpochSec = 2_000_000_000L),
            host = "portal.example.edu.cn"
        )
        val issue = provider.validateCredentials(badHostCred, nowMillis = 1_800_000_000_000L)
        assertNotNull("Placeholder host must fail credential validation cleanly", issue)
        assertEquals(AuthErrorCategory.MissingCredentials, issue!!.errorCategory)

        val apiClient = ZxPortalApiClient()
        val fetchOutcome = apiClient.fetchSingleMonth(badHostCred, YearMonth(2026, 12))
        assertTrue(fetchOutcome is PortalFetchOutcome.NetworkError)
    }

    @Test
    fun localCaptureProxy_autoDiscoversHostCapturesRequestCookieAndBearerAndForwardsPost() = runBlocking {
        // Real upstream mock portal server
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val receivedPostBody = StringBuilder()
        upstream.createContext("/Login/WxCallback") { ex ->
            val body = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
            receivedPostBody.append(body)
            ex.responseHeaders.add("Set-Cookie", ".ASPXAUTH=OAUTH_COOKIE_A1; path=/; HttpOnly")
            ex.responseHeaders.add("Set-Cookie", "ASP.NET_SessionId=OAUTH_SESS_B2; path=/")
            val resp = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        upstream.createContext("/api/Sch/GetMyEvents") { ex ->
            val resp = """{"code":0,"data":[]}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        upstream.createContext("/unrelated") { ex ->
            val resp = "unrelated-ok".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        upstream.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Auto-discovery mode: targetHost = "" (matches public open-source APK!)
        val proxy = LocalCaptureProxy(targetHost = "", port = 0)
        val manager = PacketCaptureManager("")
        val events = CopyOnWriteArrayList<Pair<PortalCredentials, Boolean>>()

        try {
            proxy.start(scope) { raw, _ ->
                manager.ingestProxyPacket(raw)?.let { events.add(it) }
            }
            var waited = 0
            while (!proxy.state.value.isRunning && waited < 40) {
                delay(25)
                waited++
            }
            assertTrue("LocalCaptureProxy must start on loopback", proxy.state.value.isRunning)
            val proxyObj = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.state.value.port))
            val upstreamPort = upstream.address.port

            // 1. Unrelated plaintext request must NOT be captured
            val unrelatedConn = (URL("http://127.0.0.1:$upstreamPort/unrelated").openConnection(proxyObj) as HttpURLConnection)
            unrelatedConn.setRequestProperty("Authorization", "Bearer UNRELATED_TOKEN")
            assertEquals(200, unrelatedConn.responseCode)
            unrelatedConn.inputStream.use { it.readBytes() }
            unrelatedConn.disconnect()
            assertTrue("Unrelated traffic must not produce credentials", events.isEmpty())

            // 2. Already-logged-in WeCom request: Cookie + Authorization sent in request, NO Set-Cookie in response!
            val sampleJwt = buildSampleJwt(expEpochSec = 2_000_000_000L)
            val apiConn = (URL("http://127.0.0.1:$upstreamPort/api/Sch/GetMyEvents?year=2026&month=12").openConnection(proxyObj) as HttpURLConnection)
            apiConn.setRequestProperty("Cookie", ".ASPXAUTH=EXISTING_ASPX_TOKEN; ASP.NET_SessionId=EXISTING_SESS; NOISE=ignored")
            apiConn.setRequestProperty("Authorization", "Bearer $sampleJwt")
            assertEquals(200, apiConn.responseCode)
            apiConn.inputStream.use { it.readBytes() }
            apiConn.disconnect()

            delay(100)
            val completed = events.lastOrNull { it.second }
            assertNotNull("Already-logged-in session must capture complete credentials from request Cookie + Bearer", completed)
            val (cred, isComplete) = completed!!
            assertTrue(isComplete)
            assertEquals("127.0.0.1:$upstreamPort", cred.host)
            assertEquals(sampleJwt, cred.bearerToken)
            assertTrue(cred.cookieHeader.contains(".ASPXAUTH=EXISTING_ASPX_TOKEN"))
            assertTrue(cred.cookieHeader.contains("ASP.NET_SessionId=EXISTING_SESS"))
            assertFalse("Non-essential noise cookies must be stripped", cred.cookieHeader.contains("NOISE"))

            // 3. POST OAuth callback body must be forwarded intact through proxy
            val postConn = (URL("http://127.0.0.1:$upstreamPort/Login/WxCallback").openConnection(proxyObj) as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            val payload = "code=wx_oauth_code_123&state=verify_ok"
            postConn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            assertEquals(200, postConn.responseCode)
            postConn.inputStream.use { it.readBytes() }
            postConn.disconnect()
            assertEquals(payload, receivedPostBody.toString())

            // Verify zero secret leakage in UI snapshot & proxy state
            assertFalse(manager.snapshot.value.toString().contains("EXISTING_ASPX_TOKEN"))
            assertFalse(proxy.state.value.toString().contains("EXISTING_ASPX_TOKEN"))
        } finally {
            proxy.stop()
            scope.cancel()
            upstream.stop(0)
        }
    }

    @Test
    fun vpnActions_and_manualCredentials_matchZhixuPackageAndValidateHost() {
        assertTrue(PortalCaptureVpnService.ACTION_START.startsWith("com.zhixu.app."))
        assertTrue(PortalCaptureVpnService.ACTION_STOP.startsWith("com.zhixu.app."))
        assertTrue(PortalCaptureVpnService.EXTRA_TARGET_HOST.startsWith("com.zhixu.app."))

        val manager = PacketCaptureManager("")
        // Rejects missing or placeholder host
        assertTrue(manager.buildManualCredentials(".ASPXAUTH=A", "B", "").isFailure)
        assertTrue(manager.buildManualCredentials(".ASPXAUTH=A", "B", "portal.example.edu.cn").isFailure)

        // Accepts real user-provided host (normalizing URL format)
        val ok = manager.buildManualCredentials(
            cookieHeader = ".ASPXAUTH=A; ASP.NET_SessionId=S",
            bearerToken = "Bearer TOKEN_VAL",
            host = "http://ZX.Campus-Demo.Test/Schedule"
        ).getOrThrow()
        assertEquals("zx.campus-demo.test", ok.host)
        assertEquals("TOKEN_VAL", ok.bearerToken)
        assertTrue(ok.hasValidHost)
    }
}
