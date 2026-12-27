package com.dodo.agent.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.models.ModelDownloadManager
import com.dodo.agent.models.OnDeviceModelCatalog
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.voice.DodoVoiceForegroundService

@Composable
fun DodoSettingsScreen(
    preferences: DodoPreferences,
    modelManager: ModelDownloadManager,
    onBack: () -> Unit,
    onOpenModelManager: () -> Unit,
    onReplayIntro: () -> Unit,
) {
    val context = LocalContext.current
    val liveState by DodoStateBus.state.collectAsState()
    val settings by preferences.settings.collectAsState()

    val deviceRamGb = remember { modelManager.detectDeviceRamGb() }
    val storageUsedMb = remember(liveState.activeModelId) { modelManager.totalStorageUsedMb() }
    val activeModel = OnDeviceModelCatalog.findById(settings.selectedModelId)

    var hasMic by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        hasMic = res[Manifest.permission.RECORD_AUDIO] == true || hasMic
        if (hasMic) DodoVoiceForegroundService.start(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        // Top bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = DodoColors.TextPrimary,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Settings",
                color = DodoColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. AI Models & Storage
            SettingsSectionHeader("AI Brain & Models")
            SettingsActionCard(
                icon = Icons.Rounded.Memory,
                tint = DodoColors.Accent,
                title = activeModel?.displayName ?: settings.selectedModelId,
                subtitle = "Phone RAM: ~$deviceRamGb GB · Model storage: $storageUsedMb MB · Tap to download or switch models",
                onClick = onOpenModelManager,
            )

            // 2. Permissions & Services
            SettingsSectionHeader("Permissions & Always-On Voice")
            Surface(
                color = DodoColors.Surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, DodoColors.Border),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsLinkRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        tint = if (liveState.isAccessibilityEnabled) DodoColors.Mint else DodoColors.Amber,
                        title = "Accessibility Service",
                        subtitle = if (liveState.isAccessibilityEnabled) "Enabled & active" else "Disabled — tap to enable in Android Settings",
                        onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    )
                    SettingsToggleRow(
                        icon = Icons.Rounded.Mic,
                        tint = DodoColors.Accent,
                        title = "\"Hey Dodo\" Wake-Word Service",
                        subtitle = if (liveState.isWakeWordListening) "Listening locally on-device" else "Off — tap to start background listening",
                        checked = liveState.isWakeWordListening,
                        onCheckedChange = { enable ->
                            if (enable) {
                                if (!hasMic) {
                                    val perms = buildList {
                                        add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                    micLauncher.launch(perms)
                                } else {
                                    DodoVoiceForegroundService.start(context)
                                }
                            } else {
                                DodoVoiceForegroundService.stop(context)
                            }
                        },
                    )
                }
            }

            // 3. Natural Voice & Conversation
            SettingsSectionHeader("Natural Voice & Interruption")
            Surface(
                color = DodoColors.Surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, DodoColors.Border),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Mic,
                        tint = DodoColors.Accent,
                        title = "Spoken Voice Replies",
                        subtitle = "Dodo narrates progress naturally and stops talking the instant you speak.",
                        checked = settings.voiceRepliesEnabled,
                        onCheckedChange = { enabled -> preferences.update { it.copy(voiceRepliesEnabled = enabled) } },
                    )
                    SettingsToggleRow(
                        icon = Icons.Rounded.Mic,
                        tint = DodoColors.Mint,
                        title = "Continue Work After Interruptions",
                        subtitle = "Ask side questions or redirect mid-task; say \"Stop\" anytime to halt.",
                        checked = settings.continuousBargeInEnabled,
                        onCheckedChange = { enabled -> preferences.update { it.copy(continuousBargeInEnabled = enabled) } },
                    )
                }
            }

            // 4. Thermal & RAM Protection
            SettingsSectionHeader("Thermal & RAM Governor")
            Surface(
                color = DodoColors.Surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, DodoColors.Border),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Thermostat,
                            contentDescription = null,
                            tint = DodoColors.Mint,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Thermal Profile: ${liveState.thermalProfile.name} (${(liveState.thermalHeadroom * 100).toInt()}%)",
                                color = DodoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Isolated :inference process protects Android from killing your foreground apps.",
                                color = DodoColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    SettingsToggleRow(
                        icon = Icons.Rounded.Memory,
                        tint = DodoColors.Accent,
                        title = "Auto-Unload Model When Idle",
                        subtitle = "Frees RAM automatically 45 seconds after a task completes.",
                        checked = settings.autoUnloadWhenIdle,
                        onCheckedChange = { enabled -> preferences.update { it.copy(autoUnloadWhenIdle = enabled) } },
                    )
                }
            }

            // 5. Privacy & Safety
            SettingsSectionHeader("Privacy & Safety")
            Surface(
                color = DodoColors.Surface,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, DodoColors.Border),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Security,
                        tint = DodoColors.Mint,
                        title = "Confirm Sensitive Actions",
                        subtitle = "Always require your approval before payments, sending messages, deletions, or permissions.",
                        checked = settings.confirmSensitiveActions,
                        onCheckedChange = { enabled -> preferences.update { it.copy(confirmSensitiveActions = enabled) } },
                    )
                    Text(
                        text = "100% On-Device Privacy: Network access is strictly limited to user-initiated model downloads from Hugging Face. Zero screen data, audio, or prompts leave your device.",
                        color = DodoColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            // 6. Walkthrough
            SettingsActionCard(
                icon = Icons.Rounded.Replay,
                tint = DodoColors.TextSecondary,
                title = "Replay Welcome & Setup Guide",
                subtitle = "Run the intro, permissions, and model picker walkthrough again.",
                onClick = onReplayIntro,
            )

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        color = DodoColors.TextMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Composable
private fun SettingsActionCard(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        color = DodoColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DodoColors.Border),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = DodoColors.TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = DodoColors.TextSecondary, fontSize = 12.sp, lineHeight = 16.5.sp)
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = DodoColors.TextMuted,
            )
        }
    }
}

@Composable
private fun SettingsLinkRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = DodoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = DodoColors.TextSecondary, fontSize = 12.sp)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = DodoColors.TextMuted,
        )
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = DodoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = DodoColors.TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = DodoColors.AccentDeep,
            ),
        )
    }
}
