package com.zhixu.app.feature.hitokoto

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.zhixu.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loads the bundled Noto Serif SC SemiBold font (`res/font/noto_serif_sc_semibold.otf`) off the
 * main thread into a concrete Android [Typeface] wrapped in [FontFamily], emitting via
 * [activeFontFamily] once ready so every [androidx.compose.ui.text.TextMeasurer] layout & MIUIX
 * [top.yukonga.miuix.kmp.basic.Text] reliably re-measures with the real serif typeface instead of
 * staying stuck on a cached fallback from [FontLoadingStrategy.Async].
 */
object HitokotoTypography {

    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadStarted = AtomicBoolean(false)
    @Volatile
    private var loadedTypeface: Typeface? = null

    val SerifFontFamily: FontFamily = runCatching {
        FontFamily(
            Font(
                resId = R.font.noto_serif_sc_semibold,
                weight = FontWeight.SemiBold,
                loadingStrategy = FontLoadingStrategy.Async
            )
        )
    }.getOrElse {
        FontFamily.Serif
    }

    private val _activeFontFamily = MutableStateFlow<FontFamily>(FontFamily.Serif)
    val activeFontFamily: StateFlow<FontFamily> = _activeFontFamily.asStateFlow()

    /** Fire-and-forget IO preload safe to invoke from [android.app.Application.onCreate]. */
    fun preloadAsync(context: Context) {
        if (loadedTypeface != null) return
        if (!loadStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        preloadScope.launch {
            loadTypefaceOnIo(appContext)
        }
    }

    /** Suspends on [Dispatchers.IO] until the bundled OTF [Typeface] is loaded and published. */
    suspend fun ensureLoaded(context: Context): FontFamily {
        if (loadedTypeface != null) return _activeFontFamily.value
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            loadTypefaceOnIo(appContext)
        }
        return _activeFontFamily.value
    }

    private fun loadTypefaceOnIo(appContext: Context) {
        if (loadedTypeface != null) return
        val tf = runCatching {
            ResourcesCompat.getFont(appContext, R.font.noto_serif_sc_semibold)
        }.getOrNull()
        if (tf != null) {
            loadedTypeface = tf
            _activeFontFamily.value = FontFamily(tf)
        } else {
            loadStarted.set(false)
        }
    }

    fun compactStyle(fontFamily: FontFamily): TextStyle = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 17.5.sp,
        letterSpacing = 0.35.sp
    )

    fun compactAttributionStyle(fontFamily: FontFamily): TextStyle = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp
    )

    fun expandedStyle(fontFamily: FontFamily): TextStyle = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 29.sp,
        letterSpacing = 0.55.sp
    )

    fun expandedLongStyle(fontFamily: FontFamily): TextStyle = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.5.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.45.sp
    )

    fun attributionStyle(fontFamily: FontFamily): TextStyle = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp
    )

    val CompactStyle = compactStyle(SerifFontFamily)
    val CompactAttributionStyle = compactAttributionStyle(SerifFontFamily)
    val ExpandedStyle = expandedStyle(SerifFontFamily)
    val ExpandedLongStyle = expandedLongStyle(SerifFontFamily)
    val AttributionStyle = attributionStyle(SerifFontFamily)
}
