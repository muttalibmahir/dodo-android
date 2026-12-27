package com.dodo.agent.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dodo.agent.ui.components.AnimatedDodoOrb
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.ui.components.OnboardingStepIndicator
import kotlinx.coroutines.delay

@Composable
fun WelcomeScreen(onGetStarted: () -> Unit) {
    var showTitle by remember { mutableStateOf(false) }
    var showFeatures by remember { mutableStateOf(false) }
    var showCta by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        showTitle = true
        delay(180)
        showFeatures = true
        delay(200)
        showCta = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OnboardingStepIndicator(currentStep = 0)

        Spacer(Modifier.weight(0.7f))

        AnimatedDodoOrb(size = 128.dp)

        Spacer(Modifier.height(24.dp))

        AnimatedVisibility(
            visible = showTitle,
            enter = fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 3 },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Hi, I'm Dodo.",
                    color = DodoColors.TextPrimary,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Control your entire phone naturally with voice or text—completely private, right on your device.",
                    color = DodoColors.TextSecondary,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(30.dp))

        AnimatedVisibility(
            visible = showFeatures,
            enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { it / 4 },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                IntroFeatureCard(
                    icon = Icons.Rounded.GraphicEq,
                    tint = DodoColors.Accent,
                    title = "Natural Voice & Floating Prompt",
                    subtitle = "Talk like a normal conversation—interrupt anytime, redirect live, or say \"Stop\" to halt instantly.",
                )
                IntroFeatureCard(
                    icon = Icons.Rounded.AutoAwesome,
                    tint = Color(0xFFA78BFA),
                    title = "Live On-Screen Guidance",
                    subtitle = "Watch every tap and step happen in real time with a floating prompt bar always within reach.",
                )
                IntroFeatureCard(
                    icon = Icons.Rounded.Shield,
                    tint = DodoColors.Mint,
                    title = "100% On-Device Privacy",
                    subtitle = "No cloud servers. Your screen, voice, and tasks stay on your phone, with confirmation before sensitive actions.",
                )
            }
        }

        Spacer(Modifier.weight(1f))

        AnimatedVisibility(
            visible = showCta,
            enter = fadeIn(tween(400)) + slideInVertically(tween(400)) { it / 3 },
        ) {
            Button(
                onClick = onGetStarted,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DodoColors.Accent),
            ) {
                Text(
                    text = "Get Started",
                    color = Color(0xFF04101B),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun IntroFeatureCard(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
) {
    Surface(
        color = DodoColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DodoColors.Border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = tint.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = tint,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    text = title,
                    color = DodoColors.TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = DodoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 17.5.sp,
                )
            }
        }
    }
}
