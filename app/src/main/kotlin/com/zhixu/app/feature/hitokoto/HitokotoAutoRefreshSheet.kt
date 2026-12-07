package com.zhixu.app.feature.hitokoto

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zhixu.app.data.hitokoto.HitokotoSettings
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
 * MIUIX Half-Sheet allowing the user to configure the Hitokoto auto-refresh interval (5s – 180min)
 * via direct numeric second input or quick preset chips. Takes effect immediately on save.
 */
@Composable
fun HitokotoAutoRefreshSheet(
    show: Boolean,
    currentIntervalSeconds: Int,
    onDismiss: () -> Unit,
    onConfirmIntervalSeconds: (Int) -> Unit
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val safeCurrent = currentIntervalSeconds.coerceIn(
        HitokotoSettings.MIN_AUTO_REFRESH_SECONDS,
        HitokotoSettings.MAX_AUTO_REFRESH_SECONDS
    )
    var inputText by remember { mutableStateOf(safeCurrent.toString()) }

    LaunchedEffect(show, safeCurrent) {
        if (show) {
            inputText = safeCurrent.toString()
        }
    }

    val parsed = parseIntervalSecondsInput(inputText)
    val validSeconds = parsed?.takeIf {
        it in HitokotoSettings.MIN_AUTO_REFRESH_SECONDS..HitokotoSettings.MAX_AUTO_REFRESH_SECONDS
    }
    val valid = validSeconds != null

    fun commitAndDismiss() {
        val target = validSeconds ?: return
        keyboardController?.hide()
        onConfirmIntervalSeconds(target)
        onDismiss()
    }

    MiuixHalfSheet(
        show = show,
        title = "自动更新间隔",
        subtitle = "默认每 30 秒自动切换，可直接输入秒数或点选常用间隔",
        onDismissRequest = {
            keyboardController?.hide()
            onDismiss()
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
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
                        Text(
                            text = if (validSeconds != null) {
                                "每 ${HitokotoSettings.formatIntervalSeconds(validSeconds)}"
                            } else {
                                "请输入 ${HitokotoSettings.MIN_AUTO_REFRESH_SECONDS}-${HitokotoSettings.MAX_AUTO_REFRESH_SECONDS} 秒"
                            },
                            style = MiuixTheme.textStyles.headline2,
                            fontWeight = FontWeight.Bold,
                            color = if (valid) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error
                        )
                    }

                    TextField(
                        value = inputText,
                        onValueChange = { raw ->
                            inputText = sanitizeIntervalDigits(raw)
                        },
                        label = "输入间隔秒数（${HitokotoSettings.MIN_AUTO_REFRESH_SECONDS} - ${HitokotoSettings.MAX_AUTO_REFRESH_SECONDS} 秒）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { commitAndDismiss() }
                        )
                    )
                }
            }

            SmallTitle(
                text = "常用间隔快捷选择",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
            )

            val presets = listOf(
                15 to "15秒",
                30 to "30秒",
                60 to "1分钟",
                180 to "3分钟",
                300 to "5分钟",
                600 to "10分钟",
                1800 to "30分钟",
                3600 to "60分钟"
            ).chunked(4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEach { (secs, label) ->
                            val isSelected = valid && parsed == secs
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) MiuixTheme.colorScheme.primary
                                        else MiuixTheme.colorScheme.secondaryContainer
                                    )
                                    .clickable {
                                        inputText = secs.toString()
                                    }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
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
                text = "自动更新与手动点击共用当前切换动效；应用退入后台时自动暂停计时，返回前台后继续。",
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
                    onClick = {
                        keyboardController?.hide()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "保存并生效",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = valid,
                    onClick = { commitAndDismiss() },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

internal fun sanitizeIntervalDigits(raw: String): String = buildString {
    for (ch in raw) {
        when (ch) {
            in '0'..'9' -> append(ch)
            in '０'..'９' -> append('0' + (ch - '０'))
        }
        if (length >= 5) break
    }
}

internal fun parseIntervalSecondsInput(raw: String): Int? =
    sanitizeIntervalDigits(raw).toIntOrNull()
