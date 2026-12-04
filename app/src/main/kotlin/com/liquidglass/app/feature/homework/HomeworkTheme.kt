/*
 * Color derivation & highlighter tokens ported from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.feature.homework

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.liquidglass.app.data.homework.Subject
import com.liquidglass.app.data.homework.TaskStatus
import com.liquidglass.app.data.homework.TaskType
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

val DefaultWorkBaseColor = Color(0xFFC4763F)

/** Pure HSV shift matching xuexitong-tool's single-base color derivation. */
private fun shiftHsv(base: Color, hueDelta: Float, satMul: Float = 1f, valMul: Float = 1f): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(base.toArgb(), hsv)
    hsv[0] = (hsv[0] + hueDelta + 360f) % 360f
    hsv[1] = (hsv[1] * satMul).coerceIn(0f, 1f)
    hsv[2] = (hsv[2] * valMul).coerceIn(0f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

fun derivedExamColor(base: Color = DefaultWorkBaseColor): Color = shiftHsv(base, -18f, 1.12f, 0.86f)

@Immutable
data class HomeworkBoardTokens(
    val dark: Boolean,
    val workBase: Color,
    val examBase: Color,
    val card: Color,
    val cardBorder: Color,
    val cardBorderSoft: Color,
    val detailSurface: Color,
    val ink: Color,
    val ink2: Color,
    val muted: Color,
    val accent: Color,
    val accentSoft: Color,
    /** Three urgency highlighter stroke colors (normal / <=3d soon / <=24h hot). */
    val mark: Color,
    val markSoon: Color,
    val markHot: Color,
    val markExpired: Color,
    val badgeInk: Color,
    val badgeInkSoon: Color,
    val badgeInkHot: Color,
    val badgeInkExpired: Color,
    /** Status colors derived from the same base hue family. */
    val statusTodo: Color,
    val statusSubmitted: Color,
    val statusGraded: Color,
    val statusExpired: Color
)

@Immutable
data class TaskGlowColors(
    val c1: Color,
    val c2: Color,
    val g1: Color,
    val g2: Color,
    val glow: Color
)

@Composable
fun rememberHomeworkBoardTokens(
    dark: Boolean,
    workBase: Color = DefaultWorkBaseColor,
    examBase: Color = derivedExamColor(workBase)
): HomeworkBoardTokens {
    val miuixCard = MiuixTheme.colorScheme.surfaceContainer
    val miuixOnSurface = MiuixTheme.colorScheme.onSurface
    val miuixSecondary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val miuixDivider = MiuixTheme.colorScheme.dividerLine

    return remember(dark, workBase, examBase, miuixCard, miuixOnSurface) {
        val mark = shiftHsv(workBase, 20f, 0.52f, 1.55f)
        val markSoon = shiftHsv(workBase, 6f, 0.78f, 1.30f)
        val markHot = shiftHsv(workBase, -6f, 0.72f, 1.35f)
        val markExpired = if (dark) Color(0xFF4A4A50) else Color(0xFFDCD8D0)

        fun inkOf(c: Color) = shiftHsv(c, 0f, 1.5f, if (dark) 1.55f else 0.34f)

        HomeworkBoardTokens(
            dark = dark,
            workBase = workBase,
            examBase = examBase,
            card = if (dark) Color(0xFF1E1E22) else Color(0xFFFFFDF8),
            cardBorder = if (dark) Color(0xFF2E2E34) else miuixDivider.copy(alpha = 0.85f),
            cardBorderSoft = if (dark) Color(0xFF3A3A42) else Color(0xFFD9CCAF),
            detailSurface = if (dark) Color(0xFF17171B) else Color(0xFFF7F4EC),
            ink = if (dark) Color(0xFFEDEDEF) else miuixOnSurface,
            ink2 = if (dark) Color(0xFFB5B5BC) else miuixSecondary,
            muted = if (dark) Color(0xFF888890) else Color(0xFF8C7D62),
            accent = if (dark) shiftHsv(workBase, 0f, 0.92f, 1.30f) else workBase,
            accentSoft = workBase.copy(alpha = if (dark) 0.22f else 0.14f),
            mark = if (dark) mark.copy(alpha = 0.28f) else mark,
            markSoon = if (dark) markSoon.copy(alpha = 0.28f) else markSoon,
            markHot = if (dark) markHot.copy(alpha = 0.32f) else markHot,
            markExpired = markExpired.copy(alpha = if (dark) 0.45f else 0.65f),
            badgeInk = inkOf(mark),
            badgeInkSoon = inkOf(markSoon),
            badgeInkHot = inkOf(markHot),
            badgeInkExpired = if (dark) Color(0xFFB0B0B8) else Color(0xFF6B655B),
            statusTodo = if (dark) shiftHsv(workBase, 0f, 0.90f, 1.25f) else workBase,
            statusSubmitted = shiftHsv(workBase, 42f, if (dark) 0.80f else 0.85f, if (dark) 1.20f else 0.92f),
            statusGraded = shiftHsv(workBase, 138f, if (dark) 0.65f else 0.70f, if (dark) 1.15f else 0.78f),
            statusExpired = if (dark) shiftHsv(examBase, 0f, 1.0f, 1.20f) else examBase
        )
    }
}

@Composable
fun rememberTaskGlow(
    isExam: Boolean,
    tokens: HomeworkBoardTokens
): TaskGlowColors = remember(isExam, tokens) {
    val c1 = if (isExam) tokens.examBase else tokens.workBase
    val lightEnd = if (isExam) Color(0xFFFFD2BC) else Color(0xFFFFEDC4)
    val darkEnd = if (isExam) Color(0xFFFFC7AE) else Color(0xFFFFD9A0)
    val c2 = lerp(c1, if (tokens.dark) darkEnd else lightEnd, if (tokens.dark) 0.45f else 0.50f)
    val g1 = c1.copy(alpha = if (tokens.dark) (if (isExam) 0.28f else 0.26f) else (if (isExam) 0.24f else 0.21f))
    val g2 = c2.copy(alpha = if (tokens.dark) (if (isExam) 0.10f else 0.09f) else (if (isExam) 0.08f else 0.07f))
    val glow = c1.copy(alpha = if (tokens.dark) 0.45f else 0.55f)
    TaskGlowColors(c1 = c1, c2 = c2, g1 = g1, g2 = g2, glow = glow)
}

fun subjectDotColor(subject: Subject, tokens: HomeworkBoardTokens): Color {
    val step = 360f / Subject.entries.size
    val hue = subject.ordinal * step
    return shiftHsv(
        tokens.workBase,
        hue,
        if (tokens.dark) 0.72f else 0.92f,
        if (tokens.dark) 1.25f else 0.86f
    )
}

fun statusAccentColor(status: TaskStatus, tokens: HomeworkBoardTokens): Color = when (status) {
    TaskStatus.TODO -> tokens.statusTodo
    TaskStatus.SUBMITTED -> tokens.statusSubmitted
    TaskStatus.GRADED -> tokens.statusGraded
    TaskStatus.EXPIRED -> tokens.statusExpired
}

fun statusDisplayLabel(status: TaskStatus): String = when (status) {
    TaskStatus.TODO -> "未完成"
    TaskStatus.SUBMITTED -> "待批阅"
    TaskStatus.GRADED -> "已完成"
    TaskStatus.EXPIRED -> "已过期"
}

fun kindDisplayLabel(type: TaskType, title: String): String = when {
    type == TaskType.EXAM -> "考试"
    title.contains("实验") -> "实验"
    else -> "作业"
}

fun formatExactDateTime(epochMillis: Long?): String {
    if (epochMillis == null) return "无截止时间"
    return SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(epochMillis))
}

fun formatCountdownBadge(dueAt: Long?, nowMillis: Long): String {
    if (dueAt == null) return "无截止"
    val ms = dueAt - nowMillis
    if (ms <= 0L) return "已过期"
    val days = TimeUnit.MILLISECONDS.toDays(ms)
    val hours = TimeUnit.MILLISECONDS.toHours(ms) % 24
    val mins = TimeUnit.MILLISECONDS.toMinutes(ms) % 60
    return when {
        days > 0L -> "${days}天${hours}时"
        hours > 0L -> "${hours}时${mins}分"
        else -> "${mins.coerceAtLeast(1)}分"
    }
}

/**
 * Urgency scale matching xuexitong-tool:
 * - 0: no due date / expired
 * - 1: > 3 days (normal)
 * - 2: <= 3 days (soon)
 * - 3: <= 24 hours (hot / urgent)
 */
fun urgencyLevelOf(dueAt: Long?, nowMillis: Long): Int = when {
    dueAt == null -> 0
    dueAt <= nowMillis -> -1
    dueAt - nowMillis <= TimeUnit.HOURS.toMillis(24) -> 3
    dueAt - nowMillis <= TimeUnit.DAYS.toMillis(3) -> 2
    else -> 1
}
