package com.liquidglass.app.feature.settings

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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.liquidglass.app.core.LocalAppState
import com.liquidglass.app.core.ScheduleViewMode
import com.liquidglass.app.core.ThemeMode
import com.liquidglass.app.data.schedule.ZxPortalApiClient
import com.liquidglass.app.feature.schedule.components.ScheduleTimeConfigSheet
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfig
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import com.liquidglass.app.ui.components.CollapsingTitleDefaults
import com.liquidglass.app.ui.components.ProgressivePageScaffold
import com.liquidglass.app.ui.components.rememberLazyListCollapseProgress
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
    onPersistTimeConfig: () -> Unit = {},
    syncMonthCount: Int = ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT,
    syncRangeSummary: String = "",
    onSyncMonthCountChange: (Int) -> Unit = {},
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val appState = LocalAppState.current
    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)
    var showAboutDialog by remember { mutableStateOf(false) }
    var showTimeConfigSheet by remember { mutableStateOf(false) }

    val themeModeEntries = ThemeMode.entries
    val viewModeEntries = ScheduleViewMode.entries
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
                    ArrowPreference(
                        title = "课程时间配置",
                        summary = "每日 ${timeConfig.sectionCount} 节 · 下午 ${ScheduleTimeConfig.formatMinute(timeConfig.afternoonBoundaryMinute)} / 晚上 ${ScheduleTimeConfig.formatMinute(timeConfig.eveningBoundaryMinute)}",
                        holdDownState = showTimeConfigSheet,
                        startAction = {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 14.dp)
                            )
                        },
                        onClick = { showTimeConfigSheet = true }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    OverlayDropdownPreference(
                        title = "课表同步抓取范围",
                        summary = if (syncRangeSummary.isNotBlank()) {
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
                    text = "系统与重置",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            item(key = "about_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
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
                        summary = "Liquid Glass Dock + MIUIX 0.9.4",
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

    ScheduleTimeConfigSheet(
        show = showTimeConfigSheet,
        timeConfig = timeConfig,
        onDismiss = {
            showTimeConfigSheet = false
            onPersistTimeConfig()
        }
    )
}
