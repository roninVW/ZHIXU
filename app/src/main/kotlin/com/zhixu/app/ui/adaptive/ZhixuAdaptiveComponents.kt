package com.zhixu.app.ui.adaptive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.preference.GlasmioPreferenceGroupTitle
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.scaffold.GlasmioPullToRefreshBox
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioCard
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import top.yukonga.miuix.kmp.basic.ButtonColors
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.TabRowColors
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButtonColors
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator as MiuixInfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiuixTabRowWithContour
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog as MiuixOverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference as MiuixArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference as MiuixSliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference as MiuixSwitchPreference

/**
 * Adaptive drop-in UI bridge switching seamlessly between:
 * - [AppUiThemeStyle.MIUIX] -> original MIUIX components
 * - [AppUiThemeStyle.LIQUID_GLASS] -> Glasmio 0.1.8 Liquid Glass components enhanced with
 *   Kyant0/AndroidLiquidGlass interactive button touch feedback ([liquidGlassButtonFeedback]).
 */

@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = ButtonDefaults.CornerRadius,
    minWidth: Dp = ButtonDefaults.MinWidth,
    minHeight: Dp = ButtonDefaults.MinHeight,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    insideMargin: PaddingValues = ButtonDefaults.InsideMargin,
    content: @Composable RowScope.() -> Unit
) {
    if (!isLiquidGlassTheme) {
        MiuixButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            cornerRadius = cornerRadius,
            minWidth = minWidth,
            minHeight = minHeight,
            colors = colors,
            insideMargin = insideMargin,
            content = content
        )
        return
    }

    val primaryColor = MiuixTheme.colorScheme.primary
    val errorColor = MiuixTheme.colorScheme.error
    val defaultSecondary = ButtonDefaults.buttonColors().color
    val isPrimary = colors.color == primaryColor
    val isDestructive = colors.color == errorColor
    val customTint = colors.color.takeIf { !isPrimary && !isDestructive && it != defaultSecondary }
    val size = when {
        minHeight <= 36.dp -> GlasmioButtonSize.Small
        minHeight <= 44.dp -> GlasmioButtonSize.Medium
        else -> GlasmioButtonSize.Large
    }

    GlasmioButton(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
            .liquidGlassButtonFeedback(enabled = enabled, shape = Capsule()),
        enabled = enabled,
        emphasis = if (isPrimary) GlassEmphasis.Prominent else GlassEmphasis.Regular,
        navigationSurfaceColor = customTint,
        size = size,
        destructive = isDestructive,
        content = content
    )
}

@Composable
fun TextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: TextButtonColors = ButtonDefaults.textButtonColors(),
    cornerRadius: Dp = ButtonDefaults.CornerRadius,
    minWidth: Dp = ButtonDefaults.MinWidth,
    minHeight: Dp = ButtonDefaults.MinHeight,
    insideMargin: PaddingValues = ButtonDefaults.InsideMargin
) {
    if (!isLiquidGlassTheme) {
        MiuixTextButton(
            text = text,
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            colors = colors,
            cornerRadius = cornerRadius,
            minWidth = minWidth,
            minHeight = minHeight,
            insideMargin = insideMargin
        )
        return
    }

    val primaryColor = MiuixTheme.colorScheme.primary
    val errorColor = MiuixTheme.colorScheme.error
    val defaultSecondary = ButtonDefaults.textButtonColors().color
    val isPrimary = colors.color == primaryColor
    val isDestructive = colors.color == errorColor
    val customTint = colors.color.takeIf { !isPrimary && !isDestructive && it != defaultSecondary }
    val size = when {
        minHeight <= 36.dp -> GlasmioButtonSize.Small
        minHeight <= 44.dp -> GlasmioButtonSize.Medium
        else -> GlasmioButtonSize.Large
    }
    val labelColor = when {
        isPrimary || isDestructive -> Color.White
        customTint != null -> colors.textColor
        else -> GlasmioTheme.colors.content
    }

    GlasmioButton(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
            .liquidGlassButtonFeedback(enabled = enabled, shape = Capsule()),
        enabled = enabled,
        emphasis = if (isPrimary) GlassEmphasis.Prominent else GlassEmphasis.Regular,
        navigationSurfaceColor = customTint,
        size = size,
        destructive = isDestructive
    ) {
        Text(
            text = text,
            color = if (enabled) labelColor else labelColor.copy(alpha = 0.42f),
            fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 40.dp,
    minWidth: Dp = 40.dp,
    minHeight: Dp = 40.dp,
    holdDownState: Boolean = false,
    content: @Composable () -> Unit
) {
    if (!isLiquidGlassTheme) {
        MiuixIconButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            cornerRadius = cornerRadius,
            minWidth = minWidth,
            minHeight = minHeight,
            holdDownState = holdDownState,
            content = content
        )
        return
    }

    val buttonSize = maxOf(minWidth, minHeight).coerceAtLeast(34.dp)
    GlasmioIconButton(
        onClick = onClick,
        modifier = modifier.liquidGlassButtonFeedback(enabled = enabled, shape = CircleShape),
        enabled = enabled,
        size = buttonSize
    ) {
        content()
    }
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = CardDefaults.CornerRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors = CardDefaults.defaultColors(),
    pressFeedbackType: PressFeedbackType = PressFeedbackType.None,
    showIndication: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!isLiquidGlassTheme) {
        MiuixCard(
            modifier = modifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = colors,
            pressFeedbackType = pressFeedbackType,
            showIndication = showIndication,
            onClick = onClick,
            content = content
        )
        return
    }

    val defaultCardColor = CardDefaults.defaultColors().color
    val hasCustomTint = colors.color != defaultCardColor
    val cardTintOverlay = if (hasCustomTint) colors.color.copy(alpha = 0.24f) else Color.Transparent

    if (onClick != null) {
        GlasmioCard(
            modifier = modifier.liquidGlassButtonFeedback(
                enabled = true,
                shape = RoundedCornerShape(22.dp),
                intensity = 0.65f
            ),
            onClick = onClick
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (hasCustomTint) Modifier.background(cardTintOverlay) else Modifier)
                    .padding(insideMargin),
                content = content
            )
        }
    } else if (insideMargin == PaddingValues(0.dp) && !hasCustomTint) {
        GlasmioGroupedList(
            modifier = modifier,
            framed = true,
            content = content
        )
    } else {
        GlasmioCard(modifier = modifier) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (hasCustomTint) Modifier.background(cardTintOverlay) else Modifier)
                    .padding(insideMargin),
                content = content
            )
        }
    }
}

