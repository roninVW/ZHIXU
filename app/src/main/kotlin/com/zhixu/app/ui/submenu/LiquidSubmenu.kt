package com.zhixu.app.ui.submenu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kyant.backdrop.Backdrop
import com.zhixu.app.ui.adaptive.IconButton
import com.zhixu.app.ui.adaptive.isLiquidGlassTheme
import com.zhixu.app.ui.adaptive.liquidGlassButtonFeedback
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Top-level or sheet-level overlay host for all [LiquidSubmenu] instances in its subtree.
 *
 * Place this outside the subtree recorded by [backdrop] so glass submenus sample the live scene
 * behind them without self-sampling cycles or clipping by parent bars/cards.
 */
@Composable
fun LiquidSubmenuHost(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    controller: LiquidSubmenuHostController = rememberLiquidSubmenuHostController(),
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalLiquidSubmenuHost provides controller) {
        Box(modifier = modifier.fillMaxSize()) {
            content()
            val active = controller.activeRequest
            if (active != null) {
                LiquidSubmenuOverlay(
                    request = active,
                    show = controller.isOpen,
                    backdrop = backdrop,
                    onExitFinished = { controller.onExitAnimationFinished(active.key) }
                )
            }
        }
    }
}

/**
 * Icon-button anchored glass submenu with trigger-to-panel Transform morphing.
 *
 * Drop-in replacement for MIUIX top-bar / header `OverlayListPopup` action menus.
 */
@Composable
fun LiquidIconSubmenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    items: List<LiquidSubmenuItem>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconTint: Color = MiuixTheme.colorScheme.onSurface,
    buttonWidth: Dp = 34.dp,
    buttonHeight: Dp = 34.dp,
    sizing: LiquidSubmenuSizing = LiquidSubmenuSizing(),
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    collapseOnSelection: Boolean = true
) {
    val groups = remember(items) { listOf(LiquidSubmenuGroup(items)) }
    LiquidIconSubmenu(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        icon = icon,
        contentDescription = contentDescription,
        groups = groups,
        modifier = modifier,
        enabled = enabled,
        iconTint = iconTint,
        buttonWidth = buttonWidth,
        buttonHeight = buttonHeight,
        sizing = sizing,
        horizontalAlignment = horizontalAlignment,
        collapseOnSelection = collapseOnSelection
    )
}

/**
 * Grouped icon-button anchored glass submenu with hairline dividers between [groups].
 */
@JvmName("LiquidIconSubmenuGrouped")
@Composable
fun LiquidIconSubmenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    groups: List<LiquidSubmenuGroup>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconTint: Color = MiuixTheme.colorScheme.onSurface,
    buttonWidth: Dp = 34.dp,
    buttonHeight: Dp = 34.dp,
    sizing: LiquidSubmenuSizing = LiquidSubmenuSizing(),
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    collapseOnSelection: Boolean = true
) {
    val anchor = rememberLiquidSubmenuAnchor()
    val haptic = LocalHapticFeedback.current
    val cornerRadius = minOf(buttonWidth, buttonHeight) / 2f
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)

    LiquidSubmenuHostBinding(
        expanded = expanded && enabled,
        presentation = LiquidSubmenuPresentation.Transform,
        anchor = anchor,
        groups = groups,
        sizing = sizing,
        horizontalAlignment = horizontalAlignment,
        collapseOnSelection = collapseOnSelection,
        onDismissRequest = { currentOnExpandedChange(false) },
        anchorContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint
            )
        }
    )

    IconButton(
        onClick = {
            if (!enabled) return@IconButton
            val next = !expanded
            if (next) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
            }
            currentOnExpandedChange(next)
        },
        enabled = enabled,
        holdDownState = expanded,
        minWidth = buttonWidth,
        minHeight = buttonHeight,
        modifier = modifier.liquidSubmenuAnchor(anchor, cornerRadius = cornerRadius)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) iconTint else iconTint.copy(alpha = 0.40f),
            modifier = Modifier.liquidSubmenuAnchorContent(anchor)
        )
    }
}

/**
 * Generic anchored glass submenu allowing a custom trigger composable while delegating all
 * expansion, collapse, glass rendering, and positioning to [LiquidSubmenuHost].
 */
@Composable
fun LiquidSubmenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    items: List<LiquidSubmenuItem>,
    modifier: Modifier = Modifier,
    anchorCornerRadius: Dp = 18.dp,
    sizing: LiquidSubmenuSizing = LiquidSubmenuSizing(),
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    collapseOnSelection: Boolean = true,
    anchorContent: (@Composable () -> Unit)? = null,
    trigger: @Composable (anchorModifier: Modifier, contentModifier: Modifier) -> Unit
) {
    val groups = remember(items) { listOf(LiquidSubmenuGroup(items)) }
    val anchor = rememberLiquidSubmenuAnchor()
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)

    LiquidSubmenuHostBinding(
        expanded = expanded,
        presentation = LiquidSubmenuPresentation.Transform,
        anchor = anchor,
        groups = groups,
        sizing = sizing,
        horizontalAlignment = horizontalAlignment,
        collapseOnSelection = collapseOnSelection,
        onDismissRequest = { currentOnExpandedChange(false) },
        anchorContent = anchorContent
    )

    Box(modifier = modifier) {
        trigger(
            Modifier.liquidSubmenuAnchor(anchor, cornerRadius = anchorCornerRadius),
            Modifier.liquidSubmenuAnchorContent(anchor)
        )
    }
}

/**
 * MIUIX-styled preference row whose option picker opens as a value-anchored [LiquidSubmenuPresentation.DropdownArc]
 * glass submenu.
 *
 * Drop-in replacement for `OverlayDropdownPreference` across settings and editor sheets.
 */
