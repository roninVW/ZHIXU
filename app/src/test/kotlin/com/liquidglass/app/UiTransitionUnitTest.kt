package com.liquidglass.app

import androidx.compose.ui.unit.dp
import com.liquidglass.app.data.auth.PacketCaptureManager
import com.liquidglass.app.data.auth.PortalCredentials
import com.liquidglass.app.data.vpn.TargetTrafficFilter
import com.liquidglass.app.data.vpn.TunPacketForwarder
import com.liquidglass.app.feature.schedule.model.CalendarDayInfo
import com.liquidglass.app.feature.schedule.model.CourseIdentityMatcher
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.model.DayCourseOccurrence
import com.liquidglass.app.feature.schedule.model.TrackedWeekCourseSlot
import com.liquidglass.app.navigation.AppDestination
import com.liquidglass.app.navigation.PageMotionController
import com.liquidglass.app.ui.components.CollapsingTitleDefaults
import com.liquidglass.app.ui.components.MiuixHalfSheetDefaults
import com.liquidglass.app.ui.components.ProgressiveBlurConfig
import com.liquidglass.app.ui.components.ProgressiveBlurDirection
import com.liquidglass.app.ui.components.ProgressiveTopBarDefaults
import com.liquidglass.app.ui.components.computeContinuousRelayMotion
import com.liquidglass.app.ui.components.computeProgressiveBlurLayers
import com.liquidglass.app.ui.components.computeSingleTitleMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTransitionUnitTest {

    @Test
    fun progressiveTopBar_has12dpBodyBlurAnd160pxEightLayerLinearFeather() {
        assertEquals(50.dp, ProgressiveTopBarDefaults.BarHeight)
        assertEquals(66.dp, CollapsingTitleDefaults.LargeTitleSlotHeight)
        assertEquals(12.dp, ProgressiveTopBarDefaults.ProgressiveMaxBlurRadius)
        assertEquals(160f, ProgressiveTopBarDefaults.ProgressiveFeatherDistancePx, 1e-4f)
        assertEquals(8, ProgressiveTopBarDefaults.ProgressiveLayerCount)

        // Verify physical 160px converts accurately by screen density (NEVER 160dp)
        assertEquals(80f, ProgressiveTopBarDefaults.featherDistanceDpForDensity(2.0f).value, 1e-4f)
        assertEquals(40f, ProgressiveTopBarDefaults.featherDistanceDpForDensity(4.0f).value, 1e-4f)
        assertEquals(160f / 2.625f, ProgressiveTopBarDefaults.featherDistanceDpForDensity(2.625f).value, 1e-3f)

        val maxBlur = 12f
        // Start of 160px feather (0px) -> 12dp blur
        assertEquals(maxBlur, ProgressiveTopBarDefaults.computeLinearDecayBlurDp(0f, maxBlur), 1e-4f)
        // Halfway down the 160px linear feather (80px) -> 6dp
        assertEquals(6f, ProgressiveTopBarDefaults.computeLinearDecayBlurDp(80f, maxBlur), 1e-4f)
        // End of 160px feather (160px) -> exact 0dp blur
        assertEquals(0f, ProgressiveTopBarDefaults.computeLinearDecayBlurDp(160f, maxBlur), 1e-4f)
        assertEquals(0f, ProgressiveTopBarDefaults.computeLinearDecayBlurDp(200f, maxBlur), 1e-4f)

        // Verify strict constant linear slope across 0..160px
        var prev = ProgressiveTopBarDefaults.computeLinearDecayBlurDp(0f, maxBlur)
        val expectedStep = maxBlur / 160f
        for (px in 1..160) {
            val cur = ProgressiveTopBarDefaults.computeLinearDecayBlurDp(px.toFloat(), maxBlur)
            assertEquals("Blur decay must be strictly linear at d=${px}px", expectedStep, prev - cur, 1e-4f)
            prev = cur
        }
    }

    @Test
    fun progressiveBackdropBlur_generatesOverlappingTrapezoidalLayersWithZeroGaps() {
        // Clamps layerCount < 2 safely to 2
        val minConfig = ProgressiveBlurConfig(layerCount = 1, maxBlurRadius = 12.dp)
        assertEquals(2, minConfig.effectiveLayerCount)
        assertEquals(2, computeProgressiveBlurLayers(minConfig).size)

        // Standard 8-layer TopBar config: 12dp max blur, 15dp feather
        val config = ProgressiveBlurConfig(
            direction = ProgressiveBlurDirection.Top,
            layerCount = 8,
            maxBlurRadius = 12.dp,
            featherDistance = 15.dp
        )
        val specs = computeProgressiveBlurLayers(config)
        assertEquals(8, specs.size)

        // Verify strictly linear blur radius step (1.5dp -> 12.0dp)
        specs.forEachIndexed { idx, spec ->
            assertEquals(1.5f * (idx + 1), spec.blurRadius.value, 1e-4f)
            assertEquals(idx == 7, spec.coversSolidBody)
        }

        // Verify adjacent overlapping trapezoidal mask stops (zero seams)
        for (i in 0 until specs.lastIndex) {
            assertEquals(specs[i].stop1, specs[i + 1].stop0, 1e-5f)
            assertEquals(specs[i].stop2, specs[i + 1].stop1, 1e-5f)
            assertEquals(specs[i].stop3, specs[i + 1].stop2, 1e-5f)
        }

        // At u = 0 (bottom edge of 15dp feather), ALL layers are completely transparent -> 0dp blur
        assertTrue(specs.all { it.evaluateMaskAlpha(0f) == 0f })

        // Everywhere inside [1/9, 1.0], at least one layer is at full 1.0 opacity (zero coverage dip)
        val seg = 1f / 9f
        for (step in 0..40) {
            val u = seg + (1f - seg) * (step / 40f)
            val maxAlpha = specs.maxOf { it.evaluateMaskAlpha(u) }
            assertEquals("Coverage must stay seamless at u=$u", 1f, maxAlpha, 1e-4f)
        }

        // Inside solid top bar body (u > 1.0), ONLY the topmost 12dp layer is opaque; layers 0..6 are 0
        for (i in 0 until 7) {
            assertEquals(0f, specs[i].evaluateMaskAlpha(1.5f), 1e-4f)
        }
        assertEquals(1f, specs[7].evaluateMaskAlpha(1.5f), 1e-4f)
    }

    @Test
    fun halfSheet_translatesFullPanelCompletelyOffscreenOnDismiss() {
        val sheetHeightPx = 1120
        val extraMarginPx = 120f
        assertEquals(0f, MiuixHalfSheetDefaults.computePanelTranslationYPx(1f, sheetHeightPx, 1000f, extraMarginPx), 1e-3f)
        assertEquals(
            sheetHeightPx + extraMarginPx,
            MiuixHalfSheetDefaults.computePanelTranslationYPx(0f, sheetHeightPx, 1000f, extraMarginPx),
            1e-3f
        )
        val half = MiuixHalfSheetDefaults.computePanelTranslationYPx(0.5f, sheetHeightPx, 1000f, extraMarginPx)
        assertEquals((sheetHeightPx + extraMarginPx) * 0.5f, half, 1e-3f)
    }

    @Test
    fun mainPageTrack_fourPagesMoveWithZeroPixelSeamAndNaturalCurve() {
        assertEquals(4, AppDestination.entries.size)
        assertTrue(PageMotionController.durationForDistance(1f) in 350..450)
        assertTrue(PageMotionController.durationForDistance(3f) in 350..450)

        val widths = listOf(1080, 1081, 1440, 720, 393)
        for (w in widths) {
            for (step in 0..40) {
                val trackPos = (step / 40f) * 3f
                val offsets = PageMotionController.computeTrackPageOffsetsPx(w, trackPos, 4)
                for (i in 0 until 3) {
                    assertEquals(w, offsets[i + 1] - offsets[i])
                }
            }
        }
    }

    @Test
    fun collapsingPageTitle_singleInstance15xTitleGlidesContinuouslyWithZeroDualFade() {
        // Verify exact 1.5x enlarged typography (18sp->27sp compact, 27sp->40.5sp large)
        assertEquals(27f, CollapsingTitleDefaults.CompactFontSize.value, 0.01f)
        assertEquals(40.5f, CollapsingTitleDefaults.LargeFontSize.value, 0.01f)
        assertEquals(CollapsingTitleDefaults.CompactFontSize.value * 1.5f, CollapsingTitleDefaults.LargeFontSize.value, 0.01f)

        val start = computeSingleTitleMotion(0f)
        val end = computeSingleTitleMotion(1f)
        assertEquals(1f, start.titleScale, 1e-4f)
        assertEquals(40.5f, start.effectiveFontSizeSp, 1e-3f)
        assertEquals(27f / 40.5f, end.titleScale, 1e-4f)
        assertEquals(27f, end.effectiveFontSizeSp, 1e-3f)
        assertTrue("Single title must travel continuously upward into top bar", end.offsetYDp < start.offsetYDp)

        // Single-instance invariant: alpha is ALWAYS 1f, blur is ALWAYS 0f, motion is strictly monotonic
        var prevY = Float.MAX_VALUE
        var prevScale = Float.MAX_VALUE
        for (step in 0..40) {
            val p = step / 40f
            val m = computeSingleTitleMotion(p)
            assertEquals("Single title must NEVER fade out/in (alpha == 1f) at p=$p", 1f, m.alpha, 1e-4f)
            assertEquals("Single title must NEVER be blurred at p=$p", 0f, m.blurDp, 1e-4f)
            assertTrue("Y offset must move monotonically upward at p=$p", m.offsetYDp <= prevY + 1e-4f)
            assertTrue("Scale must shrink monotonically at p=$p", m.titleScale <= prevScale + 1e-4f)
            prevY = m.offsetYDp
            prevScale = m.titleScale
        }

        // Month text content-change relay check (forward & backward)
        for (dir in listOf(1, -1)) {
            for (step in 0..40) {
                val p = step / 40f
                val relay = computeContinuousRelayMotion(p, direction = dir)
                val combined = relay.outgoingAlpha + relay.incomingAlpha
                assertTrue("Month relay must never dip into blank gap (dir=$dir, p=$p)", combined >= 0.82f)
            }
        }
    }

    @Test
    fun courseIdentityMatcher_matchesByTitleLocationTeacherAndPreservesStaticOrMovedSlots() {
        val mon = CalendarDayInfo(2026, 12, 7, 1, false)
        val wed = CalendarDayInfo(2026, 12, 9, 3, false)
        val thu = CalendarDayInfo(2026, 12, 10, 4, false)

        val mathStatic = CourseItem("c1", "高等数学 A", "教三 204", "张教授", 1, 480, 580)
        val osMoved = CourseItem("c2", "操作系统", "教一 108", "陈教授", 3, 840, 940)
        val oldRemoved = CourseItem("c3", "旧研讨课", "理学 B202", "刘助教", 1, 1140, 1240)

        val prevSlots = listOf(
            TrackedWeekCourseSlot("s0", DayCourseOccurrence(mathStatic, mon, false, 480, 580), true),
            TrackedWeekCourseSlot("s1", DayCourseOccurrence(osMoved, wed, false, 840, 940), true),
            TrackedWeekCourseSlot("s2", DayCourseOccurrence(oldRemoved, mon, false, 1140, 1240), true)
        )

        // Next week:
        // - mathStatic stays at exact same day/time (with whitespace difference -> normalized identical!)
        // - osMoved moves from Wed to Thu with same title+location+teacher (blank teacher compatible)
        // - oldRemoved disappears; brandNew appears
        val mathNext = CourseItem("c1_next", "  高等数学  A ", "教三 204 ", "张教授", 1, 480, 580)
        val osNext = CourseItem("c2_next", "操作系统", "教一 108", "", 4, 610, 710)
        val brandNew = CourseItem("c4_new", "软件工程", "信息 506", "孙教授", 3, 610, 710)

        var seq = 10
        val reconciled = CourseIdentityMatcher.reconcileWeekSlots(
            previousActiveSlots = prevSlots,
            nextOccurrences = listOf(
                DayCourseOccurrence(mathNext, mon, false, 480, 580),
                DayCourseOccurrence(osNext, thu, false, 610, 710),
                DayCourseOccurrence(brandNew, wed, false, 610, 710)
            ),
            allocateSlotKey = { "s${seq++}" }
        )

        val rMath = reconciled.first { it.occurrence.course.title.contains("高等数学") }
        assertEquals("Unchanged static course must keep exact slotKey", "s0", rMath.slotKey)
        assertTrue(rMath.isVisible)
        assertFalse(rMath.movedFromPrevious)

        val rOs = reconciled.first { it.occurrence.course.title == "操作系统" }
        assertEquals("Moved same-identity course must retain slotKey for continuous glide", "s1", rOs.slotKey)
        assertTrue(rOs.isVisible)
        assertTrue(rOs.movedFromPrevious)

        val rRemoved = reconciled.first { it.slotKey == "s2" }
        assertFalse("Removed course must transition to isVisible=false for sink+blur exit", rRemoved.isVisible)

        val rAdded = reconciled.first { it.occurrence.course.title == "软件工程" }
        assertEquals("s10", rAdded.slotKey)
        assertTrue(rAdded.isVisible)
    }

    @Test
    fun vpnTargetTrafficFilter_ignoresHttpsAndUnrelatedHostsAndExtractsPortalOnly() {
        val filter = TargetTrafficFilter("zx.pzhu.cn")
        filter.registerKnownTargetIp("218.6.132.10")

        // HTTPS (443) and unrelated IPs must NEVER be inspected
        assertFalse(filter.isCandidatePlaintextHttp("218.6.132.10", 443))
        assertFalse(filter.isCandidatePlaintextHttp("1.1.1.1", 80))
        assertTrue(filter.isCandidatePlaintextHttp("218.6.132.10", 80))

        // Unrelated HTTP host on port 80 is ignored
        val otherReq = "GET /index.html HTTP/1.1\r\nHost: www.example.com\r\nAuthorization: Bearer OTHER\r\n\r\n"
            .toByteArray(Charsets.ISO_8859_1)
        val (otherMatched, otherCreds) = filter.inspectHttpRequest(otherReq)
        assertFalse(otherMatched)
        assertNull(otherCreds)

        // Target zx.pzhu.cn plaintext HTTP request extracts Authorization Bearer
        val portalReq = (
            "GET /api/Sch/GetMyEvents?year=2026&month=12 HTTP/1.1\r\n" +
                "Host: zx.pzhu.cn\r\n" +
                "Authorization: Bearer PORTAL_JWT_123\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val (portalMatched, portalCreds) = filter.inspectHttpRequest(portalReq)
        assertTrue(portalMatched)
        assertNotNull(portalCreds)
        assertEquals("PORTAL_JWT_123", portalCreds!!.bearerToken)

        // Target plaintext HTTP response extracts Set-Cookie
        val portalResp = (
            "HTTP/1.1 302 Found\r\n" +
                "Set-Cookie: .ASPXAUTH=AUTH_COOKIE_VAL; path=/; HttpOnly\r\n" +
                "Set-Cookie: ASP.NET_SessionId=SESS_VAL; path=/\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val respCreds = filter.inspectHttpResponse(portalResp)
        assertNotNull(respCreds)
        assertTrue(respCreds!!.cookieHeader.contains(".ASPXAUTH=AUTH_COOKIE_VAL"))
        assertTrue(respCreds.cookieHeader.contains("ASP.NET_SessionId=SESS_VAL"))
    }

    @Test
    fun tunPacketForwarder_buildsValidIpv4TcpAndUdpChecksums() {
        val src = byteArrayOf(10, 120, 0, 2)
        val dst = byteArrayOf(8, 8, 8, 8)

        val udpPkt = TunPacketForwarder.buildUdpIpPacket(4, src, 51234, dst, 53, byteArrayOf(1, 2, 3, 4), 100)
        assertEquals(20 + 8 + 4, udpPkt.size)
        assertEquals("IPv4 header checksum verification must equal 0", 0, TunPacketForwarder.onesComplementChecksum(udpPkt, 0, 20))

        val tcpPkt = TunPacketForwarder.buildTcpIpPacket(4, dst, 80, src, 45000, 1000L, 2000L, 0x18, "OK".toByteArray(), 101)
        assertEquals(20 + 20 + 2, tcpPkt.size)
        assertEquals("IPv4 header checksum verification must equal 0", 0, TunPacketForwarder.onesComplementChecksum(tcpPkt, 0, 20))
    }

    @Test
    fun packetCaptureManager_filtersOnlyMinimalPortalCredentials() {
        val manager = PacketCaptureManager()
        val step1 = manager.ingestProxyPacket(
            PortalCredentials(
                cookieHeader = ".ASPXAUTH=SECRET_A; TRACKER=999; ASP.NET_SessionId=SECRET_S",
                bearerToken = "Bearer SECRET_BEARER_XYZ",
                host = "zx.pzhu.cn"
            )
        )
        assertNotNull(step1)
        val (cred, complete) = step1!!
        assertTrue(complete)
        assertFalse(cred.cookieHeader.contains("TRACKER"))
        assertFalse(manager.snapshot.value.toString().contains("SECRET_A"))
    }
}
