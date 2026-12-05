package com.zhixu.app.feature.schedule.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.feature.schedule.model.PendingRemoteTimeConfigUpdate
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.SectionSlot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin
import com.zhixu.app.ui.components.MiuixHalfSheet
import com.zhixu.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class EditableSectionRow(
    val section: Int,
    val startText: String,
    val endText: String,
    val errorText: String? = null
)

/**
 * Pure validation helper for direct `HH:mm` input fields in [ScheduleTimeConfigSheet].
 * Validates hours `00..23`, minutes `00..59`, and `end > start`.
 */
object TimeInputValidator {
    private val HHMM_REGEX = Regex("""^(\d{1,2})[:：](\d{2})$""")

    fun parseClockMinute(raw: String): Int? {
        val m = HHMM_REGEX.matchEntire(raw.trim()) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return h * 60 + min
    }

    fun normalizeIfValid(raw: String): String? {
        val min = parseClockMinute(raw) ?: return null
        return ScheduleTimeConfig.formatMinute(min)
    }

    fun validateRow(startText: String, endText: String): Pair<Pair<Int, Int>?, String?> {
        val startMin = parseClockMinute(startText)
            ?: return null to "开始时间格式应为 HH:mm（00:00–23:59）"
        val endMin = parseClockMinute(endText)
            ?: return null to "结束时间格式应为 HH:mm（00:00–23:59）"
        if (endMin <= startMin) {
            return null to "结束时间必须晚于开始时间"
        }
        return (startMin to endMin) to null
    }
}

/**
 * Redesigned Dual-School Course Time Configuration Half-Sheet:
 *
 * - Strictly isolates Campus Portal (`企业微信门户`) and Chaoxing Timetable
 *   (`超星学习通`) timetables with an explicit school switcher at the top.
 * - Replaces ALL `+5`/`-5` stepper buttons with direct MIUIX [TextField] inputs (`HH:mm`).
 * - Allows incomplete text while typing, validates cleanly on blur and on save (`00..23`, `00..59`,
 *   `end > start`), and highlights errors inline without silently discarding user input.
 * - Surfaces non-destructive pending remote timetable updates when user has manual edits.
 */
