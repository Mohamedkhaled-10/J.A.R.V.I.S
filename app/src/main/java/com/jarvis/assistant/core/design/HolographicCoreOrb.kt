package com.jarvis.assistant.core.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Calm, decorative holographic assistant emblem rendered with Compose Canvas.
 *
 * Intentionally rotates at a slow calibration cadence in standby/offline state
 * and does NOT depict microphone activity or voice recognition.
 */
@Composable
fun HolographicCoreOrb(
    stateLabel: String,
    modifier: Modifier = Modifier,
    orbSize: Dp = 228.dp,
) {
    val cyan = MaterialTheme.colorScheme.primary
    val blue = MaterialTheme.colorScheme.secondary
    val gold = JarvisThemeTokens.extended.goldAccent
    val offlineTone = JarvisThemeTokens.extended.statusOffline
    val description = stringResource(R.string.cd_assistant_orb)

    val transition = rememberInfiniteTransition(label = "jarvis_orb_ambient")
    val outerRotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 48_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "outer_ring_rotation",
    )
    val innerRotation by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 32_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "inner_arc_rotation",
    )
    val coreAlpha by transition.animateFloat(
        initialValue = 0.58f,
        targetValue = 0.86f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ambient_core_alpha",
    )

    Box(
        modifier = modifier
            .size(orbSize)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = size.minDimension
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = minDim / 2f

            // Subtle ambient radial halo (restrained, non-neon)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.16f * coreAlpha),
                        blue.copy(alpha = 0.08f * coreAlpha),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxRadius,
                ),
                radius = maxRadius,
                center = center,
            )

            // Outer hairline degree ring
            val outerRingRadius = maxRadius * 0.94f
            drawCircle(
                color = blue.copy(alpha = 0.25f),
                radius = outerRingRadius,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )

            // Static cardinal gold calibration ticks
            for (index in 0 until 36) {
                val angleDeg = index * 10.0
                val isCardinal = index % 9 == 0
                val isMajor = index % 3 == 0
                val rad = angleDeg * (PI / 180.0)
                val innerR = when {
                    isCardinal -> maxRadius * 0.84f
                    isMajor -> maxRadius * 0.88f
                    else -> maxRadius * 0.91f
                }
                val start = Offset(
                    x = center.x + (cos(rad) * innerR).toFloat(),
                    y = center.y + (sin(rad) * innerR).toFloat(),
                )
                val end = Offset(
                    x = center.x + (cos(rad) * outerRingRadius).toFloat(),
                    y = center.y + (sin(rad) * outerRingRadius).toFloat(),
                )
                drawLine(
                    color = when {
                        isCardinal -> gold.copy(alpha = 0.88f)
                        isMajor -> cyan.copy(alpha = 0.45f)
                        else -> blue.copy(alpha = 0.20f)
                    },
                    start = start,
                    end = end,
                    strokeWidth = if (isCardinal) 2.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Slow clockwise segmented outer reticle arcs
            val segOuterRadius = maxRadius * 0.78f
            val segOuterSize = Size(segOuterRadius * 2f, segOuterRadius * 2f)
            val segOuterTopLeft = Offset(center.x - segOuterRadius, center.y - segOuterRadius)
            rotate(degrees = outerRotation, pivot = center) {
                val starts = floatArrayOf(12f, 108f, 200f, 294f)
                val sweeps = floatArrayOf(68f, 52f, 70f, 44f)
                for (i in starts.indices) {
                    drawArc(
                        color = if (i % 2 == 0) cyan.copy(alpha = 0.58f) else blue.copy(alpha = 0.36f),
                        startAngle = starts[i],
                        sweepAngle = sweeps[i],
                        useCenter = false,
                        topLeft = segOuterTopLeft,
                        size = segOuterSize,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Butt),
                    )
                }
            }

            // Slow counter-clockwise precision track
            val midRadius = maxRadius * 0.64f
            val midSize = Size(midRadius * 2f, midRadius * 2f)
            val midTopLeft = Offset(center.x - midRadius, center.y - midRadius)
            drawCircle(
                color = cyan.copy(alpha = 0.14f),
                radius = midRadius,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            rotate(degrees = innerRotation, pivot = center) {
                drawArc(
                    color = cyan.copy(alpha = 0.72f * coreAlpha),
                    startAngle = 0f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = blue.copy(alpha = 0.50f),
                    startAngle = 160f,
                    sweepAngle = 82f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midSize,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = gold.copy(alpha = 0.65f),
                    startAngle = 278f,
                    sweepAngle = 24f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midSize,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Inner reactor containment ring
            val coreRingRadius = maxRadius * 0.45f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.18f * coreAlpha),
                        blue.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = coreRingRadius,
                ),
                radius = coreRingRadius,
                center = center,
            )
            drawCircle(
                color = cyan.copy(alpha = 0.52f * coreAlpha),
                radius = coreRingRadius,
                center = center,
                style = Stroke(width = 1.4.dp.toPx()),
            )
            drawCircle(
                color = blue.copy(alpha = 0.28f),
                radius = maxRadius * 0.39f,
                center = center,
                style = Stroke(width = 0.8.dp.toPx()),
            )
        }

        // Calm honest core state label — never claims LISTENING
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "CORE",
                style = MaterialTheme.typography.labelSmall,
                color = offlineTone,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stateLabel,
                style = MaterialTheme.typography.titleSmall,
                color = cyan.copy(alpha = 0.92f),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "STANDBY",
                style = MaterialTheme.typography.labelSmall,
                color = gold.copy(alpha = 0.85f),
            )
        }
    }
}
