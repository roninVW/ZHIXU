package com.zhixu.app.feature.hitokoto

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zhixu.app.data.hitokoto.HitokotoSettings
import com.zhixu.app.feature.schedule.components.SmallStepPill
import com.zhixu.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * MIUIX Half-Sheet allowing the user to configure the Hitokoto auto-refresh interval (1–180 minutes)
 * via quick preset chips, +/- steppers, or direct numeric input. Takes effect immediately on save.
 */
@Composable
fun HitokotoAutoRefreshSheet(
    show: Boolean,
    currentIntervalMinutes: Int,
    onDismiss: () -> Unit,
    onConfirmInterval: (Int) -> Unit
) {
    val safeCurrent = currentIntervalMinutes.coerceIn(
        HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
        HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
    )
    var selectedMinutes by remember { mutableIntStateOf(safeCurrent) }
    var inputText by remember { mutableStateOf(safeCurrent.toString()) }

    LaunchedEffect(show, safeCurrent) {
        if (show) {
            selectedMinutes = safeCurrent
            inputText = safeCurrent.toString()
        }
    }

    val parsed = inputText.trim().toIntOrNull()
    val valid = parsed != null && parsed in HitokotoSettings.MIN_AUTO_REFRESH_MINUTES..HitokotoSettings.MAX_AUTO_REFRESH_MINUTES

    MiuixHalfSheet(
        show = show,
        title = "自动更新间隔",
        subtitle = "设置每隔多少分钟自动切换一条新一言，保存后立即生效",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.secondaryContainer
                ),
                insideMargin = PaddingValues(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "刷新频率",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SmallStepPill("-") {
                                val next = (selectedMinutes - 1).coerceAtLeast(HitokotoSettings.MIN_AUTO_REFRESH_MINUTES)
                                selectedMinutes = next
                                inputText = next.toString()
                            }
                            Text(
                                text = "每 $selectedMinutes 分钟",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.primary
                            )
                            SmallStepPill("+") {
                                val next = (selectedMinutes + 1).coerceAtMost(HitokotoSettings.MAX_AUTO_REFRESH_MINUTES)
                                selectedMinutes = next
                                inputText = next.toString()
                            }
                        }
                    }

                    TextField(
                        value = inputText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(3)
                            inputText = digits
                            digits.toIntOrNull()
                                ?.takeIf { it in HitokotoSettings.MIN_AUTO_REFRESH_MINUTES..HitokotoSettings.MAX_AUTO_REFRESH_MINUTES }
                                ?.let { selectedMinutes = it }
                        },
                        label = "输入分钟数（${HitokotoSettings.MIN_AUTO_REFRESH_MINUTES} - ${HitokotoSettings.MAX_AUTO_REFRESH_MINUTES} 分钟）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            }

            SmallTitle(
                text = "常用间隔快捷选择",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
            )

            val presets = listOf(1, 3, 5, 10, 15, 30, 60, 120).chunked(4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEach { mins ->
                            val isSelected = selectedMinutes == mins
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) MiuixTheme.colorScheme.primary
                                        else MiuixTheme.colorScheme.secondaryContainer
                                    )
                                    .clickable {
                                        selectedMinutes = mins
                                        inputText = mins.toString()
                                    }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${mins}分钟",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        MiuixTheme.colorScheme.onPrimary
                                    } else {
                                        MiuixTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "自动更新与手动点击共用同一套先退出、再获取、后浮现流程；应用退入后台时自动暂停计时，返回前台后继续。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "保存并生效",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = valid,
                    onClick = {
                        val target = (parsed ?: selectedMinutes).coerceIn(
                            HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
                            HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
                        )
                        onConfirmInterval(target)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
