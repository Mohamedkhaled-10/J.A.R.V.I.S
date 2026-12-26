package com.jarvis.assistant.core.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Atmospheric deep black-to-navy backdrop with restrained radial core glow
 * and whisper-faint coordinate crosshairs.
 */
@Composable
fun HudBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        extended.backgroundTop,
                        extended.backgroundBottom,
                    ),
                ),
            )
            .drawBehind {
                // Soft ambient radial illumination behind upper HUD area
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            secondaryColor.copy(alpha = 0.11f),
                            primaryColor.copy(alpha = 0.04f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.28f),
                        radius = size.minDimension * 0.85f,
                    ),
                    radius = size.minDimension * 0.85f,
                    center = Offset(size.width * 0.5f, size.height * 0.28f),
                )

                // Ultra-subtle telemetry grid lines for precision instrument feel
                val gridStep = 48.dp.toPx()
                val lineColor = primaryColor.copy(alpha = 0.03f)
                var x = gridStep
                while (x < size.width) {
                    drawLine(
                        color = lineColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 1f,
                    )
                    x += gridStep
                }
                var y = gridStep
                while (y < size.height) {
                    drawLine(
                        color = lineColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1f,
                    )
                    y += gridStep
                }
            },
        content = content,
    )
}

/**
 * Architectural HUD surface panel with hairline border and optional precision corner ticks.
 */
@Composable
fun HudPanel(
    modifier: Modifier = Modifier,
    accentBorder: Boolean = false,
    showCornerTicks: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    val primary = MaterialTheme.colorScheme.primary
    val borderColor = if (accentBorder) extended.cyanStroke else extended.panelStroke
    val shape = MaterialTheme.shapes.medium

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(
            modifier = if (showCornerTicks) {
                Modifier.drawBehind {
                    val tick = 10.dp.toPx()
                    val stroke = 1.6.dp.toPx()
                    val tickColor = primary.copy(alpha = 0.75f)
                    // Top-left
                    drawLine(tickColor, Offset(0f, tick), Offset(0f, 0f), stroke, StrokeCap.Square)
                    drawLine(tickColor, Offset(0f, 0f), Offset(tick, 0f), stroke, StrokeCap.Square)
                    // Top-right
                    drawLine(tickColor, Offset(size.width - tick, 0f), Offset(size.width, 0f), stroke, StrokeCap.Square)
                    drawLine(tickColor, Offset(size.width, 0f), Offset(size.width, tick), stroke, StrokeCap.Square)
                    // Bottom-left
                    drawLine(tickColor, Offset(0f, size.height - tick), Offset(0f, size.height), stroke, StrokeCap.Square)
                    drawLine(tickColor, Offset(0f, size.height), Offset(tick, size.height), stroke, StrokeCap.Square)
                    // Bottom-right
                    drawLine(tickColor, Offset(size.width - tick, size.height), Offset(size.width, size.height), stroke, StrokeCap.Square)
                    drawLine(tickColor, Offset(size.width, size.height - tick), Offset(size.width, size.height), stroke, StrokeCap.Square)
                }
            } else {
                Modifier
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                content = content,
            )
        }
    }
}

@Composable
fun HudSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingLabel: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(12.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(1.dp)),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailingLabel != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = trailingLabel,
                style = MaterialTheme.typography.labelSmall,
                color = JarvisThemeTokens.extended.goldAccent,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun StatusPill(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    showIndicatorDot: Boolean = false,
) {
    val pillShape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .background(accentColor.copy(alpha = 0.12f), pillShape)
            .border(1.dp, accentColor.copy(alpha = 0.45f), pillShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showIndicatorDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(accentColor, CircleShape),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    showDivider: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.45f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = valueColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
fun ScreenTitleHeader(
    title: String,
    subtitle: String,
    badgeLabel: String,
    modifier: Modifier = Modifier,
    badgeColor: Color = JarvisThemeTokens.extended.goldAccent,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            StatusPill(label = badgeLabel, accentColor = badgeColor)
        }
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
        )
    }
}
