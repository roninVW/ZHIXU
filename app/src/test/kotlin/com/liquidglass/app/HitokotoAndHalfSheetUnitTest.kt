package com.liquidglass.app

import com.liquidglass.app.data.hitokoto.HitokotoQuote
import com.liquidglass.app.data.hitokoto.HitokotoRepository
import com.liquidglass.app.data.hitokoto.HitokotoSettings
import com.liquidglass.app.feature.hitokoto.HitokotoMotionMath
import com.liquidglass.app.feature.hitokoto.HitokotoTextSegmenter
import com.liquidglass.app.ui.components.MiuixHalfSheetDefaults
import com.sun.net.httpserver.HttpServer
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
}