@Composable
fun LiquidDropdownPreference(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    showValue: Boolean = true,
    titleColor: BasicComponentColors = BasicComponentDefaults.titleColor(),
    summaryColor: BasicComponentColors = BasicComponentDefaults.summaryColor(),
    startAction: (@Composable () -> Unit)? = null,
    bottomAction: (@Composable () -> Unit)? = null,
    insideMargin: PaddingValues = BasicComponentDefaults.InsideMargin,
    sizing: LiquidSubmenuSizing = LiquidSubmenuSizing(),
    onExpandedChange: ((Boolean) -> Unit)? = null
) {
    val actualEnabled = enabled && items.isNotEmpty()
    var expanded by remember { mutableStateOf(false) }
    val anchor = rememberLiquidSubmenuAnchor()
    val haptic = LocalHapticFeedback.current
    val currentOnSelected by rememberUpdatedState(onSelectedIndexChange)
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)

    val setExpanded: (Boolean) -> Unit = remember {
        { next ->
            if (expanded != next) {
                expanded = next
                currentOnExpandedChange?.invoke(next)
            }
        }
    }

    LaunchedEffect(actualEnabled) {
        if (!actualEnabled && expanded) {
            setExpanded(false)
        }
    }

    val menuGroups = remember(items, selectedIndex) {
        listOf(
            LiquidSubmenuGroup(
                items = items.mapIndexed { idx, label ->
                    LiquidSubmenuItem(
                        id = "opt_$idx",
                        text = label,
                        selected = idx == selectedIndex,
                        onClick = { currentOnSelected(idx) }
                    )
                }
            )
        )
    }

    val selectedLabel = items.getOrNull(selectedIndex).orEmpty()
    val actionColor = if (actualEnabled) {
        MiuixTheme.colorScheme.onSurfaceVariantActions
    } else {
        MiuixTheme.colorScheme.disabledOnSecondaryVariant
    }

    LiquidSubmenuHostBinding(
        expanded = expanded && actualEnabled,
        presentation = LiquidSubmenuPresentation.DropdownArc,
        anchor = anchor,
        groups = menuGroups,
        sizing = sizing,
        horizontalAlignment = Alignment.End,
        collapseOnSelection = true,
        onDismissRequest = { setExpanded(false) },
        anchorContent = null
    )

    if (isLiquidGlassTheme) {
        GlasmioListRow(
            title = title,
            modifier = modifier
                .liquidSubmenuAnchorRow(anchor)
                .liquidGlassButtonFeedback(
                    enabled = actualEnabled,
                    shape = RoundedCornerShape(14.dp),
                    intensity = 0.42f
                ),
            subtitle = summary,
            leading = startAction,
            onClick = {
                if (!actualEnabled) return@GlasmioListRow
                val next = !expanded
                if (next) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                }
                setExpanded(next)
            },
            trailing = {
                Row(
                    modifier = Modifier.liquidSubmenuAnchorValue(anchor, trackBounds = true),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showValue && selectedLabel.isNotEmpty()) {
                        Text(
                            text = selectedLabel,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .weight(1f, fill = false),
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = GlasmioTheme.colors.secondaryContent,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        tint = GlasmioTheme.colors.secondaryContent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            showTopSeparator = false,
            enabled = actualEnabled,
            showDisclosure = false
        )
    } else {
        BasicComponent(
            modifier = modifier.liquidSubmenuAnchorRow(anchor),
            title = title,
            titleColor = titleColor,
            summary = summary,
            summaryColor = summaryColor,
            startAction = startAction,
            endActions = {
                Row(
                    modifier = Modifier.liquidSubmenuAnchorValue(anchor, trackBounds = true),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showValue && selectedLabel.isNotEmpty()) {
                        Text(
                            text = selectedLabel,
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .weight(1f, fill = false),
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = actionColor,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        tint = actionColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            bottomAction = bottomAction,
            insideMargin = insideMargin,
            onClick = {
                if (!actualEnabled) return@BasicComponent
                val next = !expanded
                if (next) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                }
                setExpanded(next)
            },
            role = Role.DropdownList,
            holdDownState = expanded,
            enabled = actualEnabled
        )
    }
}

@Composable
private fun LiquidSubmenuHostBinding(
    expanded: Boolean,
    presentation: LiquidSubmenuPresentation,
    anchor: LiquidSubmenuAnchor,
    groups: List<LiquidSubmenuGroup>,
    sizing: LiquidSubmenuSizing,
    horizontalAlignment: Alignment.Horizontal,
    collapseOnSelection: Boolean,
    onDismissRequest: () -> Unit,
    anchorContent: (@Composable () -> Unit)?
) {
    val host = LocalLiquidSubmenuHost.current
        ?: error("LiquidSubmenu must be placed inside a LiquidSubmenuHost")
    val bindingKey = remember { Any() }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    val request = SubmenuHostRequest(
        key = bindingKey,
        presentation = presentation,
        anchor = anchor,
        groups = groups,
        sizing = sizing,
        horizontalAlignment = horizontalAlignment,
        collapseOnSelection = collapseOnSelection,
        onDismissRequest = { currentOnDismiss() },
        anchorContent = anchorContent
    )

    SideEffect {
        host.updateIfActive(request)
    }

    LaunchedEffect(expanded, host) {
        if (expanded) {
            host.show(request)
        } else {
            host.dismiss(bindingKey)
        }
    }

    DisposableEffect(host, bindingKey) {
        onDispose {
            host.releaseKey(bindingKey)
        }
    }
}
