package com.zhixu.app.feature.schedule.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.ResolvedCourseSubject
import com.zhixu.app.data.schedule.SubjectCategorySource
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Lightweight horizontal subject filter strip shared by WeeklyCalendarView and TraditionalScheduleView.
 * Displays "全部" plus each subject category present in the active week with its semantic color dot
 * and course count. Tapping an already-selected subject clears the filter cleanly.
 */
@Composable
fun ScheduleSubjectFilterBar(
    subjects: List<Pair<String, Int>>,
    totalCount: Int,
    selectedSubject: String?,
    onSelectSubject: (String?) -> Unit,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp)
) {
    if (subjects.size < 2) return
    val scrollState = rememberScrollState()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SubjectFilterChip(
            label = "全部",
            count = totalCount,
            dotColor = null,
            accent = MiuixTheme.colorScheme.primary,
            selected = selectedSubject == null,
            onClick = { onSelectSubject(null) }
        )

        subjects.forEach { (subject, count) ->
            val accent = CourseSubjectClassifier.accentColorFor(subject, isDark)
            val isSelected = selectedSubject == subject
            SubjectFilterChip(
                label = subject,
                count = count,
                dotColor = accent,
                accent = accent,
                selected = isSelected,
                onClick = {
                    onSelectSubject(if (isSelected) null else subject)
                }
            )
        }
    }
}

@Composable
private fun SubjectFilterChip(
    label: String,
    count: Int,
    dotColor: Color?,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.18f) else MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        animationSpec = tween(180),
        label = "subjectChipBg"
    )
    val border by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.55f) else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.45f),
        animationSpec = tween(180),
        label = "subjectChipBorder"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) accent else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        animationSpec = tween(180),
        label = "subjectChipText"
    )
    val shape = RoundedCornerShape(14.dp)

    Row(
        modifier = Modifier
            .height(26.dp)
            .clip(shape)
            .background(bg)
            .border(0.75.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = count.toString(),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = textColor.copy(alpha = 0.75f),
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Clean MIUIX dialog allowing users to inspect a course's subject provenance (教务数据 / 自动归类 /
 * 手动指定), choose from detected + standard subjects, enter a custom subject name, or reset to auto.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CourseSubjectEditDialog(
    show: Boolean,
    courseTitle: String,
    currentResolved: ResolvedCourseSubject,
    availableSubjects: List<String>,
    isDark: Boolean,
    onConfirmSubject: (String) -> Unit,
    onResetToAuto: () -> Unit,
    onDismiss: () -> Unit
) {
    var draftSubject by remember(show, currentResolved.category) {
        mutableStateOf(currentResolved.category)
    }
    val allChoices = remember(availableSubjects) {
        (availableSubjects + CourseSubjectClassifier.standardCategories)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    val summaryText = buildString {
        append("课程：$courseTitle · 当前来源：${currentResolved.source.label}")
        val rawHint = currentResolved.rawRemoteHint
        if (!rawHint.isNullOrBlank() && rawHint != currentResolved.category) {
            append("（教务原始：$rawHint）")
        }
    }

    OverlayDialog(
        show = show,
        title = "修改所属科目",
        summary = summaryText,
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TextField(
                value = draftSubject,
                onValueChange = { if (it.length <= 16) draftSubject = it },
                label = "科目名称（支持自定义，最多 16 字）",
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    allChoices.forEach { option ->
                        val accent = CourseSubjectClassifier.accentColorFor(option, isDark)
                        val selected = draftSubject.trim() == option
                        val shape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .clip(shape)
                                .background(
                                    if (selected) accent.copy(alpha = 0.18f)
                                    else MiuixTheme.colorScheme.secondaryContainer
                                )
                                .border(
                                    width = if (selected) 1.dp else 0.5.dp,
                                    color = if (selected) accent else MiuixTheme.colorScheme.dividerLine,
                                    shape = shape
                                )
                                .clickable { draftSubject = option }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                            Text(
                                text = option,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) accent else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (currentResolved.source == SubjectCategorySource.MANUAL_OVERRIDE) {
                TextButton(
                    text = "恢复教务/自动识别",
                    onClick = {
                        onResetToAuto()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "保存科目",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val clean = draftSubject.trim()
                        if (clean.isNotEmpty()) {
                            onConfirmSubject(clean)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
