package com.zhixu.app.feature.schedule.components

import android.Manifest
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.rounded.Alarm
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
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import com.zhixu.app.data.schedule.reminder.ReminderScheduleSummary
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

private val ReminderPresetMinutes = listOf(5, 10, 15, 20, 30, 45, 60)

/**
 * MIUIX Half-Sheet configuring course class reminder notifications:
 * - Master toggle & custom lead time (presets + direct numeric input, 1..180 min)
 * - Android 13+ notification permission check & one-tap request
 * - Android 12+ exact-alarm permission check with graceful inexact fallback notice
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CourseReminderSheet(
    show: Boolean,
    config: CourseReminderConfigEntity,
    lastSummary: ReminderScheduleSummary?,
    onSaveSettings: (enabled: Boolean, leadMinutes: Int) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var draftEnabled by remember(show, config.enabled) { mutableStateOf(config.enabled) }
    var draftLeadText by remember(show, config.leadMinutes) {
        mutableStateOf(config.leadMinutes.coerceIn(CourseReminderScheduler.MIN_LEAD_MINUTES, CourseReminderScheduler.MAX_LEAD_MINUTES).toString())
    }
    var hasNotifPerm by remember { mutableStateOf(CourseReminderScheduler.hasNotificationPermission(context)) }
    var canExactAlarm by remember { mutableStateOf(CourseReminderScheduler.canScheduleExactAlarms(context)) }
    var notifDeniedOnce by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
        if (!granted) notifDeniedOnce = true
    }

    LaunchedEffect(show) {
        if (show) {
            hasNotifPerm = CourseReminderScheduler.hasNotificationPermission(context)
            canExactAlarm = CourseReminderScheduler.canScheduleExactAlarms(context)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPerm = CourseReminderScheduler.hasNotificationPermission(context)
                canExactAlarm = CourseReminderScheduler.canScheduleExactAlarms(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val parsedMinutes = draftLeadText.trim().toIntOrNull()
    val validMinutes = parsedMinutes != null &&
        parsedMinutes in CourseReminderScheduler.MIN_LEAD_MINUTES..CourseReminderScheduler.MAX_LEAD_MINUTES

    MiuixHalfSheet(
        show = show,
        title = "课程上课提醒",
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
                    title = "开启课前提醒通知",
                    summary = "严格按当前课表时间配置计算上课时间，每节课仅提醒一次，点击通知直达课程详情",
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

            SmallTitle(text = "提前提醒时间（分钟）")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReminderPresetMinutes.forEach { preset ->
                            val selected = parsedMinutes == preset
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MiuixTheme.colorScheme.primary
                                        else MiuixTheme.colorScheme.secondaryContainer
                                    )
                                    .clickable { draftLeadText = preset.toString() }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${preset}分钟",
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) MiuixTheme.colorScheme.onPrimary
                                    else MiuixTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    TextField(
                        value = draftLeadText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(3)
                            draftLeadText = digits
                        },
                        label = "自定义提前分钟数（1 - 180）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!validMinutes) {
                        Text(
                            text = "请输入 1 到 180 之间的整数分钟数",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.error
                        )
                    }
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
                    // Android 13+ Notification Permission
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
                                text = if (hasNotifPerm) "已授权，可正常弹出上课提醒" else "未授权，开启提醒后可能无法显示通知",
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
                                        text = if (canExactAlarm) "精确闹钟权限已开启" else "精确闹钟未授权（将自动降级）",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (canExactAlarm) {
                                            "可在设定分钟准时触发课程提醒，无需后台轮询"
                                        } else {
                                            "未授予精确闹钟权限时将自动使用系统节能定时，提醒可能存在几分钟延迟"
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
                                                CourseReminderScheduler.buildExactAlarmSettingsIntent(context)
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
                        !lastSummary.enabled -> "课前提醒已关闭，所有待触发提醒均已取消。"
                        lastSummary.scheduledCount == 0 -> "提醒已开启（提前 ${lastSummary.leadMinutes} 分钟），未来 14 天内暂无待提醒课程。"
                        lastSummary.usedInexactFallback -> "已排程未来 14 天内 ${lastSummary.scheduledCount} 节课程提醒（提前 ${lastSummary.leadMinutes} 分钟，节能定时模式）。"
                        else -> "已精确排程未来 14 天内 ${lastSummary.scheduledCount} 节课程提醒（提前 ${lastSummary.leadMinutes} 分钟）。"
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
                    enabled = validMinutes,
                    onClick = {
                        val minutes = parsedMinutes ?: return@TextButton
                        onSaveSettings(draftEnabled, minutes)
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
