package com.dodo.agent.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object DodoColors {
    val Background = Color(0xFF070B14)
    val Surface = Color(0xFF101726)
    val SurfaceElevated = Color(0xFF172136)
    val Border = Color(0xFF23304A)
    val Accent = Color(0xFF38BDF8)
    val AccentDeep = Color(0xFF0284C7)
    val Mint = Color(0xFF34D399)
    val Amber = Color(0xFFF59E0B)
    val Rose = Color(0xFFEF4444)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

/**
 * Minimal animated breathing orb used in onboarding and as the live status centerpiece on Home.
 */
@Composable
fun AnimatedDodoOrb(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    primaryColor: Color = DodoColors.Accent,
    secondaryColor: Color = DodoColors.Mint,
    pulseFast: Boolean = false,
) {
    val infinite = rememberInfiniteTransition(label = "dodo_orb")
    val duration = if (pulseFast) 1100 else 2600
    val scale by infinite.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = duration, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orb_scale",
    )
    val ringAlpha by infinite.animateFloat(
        initialValue = 0.16f,
        targetValue = 0.42f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = duration, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orb_alpha",
    )

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val baseR = this.size.minDimension / 2f

            // Outer ambient halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primaryColor.copy(alpha = ringAlpha), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = baseR * scale,
                ),
                radius = baseR * scale,
                center = Offset(cx, cy),
            )

            // Mid translucent ring
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.55f), secondaryColor.copy(alpha = 0.45f)),
                ),
                radius = baseR * 0.62f * scale,
                center = Offset(cx, cy),
            )

            // Crisp core sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.92f), primaryColor),
                    center = Offset(cx - baseR * 0.12f, cy - baseR * 0.12f),
                    radius = baseR * 0.48f,
                ),
                radius = baseR * 0.42f,
                center = Offset(cx, cy),
            )
        }
    }
}

@Composable
fun OnboardingStepIndicator(currentStep: Int, totalSteps: Int = 3, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until totalSteps) {
            val selected = i == currentStep
            val width by animateDpAsState(
                targetValue = if (selected) 28.dp else 8.dp,
                animationSpec = tween(260),
                label = "dot_w_$i",
            )
            val color = when {
                selected -> DodoColors.Accent
                i < currentStep -> DodoColors.Mint
                else -> DodoColors.Border
            }
            Box(
                modifier = Modifier
                    .height(8.dp)
                    .width(width)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}
