package com.zhixu.app

import com.zhixu.app.data.hitokoto.HitokotoFetchResult
import com.zhixu.app.data.hitokoto.HitokotoQuote
import com.zhixu.app.data.hitokoto.HitokotoRepository
import com.zhixu.app.data.hitokoto.HitokotoSettings
import com.zhixu.app.data.hitokoto.HitokotoTransitionStyle
import com.zhixu.app.feature.hitokoto.HitokotoMotionMath
import com.zhixu.app.feature.hitokoto.HitokotoStateMachine
import com.zhixu.app.feature.hitokoto.HitokotoTextAnimStage
import com.zhixu.app.feature.hitokoto.HitokotoTextSegmenter
import com.zhixu.app.feature.hitokoto.HitokotoTransitionPhase
import com.zhixu.app.ui.components.MiuixHalfSheetDefaults
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class HitokotoAndHalfSheetUnitTest {

    @Test
    fun hitokotoJsonParser_parsesFieldsAndGuardsInvalidPayloads() {
        val valid = """{"id": 1001, "uuid": "abc-1", "hitokoto": "星河滚烫，你是人间理想。", "type": "d", "from": "网络", "from_who": "佚名"}"""
        val q = HitokotoRepository.parseQuoteJson(valid)
        assertNotNull(q)
        assertEquals("星河滚烫，你是人间理想。", q!!.text)
        assertEquals("网络", q.from)
        assertEquals("佚名", q.fromWho)
        assertEquals("—— 佚名 · 《网络》", q.formatAttribution())

        val nullWho = """{"id": 1002, "hitokoto": "清风徐来，水波不兴。", "from": "赤壁赋", "from_who": null}"""
        val q2 = HitokotoRepository.parseQuoteJson(nullWho)
        assertNotNull(q2)
        assertEquals("", q2!!.fromWho)
        assertEquals("—— 《赤壁赋》", q2.formatAttribution())

        assertNull(HitokotoRepository.parseQuoteJson(""))
        assertNull(HitokotoRepository.parseQuoteJson("<html>error</html>"))
        assertNull(HitokotoRepository.parseQuoteJson("""{"id":1,"hitokoto":"   "}"""))
    }

    @Test
    fun hitokotoRepository_fetchesFromOfficialJsonSchemaAndRetainsValidQuoteOnFailure() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}/?encode=json"
        val counter = AtomicInteger(0)
        var failMode = false

        server.createContext("/") { ex ->
            if (failMode) {
                ex.sendResponseHeaders(503, 0)
                ex.responseBody.close()
                return@createContext
            }
            val n = counter.incrementAndGet()
            val body = """{"id":$n,"hitokoto":"第${n}条一言，山高水长。","from":"测试集","from_who":"作者$n"}"""
                .toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val repo = HitokotoRepository(
                settingsStore = null,
                endpointUrl = baseUrl,
                minNetworkIntervalMs = 0L
            )
            val first = repo.nextQuote(null)
            assertNotNull(first)
            assertEquals("第1条一言，山高水长。", first!!.text)

            val second = repo.nextQuote(first)
            assertNotNull(second)
            assertEquals("第2条一言，山高水长。", second!!.text)

            // Network outage: must NEVER return blank; preserves/rotates cached quote cleanly
            failMode = true
            val duringOutage = repo.nextQuote(second)
            assertNotNull(duringOutage)
            assertTrue(duringOutage!!.text.isNotBlank())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun hitokotoSegmenter_splitsByPunctuationAndNeverSplitsWordsOrNumbers() {
        // Simple deterministic char width estimator: CJK = 20px, ASCII = 11px
        fun measure(s: String): Float = s.sumOf { ch -> if (ch.code > 127) 20.0 else 11.0 }.toFloat()

        // Short sentence -> 1 segment
        val shortSegs = HitokotoTextSegmenter.segment("凡是过往，皆为序章。", maxWidthPx = 400f, maxLines = 1, ::measure)
        assertEquals(1, shortSegs.size)

        // Long punctuated Chinese sentence -> splits at punctuation, never starts segment with punctuation
        val longChinese = "愿中国青年都摆脱冷气，只是向上走，不必听自暴自弃者流的话，能做事的做事，能发声的发声。"
        val cnSegs = HitokotoTextSegmenter.segment(longChinese, maxWidthPx = 280f, maxLines = 1, ::measure)
        assertTrue("Expected multiple segments, got $cnSegs", cnSegs.size >= 3)
        cnSegs.forEach { seg ->
            assertFalse("Segment must never start with punctuation: '$seg'", seg.first() in setOf('，', '。', '！', '？'))
        }

        // Mixed English words & numbers without punctuation -> never splits inside "Compose" or "2026.12"
        val mixed = "在2026.12使用JetpackCompose构建优雅的LiquidGlass界面"
        val mixSegs = HitokotoTextSegmenter.segment(mixed, maxWidthPx = 220f, maxLines = 1, ::measure)
        assertTrue(mixSegs.any { it.contains("2026.12") })
        assertTrue(mixSegs.any { it.contains("JetpackCompose") })
        assertTrue(mixSegs.any { it.contains("LiquidGlass") })

        // Adaptive dwell duration stays within bounded reading range
        val shortDwell = HitokotoTextSegmenter.dwellDurationMs("短句。")
        val longDwell = HitokotoTextSegmenter.dwellDurationMs("这是一段包含较多字数的优美长句用来验证阅读停留时间。")
        assertTrue(shortDwell in 3_400L..7_600L)
        assertTrue(longDwell in 3_400L..7_600L)
        assertTrue(longDwell > shortDwell)
    }

    @Test
    fun hitokotoMotionMath_andSettingsMasterSwitchBehavior() {
        // Master switch disables all effective sub-features while preserving stored booleans
        val disabledMaster = HitokotoSettings(
            enabled = false,
            floatingEnabled = true,
            waterTransitionEnabled = true,
            idleTitleTakeoverEnabled = true
        )
        assertFalse(disabledMaster.effectiveFloating)
        assertFalse(disabledMaster.effectiveWaterTransition)
        assertFalse(disabledMaster.effectiveIdleTakeover)
        assertTrue(disabledMaster.floatingEnabled)

        // Water-surface emerge motion: submerged (0) -> clear surface (1)
        val submerged = HitokotoMotionMath.computeWaterSurfaceMotion(0f, waterEffectEnabled = true)
        val surfaced = HitokotoMotionMath.computeWaterSurfaceMotion(1f, waterEffectEnabled = true)
        assertTrue(submerged.offsetYDp > 8f)
        assertTrue(submerged.blurDp > 5f)
        assertEquals(0f, submerged.alpha, 1e-4f)
        assertEquals(0f, surfaced.offsetYDp, 1e-4f)
        assertEquals(0f, surfaced.blurDp, 1e-4f)
        assertEquals(1f, surfaced.alpha, 1e-4f)

        // Water effect disabled -> pure fade with zero vertical movement & zero blur
        val crossfadeMid = HitokotoMotionMath.computeWaterSurfaceMotion(0.5f, waterEffectEnabled = false)
        assertEquals(0f, crossfadeMid.offsetYDp, 1e-4f)
        assertEquals(0f, crossfadeMid.blurDp, 1e-4f)
        assertEquals(0.5f, crossfadeMid.alpha, 1e-4f)

        // Per-character floating: subtle bounded vertical offset, distinct phases across neighbors
        val c0 = HitokotoMotionMath.computeCharacterFloatOffsetDp(0, phaseRad = 0.5f)
        val c1 = HitokotoMotionMath.computeCharacterFloatOffsetDp(1, phaseRad = 0.5f)
        assertNotEquals(c0, c1, 0.01f)
        assertTrue(abs(c0) <= 2.0f)
        assertTrue(abs(c1) <= 2.0f)

        // 10s Idle title takeover: original title fades & blurs out before Hitokoto settles
        assertEquals(10_000L, HitokotoMotionMath.IDLE_TAKEOVER_DELAY_MS)
        val idleStart = HitokotoMotionMath.computeIdleTakeoverMotion(0f, compactYDp = 30f, expandedTitleYDp = 90f)
        val idleMid = HitokotoMotionMath.computeIdleTakeoverMotion(0.55f, compactYDp = 30f, expandedTitleYDp = 90f)
        val idleEnd = HitokotoMotionMath.computeIdleTakeoverMotion(1f, compactYDp = 30f, expandedTitleYDp = 90f)

        assertEquals(1f, idleStart.originalTitleAlpha, 1e-4f)
        assertEquals(0f, idleStart.originalTitleBlurDp, 1e-4f)
        assertEquals(0f, idleMid.originalTitleAlpha, 1e-4f) // Original title gone -> zero overlap!
        assertTrue(idleMid.originalTitleBlurDp > 6f)
        assertEquals(90f, idleEnd.hitokotoOffsetYDp, 0.1f)
        assertEquals(21.5f, idleEnd.hitokotoFontSizeSp, 0.1f)
        assertEquals(1f, idleEnd.attributionAlpha, 1e-4f)
    }

    @Test
    fun miuixHalfSheet_swipeDismissThresholdsAndFlingPhysics() {
        val density = 2.625f
        val sheetHeightPx = 1100

        // Zero or upward drag never dismisses
        assertFalse(MiuixHalfSheetDefaults.shouldDismissOnRelease(0f, sheetHeightPx, 2000f, density))
        assertFalse(MiuixHalfSheetDefaults.shouldDismissOnRelease(-40f, sheetHeightPx, 0f, density))

        // Gentle short pull without fast fling snaps back cleanly
        assertFalse(MiuixHalfSheetDefaults.shouldDismissOnRelease(120f, sheetHeightPx, 100f, density))

        // Pulling beyond 28% of sheet height (308px) dismisses even at 0 velocity
        assertTrue(MiuixHalfSheetDefaults.shouldDismissOnRelease(330f, sheetHeightPx, 0f, density))

        // Fast downward fling with modest downward displacement (>14dp) dismisses
        assertTrue(MiuixHalfSheetDefaults.shouldDismissOnRelease(60f, sheetHeightPx, 1800f, density))
    }

    @Test
    fun randomizedFloatingProfiles_areIndependentStablePerQuoteAndBounded() {
        val p1 = HitokotoMotionMath.generateCharacterProfiles(quoteSeed = 1001L, count = 16)
        val p1Again = HitokotoMotionMath.generateCharacterProfiles(quoteSeed = 1001L, count = 16)
        val p2 = HitokotoMotionMath.generateCharacterProfiles(quoteSeed = 2002L, count = 16)

        // Same quote seed stays 100% stable (never re-randomizes on recomposition)
        assertEquals(p1, p1Again)
        // New quote seed generates distinct independent profiles
        assertNotEquals(p1, p2)

        // Neighboring characters have distinct durations/speeds/trajectories (non-wave)
        val distinctDurations = p1.map { (it.durationSec * 100).toInt() }.distinct().size
        assertTrue("Expected varied durations across characters, got $distinctDurations", distinctDurations >= 10)
        val distinctTrajectories = p1.map { it.trajectoryType }.distinct().size
        assertTrue("Expected multiple trajectory types", distinctTrajectories >= 2)

        // Evaluated 2D drift remains strictly restrained so glyphs never collide
        for (sec in 0..20) {
            val t = sec * 0.37f
            p1.forEach { prof ->
                val dx = HitokotoMotionMath.evaluateFloatXDp(prof, t, amplitudeScale = 1.25f)
                val dy = HitokotoMotionMath.evaluateFloatYDp(prof, t, amplitudeScale = 1.25f)
                assertTrue("Horizontal drift too large: $dx", abs(dx) <= HitokotoMotionMath.MAX_HORIZONTAL_DRIFT_DP + 1e-4f)
                assertTrue("Vertical drift too large: $dy", abs(dy) <= HitokotoMotionMath.MAX_VERTICAL_DRIFT_DP + 1e-4f)
            }
        }
    }

    @Test
    fun semanticLineBreaker_prefersPunctuationAndAlwaysDisplaysAttribution() {
        fun measure(s: String): Float = s.sumOf { ch -> if (ch.code > 127) 20.0 else 11.0 }.toFloat()

        val longQuote = "愿中国青年都摆脱冷气，只是向上走，不必听自暴自弃者流的话，能做事的做事，能发声的发声。"
        val lines = HitokotoTextSegmenter.breakIntoLines(longQuote, maxWidthPx = 300f, ::measure)
        assertTrue("Expected multi-line break, got $lines", lines.size >= 3)
        lines.forEach { line ->
            assertFalse("Line must never start with punctuation: '$line'", line.first() in setOf('，', '。', '！', '？', '；'))
        }
        // First line should end cleanly at a natural Chinese punctuation pause
        assertTrue(
            "Expected punctuation break at end of line 0: '${lines.first()}'",
            lines.first().last() in setOf('，', '。', '！', '？', '；', '、')
        )

        // Always-visible attribution fallback when API leaves author & source empty
        val anonymous = HitokotoQuote(id = "a1", text = "清风不识字，何故乱翻书。", from = "", fromWho = "")
        assertEquals("—— 佚名", anonymous.formatDisplayAttribution())
    }

    @Test
    fun hitokotoStateMachine_enforcesStrictTwoPhaseSwitchAndRecoversOnFailure() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetchCalls = AtomicInteger(0)
            val fetchGate = CompletableDeferred<HitokotoFetchResult>()
            var failNext = false

            val initialQuote = HitokotoQuote(id = "q0", text = "旧句子。", from = "原出处", fromWho = "原作者")
            val nextQuote = HitokotoQuote(id = "q1", text = "新句子，清风徐来。", from = "新出处", fromWho = "新作者")

            val machine = HitokotoStateMachine(
                scope = testScope,
                fetchInitialQuote = { initialQuote },
                fetchSwitchQuote = {
                    fetchCalls.incrementAndGet()
                    if (failNext) {
                        HitokotoFetchResult.Failure("网络失败")
                    } else {
                        fetchGate.await()
                    }
                },
                initialSettings = HitokotoSettings(enabled = true, autoRefreshEnabled = false),
                initialCachedQuote = initialQuote,
                clockElapsedMs = { System.currentTimeMillis() },
                exitWatchdogMs = 0L,
                enterWatchdogMs = 0L
            )

            assertEquals(HitokotoTransitionPhase.Visible, machine.uiState.value.phase)
            assertEquals("旧句子。", machine.uiState.value.currentQuote?.text)

            // 1. User taps -> enters Exiting FIRST, ZERO network fetch triggered yet!
            assertTrue(machine.requestQuoteSwitch())
            val tok1 = machine.uiState.value.transitionToken
            assertEquals(HitokotoTransitionPhase.Exiting, machine.uiState.value.phase)
            assertEquals(0, fetchCalls.get())

            // Rapid duplicate taps during Exiting must be strictly rejected
            assertFalse(machine.requestQuoteSwitch())
            assertEquals(tok1, machine.uiState.value.transitionToken)

            // 2. Exit finishes -> enters Loading and starts network fetch ONLY NOW
            machine.onExitAnimationCompleted(tok1)
            assertEquals(HitokotoTransitionPhase.Loading, machine.uiState.value.phase)
            // Wait briefly for IO coroutine to hit fetchSwitchQuote
            var waits = 0
            while (fetchCalls.get() == 0 && waits < 50) {
                delay(10)
                waits++
            }
            assertEquals(1, fetchCalls.get())
            assertFalse("Duplicate clicks during Loading must be rejected", machine.requestQuoteSwitch())

            // 3. Network resolves -> commits new quote + author atomically & enters Entering ONCE
            fetchGate.complete(HitokotoFetchResult.Success(nextQuote))
            waits = 0
            while (machine.uiState.value.phase != HitokotoTransitionPhase.Entering && waits < 50) {
                delay(10)
                waits++
            }
            assertEquals(HitokotoTransitionPhase.Entering, machine.uiState.value.phase)
            assertEquals("新句子，清风徐来。", machine.uiState.value.currentQuote?.text)
            assertEquals("新作者", machine.uiState.value.currentQuote?.fromWho)

            // Wrong stale token must be ignored
            machine.onEnterAnimationCompleted(tok1 - 1)
            assertEquals(HitokotoTransitionPhase.Entering, machine.uiState.value.phase)

            // 4. Enter finishes -> settles Visible
            machine.onEnterAnimationCompleted(tok1)
            assertEquals(HitokotoTransitionPhase.Visible, machine.uiState.value.phase)

            // 5. Network failure case: preserves current quote, re-enters cleanly, never hangs blank
            failNext = true
            assertTrue(machine.requestQuoteSwitch())
            val tok2 = machine.uiState.value.transitionToken
            machine.onExitAnimationCompleted(tok2)
            waits = 0
            while (machine.uiState.value.phase != HitokotoTransitionPhase.Entering && waits < 50) {
                delay(10)
                waits++
            }
            assertEquals(HitokotoTransitionPhase.Entering, machine.uiState.value.phase)
            assertEquals("新句子，清风徐来。", machine.uiState.value.currentQuote?.text)
            assertNotNull(machine.uiState.value.statusHint)
            machine.onEnterAnimationCompleted(tok2)
            assertEquals(HitokotoTransitionPhase.Visible, machine.uiState.value.phase)

            // 6. Auto-refresh settings respect master switch & safe minute bounds
            machine.updateSettings { it.copy(autoRefreshEnabled = true, autoRefreshIntervalMinutes = 999) }
            assertEquals(HitokotoSettings.MAX_AUTO_REFRESH_MINUTES, machine.uiState.value.settings.autoRefreshIntervalMinutes)
            assertTrue(machine.uiState.value.settings.effectiveAutoRefresh)
            machine.updateSettings { it.copy(enabled = false) }
            assertFalse(machine.uiState.value.settings.effectiveAutoRefresh)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun headerShowcaseLayout_centersExpandedTitleAndAdaptiveExpandedHitokotoWithoutOcclusion() {
        // 1. Short title ("设置" / "作业") -> horizontally centered, zero collision with right actions, tight below Hitokoto
        val shortTitle = HitokotoMotionMath.computeExpandedTitlePlacementPx(
            totalWidthPx = 1080f,
            titleWidthPx = 220f,
            subtitleWidthPx = 380f,
            blockHeightPx = 160f,
            compactBottomPx = 200f,
            contentStartYPx = 500f,
            leadingWidthPx = 0f,
            actionsWidthPx = 220f,
            actionsHeightPx = 90f,
            horizontalMarginPx = 36f,
            verticalPaddingPx = 10f
        )
        assertFalse("Short centered title should not collide with right actions", shortTitle.collidesWithActions)
        assertEquals((1080f - 220f) * 0.5f, shortTitle.titleXPx, 1f)
        assertEquals((1080f - 380f) * 0.5f, shortTitle.subtitleXPx, 1f)
        assertTrue("Tight spacing below compact Hitokoto", shortTitle.topYPx < 290f)

        // 2. Wide title ("2026年11-12月") -> detects right actions, stays centered horizontally & clears actions cleanly
        val wideTitle = HitokotoMotionMath.computeExpandedTitlePlacementPx(
            totalWidthPx = 1080f,
            titleWidthPx = 680f,
            subtitleWidthPx = 420f,
            blockHeightPx = 165f,
            compactBottomPx = 200f,
            contentStartYPx = 510f,
            leadingWidthPx = 0f,
            actionsWidthPx = 340f,
            actionsHeightPx = 90f,
            horizontalMarginPx = 36f,
            verticalPaddingPx = 10f
        )
        assertTrue("Wide centered title overlaps right actions band horizontally", wideTitle.collidesWithActions)
        assertEquals((1080f - 680f) * 0.5f, wideTitle.titleXPx, 1f)
        assertTrue("Must clear measured actions height", wideTitle.topYPx >= 200f + 90f)
        assertTrue("Must remain above content start", wideTitle.topYPx + 165f <= 510f)

        // 3. Expanded Hitokoto (normal 2-line + author = 78dp) -> reclaims compact Hitokoto space, tighter than baseContentStartYDp!
        val normalExpanded = HitokotoMotionMath.computeExpandedHitokotoPlacementDp(
            statusBarTopDp = 36f,
            measuredActionsHeightDp = 34f,
            baseContentStartYDp = 190f,
            expandedContentHeightDp = 78f,
            maxExtraReserveDp = 64f
        )
        assertEquals(0f, normalExpanded.extraHeaderReserveDp, 1e-3f)
        assertTrue(
            "Expanded Hitokoto must remove compact placeholder dead space",
            normalExpanded.requiredContentStartYDp < 190f
        )
        assertTrue("Expanded Hitokoto must clear action bar", normalExpanded.contentTopDp >= normalExpanded.showcaseTopDp)
        assertTrue(
            "Expanded Hitokoto + author must fit cleanly above requiredContentStartYDp",
            normalExpanded.contentTopDp + 78f <= normalExpanded.requiredContentStartYDp
        )

        // 4. Expanded Hitokoto (ultra-long 4-line + author = 136dp) -> dynamically adds exact extraHeaderReserveDp so author stays visible
        val longExpanded = HitokotoMotionMath.computeExpandedHitokotoPlacementDp(
            statusBarTopDp = 36f,
            measuredActionsHeightDp = 34f,
            baseContentStartYDp = 190f,
            expandedContentHeightDp = 136f,
            maxExtraReserveDp = 64f
        )
        assertTrue("Long quote should request smooth extra reserve", longExpanded.extraHeaderReserveDp > 20f)
        val effectiveBottom = longExpanded.requiredContentStartYDp
        assertTrue(
            "Author line must stay completely visible above effective bottom",
            longExpanded.contentTopDp + 136f <= effectiveBottom
        )
    }

    @Test
    fun shatterProfiles_areDeterministicVariedAndMeetExitEnterBoundaryInvariants() {
        val p1 = HitokotoMotionMath.generateShatterProfiles(seed = 4242L, count = 20)
        val p1Again = HitokotoMotionMath.generateShatterProfiles(seed = 4242L, count = 20)
        val p2 = HitokotoMotionMath.generateShatterProfiles(seed = 9898L, count = 20)

        assertEquals(p1, p1Again)
        assertNotEquals(p1, p2)

        // Neighboring characters have distinct delays, varied drop distances, and both tilt signs
        assertTrue(p1.any { it.exitTiltDeg > 0f } && p1.any { it.exitTiltDeg < 0f })
        assertTrue(p1.map { (it.exitDropDp * 10).toInt() }.distinct().size >= 12)
        assertTrue(p1.map { it.exitBlurBucket }.distinct().size == HitokotoMotionMath.SHATTER_BLUR_BUCKET_COUNT)

        for (prof in p1) {
            // Exit start = exact resting baseline
            val exitStart = HitokotoMotionMath.evaluateShatterExit(prof, 0f)
            assertEquals(0f, exitStart.offsetXDp, 1e-4f)
            assertEquals(0f, exitStart.offsetYDp, 1e-4f)
            assertEquals(0f, exitStart.rotationDeg, 1e-4f)
            assertEquals(0f, exitStart.blurDp, 1e-4f)
            assertEquals(1f, exitStart.alpha, 1e-4f)

            // Exit mid = falling downward with tilt, blur, and reduced opacity
            val exitMid = HitokotoMotionMath.evaluateShatterExit(prof, 0.65f)
            assertTrue(exitMid.offsetYDp > 0f)
            assertTrue(abs(exitMid.rotationDeg) > 0f)
            assertTrue(exitMid.blurDp > 0f)
            assertTrue(exitMid.alpha in 0f..0.99f)

            // Exit end = fully dissolved (alpha == 0f)
            val exitEnd = HitokotoMotionMath.evaluateShatterExit(prof, 1f)
            assertEquals(0f, exitEnd.alpha, 1e-4f)
            assertTrue(exitEnd.offsetYDp >= 20f)
            assertTrue(exitEnd.blurDp >= 5.5f)

            // Enter start = invisible, blurred, tilted, misaligned
            val enterStart = HitokotoMotionMath.evaluateShatterEnter(prof, 0f)
            assertEquals(0f, enterStart.alpha, 1e-4f)
            assertTrue(enterStart.blurDp >= 5.5f)
            assertTrue(abs(enterStart.rotationDeg) >= 5f)

            // Enter early = soft low-opacity blurred emergence (no sudden pop-in)
            val enterEarly = HitokotoMotionMath.evaluateShatterEnter(prof, 0.25f)
            assertTrue(enterEarly.alpha in 0.05f..0.95f)
            assertTrue(enterEarly.blurDp > 1f)

            // Enter end = crystal-clear exact resting position (zero residual shift/tilt/blur)
            val enterEnd = HitokotoMotionMath.evaluateShatterEnter(prof, 1f)
            assertEquals(0f, enterEnd.offsetXDp, 1e-4f)
            assertEquals(0f, enterEnd.offsetYDp, 1e-4f)
            assertEquals(0f, enterEnd.rotationDeg, 1e-4f)
            assertEquals(0f, enterEnd.blurDp, 1e-4f)
            assertEquals(1f, enterEnd.alpha, 1e-4f)
        }

        // Bucket blur ramps up on exit and clarifies to 0 on enter
        for (bucket in 0 until HitokotoMotionMath.SHATTER_BLUR_BUCKET_COUNT) {
            assertEquals(0f, HitokotoMotionMath.evaluateShatterBucketBlurDp(bucket, isExiting = true, globalProgress = 0f), 1e-4f)
            assertTrue(HitokotoMotionMath.evaluateShatterBucketBlurDp(bucket, isExiting = true, globalProgress = 1f) > 5f)
            assertTrue(HitokotoMotionMath.evaluateShatterBucketBlurDp(bucket, isExiting = false, globalProgress = 0f) > 5f)
            assertEquals(0f, HitokotoMotionMath.evaluateShatterBucketBlurDp(bucket, isExiting = false, globalProgress = 1f), 1e-4f)
        }
    }

    @Test
    fun hitokotoSettings_default30sRefreshAndTransitionStyleSwitchingDoesNotResetQuote() = runBlocking {
        val defaults = HitokotoSettings()
        assertTrue(defaults.autoRefreshEnabled)
        assertEquals(30, defaults.autoRefreshIntervalSeconds)
        assertEquals(30_000L, defaults.autoRefreshIntervalMillis)
        assertEquals(HitokotoTransitionStyle.WATER_SURFACE, defaults.transitionStyle)
        assertTrue(defaults.effectiveWaterTransition)
        assertFalse(defaults.effectiveShatterTransition)

        assertEquals("30 秒", HitokotoSettings.formatIntervalSeconds(30))
        assertEquals("1 分钟", HitokotoSettings.formatIntervalSeconds(60))
        assertEquals("1 分 30 秒", HitokotoSettings.formatIntervalSeconds(90))
        assertEquals("5 分钟", HitokotoSettings.formatIntervalSeconds(300))

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetchCalls = AtomicInteger(0)
            val initialQuote = HitokotoQuote(id = "q-init", text = "长风破浪会有时，直挂云帆济沧海。", from = "行路难", fromWho = "李白")
            val machine = HitokotoStateMachine(
                scope = testScope,
                fetchInitialQuote = { initialQuote },
                fetchSwitchQuote = {
                    fetchCalls.incrementAndGet()
                    HitokotoFetchResult.Success(HitokotoQuote(id = "q-new", text = "新句子"))
                },
                initialSettings = defaults,
                initialCachedQuote = initialQuote,
                clockElapsedMs = { System.currentTimeMillis() }
            )

            val beforeVersion = machine.uiState.value.quoteVersion
            machine.updateSettings {
                it.copy(
                    waterTransitionEnabled = true,
                    transitionStyle = HitokotoTransitionStyle.SHATTER_REASSEMBLE
                )
            }

            // Switching transition style takes effect immediately without resetting quote or fetching network
            assertTrue(machine.uiState.value.settings.effectiveShatterTransition)
            assertEquals(initialQuote, machine.uiState.value.currentQuote)
            assertEquals(beforeVersion, machine.uiState.value.quoteVersion)
            assertEquals(HitokotoTransitionPhase.Visible, machine.uiState.value.phase)
            assertEquals(0, fetchCalls.get())

            // Custom second interval is clamped safely, never overwritten by derived minutes, and retained
            machine.updateSettings {
                it.copy(
                    autoRefreshIntervalSeconds = 45,
                    autoRefreshIntervalMinutes = 1,
                    autoRefreshIntervalCustomized = true
                )
            }
            assertEquals(45, machine.uiState.value.settings.safeAutoRefreshIntervalSeconds)
            assertEquals(45_000L, machine.uiState.value.settings.autoRefreshIntervalMillis)
            assertTrue(machine.uiState.value.settings.autoRefreshIntervalCustomized)

            // Setting seconds equal to previous seconds while minutes differs MUST NOT overwrite seconds to minutes*60
            machine.updateSettings {
                it.copy(
                    autoRefreshIntervalSeconds = 45,
                    autoRefreshIntervalMinutes = 5,
                    autoRefreshIntervalCustomized = true
                )
            }
            assertEquals(45, machine.uiState.value.settings.safeAutoRefreshIntervalSeconds)

            // Below minimum clamps cleanly to MIN_AUTO_REFRESH_SECONDS (5s)
            machine.updateSettings {
                it.copy(autoRefreshIntervalSeconds = 2, autoRefreshIntervalCustomized = true)
            }
            assertEquals(HitokotoSettings.MIN_AUTO_REFRESH_SECONDS, machine.uiState.value.settings.safeAutoRefreshIntervalSeconds)
            assertEquals(5, HitokotoSettings.MIN_AUTO_REFRESH_SECONDS)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun textAnimStage_enforcesReassemblyBeforeFloatingAndSeamlessContinuousLoop() {
        // 1. Strict sequencing: Floating is NEVER active during Exiting, Loading, Entering, or Settling
        assertEquals(
            HitokotoTextAnimStage.Exiting,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Exiting,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Loading,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Loading,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Reassembling,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Entering,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Settling,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Visible,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = false
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Floating,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Visible,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )

        // 2. Visibility, foreground, toggle, and system animation scale guards pause floating cleanly
        assertEquals(
            HitokotoTextAnimStage.Idle,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Visible,
                floatingEnabled = false,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Idle,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Visible,
                floatingEnabled = true,
                systemAnimationsEnabled = false,
                isVisibleAndForeground = true,
                settleCompleted = true
            )
        )
        assertEquals(
            HitokotoTextAnimStage.Idle,
            HitokotoMotionMath.resolveTextAnimStage(
                phase = HitokotoTransitionPhase.Visible,
                floatingEnabled = true,
                systemAnimationsEnabled = true,
                isVisibleAndForeground = false,
                settleCompleted = true
            )
        )

        // 3. Seamless C-infinity continuous loop: 0 == 2pi == 0, smooth slope across seam, strictly 0 when envelope == 0
        val amp = HitokotoMotionMath.EXPANDED_FLOAT_AMPLITUDE_DP
        assertEquals(0f, HitokotoMotionMath.evaluateContinuousFloatOffsetDp(0f, envelope = 1f, amplitudeDp = amp), 1e-4f)
        assertEquals(
            0f,
            HitokotoMotionMath.evaluateContinuousFloatOffsetDp(HitokotoMotionMath.TWO_PI_RAD, envelope = 1f, amplitudeDp = amp),
            1e-4f
        )
        assertEquals(
            0f,
            HitokotoMotionMath.evaluateContinuousFloatOffsetDp(phaseRad = 1.2f, envelope = 0f, amplitudeDp = amp),
            1e-4f
        )
        val eps = 0.01f
        val slopeAfterZero =
            (HitokotoMotionMath.evaluateContinuousFloatOffsetDp(eps, 1f, amp) -
                HitokotoMotionMath.evaluateContinuousFloatOffsetDp(0f, 1f, amp)) / eps
        val slopeBeforeTwoPi =
            (HitokotoMotionMath.evaluateContinuousFloatOffsetDp(HitokotoMotionMath.TWO_PI_RAD, 1f, amp) -
                HitokotoMotionMath.evaluateContinuousFloatOffsetDp(HitokotoMotionMath.TWO_PI_RAD - eps, 1f, amp)) / eps
        assertEquals(slopeAfterZero, slopeBeforeTwoPi, 0.05f)

        // Dense step-to-step delta stays smooth and bounded (zero sudden jump across entire 2-cycle walk)
        var prevY = HitokotoMotionMath.evaluateContinuousFloatOffsetDp(0f, 1f, amp)
        val steps = 360
        for (i in 1..(steps * 2)) {
            val phase = ((i % steps).toFloat() / steps) * HitokotoMotionMath.TWO_PI_RAD
            val curY = HitokotoMotionMath.evaluateContinuousFloatOffsetDp(phase, 1f, amp)
            assertTrue("Offset must remain bounded", abs(curY) <= amp + 1e-4f)
            assertTrue("Step delta must stay smooth without jumps", abs(curY - prevY) < 0.1f)
            prevY = curY
        }

        // 4. Per-character independent continuous floating: staggered amplitudes/periods/phases & exact 0==2pi continuity
        val profiles = HitokotoMotionMath.generateCharacterProfiles(quoteSeed = 778899L, count = 16)
        assertEquals(16, profiles.size)
        assertTrue("Characters must have varied harmonic periods", profiles.map { it.harmonicCycles }.distinct().size >= 6)
        assertTrue("Characters must have varied amplitudes", profiles.map { (it.amplitudeYDp * 100).toInt() }.distinct().size >= 10)
        assertTrue("Characters must have varied initial phases", profiles.map { (it.phaseOffsetRad * 100).toInt() }.distinct().size >= 10)

        // Adjacent characters must not share identical period or instantaneous position
        for (i in 1 until profiles.size) {
            assertTrue(
                "Adjacent chars should have distinct periods",
                abs(profiles[i].harmonicCycles - profiles[i - 1].harmonicCycles) >= 2
            )
        }
        val instantOffsets = profiles.map {
            HitokotoMotionMath.evaluateCharContinuousFloatYDp(it, masterPhaseRad = 0.73f, envelope = 1f)
        }
        assertTrue(
            "Characters must float at staggered heights rather than moving as one rigid block",
            instantOffsets.map { (it * 100).toInt() }.distinct().size >= 10
        )

        // Strictly 0 when envelope == 0 (reassembling/settling) and C-infinity seamless across 0 == 2pi loop boundary
        val frameStepRad = (16f / HitokotoMotionMath.FLOAT_MASTER_CYCLE_MS.toFloat()) * HitokotoMotionMath.TWO_PI_RAD
        for (prof in profiles) {
            assertEquals(0f, HitokotoMotionMath.evaluateCharContinuousFloatYDp(prof, 1.5f, envelope = 0f), 1e-5f)
            assertEquals(0f, HitokotoMotionMath.evaluateCharContinuousFloatXDp(prof, 1.5f, envelope = 0f), 1e-5f)

            val yAt0 = HitokotoMotionMath.evaluateCharContinuousFloatYDp(prof, 0f, envelope = 1f)
            val yAt2Pi = HitokotoMotionMath.evaluateCharContinuousFloatYDp(prof, HitokotoMotionMath.TWO_PI_RAD, envelope = 1f)
            assertEquals("Per-char Y must match identically at 0 and 2pi", yAt0, yAt2Pi, 1e-3f)

            val xAt0 = HitokotoMotionMath.evaluateCharContinuousFloatXDp(prof, 0f, envelope = 1f)
            val xAt2Pi = HitokotoMotionMath.evaluateCharContinuousFloatXDp(prof, HitokotoMotionMath.TWO_PI_RAD, envelope = 1f)
            assertEquals("Per-char X must match identically at 0 and 2pi", xAt0, xAt2Pi, 1e-3f)

            // Frame-to-frame delta across the 2pi -> 0 seam must match adjacent 60fps frames smoothly
            val dyBeforeSeam =
                yAt2Pi - HitokotoMotionMath.evaluateCharContinuousFloatYDp(prof, HitokotoMotionMath.TWO_PI_RAD - frameStepRad, 1f)
            val dyAfterSeam =
                HitokotoMotionMath.evaluateCharContinuousFloatYDp(prof, frameStepRad, 1f) - yAt0
            assertEquals("Per-char 60fps velocity must be seamless across loop boundary", dyBeforeSeam, dyAfterSeam, 0.01f)
        }
    }
}
