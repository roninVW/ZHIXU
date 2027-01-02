package com.zhixu.app.feature.settings

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AssignmentLate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.BlurLinear
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Water
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.core.ScheduleViewMode
import com.zhixu.app.core.ThemeMode
import com.zhixu.app.data.hitokoto.HitokotoSettings
import com.zhixu.app.data.hitokoto.HitokotoTransitionStyle
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.reminder.DeadlineReminderConfig
import com.zhixu.app.data.homework.reminder.DeadlineReminderPolicy
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.reminder.DeadlineReminderStore
import com.zhixu.app.data.homework.reminder.DeadlineReminderSummary
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.schedule.maintenance.CredentialHealthState
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceConfig
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenancePolicy
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceSnapshot
import com.zhixu.app.data.update.UpdateChannel
import com.zhixu.app.data.update.UpdateUiState
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyle
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyleStore
import com.zhixu.app.feature.homework.widget.HomeworkWidgetSettings
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggSettings
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetSettings
import com.zhixu.app.feature.schedule.widget.WidgetTextScrimMode
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.sync.ChaoxingScheduleSyncUiState
import com.zhixu.app.feature.update.UpdateScreenState
import com.zhixu.app.feature.update.formatUpdateCheckTime
import com.zhixu.app.feature.update.openUrlInBrowser
import com.zhixu.app.feature.update.summarizeUpdateStatus
import com.zhixu.app.ui.adaptive.AppUiThemeStore
import com.zhixu.app.ui.adaptive.AppUiThemeStyle
import com.zhixu.app.ui.adaptive.ArrowPreference
import com.zhixu.app.ui.adaptive.Card
import com.zhixu.app.ui.adaptive.HorizontalDivider
import com.zhixu.app.ui.adaptive.InfiniteProgressIndicator
import com.zhixu.app.ui.adaptive.OverlayDialog
import com.zhixu.app.ui.adaptive.SliderPreference
import com.zhixu.app.ui.adaptive.SmallTitle
import com.zhixu.app.ui.adaptive.SwitchPreference
import com.zhixu.app.ui.adaptive.TextButton
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.components.ProgressivePageScaffold
import com.zhixu.app.ui.components.rememberLazyListCollapseProgress
import com.zhixu.app.ui.miuix.MiuixTagBadge
import com.zhixu.app.ui.submenu.LiquidDropdownPreference
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Settings screen with MIUIX Preferences and unified Liquid Glass Dropdown submenus
 * ([LiquidDropdownPreference]), while keeping real-time optical tuning for the preserved
 * Liquid Glass Dock.
 */
