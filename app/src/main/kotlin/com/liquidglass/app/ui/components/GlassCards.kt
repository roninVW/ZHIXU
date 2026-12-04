package com.liquidglass.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import com.liquidglass.app.glass.LiquidButton
import com.liquidglass.app.glass.LiquidGlassSurface
import com.liquidglass.app.ui.theme.LiquidGlassTheme

@Composable
fun GlassSectionHeader(
    title: String,
    trailing: String? = null,
    modifier: Modifier = Modifier
) {
    val colors = LiquidGlassTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicText(
            text = title,
            style = TextStyle(
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp
            )
        )
        if (trailing != null) {
            BasicText(
                text = trailing,
                style = TextStyle(
                    color = colors.textTertiary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}

@Composable
fun GlassContentCard(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LiquidGlassTheme.tokens.cardCornerRadius,
    interactive: Boolean = true,
    chromaticAberration: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    LiquidGlassSurface(
        backdrop = backdrop,
        modifier = modifier.fillMaxWidth(),
        shape = { RoundedRectangle(cornerRadius) },
        interactive = interactive,
        chromaticAberration = chromaticAberration,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun GlassStatCard(
    backdrop: Backdrop,
    title: String,
    value: String,
    caption: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val colors = LiquidGlassTheme.colors
    val compactCornerRadius = LiquidGlassTheme.tokens.compactCardCornerRadius
    LiquidGlassSurface(
        backdrop = backdrop,
        modifier = modifier,
        shape = { RoundedRectangle(compactCornerRadius) },
        interactive = true,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(Capsule())
                        .background(accent.copy(alpha = if (colors.isLight) 0.16f else 0.24f)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = rememberVectorPainter(icon),
                        contentDescription = title,
                        colorFilter = ColorFilter.tint(accent),
                        modifier = Modifier.size(18.dp)
                    )
                }
                BasicText(
                    text = caption,
                    style = TextStyle(
                        color = colors.textTertiary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    text = value,
                    style = TextStyle(
                        color = colors.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                BasicText(
                    text = title,
                    style = TextStyle(
                        color = colors.textSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
        }
    }
}

@Composable
fun GlassFilterChip(
    label: String,
    selected: Boolean,
    backdrop: Backdrop,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val colors = LiquidGlassTheme.colors
    LiquidButton(
        onClick = onClick,
        backdrop = backdrop,
        modifier = modifier,
        height = 38.dp,
        horizontalPadding = 14.dp,
        tint = if (selected) colors.accentBlue else Color.Unspecified,
        surfaceColor = if (selected) Color.Unspecified else colors.glassChipSurface
    ) {
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = label,
                colorFilter = ColorFilter.tint(if (selected) Color.White else colors.textPrimary),
                modifier = Modifier.size(16.dp)
            )
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = if (selected) Color.White else colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

@Composable
fun GlassBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val isLight = LiquidGlassTheme.colors.isLight
    Box(
        modifier = modifier
            .clip(Capsule())
            .background(accent.copy(alpha = if (isLight) 0.15f else 0.24f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = accent,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}
