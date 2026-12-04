package com.liquidglass.app.feature.schedule.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfig
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import com.liquidglass.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Reusable MIUIX Course Time Configuration BottomSheet accessible from both
 * SettingsScreen and ScheduleScreen's secondary menu.
 *
 * Allows live customization of:
 * - Daily section count (4..14)
 * - Default inter-section break duration (with one-tap apply within periods)
 * - Morning / Afternoon / Evening time boundaries
 * - Individual start/end clock time & variable duration for every single section
 */
@Composable
fun ScheduleTimeConfigSheet(
    show: Boolean,
    timeConfig: ScheduleTimeConfigState,
    onDismiss: () -> Unit
) {
    MiuixHalfSheet(
        show = show,
        title = "课程时间配置",
        subtitle = "修改后立即同步至课表与周视图",
        onDismissRequest = onDismiss
    ) {
        Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "修改后将立即同步更新传统课表与日历周视图，并保留已单独设定自定义时间的课程。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )

                // General settings card: section count, default break, period boundaries
                SmallTitle(
                    text = "通用时段与分区",
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    )
                ) {
                    ConfigControlRow(
                        title = "每日课程节次数",
                        subtitle = "支持 4 至 14 节",
                        valueText = "${timeConfig.sectionCount} 节",
                        onMinus = { timeConfig.setSectionCount(timeConfig.sectionCount - 1) },
                        onPlus = { timeConfig.setSectionCount(timeConfig.sectionCount + 1) }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ConfigControlRow(
                        title = "课间默认间隔",
                        subtitle = "点击调整后自动顺延同分区课间",
                        valueText = "${timeConfig.defaultBreakMinutes} 分钟",
                        onMinus = { timeConfig.applyBreakAcrossPeriods(timeConfig.defaultBreakMinutes - 5) },
                        onPlus = { timeConfig.applyBreakAcrossPeriods(timeConfig.defaultBreakMinutes + 5) }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ConfigControlRow(
                        title = "上午 / 下午分界",
                        subtitle = "早于此时段归为上午",
                        valueText = ScheduleTimeConfig.formatMinute(timeConfig.afternoonBoundaryMinute),
                        onMinus = {
                            timeConfig.updateBoundaries(
                                timeConfig.afternoonBoundaryMinute - 30,
                                timeConfig.eveningBoundaryMinute
                            )
                        },
                        onPlus = {
                            timeConfig.updateBoundaries(
                                timeConfig.afternoonBoundaryMinute + 30,
                                timeConfig.eveningBoundaryMinute
                            )
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    ConfigControlRow(
                        title = "下午 / 晚间分界",
                        subtitle = "不早于此时段归为晚上",
                        valueText = ScheduleTimeConfig.formatMinute(timeConfig.eveningBoundaryMinute),
                        onMinus = {
                            timeConfig.updateBoundaries(
                                timeConfig.afternoonBoundaryMinute,
                                timeConfig.eveningBoundaryMinute - 30
                            )
                        },
                        onPlus = {
                            timeConfig.updateBoundaries(
                                timeConfig.afternoonBoundaryMinute,
                                timeConfig.eveningBoundaryMinute + 30
                            )
                        }
                    )
                }

                // Individual per-section start & end times (supports variable duration per section!)
                SmallTitle(
                    text = "单节起止时间（支持不同节次独立时长）",
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    )
                ) {
                    timeConfig.sections.forEachIndexed { index, slot ->
                        val period = timeConfig.periodForMinute(slot.startMinute)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "第 ${slot.section} 节",
                                        style = MiuixTheme.textStyles.headline2,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(MiuixTheme.colorScheme.tertiaryContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = period.label,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.onTertiaryContainer
                                        )
                                    }
                                }
                                Text(
                                    text = "${slot.durationMinutes} 分钟",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "起",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                    SmallStepPill("-5") {
                                        timeConfig.updateSectionTime(
                                            index,
                                            slot.startMinute - 5,
                                            slot.endMinute
                                        )
                                    }
                                    Text(
                                        text = slot.formattedStart,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    SmallStepPill("+5") {
                                        timeConfig.updateSectionTime(
                                            index,
                                            slot.startMinute + 5,
                                            slot.endMinute.coerceAtLeast(slot.startMinute + 20)
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "止",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                    SmallStepPill("-5") {
                                        timeConfig.updateSectionTime(
                                            index,
                                            slot.startMinute,
                                            slot.endMinute - 5
                                        )
                                    }
                                    Text(
                                        text = slot.formattedEnd,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    SmallStepPill("+5") {
                                        timeConfig.updateSectionTime(
                                            index,
                                            slot.startMinute,
                                            slot.endMinute + 5
                                        )
                                    }
                                }
                            }
                        }
                        if (index < timeConfig.sections.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TextButton(
                        text = "恢复标准配置",
                        onClick = { timeConfig.resetDefaults() },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "完成",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

@Composable
private fun ConfigControlRow(
    title: String,
    subtitle: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.headline2,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Spacer(Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SmallStepPill("-") { onMinus() }
            Text(
                text = valueText,
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface
            )
            SmallStepPill("+") { onPlus() }
        }
    }
}
