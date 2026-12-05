package com.zhixu.app.feature.hitokoto

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.zhixu.app.R

/**
 * Registers the bundled Noto Serif SC SemiBold font (`res/font/noto_serif_sc_semibold.otf`)
 * asynchronously so cold launch never stalls on the ~11.7MB OTF table parse.
 * Preserves native SemiBold weight and glyph shapes without synthetic bolding.
 */
object HitokotoTypography {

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

    val CompactStyle = TextStyle(
        fontFamily = SerifFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 17.5.sp,
        letterSpacing = 0.35.sp
    )

    val CompactAttributionStyle = TextStyle(
        fontFamily = SerifFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp
    )

    val ExpandedStyle = TextStyle(
        fontFamily = SerifFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 29.sp,
        letterSpacing = 0.55.sp
    )

    val ExpandedLongStyle = TextStyle(
        fontFamily = SerifFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.5.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.45.sp
    )

    val AttributionStyle = TextStyle(
        fontFamily = SerifFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp
    )
}