@Composable
fun ScheduleTimeConfigSheet(
    show: Boolean,
    activeSchoolSource: ScheduleSchoolSource,
    schoolTimeConfigs: Map<ScheduleSchoolSource, SchoolTimeConfigSnapshot>,
    pendingRemoteUpdates: Map<ScheduleSchoolSource, PendingRemoteTimeConfigUpdate> = emptyMap(),
    onSaveSchoolTimeConfig: (ScheduleSchoolSource, List<SectionSlot>) -> Unit,
    onAcceptPendingRemoteUpdate: (ScheduleSchoolSource) -> Unit = {},
    onDismissPendingRemoteUpdate: (ScheduleSchoolSource) -> Unit = {},
    onResetSchoolTimeConfig: (ScheduleSchoolSource) -> Unit,
    onDismiss: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val schoolTabs = remember { listOf(ScheduleSchoolSource.CAMPUS_PORTAL, ScheduleSchoolSource.CHAOXING_KB) }
    val schoolLabels = remember { listOf("企业微信门户", "超星学习通") }

    var editingSchool by remember { mutableStateOf(activeSchoolSource) }
    val draftRows = remember { mutableStateListOf<EditableSectionRow>() }
    var globalValidationError by remember { mutableStateOf<String?>(null) }

    fun loadDraftFrom(snapshot: SchoolTimeConfigSnapshot) {
        draftRows.clear()
        snapshot.sections.sortedBy { it.section }.forEachIndexed { idx, slot ->
            draftRows.add(
                EditableSectionRow(
                    section = idx + 1,
                    startText = slot.formattedStart,
                    endText = slot.formattedEnd,
                    errorText = null
                )
            )
        }
        globalValidationError = null
    }

    // Sync editingSchool to activeSchoolSource every time sheet opens
    LaunchedEffect(show) {
        if (show) {
            editingSchool = activeSchoolSource
            val snap = schoolTimeConfigs[activeSchoolSource]
                ?: SchoolTimeConfigSnapshot.defaultFor(activeSchoolSource)
            loadDraftFrom(snap)
        }
    }

    val currentSnapshot = schoolTimeConfigs[editingSchool]
        ?: SchoolTimeConfigSnapshot.defaultFor(editingSchool)
    val pendingUpdate = pendingRemoteUpdates[editingSchool]

    // Reload draft when switching school tab OR when external snapshot updates (e.g. accept remote/reset)
    LaunchedEffect(editingSchool, currentSnapshot.sections, currentSnapshot.origin, currentSnapshot.lastSyncedAtMillis) {
        if (show) {
            loadDraftFrom(currentSnapshot)
        }
    }

    val originAccent = when (currentSnapshot.origin) {
        TimeConfigOrigin.AUTO_MAPPED -> Color(0xFF1FA64C)
        TimeConfigOrigin.USER_MANUAL -> MiuixTheme.colorScheme.primary
        TimeConfigOrigin.DEFAULT -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }

    fun validateSingleRowInPlace(index: Int) {
        if (index !in draftRows.indices) return
        val row = draftRows[index]
        val (_, err) = TimeInputValidator.validateRow(row.startText, row.endText)
        val normStart = TimeInputValidator.normalizeIfValid(row.startText) ?: row.startText
        val normEnd = TimeInputValidator.normalizeIfValid(row.endText) ?: row.endText
        draftRows[index] = row.copy(startText = normStart, endText = normEnd, errorText = err)
    }

    fun validateAndSaveAll(): Boolean {
        focusManager.clearFocus()
        val parsedSlots = mutableListOf<SectionSlot>()
        var firstError: String? = null
        for (i in draftRows.indices) {
            val row = draftRows[i]
            val (pair, err) = TimeInputValidator.validateRow(row.startText, row.endText)
            if (err != null || pair == null) {
                draftRows[i] = row.copy(errorText = err)
                if (firstError == null) firstError = "第 ${row.section} 节：$err"
            } else {
                val normS = ScheduleTimeConfig.formatMinute(pair.first)
                val normE = ScheduleTimeConfig.formatMinute(pair.second)
                draftRows[i] = row.copy(startText = normS, endText = normE, errorText = null)
                parsedSlots.add(SectionSlot(section = i + 1, startMinute = pair.first, endMinute = pair.second))
            }
        }
        if (firstError != null) {
            globalValidationError = firstError
            return false
        }
        if (parsedSlots.size < 2) {
            globalValidationError = "请至少保留 2 节课程时间"
            return false
        }
        globalValidationError = null
        onSaveSchoolTimeConfig(editingSchool, parsedSlots)
        return true
    }

    MiuixHalfSheet(
        show = show,
        title = "课程时间配置",
        subtitle = "当前编辑：${editingSchool.shortName} · 各来源配置完全独立",
        onDismissRequest = onDismiss
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Explicit dual-school switcher
            TabRowWithContour(
                tabs = schoolLabels,
                selectedTabIndex = schoolTabs.indexOf(editingSchool).coerceAtLeast(0),
                onTabSelected = { idx ->
                    focusManager.clearFocus()
                    editingSchool = schoolTabs[idx]
                }
            )

            Spacer(Modifier.height(10.dp))

            // Scrollable timetable editor
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Compact status strip showing school, config origin & auto-mapping summary
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${editingSchool.shortName} · 共 ${draftRows.size} 节",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            MiuixTagBadge(
                                text = currentSnapshot.origin.label,
                                accent = originAccent
                            )
                        }
                        val subInfo = buildString {
                            val summary = currentSnapshot.mappingSummary
                            if (!summary.isNullOrBlank()) {
                                append(summary)
                            } else if (editingSchool == ScheduleSchoolSource.CAMPUS_PORTAL) {
                                append("同步门户课务类课程后按 45+10+45 自动推导；考务类按真实时间伸缩")
                            } else {
                                append("同步学习通课表后直接应用 lessonTimeConfigArray 原始节次时间")
                            }
                            if (currentSnapshot.lastSyncedAtMillis > 0L) {
                                append(" · 更新于 ${formatConfigTime(currentSnapshot.lastSyncedAtMillis)}")
                            }
                        }
                        Text(
                            text = subInfo,
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }

                // Non-destructive remote timetable update prompt (when user has manual edits)
                if (pendingUpdate != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.tertiaryContainer),
                        insideMargin = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "检测到服务端新时间表（${pendingUpdate.sections.size} 节）",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "${pendingUpdate.summary}。由于当前为手动配置，未自动覆盖。",
                                fontSize = 11.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(
                                    text = "保留手动",
                                    onClick = { onDismissPendingRemoteUpdate(editingSchool) },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    text = "应用新时间表",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = { onAcceptPendingRemoteUpdate(editingSchool) },
                                    modifier = Modifier.weight(1.2f)
                                )
                            }
                        }
                    }
                }

                if (!globalValidationError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.errorContainer)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = globalValidationError.orEmpty(),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.error
                        )
                    }
                }

                // Flat aligned table header: 节次 | 开始时间 | 结束时间
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "节次",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.width(64.dp)
                    )
                    Text(
                        text = "开始时间 (HH:mm)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "结束时间 (HH:mm)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Clean un-nested rows — every start & end time is a direct MIUIX TextField (ZERO +5/-5 buttons!)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        draftRows.forEachIndexed { index, row ->
                            val parsedStart = TimeInputValidator.parseClockMinute(row.startText)
                            val periodLabel = when {
                                parsedStart == null -> ""
                                parsedStart < currentSnapshot.afternoonBoundaryMinute -> "上午"
                                parsedStart < currentSnapshot.eveningBoundaryMinute -> "下午"
                                else -> "晚上"
                            }
                            val isLastRow = index == draftRows.lastIndex

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.width(60.dp),
                                        verticalArrangement = Arrangement.spacedBy(1.dp)
                                    ) {
                                        Text(
                                            text = "第 ${row.section} 节",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface
                                        )
                                        if (periodLabel.isNotEmpty()) {
                                            Text(
                                                text = periodLabel,
                                                fontSize = 10.sp,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    TextField(
                                        value = row.startText,
                                        onValueChange = { input ->
                                            val filtered = input.filter { it.isDigit() || it == ':' || it == '：' }.take(5)
                                            draftRows[index] = draftRows[index].copy(
                                                startText = filtered,
                                                errorText = null
                                            )
                                            globalValidationError = null
                                        },
                                        label = "",
                                        singleLine = true,
                                        cornerRadius = 10.dp,
                                        insideMargin = DpSizePadding,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Ascii,
                                            imeAction = ImeAction.Next
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onNext = {
                                                validateSingleRowInPlace(index)
                                                focusManager.moveFocus(FocusDirection.Next)
                                            }
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .onFocusChanged { f ->
                                                if (!f.isFocused) validateSingleRowInPlace(index)
                                            }
                                    )

                                    TextField(
                                        value = row.endText,
                                        onValueChange = { input ->
                                            val filtered = input.filter { it.isDigit() || it == ':' || it == '：' }.take(5)
                                            draftRows[index] = draftRows[index].copy(
                                                endText = filtered,
                                                errorText = null
                                            )
                                            globalValidationError = null
                                        },
                                        label = "",
                                        singleLine = true,
                                        cornerRadius = 10.dp,
                                        insideMargin = DpSizePadding,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Ascii,
                                            imeAction = if (isLastRow) ImeAction.Done else ImeAction.Next
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onNext = {
                                                validateSingleRowInPlace(index)
                                                focusManager.moveFocus(FocusDirection.Next)
                                            },
                                            onDone = {
                                                validateSingleRowInPlace(index)
                                                focusManager.clearFocus()
                                            }
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .onFocusChanged { f ->
                                                if (!f.isFocused) validateSingleRowInPlace(index)
                                            }
                                    )
                                }

                                if (!row.errorText.isNullOrBlank()) {
                                    Text(
                                        text = row.errorText,
                                        fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.error,
                                        modifier = Modifier.padding(start = 68.dp)
                                    )
                                }
                            }

                            if (!isLastRow) {
                                HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f))
                            }
                        }
                    }
                }

                // Section count management (Add / Remove last section, 2..16)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "添加一节",
                        enabled = draftRows.size < 16,
                        onClick = {
                            val lastRow = draftRows.lastOrNull()
                            val lastEnd = lastRow?.let { TimeInputValidator.parseClockMinute(it.endText) } ?: (20 * 60)
                            val nextStart = (lastEnd + 10).coerceAtMost(23 * 60)
                            val nextEnd = (nextStart + 45).coerceAtMost(23 * 60 + 55)
                            draftRows.add(
                                EditableSectionRow(
                                    section = draftRows.size + 1,
                                    startText = ScheduleTimeConfig.formatMinute(nextStart),
                                    endText = ScheduleTimeConfig.formatMinute(nextEnd)
                                )
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "删除末节",
                        enabled = draftRows.size > 2,
                        onClick = {
                            if (draftRows.size > 2) {
                                draftRows.removeAt(draftRows.lastIndex)
                                globalValidationError = null
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(4.dp))
            }

            // Sticky bottom action bar with navigation-bar safe padding
            HorizontalDivider(modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    text = "恢复默认",
                    onClick = {
                        focusManager.clearFocus()
                        onResetSchoolTimeConfig(editingSchool)
                    },
                    modifier = Modifier.weight(0.85f)
                )
                TextButton(
                    text = "保存并应用",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        if (validateAndSaveAll()) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1.25f)
                )
            }
        }
    }
}

private val DpSizePadding = androidx.compose.ui.unit.DpSize(10.dp, 9.dp)

private fun formatConfigTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