@Composable
fun SettingsScreen(
    timeConfig: ScheduleTimeConfigState,
    onOpenTimeConfig: () -> Unit = {},
    hitokotoSettings: HitokotoSettings = HitokotoSettings(),
    onHitokotoMasterChange: (Boolean) -> Unit = {},
    onHitokotoFloatingChange: (Boolean) -> Unit = {},
    onHitokotoTransitionModeChange: (Boolean, HitokotoTransitionStyle) -> Unit = { _, _ -> },
    onHitokotoIdleTakeoverChange: (Boolean) -> Unit = {},
    onHitokotoAutoRefreshChange: (Boolean) -> Unit = {},
    onOpenHitokotoAutoRefreshInterval: () -> Unit = {},
    updateState: UpdateScreenState = UpdateScreenState(),
    onManualCheckUpdate: () -> Unit = {},
    onOpenUpdateDetails: () -> Unit = {},
    onSelectUpdateChannel: (UpdateChannel, Boolean) -> Unit = { _, _ -> },
    activeSchoolSource: ScheduleSchoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
    onSchoolSourceChange: (ScheduleSchoolSource) -> Unit = {},
    chaoxingSyncState: ChaoxingScheduleSyncUiState = ChaoxingScheduleSyncUiState(),
    activeTimeConfigSnapshot: SchoolTimeConfigSnapshot? = null,
    hasPendingTimeConfigUpdate: Boolean = false,
    onOpenScheduleAuth: () -> Unit = {},
    baseTeachingWeek: Int = ScheduleTimeConfig.BASE_CURRENT_WEEK,
    onOpenTeachingWeekPicker: () -> Unit = {},
    syncMonthCount: Int = ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT,
    syncRangeSummary: String = "",
    onSyncMonthCountChange: (Int) -> Unit = {},
    reminderConfig: CourseReminderConfigEntity = CourseReminderConfigEntity(),
    onReminderToggleChange: (Boolean) -> Unit = {},
    onOpenReminderSheet: () -> Unit = {},
    deadlineReminderConfig: DeadlineReminderConfig = DeadlineReminderConfig(),
    deadlineReminderSummary: DeadlineReminderSummary? = null,
    onDeadlineReminderToggleChange: (Boolean) -> Unit = {},
    onOpenDeadlineReminderSheet: () -> Unit = {},
    exportedCalendarCount: Int = 0,
    lastCalendarExportMillis: Long = 0L,
    onOpenSystemCalendarSheet: () -> Unit = {},
    maintenanceState: ScheduleMaintenanceSnapshot = ScheduleMaintenanceSnapshot(),
    onSetBackgroundAutoSyncEnabled: (Boolean) -> Unit = {},
    onSetBackgroundSyncIntervalHours: (Int) -> Unit = {},
    onTriggerImmediateMaintenanceSync: () -> Unit = {},
    onOpenCredentialRecovery: () -> Unit = {},
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appState = LocalAppState.current
    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)
    var showAboutDialog by remember { mutableStateOf(false) }
    var homeworkOverdueDays by remember(context) {
        mutableIntStateOf(HomeworkWidgetSettings.getOverdueWindowDays(context))
    }
    var scheduleWidgetScrimMode by remember(context) {
        mutableStateOf(ScheduleWidgetSettings.getTextScrimMode(context))
    }
    var scheduleWidgetBlurWidth by remember(context) {
        mutableFloatStateOf(ScheduleWidgetSettings.getProgressiveBlurWidth(context))
    }
    var scheduleWidgetBlurWidthEditTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(scheduleWidgetBlurWidthEditTick) {
        if (scheduleWidgetBlurWidthEditTick > 0) {
            delay(150L)
            ScheduleWidgetProvider.clearRenderFingerprints()
            ScheduleWidgetProvider.refreshAllWidgets(context)
        }
    }
    remember(context) { ScheduleWidgetSettings.ensureInitialized(context) }
    val hideEmptyWeekendInWidget by ScheduleWidgetSettings.hideEmptyWeekendState.collectAsState()
    remember(context) { ScheduleEasterEggSettings.ensureInitialized(context) }
    val easterEggPrefs by ScheduleEasterEggSettings.state.collectAsState()
    remember(context) { AppUiThemeStore.ensureInitialized(context) }
    val uiThemeStyle by AppUiThemeStore.styleState.collectAsState()
    val liquidGlassSupported = remember { AppUiThemeStore.isLiquidGlassSupported() }
    val uiThemeStyleEntries = AppUiThemeStyle.entries
    remember(context) { HomeworkCardStyleStore.ensureInitialized(context) }
    val homeworkCardStyle by HomeworkCardStyleStore.styleState.collectAsState()
    remember(context) { DeadlineReminderStore.ensureLoaded(context) }
    val deadlineNotifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, "未授予通知权限，截止提醒可能无法显示，请在提醒设置中授权", Toast.LENGTH_SHORT).show()
        }
    }

    val themeModeEntries = ThemeMode.entries
    val viewModeEntries = ScheduleViewMode.entries
    val homeworkCardStyleEntries = HomeworkCardStyle.entries
    val schoolSourceEntries = ScheduleSchoolSource.entries
    val syncMonthOptions = listOf(1, 3, 5, 7, 9, 12)
    val syncMonthLabels = listOf(
        "1 个月",
        "3 个月",
        "5 个月（默认）",
        "7 个月",
        "9 个月",
        "12 个月"
    )
    val selectedSyncMonthIndex = syncMonthOptions.indexOf(syncMonthCount)
        .takeIf { it >= 0 }
        ?: syncMonthOptions.indexOf(ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT)
    val subtitleText = "外观、课表与提醒"

    ProgressivePageScaffold(
        title = "设置",
        subtitle = subtitleText,
        collapseProgress = collapseProgress,
        modifier = modifier
    ) { topBarInset ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = topBarInset,
                bottom = dockBottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "settings_large_title_spacer") {
                Spacer(modifier = Modifier.height(CollapsingTitleDefaults.LargeTitleSlotHeight))
            }
            item(key = "theme_section_title") {
                SmallTitle(
                    text = "外观与课表",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "theme_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    LiquidDropdownPreference(
                        title = "界面风格",
                        summary = if (liquidGlassSupported) uiThemeStyle.description else "液态玻璃需 Android 12 及以上",
                        items = uiThemeStyleEntries.map { it.label },
                        selectedIndex = uiThemeStyleEntries.indexOf(uiThemeStyle).coerceAtLeast(0),
                        enabled = liquidGlassSupported,
                        onSelectedIndexChange = { idx ->
                            val chosen = uiThemeStyleEntries[idx]
                            AppUiThemeStore.setStyle(context, chosen)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "深浅色模式",
                        items = themeModeEntries.map { it.label },
                        selectedIndex = themeModeEntries.indexOf(appState.themeMode).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            appState.themeMode = themeModeEntries[idx]
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "动态取色",
                        summary = "跟随壁纸配色",
                        checked = appState.useMonetColor,
                        onCheckedChange = { appState.useMonetColor = it },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Palette,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "默认课表视图",
                        items = viewModeEntries.map { it.label },
                        selectedIndex = viewModeEntries.indexOf(appState.scheduleViewMode).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            appState.scheduleViewMode = viewModeEntries[idx]
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.CalendarViewWeek,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "作业卡片风格",
                        items = homeworkCardStyleEntries.map { it.label },
                        selectedIndex = homeworkCardStyleEntries.indexOf(homeworkCardStyle).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val chosen = homeworkCardStyleEntries.getOrElse(idx) { HomeworkCardStyle.DEFAULT }
                            HomeworkCardStyleStore.setStyle(context, chosen)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Style,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "课表彩蛋",
                        summary = "空白时段随机角色",
                        checked = easterEggPrefs.enabled,
                        onCheckedChange = { enabled ->
                            ScheduleEasterEggSettings.setEnabled(context, enabled)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "课表来源",
                        summary = "切换保留现有课程",
                        items = schoolSourceEntries.map { it.displayName },
                        selectedIndex = schoolSourceEntries.indexOf(activeSchoolSource).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val chosen = schoolSourceEntries.getOrElse(idx) { ScheduleSchoolSource.CAMPUS_PORTAL }
                            onSchoolSourceChange(chosen)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.School,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    if (activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        val cxSummary = when {
                            !chaoxingSyncState.isLoggedIn -> "未登录"
                            chaoxingSyncState.totalSyncedCourses > 0 -> "已同步 ${chaoxingSyncState.totalSyncedCourses} 节课"
                            else -> "已登录 · 待同步"
                        }
                        ArrowPreference(
                            title = "学习通课表",
                            summary = cxSummary,
                            startAction = {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 14.dp)
                                )
                            },
                            onClick = onOpenScheduleAuth
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "当前教学周",
                        summary = "第 $baseTeachingWeek 周",
                        startAction = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.EventNote,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenTeachingWeekPicker
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "节次时间",
                        summary = buildString {
                            append("${timeConfig.sectionCount} 节")
                            if (hasPendingTimeConfigUpdate) {
                                append(" · 有更新")
                            } else {
                                activeTimeConfigSnapshot?.let { append(" · ${it.origin.label}") }
                            }
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenTimeConfig
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "同步范围",
                        summary = when {
                            activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB -> "仅门户模式生效"
                            syncRangeSummary.isNotBlank() -> syncRangeSummary
                            else -> null
                        },
                        items = syncMonthLabels,
                        selectedIndex = selectedSyncMonthIndex,
                        onSelectedIndexChange = { idx ->
                            val months = syncMonthOptions.getOrElse(idx) { ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT }
                            onSyncMonthCountChange(months)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.DateRange,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                }
            }

            item(key = "background_maintenance_section_title") {
                SmallTitle(
                    text = "后台同步",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "background_maintenance_card") {
                val intervalOptions = ScheduleMaintenanceConfig.INTERVAL_HOUR_OPTIONS
                val intervalLabels = remember(intervalOptions) {
                    intervalOptions.map { ScheduleMaintenanceConfig.formatIntervalLabel(it) }
                }
                val selectedIntervalIdx = intervalOptions.indexOf(maintenanceState.config.effectiveIntervalHours)
                    .takeIf { it >= 0 }
                    ?: intervalOptions.indexOf(ScheduleMaintenanceConfig.DEFAULT_INTERVAL_HOURS)

                val healthBadgeColor = when (maintenanceState.credentialHealth) {
                    CredentialHealthState.VALID -> MiuixTheme.colorScheme.primary
                    CredentialHealthState.EXPIRING_SOON -> androidx.compose.ui.graphics.Color(0xFFD97706)
                    CredentialHealthState.EXPIRED -> MiuixTheme.colorScheme.error
                    CredentialHealthState.VERIFY_FAILED -> androidx.compose.ui.graphics.Color(0xFFD97706)
                    CredentialHealthState.UNKNOWN -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                }

                val lastSyncStr = ScheduleMaintenancePolicy.formatTimestamp(maintenanceState.lastSyncAtMillis)
                val nextSyncStr = when {
                    !maintenanceState.config.autoSyncEnabled -> null
                    maintenanceState.config.pausedDueToExpiry -> "已暂停"
                    maintenanceState.nextScheduledAtMillis > 0L ->
                        ScheduleMaintenancePolicy.formatTimestamp(maintenanceState.nextScheduledAtMillis)
                    else -> null
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "自动同步",
                        summary = when {
                            !maintenanceState.config.autoSyncEnabled -> null
                            maintenanceState.config.pausedDueToExpiry -> "凭证过期已暂停"
                            else -> "每 ${maintenanceState.config.effectiveIntervalHours} 小时维护凭证与课表"
                        },
                        checked = maintenanceState.config.autoSyncEnabled,
                        onCheckedChange = onSetBackgroundAutoSyncEnabled,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.CloudSync,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "同步间隔",
                        summary = if (maintenanceState.config.autoSyncEnabled) null else "需先开启自动同步",
                        items = intervalLabels,
                        selectedIndex = selectedIntervalIdx,
                        enabled = maintenanceState.config.autoSyncEnabled,
                        onSelectedIndexChange = { idx ->
                            val hours = intervalOptions.getOrElse(idx) {
                                ScheduleMaintenanceConfig.DEFAULT_INTERVAL_HOURS
                            }
                            onSetBackgroundSyncIntervalHours(hours)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = if (maintenanceState.config.autoSyncEnabled) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
                                },
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "凭证状态",
                        summary = maintenanceState.credentialDetail,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = healthBadgeColor,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        endActions = {
                            MiuixTagBadge(
                                text = maintenanceState.credentialHealth.label,
                                accent = healthBadgeColor,
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        },
                        onClick = onOpenCredentialRecovery
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val syncStatusSummary = buildString {
                        append("上次 $lastSyncStr · ${maintenanceState.lastSyncOutcome.label}")
                        if (nextSyncStr != null) {
                            append(" · 下次 $nextSyncStr")
                        }
                    }
                    ArrowPreference(
                        title = "立即同步",
                        summary = syncStatusSummary,
                        enabled = !maintenanceState.isRunning,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        endActions = {
                            if (maintenanceState.isRunning) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    InfiniteProgressIndicator(
                                        color = MiuixTheme.colorScheme.primary,
                                        size = 16.dp,
                                        strokeWidth = 2.dp,
                                        orbitingDotSize = 3.dp
                                    )
                                    Text(
                                        text = "同步中",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        },
                        onClick = onTriggerImmediateMaintenanceSync
                    )
                }
            }

            item(key = "schedule_extensions_section_title") {
                SmallTitle(
                    text = "提醒与组件",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "schedule_extensions_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "上课提醒",
                        summary = if (reminderConfig.enabled) "提前 ${reminderConfig.leadMinutes} 分钟" else null,
                        checked = reminderConfig.enabled,
                        onCheckedChange = onReminderToggleChange,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "上课提醒设置",
                        summary = "提前 ${reminderConfig.leadMinutes} 分钟",
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Alarm,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenReminderSheet
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val deadlineSummaryText = when {
                        !deadlineReminderConfig.enabled -> null
                        !DeadlineReminderScheduler.hasNotificationPermission(context) -> "缺少通知权限"
                        else -> buildString {
                            val parts = buildList {
                                if (deadlineReminderConfig.homeworkEnabled) {
                                    add("作业 ${DeadlineReminderPolicy.formatLeadDuration(deadlineReminderConfig.safeHomeworkLeadMinutes)}")
                                }
                                if (deadlineReminderConfig.examEnabled) {
                                    add("考试 ${DeadlineReminderPolicy.formatLeadDuration(deadlineReminderConfig.safeExamLeadMinutes)}")
                                }
                            }
                            append(if (parts.isEmpty()) "未勾选类型" else parts.joinToString(" · "))
                            val scheduled = deadlineReminderSummary?.scheduledCount ?: 0
                            if (scheduled > 0) append(" · $scheduled 项")
                        }
                    }
                    SwitchPreference(
                        title = "截止提醒",
                        summary = deadlineSummaryText,
                        checked = deadlineReminderConfig.enabled,
                        onCheckedChange = { enabled ->
                            if (enabled &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !DeadlineReminderScheduler.hasNotificationPermission(context)
                            ) {
                                deadlineNotifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            onDeadlineReminderToggleChange(enabled)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.AssignmentLate,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "截止提醒设置",
                        summary = buildString {
                            append("作业 ${DeadlineReminderPolicy.formatLeadDuration(deadlineReminderConfig.safeHomeworkLeadMinutes)}")
                            append(" · 考试 ${DeadlineReminderPolicy.formatLeadDuration(deadlineReminderConfig.safeExamLeadMinutes)}")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !DeadlineReminderScheduler.canScheduleExactAlarms(context)) {
                                append(" · 节能")
                            }
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Alarm,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenDeadlineReminderSheet
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val calendarSummary = if (exportedCalendarCount > 0) {
                        val lastStr = if (lastCalendarExportMillis > 0L) {
                            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                                .format(java.util.Date(lastCalendarExportMillis))
                        } else {
                            ""
                        }
                        if (lastStr.isNotEmpty()) {
                            "已同步 $exportedCalendarCount 条 · $lastStr"
                        } else {
                            "已同步 $exportedCalendarCount 条"
                        }
                    } else {
                        null
                    }
                    ArrowPreference(
                        title = "同步系统日历",
                        summary = calendarSummary,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.CalendarMonth,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenSystemCalendarSheet
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val overdueOptions = HomeworkWidgetSettings.OVERDUE_WINDOW_OPTIONS
                    val selectedOverdueIndex = overdueOptions.indexOf(homeworkOverdueDays)
                        .takeIf { it >= 0 }
                        ?: overdueOptions.indexOf(HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS)
                    LiquidDropdownPreference(
                        title = "作业组件逾期",
                        items = overdueOptions.map { HomeworkWidgetSettings.optionLabel(it) },
                        selectedIndex = selectedOverdueIndex,
                        onSelectedIndexChange = { idx ->
                            val chosen = overdueOptions.getOrElse(idx) {
                                HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS
                            }
                            homeworkOverdueDays = chosen
                            HomeworkWidgetSettings.setOverdueWindowDays(context, chosen)
                            ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(context)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val scrimModeEntries = WidgetTextScrimMode.entries
                    LiquidDropdownPreference(
                        title = "课表组件遮罩",
                        items = scrimModeEntries.map { it.label },
                        selectedIndex = scrimModeEntries.indexOf(scheduleWidgetScrimMode).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val chosen = scrimModeEntries.getOrElse(idx) { WidgetTextScrimMode.GRADIENT_ALPHA }
                            scheduleWidgetScrimMode = chosen
                            ScheduleWidgetSettings.setTextScrimMode(context, chosen)
                            ScheduleWidgetProvider.clearRenderFingerprints()
                            ScheduleWidgetProvider.refreshAllWidgets(context)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.BlurLinear,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    if (scheduleWidgetScrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SliderPreference(
                            title = "模糊遮罩宽度",
                            value = scheduleWidgetBlurWidth,
                            onValueChange = { raw ->
                                val snapped = (raw * 100f).roundToInt() / 100f
                                val clamped = ScheduleWidgetSettings.clampProgressiveBlurWidth(snapped)
                                if (clamped != scheduleWidgetBlurWidth) {
                                    scheduleWidgetBlurWidth = clamped
                                    ScheduleWidgetSettings.setProgressiveBlurWidth(context, clamped)
                                    scheduleWidgetBlurWidthEditTick++
                                }
                            },
                            valueRange = ScheduleWidgetSettings.MIN_PROGRESSIVE_BLUR_WIDTH..ScheduleWidgetSettings.MAX_PROGRESSIVE_BLUR_WIDTH,
                            valueText = "${(scheduleWidgetBlurWidth * 100f).roundToInt()}%"
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "隐藏无课周末",
                        summary = "课表与小组件生效",
                        checked = hideEmptyWeekendInWidget,
                        onCheckedChange = { enabled ->
                            ScheduleWidgetSettings.setHideEmptyWeekendEnabled(context, enabled)
                            ScheduleWidgetProvider.clearRenderFingerprints()
                            ScheduleWidgetProvider.refreshAllWidgets(context)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.EventBusy,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                }
            }

            item(key = "hitokoto_section_title") {
                SmallTitle(
                    text = "动态一言",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "hitokoto_settings_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "显示一言",
                        summary = "顶栏展示，点击切换",
                        checked = hitokotoSettings.enabled,
                        onCheckedChange = onHitokotoMasterChange,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.FormatQuote,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "文字漂浮",
                        checked = hitokotoSettings.floatingEnabled,
                        enabled = hitokotoSettings.enabled,
                        onCheckedChange = onHitokotoFloatingChange,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Waves,
                                contentDescription = null,
                                tint = if (hitokotoSettings.enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    val transitionLabels = listOf(
                        HitokotoTransitionStyle.WATER_SURFACE.label,
                        HitokotoTransitionStyle.SHATTER_REASSEMBLE.label,
                        "简洁淡入淡出"
                    )
                    val selectedTransitionIndex = when {
                        !hitokotoSettings.waterTransitionEnabled -> 2
                        hitokotoSettings.transitionStyle == HitokotoTransitionStyle.SHATTER_REASSEMBLE -> 1
                        else -> 0
                    }
                    LiquidDropdownPreference(
                        title = "切换动效",
                        items = transitionLabels,
                        selectedIndex = selectedTransitionIndex,
                        enabled = hitokotoSettings.enabled,
                        onSelectedIndexChange = { idx ->
                            when (idx) {
                                0 -> onHitokotoTransitionModeChange(true, HitokotoTransitionStyle.WATER_SURFACE)
                                1 -> onHitokotoTransitionModeChange(true, HitokotoTransitionStyle.SHATTER_REASSEMBLE)
                                else -> onHitokotoTransitionModeChange(false, hitokotoSettings.transitionStyle)
                            }
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Water,
                                contentDescription = null,
                                tint = if (hitokotoSettings.enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "空闲居中展示",
                        summary = if (hitokotoSettings.enabled) "静置 10 秒触发" else null,
                        checked = hitokotoSettings.idleTitleTakeoverEnabled,
                        enabled = hitokotoSettings.enabled,
                        onCheckedChange = onHitokotoIdleTakeoverChange,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.HourglassTop,
                                contentDescription = null,
                                tint = if (hitokotoSettings.enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = "自动切换",
                        summary = if (hitokotoSettings.enabled && hitokotoSettings.autoRefreshEnabled) {
                            "每 ${hitokotoSettings.formatAutoRefreshInterval()}"
                        } else {
                            null
                        },
                        checked = hitokotoSettings.autoRefreshEnabled,
                        enabled = hitokotoSettings.enabled,
                        onCheckedChange = onHitokotoAutoRefreshChange,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Autorenew,
                                contentDescription = null,
                                tint = if (hitokotoSettings.enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "切换间隔",
                        summary = hitokotoSettings.formatAutoRefreshInterval(),
                        enabled = hitokotoSettings.effectiveAutoRefresh,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = if (hitokotoSettings.effectiveAutoRefresh) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = onOpenHitokotoAutoRefreshInterval
                    )
                }
            }

            item(key = "dock_section_title") {
                SmallTitle(
                    text = "Dock 光学",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "dock_optics_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "光谱色散",
                        checked = appState.chromaticAberrationEnabled,
                        onCheckedChange = { appState.chromaticAberrationEnabled = it },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SliderPreference(
                        title = "透镜折射",
                        value = appState.refractionScale,
                        onValueChange = { appState.refractionScale = it },
                        valueRange = 0.25f..1.6f,
                        valueText = "${(appState.refractionScale * 100).roundToInt()}%"
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SliderPreference(
                        title = "背景模糊",
                        value = appState.blurScale,
                        onValueChange = { appState.blurScale = it },
                        valueRange = 0.2f..1.8f,
                        valueText = "${(appState.blurScale * 100).roundToInt()}%"
                    )
                }
            }

            item(key = "about_section_title") {
                SmallTitle(
                    text = "关于与更新",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "about_card") {
                val isChecking = updateState.status is UpdateUiState.Checking
                val isTransferBusy = updateState.status is UpdateUiState.Downloading ||
                    updateState.status is UpdateUiState.Downloaded ||
                    updateState.status is UpdateUiState.Verifying ||
                    updateState.status is UpdateUiState.Installing
                val currentChannel = updateState.selectedChannel
                val updateChannels = UpdateChannel.entries
                val channelLabels = listOf("Gitee（默认）", "GitHub")
                val statusLabel = summarizeUpdateStatus(updateState.status)
                val lastCheckLabel = formatUpdateCheckTime(updateState.lastCheckedAt)
                val hasUpdate = updateState.cachedAvailableUpdate != null || updateState.status is UpdateUiState.UpdateAvailable

                Card(modifier = Modifier.fillMaxWidth()) {
                    ArrowPreference(
                        title = "版本 v${updateState.currentVersionName}",
                        summary = if (updateState.lastCheckedAt > 0L) "$statusLabel · $lastCheckLabel" else statusLabel,
                        enabled = !isChecking,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = if (hasUpdate) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        endActions = {
                            if (isChecking) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    InfiniteProgressIndicator(
                                        color = MiuixTheme.colorScheme.primary,
                                        size = 16.dp,
                                        strokeWidth = 2.dp,
                                        orbitingDotSize = 3.dp
                                    )
                                    Text(
                                        text = "检查中",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            } else {
                                Text(
                                    text = if (hasUpdate) "查看更新" else "检查更新",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(end = 4.dp)
                                )
                            }
                        },
                        onClick = {
                            if (hasUpdate) onOpenUpdateDetails() else onManualCheckUpdate()
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    LiquidDropdownPreference(
                        title = "更新渠道",
                        items = channelLabels,
                        selectedIndex = updateChannels.indexOf(currentChannel).coerceAtLeast(0),
                        enabled = !isChecking && !isTransferBusy,
                        onSelectedIndexChange = { idx ->
                            val chosen = updateChannels.getOrElse(idx) { UpdateChannel.DEFAULT }
                            onSelectUpdateChannel(chosen, false)
                        },
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "项目仓库",
                        summary = currentChannel.repoPageUrl.removePrefix("https://"),
                        startAction = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = { openUrlInBrowser(context, currentChannel.repoPageUrl) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "重置光学参数",
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = {
                            appState.refractionScale = 1f
                            appState.blurScale = 1f
                            appState.chromaticAberrationEnabled = true
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "关于知序",
                        summary = "v${updateState.currentVersionName} (${updateState.currentVersionCode})",
                        holdDownState = showAboutDialog,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = { showAboutDialog = true }
                    )
                }
            }
        }
    }

    OverlayDialog(
        title = "Liquid Glass + MIUIX 混合架构",
        summary = "架构分层说明",
        show = showAboutDialog,
        onDismissRequest = { showAboutDialog = false }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "• 底部悬浮 Dock：完整保留 Kyant0 Backdrop 2.0.2 三层液态玻璃实现（背景采样、高斯模糊、AGSL 透镜折射、7 色色散与阻尼形变）。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceSecondary
            )
            Text(
                text = "• 页面与交互组件：全面采用 MIUIX 0.9.4（MiuixTheme、Scaffold、TopAppBar、Card、TabRow、SearchBar、Preference、OverlayDialog 与 OverlayBottomSheet）。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceSecondary
            )
            Spacer(Modifier.height(6.dp))
            TextButton(
                text = "知道了",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = { showAboutDialog = false },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
