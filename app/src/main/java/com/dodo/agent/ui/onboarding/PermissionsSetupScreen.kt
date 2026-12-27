package com.dodo.agent.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.ui.components.OnboardingStepIndicator
import com.dodo.agent.voice.DodoVoiceForegroundService

@Composable
fun PermissionsSetupScreen(
    onContinue: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val liveState by DodoStateBus.state.collectAsState()

    var hasMic by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasNotifications by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    // Refresh permissions automatically when user returns from Android Accessibility Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                DodoStateBus.setAccessibilityEnabled(
                    com.dodo.agent.accessibility.DodoAccessibilityService.isServiceEnabledInSystem(context)
                )
                hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                hasNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMic = granted
        if (granted) DodoVoiceForegroundService.start(context)
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotifications = granted
    }

    val a11yGranted = liveState.isAccessibilityEnabled
    val grantedCount = listOf(a11yGranted, hasMic, hasNotifications).count { it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 24.dp),
    ) {
        BoxHeader(onBack = onBack, step = 1)

        Spacer(Modifier.height(22.dp))

        Text(
            text = "Quick Permissions",
            color = DodoColors.TextPrimary,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Dodo only asks for what it needs to see your screen, tap buttons for you, and hear \"Hey Dodo\". ($grantedCount of 3 ready)",
            color = DodoColors.TextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(20.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PermissionRowCard(
                icon = Icons.Rounded.AccessibilityNew,
                title = "Accessibility Control",
                description = "Lets Dodo read visible buttons, tap & type on your behalf, and display the live floating prompt bar.",
                granted = a11yGranted,
                buttonLabel = "Open Settings",
                onAction = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
            )

            PermissionRowCard(
                icon = Icons.Rounded.Mic,
                title = "Microphone (\"Hey Dodo\")",
                description = "Used on-device for natural voice commands, live barge-in, and saying \"Stop\" anytime.",
                granted = hasMic,
                buttonLabel = "Allow Mic",
                onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            )

            PermissionRowCard(
                icon = Icons.Rounded.NotificationsActive,
                title = "Status Indicator",
                description = "Shows a transparent notification whenever Dodo is listening, with a one-tap Stop button.",
                granted = hasNotifications,
                buttonLabel = "Allow",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        hasNotifications = true
                    }
                },
            )
        }

        Spacer(Modifier.height(14.dp))

        Button(
            onClick = {
                if (hasMic) DodoVoiceForegroundService.start(context)
                onContinue()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = DodoColors.Accent),
        ) {
            Text(
                text = if (grantedCount == 3) "Continue to AI Models" else "Continue",
                color = Color(0xFF04101B),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (grantedCount < 3) {
            TextButton(
                onClick = onContinue,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(
                    text = "You can also finish permissions later in Settings",
                    color = DodoColors.TextMuted,
                    fontSize = 12.5.sp,
                )
            }
        }
    }
}

@Composable
private fun BoxHeader(onBack: () -> Unit, step: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onBack) {
            Text("Back", color = DodoColors.TextSecondary, fontSize = 14.sp)
        }
        OnboardingStepIndicator(currentStep = step)
        Spacer(Modifier.width(56.dp))
    }
}

@Composable
private fun PermissionRowCard(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    buttonLabel: String,
    onAction: () -> Unit,
) {
    val borderColor by animateColorAsState(
        targetValue = if (granted) DodoColors.Mint.copy(alpha = 0.65f) else DodoColors.Border,
        animationSpec = tween(250),
        label = "perm_border",
    )

    Surface(
        color = DodoColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = (if (granted) DodoColors.Mint else DodoColors.Accent).copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (granted) DodoColors.Mint else DodoColors.Accent,
                        modifier = Modifier.padding(9.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = DodoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (granted) "Enabled" else "Required for full hands-free control",
                        color = if (granted) DodoColors.Mint else DodoColors.TextMuted,
                        fontSize = 12.sp,
                    )
                }
                if (granted) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Enabled",
                        tint = DodoColors.Mint,
                        modifier = Modifier.size(24.dp),
                    )
                } else {
                    Button(
                        onClick = onAction,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DodoColors.AccentDeep),
                    ) {
                        Text(buttonLabel, color = Color.White, fontSize = 12.5.sp)
                    }
                }
            }
            Text(
                text = description,
                color = DodoColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
            )
        }
    }
}
