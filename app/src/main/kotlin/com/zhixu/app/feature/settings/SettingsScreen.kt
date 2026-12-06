package com.zhixu.app.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Water
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.core.ScheduleViewMode
import com.zhixu.app.core.ThemeMode
import com.zhixu.app.data.hitokoto.HitokotoSettings
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.update.GitHubReleaseService
import com.zhixu.app.data.update.UpdateUiState
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.sync.ChaoxingScheduleSyncUiState
import com.zhixu.app.feature.update.UpdateScreenState
import com.zhixu.app.feature.update.formatUpdateCheckTime
import com.zhixu.app.feature.update.openUrlInBrowser
import com.zhixu.app.feature.update.summarizeUpdateStatus
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.components.ProgressivePageScaffold
import com.zhixu.app.ui.components.rememberLazyListCollapseProgress
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * Settings screen migrated to MIUIX Preferences (OverlayDropdownPreference, SwitchPreference,
 * SliderPreference, ArrowPreference) while keeping real-time optical tuning for the preserved
 * Liquid Glass Dock.
 */
@Composable
fun SettingsScreen(
    timeConfig: ScheduleTimeConfigState,
    onOpenTimeConfig: () -> Unit = {},
    hitokotoSettings: HitokotoSettings = HitokotoSettings(),
    onHitokotoMasterChange: (Boolean) -> Unit = {},
    onHitokotoFloatingChange: (Boolean) -> Unit = {},
    onHitokotoWaterTransitionChange: (Boolean) -> Unit = {},
    onHitokotoIdleTakeoverChange: (Boolean) -> Unit = {},
    onHitokotoAutoRefreshChange: (Boolean) -> Unit = {},
    onOpenHitokotoAutoRefreshInterval: () -> Unit = {},
    updateState: UpdateScreenState = UpdateScreenState(),
    onManualCheckUpdate: () -> Unit = {},
    onOpenUpdateDetails: () -> Unit = {},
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
    exportedCalendarCount: Int = 0,
    lastCalendarExportMillis: Long = 0L,
    onOpenSystemCalendarSheet: () -> Unit = {},
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appState = LocalAppState.current
    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)
    var showAboutDialog by remember { mutableStateOf(false) }

    val themeModeEntries = ThemeMode.entries
    val viewModeEntries = ScheduleViewMode.entries
    val schoolSourceEntries = ScheduleSchoolSource.entries
    val syncMonthOptions = listOf(1, 3, 5, 7, 9, 12)
    val syncMonthLabels = listOf(
        "仅当前月（1 个月）",
        "前后各 1 月（共 3 个月）",
        "前后各 2 月（共 5 个月，默认）",
        "前后各 3 月（共 7 个月）",
        "前后各 4 月（共 9 个月）",
        "全年范围（共 12 个月）"
    )
    val selectedSyncMonthIndex = syncMonthOptions.indexOf(syncMonthCount)
        .takeIf { it >= 0 }
        ?: syncMonthOptions.indexOf(ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT)
    val subtitleText = "主题、课表与 Dock 光学配置"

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
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "settings_large_title_spacer") {
                Spacer(modifier = Modifier.height(CollapsingTitleDefaults.LargeTitleSlotHeight))
            }
            item(key = "theme_section_title") {
                SmallTitle(
                    text = "外观与主题（MIUIX）",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "theme_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    OverlayDropdownPreference(
                        title = "深浅色模式",
                        summary = "统一驱动 MIUIX 界面与底部液态玻璃 Dock",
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
                        title = "Monet 动态取色",
                        summary = "启用 Android 壁纸动态配色方案",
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
                    OverlayDropdownPreference(
                        title = "课表默认展示模式",
                        summary = "记住传统课表或日历周视图偏好",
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
                    OverlayDropdownPreference(
                        title = "课表获取方式",
                        summary = "${activeSchoolSource.subtitle}（切换不会覆盖其他来源或手动课程）",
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
                        val cxSummary = buildString {
                            append(if (chaoxingSyncState.isLoggedIn) chaoxingSyncState.cookieSummary else "未登录学习通")
                            if (chaoxingSyncState.totalSyncedCourses > 0) {
                                append(" · 已同步 ${chaoxingSyncState.totalSyncedCourses} 节课程")
                            } else {
                                append(" · 点击获取整学期课表")
                            }
                        }
                        ArrowPreference(
                            title = "学习通课表同步",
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
                        summary = "当前设定：第 $baseTeachingWeek 周（点击手动输入或选择，立即刷新课表）",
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
                        title = "课程时间配置",
                        summary = buildString {
                            append("${activeSchoolSource.shortName} · ${timeConfig.sectionCount} 节")
                            activeTimeConfigSnapshot?.let { append("（${it.origin.label}）") }
                            if (hasPendingTimeConfigUpdate) append(" · 有新时间表可更新")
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
                    OverlayDropdownPreference(
                        title = "课表同步抓取范围",
                        summary = if (activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB) {
                            "仅适用于企业微信门户按月拉取模式；学习通模式自动按整学期周次同步"
                        } else if (syncRangeSummary.isNotBlank()) {
                            "当前范围：$syncRangeSummary（修改后下次同步生效）"
                        } else {
                            "默认抓取本月前后各 2 个月，共 5 个自然月（修改后下次同步生效）"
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

            item(key = "schedule_extensions_section_title") {
                SmallTitle(
                    text = "课程提醒与系统日历",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "schedule_extensions_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "课前上课提醒",
                        summary = if (reminderConfig.enabled) {
                            "已开启 · 课前 ${reminderConfig.leadMinutes} 分钟按实际节次时间推送通知"
                        } else {
                            "开启后将按当前课表时间配置在上课前准时发送提醒"
                        },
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
                        title = "提醒提前时间与权限",
                        summary = "当前提前 ${reminderConfig.leadMinutes} 分钟 · 可自定义分钟数并检查通知与精确定时权限",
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
                    val calendarSummary = if (exportedCalendarCount > 0) {
                        val lastStr = if (lastCalendarExportMillis > 0L) {
                            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                                .format(java.util.Date(lastCalendarExportMillis))
                        } else {
                            ""
                        }
                        if (lastStr.isNotEmpty()) {
                            "已写入 $exportedCalendarCount 条日程 · 最近同步 $lastStr · 支持重复去重与一键精准删除"
                        } else {
                            "已写入 $exportedCalendarCount 条日程 · 支持重复去重与一键精准删除"
                        }
                    } else {
                        "将当前课表按真实教学周批量写入系统日历，并支持一键精准清除"
                    }
                    ArrowPreference(
                        title = "写入系统日历",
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
                }
            }

            item(key = "hitokoto_section_title") {
                SmallTitle(
                    text = "动态一言（Hitokoto）",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "hitokoto_settings_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "启用动态一言",
                        summary = "在主页面顶栏上方显示一言语句，点击可切换下一条",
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
                        title = "文字随机漂浮",
                        summary = if (hitokotoSettings.enabled) "每个字符独立随机方向、幅度与节奏轻微浮动，关闭后全部静止" else "需先开启「启用动态一言」",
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
                    SwitchPreference(
                        title = "水面切换动画",
                        summary = if (hitokotoSettings.enabled) "切换时呈现先沉入水面、再获取新句后浮出效果，关闭则使用简洁淡入淡出" else "需先开启「启用动态一言」",
                        checked = hitokotoSettings.waterTransitionEnabled,
                        enabled = hitokotoSettings.enabled,
                        onCheckedChange = onHitokotoWaterTransitionChange,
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
                        title = "空闲标题替换",
                        summary = if (hitokotoSettings.enabled) "页面静置约 10 秒后，一言自动居中放大接替页面标题位置" else "需先开启「启用动态一言」",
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
                        title = "自动更新语句",
                        summary = if (!hitokotoSettings.enabled) {
                            "需先开启「启用动态一言」"
                        } else if (hitokotoSettings.autoRefreshEnabled) {
                            "每 ${hitokotoSettings.safeAutoRefreshIntervalMinutes} 分钟自动切换一条新一言（退入后台自动暂停）"
                        } else {
                            "关闭后仅支持手动点击切换，不执行定时请求"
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
                        title = "自动更新间隔",
                        summary = if (hitokotoSettings.effectiveAutoRefresh) {
                            "当前间隔：每 ${hitokotoSettings.safeAutoRefreshIntervalMinutes} 分钟（点击输入或选择）"
                        } else {
                            "当前设定：${hitokotoSettings.safeAutoRefreshIntervalMinutes} 分钟（需先开启「自动更新语句」）"
                        },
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
                    text = "底部 Dock 液态玻璃光学参数（Backdrop）",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "dock_optics_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = "指示器边缘光谱色散",
                        summary = "拖拽或切换 Dock 时启用 7 色 AGSL 折射色散",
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
                        title = "Dock 透镜折射强度",
                        summary = "控制底部液态玻璃边缘弯曲折射幅度",
                        value = appState.refractionScale,
                        onValueChange = { appState.refractionScale = it },
                        valueRange = 0.25f..1.6f,
                        valueText = "${(appState.refractionScale * 100).roundToInt()}%"
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SliderPreference(
                        title = "Dock 背景高斯模糊",
                        summary = "控制底部液态玻璃对后方页面内容的模糊半径",
                        value = appState.blurScale,
                        onValueChange = { appState.blurScale = it },
                        valueRange = 0.2f..1.8f,
                        valueText = "${(appState.blurScale * 100).roundToInt()}%"
                    )
                }
            }

            item(key = "about_section_title") {
                SmallTitle(
                    text = "关于知序 · 版本与更新",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "about_card") {
                val isChecking = updateState.status is UpdateUiState.Checking
                val statusLabel = summarizeUpdateStatus(updateState.status)
                val lastCheckLabel = formatUpdateCheckTime(updateState.lastCheckedAt)
                val hasUpdate = updateState.cachedAvailableUpdate != null || updateState.status is UpdateUiState.UpdateAvailable
                val errorState = updateState.status as? UpdateUiState.Error

                Card(modifier = Modifier.fillMaxWidth()) {
                    ArrowPreference(
                        title = "知序 ZHIXU · v${updateState.currentVersionName} (${updateState.currentVersionCode})",
                        summary = "$statusLabel · 上次检查：$lastCheckLabel",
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
                            Text(
                                text = when {
                                    isChecking -> "检查中…"
                                    hasUpdate -> "查看更新"
                                    else -> "检查更新"
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        },
                        onClick = {
                            if (hasUpdate) onOpenUpdateDetails() else onManualCheckUpdate()
                        }
                    )

                    if (hasUpdate || errorState != null) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        ArrowPreference(
                            title = if (errorState != null) "前往 GitHub Release 页面" else "重新检查版本",
                            summary = errorState?.message ?: "手动从 GitHub Releases 重新拉取最新正式版",
                            enabled = !isChecking,
                            startAction = {
                                Icon(
                                    imageVector = if (errorState != null) Icons.AutoMirrored.Rounded.OpenInNew else Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 14.dp)
                                )
                            },
                            onClick = {
                                if (errorState != null) {
                                    openUrlInBrowser(context, errorState.releasePageUrl)
                                } else {
                                    onManualCheckUpdate()
                                }
                            }
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "GitHub 仓库（roninVW/ZHIXU）",
                        summary = GitHubReleaseService.REPO_PAGE_URL,
                        startAction = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = { openUrlInBrowser(context, GitHubReleaseService.REPO_PAGE_URL) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ArrowPreference(
                        title = "恢复默认光学参数",
                        summary = "将底部 Dock 折射与模糊恢复为 100%",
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
                        title = "关于混合 UI 架构",
                        summary = "知序 ZHIXU · Liquid Glass Dock + MIUIX 0.9.4",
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