@Composable
fun SmallTitle(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = MiuixTheme.colorScheme.onBackgroundVariant,
    insideMargin: PaddingValues = PaddingValues(16.dp, 8.dp)
) {
    if (!isLiquidGlassTheme) {
        MiuixSmallTitle(
            text = text,
            modifier = modifier,
            textColor = textColor,
            insideMargin = insideMargin
        )
        return
    }
    GlasmioPreferenceGroupTitle(
        title = text,
        modifier = modifier
    )
}

@Composable
fun HorizontalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = 0.75.dp,
    color: Color = MiuixTheme.colorScheme.dividerLine
) {
    if (!isLiquidGlassTheme) {
        MiuixHorizontalDivider(
            modifier = modifier,
            thickness = thickness,
            color = color
        )
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(GlasmioTheme.colors.separator)
    )
}

@Composable
fun InfiniteProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.primary,
    size: Dp = 24.dp,
    strokeWidth: Dp = 2.5.dp,
    orbitingDotSize: Dp = 4.dp
) {
    if (!isLiquidGlassTheme) {
        MiuixInfiniteProgressIndicator(
            modifier = modifier,
            color = color,
            size = size,
            strokeWidth = strokeWidth,
            orbitingDotSize = orbitingDotSize
        )
        return
    }
    GlasmioProgressIndicator(
        modifier = modifier,
        color = color,
        size = size
    )
}

@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f
) {
    if (!isLiquidGlassTheme) {
        MiuixSlider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange
        )
        return
    }
    GlasmioSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = valueRange,
        enabled = enabled
    )
}

@Composable
fun TabRowWithContour(
    tabs: List<String>,
    selectedTabIndex: Int,
    modifier: Modifier = Modifier,
    colors: TabRowColors = TabRowDefaults.tabRowColors(),
    minWidth: Dp = 64.dp,
    onTabSelected: (Int) -> Unit
) {
    if (!isLiquidGlassTheme) {
        MiuixTabRowWithContour(
            tabs = tabs,
            selectedTabIndex = selectedTabIndex,
            modifier = modifier,
            colors = colors,
            minWidth = minWidth,
            onTabSelected = onTabSelected
        )
        return
    }
    if (tabs.isEmpty()) return
    val items = remember(tabs) { tabs.mapIndexed { idx, label -> idx to label } }
    GlasmioSegmentedControl(
        items = items,
        selected = selectedTabIndex.coerceIn(0, tabs.lastIndex),
        onSelected = onTabSelected,
        modifier = modifier.fillMaxWidth()
    )
}

@Suppress("DEPRECATION")
@Composable
fun TextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    insideMargin: Dp = 16.dp,
    cornerRadius: Dp = 12.dp,
    label: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default
) {
    if (!isLiquidGlassTheme) {
        MiuixTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            insideMargin = androidx.compose.ui.unit.DpSize(insideMargin, insideMargin),
            cornerRadius = cornerRadius,
            label = label,
            enabled = enabled,
            singleLine = singleLine,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions
        )
        return
    }
    GlasmioTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = label,
        enabled = enabled,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions
    )
}

@Suppress("DEPRECATION")
@Composable
fun TextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    insideMargin: androidx.compose.ui.unit.DpSize,
    cornerRadius: Dp = 12.dp,
    label: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default
) {
    if (!isLiquidGlassTheme) {
        MiuixTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            insideMargin = insideMargin,
            cornerRadius = cornerRadius,
            label = label,
            enabled = enabled,
            singleLine = singleLine,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions
        )
        return
    }
    GlasmioTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = label,
        enabled = enabled,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions
    )
}

