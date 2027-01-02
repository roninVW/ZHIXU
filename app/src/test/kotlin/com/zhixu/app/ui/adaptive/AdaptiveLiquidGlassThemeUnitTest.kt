package com.zhixu.app.ui.adaptive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLiquidGlassThemeUnitTest {

    @Test
    fun storageKeyRoundTripAndFallback() {
        assertEquals(AppUiThemeStyle.MIUIX, AppUiThemeStyle.fromStorageKey("miuix"))
        assertEquals(AppUiThemeStyle.LIQUID_GLASS, AppUiThemeStyle.fromStorageKey("liquid_glass"))
        assertEquals(AppUiThemeStyle.MIUIX, AppUiThemeStyle.fromStorageKey("unknown"))
        assertEquals(AppUiThemeStyle.MIUIX, AppUiThemeStyle.fromStorageKey(null))
    }

    @Test
    fun api31GuardFallsBackSafelyToMiuixOnOlderAndroid() {
        assertFalse(AppUiThemeStore.isLiquidGlassSupported(sdkInt = 30))
        assertTrue(AppUiThemeStore.isLiquidGlassSupported(sdkInt = 31))
        assertTrue(AppUiThemeStore.isLiquidGlassSupported(sdkInt = 35))

        assertEquals(
            AppUiThemeStyle.MIUIX,
            AppUiThemeStore.resolveEffectiveStyle(AppUiThemeStyle.LIQUID_GLASS, sdkInt = 30)
        )
        assertEquals(
            AppUiThemeStyle.LIQUID_GLASS,
            AppUiThemeStore.resolveEffectiveStyle(AppUiThemeStyle.LIQUID_GLASS, sdkInt = 31)
        )
        assertEquals(
            AppUiThemeStyle.MIUIX,
            AppUiThemeStore.resolveEffectiveStyle(AppUiThemeStyle.MIUIX, sdkInt = 35)
        )
    }

    @Test
    fun liquidTouchFeedbackAtRestIsExactIdentity() {
        val rest = LiquidTouchFeedbackMath.computeTransform(
            pressProgress = 0f,
            dragOffsetX = 0f,
            dragOffsetY = 0f,
            widthPx = 320f,
            heightPx = 120f,
            density = 3f
        )
        assertEquals(1f, rest.scaleX, 0.0001f)
        assertEquals(1f, rest.scaleY, 0.0001f)
        assertEquals(0f, rest.translationX, 0.0001f)
        assertEquals(0f, rest.translationY, 0.0001f)
    }

    @Test
    fun liquidTouchFeedbackExpandsSmoothlyOnPressAndRubberBandsOnDrag() {
        val pressed = LiquidTouchFeedbackMath.computeTransform(
            pressProgress = 1f,
            dragOffsetX = 0f,
            dragOffsetY = 0f,
            widthPx = 360f,
            heightPx = 132f,
            density = 3f
        )
        assertTrue(pressed.scaleX > 1.05f && pressed.scaleX <= 1f + LiquidTouchFeedbackMath.MAX_SCALE_BOOST + 0.001f)
        assertEquals(pressed.scaleX, pressed.scaleY, 0.0001f)
        assertEquals(0f, pressed.translationX, 0.0001f)
        assertEquals(0f, pressed.translationY, 0.0001f)

        val dragged = LiquidTouchFeedbackMath.computeTransform(
            pressProgress = 1f,
            dragOffsetX = 80f,
            dragOffsetY = -12f,
            widthPx = 360f,
            heightPx = 132f,
            density = 3f
        )
        assertTrue(dragged.translationX > 0f && dragged.translationX < 80f)
        assertTrue(dragged.translationY < 0f && dragged.translationY > -12f)
        assertTrue(dragged.scaleX >= pressed.scaleX)

        val disabled = LiquidTouchFeedbackMath.computeTransform(
            pressProgress = 1f,
            dragOffsetX = 80f,
            dragOffsetY = 40f,
            widthPx = 360f,
            heightPx = 132f,
            density = 3f,
            intensity = 0f
        )
        assertEquals(1f, disabled.scaleX, 0.0001f)
        assertEquals(1f, disabled.scaleY, 0.0001f)
        assertEquals(0f, disabled.translationX, 0.0001f)
        assertEquals(0f, disabled.translationY, 0.0001f)
    }
}
