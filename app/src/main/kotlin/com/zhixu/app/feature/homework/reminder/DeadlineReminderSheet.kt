package com.zhixu.app.feature.homework.reminder

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AssignmentLate
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zhixu.app.data.homework.reminder.DeadlineReminderConfig
import com.zhixu.app.data.homework.reminder.DeadlineReminderPolicy
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.reminder.DeadlineReminderSummary
import com.zhixu.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * MIUIX Half-Sheet configuring Homework & Exam deadline reminder notifications:
 * - Master toggle + separate toggles for Homework (`WORK`) and Exam (`EXAM`)
 * - Preset & custom lead durations (5..10080 minutes) for each category
 * - Android 13+ notification permission check & one-tap prompt
 * - Android 12+ exact alarm permission status with graceful inexact fallback explanation
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeadlineReminderSheet(
    show: Boolean,
    config: DeadlineReminderConfig,
    lastSummary: DeadlineReminderSummary?,
    onSaveConfig: (DeadlineReminderConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var draftEnabled by remember(show, config.enabled) { mutableStateOf(config.enabled) }
    var draftHomeworkEnabled by remember(show, config.homeworkEnabled) { mutableStateOf(config.homeworkEnabled) }
    var draftExamEnabled by remember(show, config.examEnabled) { mutableStateOf(config.examEnabled) }
    var draftHomeworkLeadText by remember(show, config.homeworkLeadMinutes) {
        mutableStateOf(config.safeHomeworkLeadMinutes.toString())
    }
    var draftExamLeadText by remember(show, config.examLeadMinutes) {
        mutableStateOf(config.safeExamLeadMinutes.toString())
    }

    var hasNotifPerm by remember { mutableStateOf(DeadlineReminderScheduler.hasNotificationPermission(context)) }
    var canExactAlarm by remember { mutableStateOf(DeadlineReminderScheduler.canScheduleExactAlarms(context)) }
    var notifDeniedOnce by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
        if (!granted) notifDeniedOnce = true
    }

    LaunchedEffect(show) {
        if (show) {
            hasNotifPerm = DeadlineReminderScheduler.hasNotificationPermission(context)
            canExactAlarm = DeadlineReminderScheduler.canScheduleExactAlarms(context)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPerm = DeadlineReminderScheduler.hasNotificationPermission(context)
                canExactAlarm = DeadlineReminderScheduler.canScheduleExactAlarms(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val parsedHomeworkMin = draftHomeworkLeadText.trim().toIntOrNull()
    val validHomeworkMin = parsedHomeworkMin != null &&
        parsedHomeworkMin in DeadlineReminderConfig.MIN_LEAD_MINUTES..DeadlineReminderConfig.MAX_LEAD_MINUTES
    val parsedExamMin = draftExamLeadText.trim().toIntOrNull()
    val validExamMin = parsedExamMin != null &&
        parsedExamMin in DeadlineReminderConfig.MIN_LEAD_MINUTES..DeadlineReminderConfig.MAX_LEAD_MINUTES
    val canSave = validHomeworkMin && validExamMin

    MiuixHalfSheet(
        show = show,
        title = "作业与考试截止提醒",
        subtitle = "按需低功耗提醒未完成任务",
        onDismissRequest = onDismiss
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "开启截止提醒",
                    summary = "关闭后取消全部待发提醒",
                    checked = draftEnabled,
                    onCheckedChange = { checked ->
                        draftEnabled = checked
                        if (checked && !hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    startAction = {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
            }

            SmallTitle(text = "作业截止提醒")
            Card(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "作业截止提醒",
                    summary = if (draftHomeworkEnabled && parsedHomeworkMin != null && validHomeworkMin) {
                        "提前 ${DeadlineReminderPolicy.formatLeadDuration(parsedHomeworkMin)}"
                    } else {
                        null
                    },
                    checked = draftHomeworkEnabled,
                    enabled = draftEnabled,
                    onCheckedChange = { draftHomeworkEnabled = it },
                    startAction = {
                        Icon(
                            imageVector = Icons.Rounded.AssignmentLate,
                            contentDescription = null,
                            tint = if (draftEnabled && draftHomeworkEnabled) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
                if (draftEnabled && draftHomeworkEnabled) {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    LeadTimeEditorBlock(
                        presets = DeadlineReminderConfig.HOMEWORK_PRESET_MINUTES,
                        rawText = draftHomeworkLeadText,
                        parsedMinutes = parsedHomeworkMin,
                        valid = validHomeworkMin,
                        inputLabel = "自定义作业提前分钟数（5 - 10080）",
                        onTextChange = { draftHomeworkLeadText = it }
                    )
                }
            }

            SmallTitle(text = "考试结束提醒")
            Card(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "考试结束提醒",
                    summary = if (draftExamEnabled && parsedExamMin != null && validExamMin) {
                        "提前 ${DeadlineReminderPolicy.formatLeadDuration(parsedExamMin)}"
                    } else {
                        null
                    },
                    checked = draftExamEnabled,
                    enabled = draftEnabled,
                    onCheckedChange = { draftExamEnabled = it },
                    startAction = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.EventNote,
                            contentDescription = null,
                            tint = if (draftEnabled && draftExamEnabled) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
                if (draftEnabled && draftExamEnabled) {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    LeadTimeEditorBlock(
                        presets = DeadlineReminderConfig.EXAM_PRESET_MINUTES,
                        rawText = draftExamLeadText,
                        parsedMinutes = parsedExamMin,
                        valid = validExamMin,
                        inputLabel = "自定义考试提前分钟数（5 - 10080）",
                        onTextChange = { draftExamLeadText = it }
                    )
                }
            }

            SmallTitle(text = "系统权限与定时精度")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "通知权限",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (hasNotifPerm) {
                                    "已授权，到期前可正常推送作业/考试提醒"
                                } else {
                                    "未授权，系统会拦截提醒通知，请先授予通知权限"
                                },
                                fontSize = 12.sp,
                                color = if (hasNotifPerm) MiuixTheme.colorScheme.onSurfaceVariantSummary
                                else MiuixTheme.colorScheme.error
                            )
                        }
                        if (!hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(
                                text = if (notifDeniedOnce) "去设置" else "授权",
                                onClick = {
                                    if (notifDeniedOnce) {
                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        runCatching { context.startActivity(intent) }
                                    } else {
                                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                colors = ButtonDefaults.textButtonColorsPrimary()
                            )
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = if (canExactAlarm) Icons.Rounded.Alarm else Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = if (canExactAlarm) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.error,
                                    modifier = Modifier
                                        .padding(top = 2.dp, end = 8.dp)
                                        .size(18.dp)
                                )
                                Column {
                                    Text(
                                        text = if (canExactAlarm) "精确闹钟权限已开启" else "精确闹钟未授权（已平滑降级）",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (canExactAlarm) {
                                            "将按「截止时间 - 提前时长」准时触发，无常驻后台耗电"
                                        } else {
                                            "未授予精确闹钟权限时自动使用系统节能非精确调度，提醒可能略有延迟"
                                        },
                                        fontSize = 12.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                            }
                            if (!canExactAlarm) {
                                Spacer(modifier = Modifier.width(8.dp))
                                TextButton(
                                    text = "去开启",
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                DeadlineReminderScheduler.buildExactAlarmSettingsIntent(context)
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (lastSummary != null) {
                val infoBg = MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(infoBg)
                        .border(
                            width = 1.dp,
                            color = MiuixTheme.colorScheme.outline.copy(alpha = 0.25f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    val statusLine = when {
                        !lastSummary.enabled -> "截止提醒已关闭，所有待发闹钟均已取消。"
                        !lastSummary.homeworkEnabled && !lastSummary.examEnabled ->
                            "作业与考试提醒均未启用，当前无排程任务。"
                        lastSummary.scheduledCount == 0 ->
                            "提醒已开启，当前暂无符合条件的待截止未完成任务。"
                        lastSummary.usedInexactFallback ->
                            "已排程 ${lastSummary.scheduledCount} 项待截止提醒（节能非精确模式）。"
                        else ->
                            "已精确排程 ${lastSummary.scheduledCount} 项待截止提醒。"
                    }
                    Text(
                        text = statusLine,
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "保存设置",
                    enabled = canSave,
                    onClick = {
                        val hwMin = parsedHomeworkMin ?: return@TextButton
                        val examMin = parsedExamMin ?: return@TextButton
                        onSaveConfig(
                            DeadlineReminderConfig(
                                enabled = draftEnabled,
                                homeworkEnabled = draftHomeworkEnabled,
                                examEnabled = draftExamEnabled,
                                homeworkLeadMinutes = hwMin,
                                examLeadMinutes = examMin
                            )
                        )
                        onDismiss()
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeadTimeEditorBlock(
    presets: List<Int>,
    rawText: String,
    parsedMinutes: Int?,
    valid: Boolean,
    inputLabel: String,
    onTextChange: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { preset ->
                val selected = parsedMinutes == preset
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.secondaryContainer
                        )
                        .clickable { onTextChange(preset.toString()) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = DeadlineReminderPolicy.formatLeadDuration(preset),
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) MiuixTheme.colorScheme.onPrimary
                        else MiuixTheme.colorScheme.onSurface
                    )
                }
            }
        }

        TextField(
            value = rawText,
            onValueChange = { raw ->
                onTextChange(raw.filter { it.isDigit() }.take(5))
            },
            label = inputLabel,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        if (!valid) {
            Text(
                text = "请输入 ${DeadlineReminderConfig.MIN_LEAD_MINUTES} 到 ${DeadlineReminderConfig.MAX_LEAD_MINUTES} 分钟（最多 7 天）",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.error
            )
        } else if (parsedMinutes != null) {
            Text(
                text = "当前设定：提前 ${DeadlineReminderPolicy.formatLeadDuration(parsedMinutes)}",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
    }
}