@Composable
fun SwitchPreference(
    title: String,
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    summary: String? = null,
    startAction: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    if (!isLiquidGlassTheme) {
        MiuixSwitchPreference(
            title = title,
            checked = checked,
            onCheckedChange = { onCheckedChange?.invoke(it) },
            modifier = modifier,
            summary = summary,
            startAction = startAction,
            enabled = enabled
        )
        return
    }
    GlasmioSwitchPreference(
        modifier = modifier,
        title = {
            Text(
                text = title,
                color = GlasmioTheme.colors.content,
                style = GlasmioTheme.textStyles.body
            )
        },
        description = summary,
        icon = startAction,
        checked = checked,
        onCheckedChange = { onCheckedChange?.invoke(it) },
        isEnabled = enabled,
        showTopSeparator = false,
        rowClickable = true,
        switchContentDescription = title
    )
}

@Composable
fun ArrowPreference(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    startAction: (@Composable () -> Unit)? = null,
    endActions: (@Composable RowScope.() -> Unit) = {},
    onClick: (() -> Unit)? = null,
    holdDownState: Boolean = false,
    enabled: Boolean = true
) {
    if (!isLiquidGlassTheme) {
        MiuixArrowPreference(
            title = title,
            modifier = modifier,
            summary = summary,
            startAction = startAction,
            endActions = endActions,
            onClick = onClick,
            holdDownState = holdDownState,
            enabled = enabled
        )
        return
    }
    GlasmioListRow(
        title = title,
        modifier = modifier.liquidGlassButtonFeedback(
            enabled = enabled && onClick != null,
            shape = RoundedCornerShape(14.dp),
            intensity = 0.42f
        ),
        subtitle = summary,
        leading = startAction,
        onClick = onClick,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = endActions
            )
        },
        showTopSeparator = false,
        enabled = enabled,
        showDisclosure = true
    )
}

@Composable
fun SliderPreference(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    valueText: String? = null,
    enabled: Boolean = true
) {
    if (!isLiquidGlassTheme) {
        MiuixSliderPreference(
            title = title,
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            summary = summary,
            valueRange = valueRange,
            valueText = valueText,
            enabled = enabled
        )
        return
    }
    GlasmioListRow(
        title = title,
        adjustment = {
            GlasmioSlider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            )
        },
        modifier = modifier,
        subtitle = summary,
        enabled = enabled,
        showTopSeparator = false,
        detail = valueText
    )
}

@Composable
fun OverlayDialog(
    show: Boolean,
    modifier: Modifier = Modifier,
    title: String? = null,
    summary: String? = null,
    onDismissRequest: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    if (!isLiquidGlassTheme) {
        MiuixOverlayDialog(
            show = show,
            modifier = modifier,
            title = title,
            summary = summary,
            onDismissRequest = onDismissRequest,
            content = content
        )
        return
    }
    GlasmioAlertDialog(
        onDismissRequest = onDismissRequest ?: {},
        title = title.orEmpty(),
        message = summary,
        modifier = modifier,
        visible = show,
        content = {
            content()
        }
    )
}

@Composable
fun AdaptiveSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    if (!isLiquidGlassTheme) {
        SearchBar(
            modifier = modifier,
            inputField = {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = { onExpandedChange(false) },
                    expanded = expanded,
                    onExpandedChange = onExpandedChange,
                    label = placeholder,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "搜索",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(start = 14.dp, end = 8.dp)
                        )
                    }
                )
            },
            expanded = false,
            onExpandedChange = onExpandedChange
        ) {}
        return
    }

    var textFieldValue by remember { mutableStateOf(TextFieldValue(query)) }
    LaunchedEffect(query) {
        if (textFieldValue.text != query) {
            textFieldValue = textFieldValue.copy(text = query)
        }
    }
    GlasmioSearchBar(
        query = textFieldValue,
        onQueryChange = { next ->
            textFieldValue = next
            if (next.text != query) {
                onQueryChange(next.text)
            }
        },
        active = expanded,
        onActiveChange = onExpandedChange,
        onClose = {
            onExpandedChange(false)
            if (query.isNotEmpty()) {
                textFieldValue = TextFieldValue("")
                onQueryChange("")
            }
        },
        placeholder = placeholder,
        closeContentDescription = "关闭搜索",
        onSearch = { onExpandedChange(false) },
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
fun AdaptivePullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    contentPadding: PaddingValues,
    refreshTexts: List<String>,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    if (!isLiquidGlassTheme) {
        val pullToRefreshState = rememberPullToRefreshState()
        PullToRefresh(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            pullToRefreshState = pullToRefreshState,
            contentPadding = contentPadding,
            refreshTexts = refreshTexts,
            modifier = modifier,
            content = { Box(modifier = Modifier.fillMaxWidth(), content = content) }
        )
        return
    }
    GlasmioPullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
        indicatorPadding = contentPadding,
        content = content
    )
}
