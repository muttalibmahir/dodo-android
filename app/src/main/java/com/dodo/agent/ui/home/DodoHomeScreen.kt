package com.dodo.agent.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.UserCommandEvent
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.LiveAgentState
import com.dodo.agent.model.LiveStepEvent
import com.dodo.agent.models.OnDeviceModelCatalog
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.ui.components.AnimatedDodoOrb
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.voice.DodoVoiceForegroundService

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DodoHomeScreen(
    preferences: DodoPreferences,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val state by DodoStateBus.state.collectAsState()
    val settings by preferences.settings.collectAsState()
    var promptText by remember { mutableStateOf("") }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasMicPermission = results[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission
        if (hasMicPermission) {
            DodoVoiceForegroundService.start(context)
            DodoStateBus.emitCommand(UserCommandEvent.ToggleVoiceMic)
        }
    }

    val selectedModelName = remember(settings.selectedModelId) {
        OnDeviceModelCatalog.findById(settings.selectedModelId)?.displayName ?: "On-Device Brain"
    }

    Scaffold(
        containerColor = DodoColors.Background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(id = com.dodo.agent.R.drawable.ic_launcher_foreground),
                        contentDescription = "Dodo Logo",
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(DodoColors.SurfaceElevated),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Dodo",
                            color = DodoColors.TextPrimary,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val dotColor = if (state.isAccessibilityEnabled) DodoColors.Mint else DodoColors.Amber
                            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.isAccessibilityEnabled) {
                                    "On-Device · $selectedModelName"
                                } else {
                                    "Enable Accessibility in Settings"
                                },
                                color = DodoColors.TextSecondary,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                }

                // Top-right Gear icon -> opens dedicated Settings page
                Surface(
                    color = DodoColors.Surface,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, DodoColors.Border),
                    modifier = Modifier.size(42.dp),
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                            tint = DodoColors.TextPrimary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        },
        bottomBar = {
            HomeBottomPromptBar(
                text = promptText,
                onTextChange = { promptText = it },
                state = state,
                onSend = {
                    val clean = promptText.trim()
                    if (clean.isNotEmpty()) {
                        promptText = ""
                        DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(clean, fromVoice = false))
                    }
                },
                onMicClick = {
                    if (!hasMicPermission) {
                        val perms = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        permissionLauncher.launch(perms)
                    } else {
                        DodoStateBus.emitCommand(UserCommandEvent.ToggleVoiceMic)
                    }
                },
                onStop = { DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(10.dp))

            // Animated centerpiece orb responding live to Dodo's phase
            val orbPrimary = when (state.phase) {
                AgentPhase.AWAITING_CONFIRMATION -> DodoColors.Amber
                AgentPhase.COMPLETED -> DodoColors.Mint
                AgentPhase.STOPPED, AgentPhase.ERROR, AgentPhase.PAUSED_THERMAL -> DodoColors.Rose
                else -> DodoColors.Accent
            }
            val pulseFast = state.isVoiceCapturing || state.isTaskActive

            AnimatedDodoOrb(
                size = if (state.recentEvents.isEmpty()) 116.dp else 84.dp,
                primaryColor = orbPrimary,
                pulseFast = pulseFast,
            )

            Spacer(Modifier.height(14.dp))

            Text(
                text = state.liveStatusText,
                color = DodoColors.TextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )

            AnimatedVisibility(visible = state.liveTranscript.isNotBlank(), enter = fadeIn(), exit = fadeOut()) {
                Text(
                    text = "\"${state.liveTranscript}\"",
                    color = DodoColors.Accent,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            if (state.recentEvents.isEmpty()) {
                Spacer(Modifier.height(22.dp))
                Text(
                    text = "Try saying \"Hey Dodo\" or tap a quick command",
                    color = DodoColors.TextMuted,
                    fontSize = 12.5.sp,
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    listOf("Open Settings", "Open Camera", "Scroll down", "Go Home").forEach { sample ->
                        Surface(
                            color = DodoColors.Surface,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, DodoColors.Border),
                            modifier = Modifier.clickable {
                                DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(sample, fromVoice = false))
                            },
                        ) {
                            Text(
                                text = sample,
                                color = DodoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "LIVE ACTIVITY",
                        color = DodoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                    )
                    Text(
                        text = "Floating bar stays active over other apps",
                        color = DodoColors.TextMuted,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.recentEvents.asReversed(), key = { it.id }) { event ->
                        LiveStepFeedCard(event)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveStepFeedCard(event: LiveStepEvent) {
    val badgeColor = when (event.phase) {
        AgentPhase.ACTING -> DodoColors.Accent
        AgentPhase.AWAITING_CONFIRMATION -> DodoColors.Amber
        AgentPhase.COMPLETED -> DodoColors.Mint
        AgentPhase.STOPPED, AgentPhase.ERROR -> DodoColors.Rose
        else -> DodoColors.TextSecondary
    }
    Surface(
        color = DodoColors.Surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, DodoColors.Border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(badgeColor))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = event.phase.name.replace('_', ' '),
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                )
                Text(
                    text = event.message,
                    color = DodoColors.TextPrimary,
                    fontSize = 13.5.sp,
                )
            }
        }
    }
}

@Composable
private fun HomeBottomPromptBar(
    text: String,
    onTextChange: (String) -> Unit,
    state: LiveAgentState,
    onSend: () -> Unit,
    onMicClick: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        color = DodoColors.Surface,
        border = BorderStroke(1.dp, DodoColors.Border),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        modifier = Modifier.fillMaxWidth().imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onMicClick,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (state.isVoiceCapturing) DodoColors.AccentDeep else DodoColors.SurfaceElevated),
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = "Speak to Dodo", tint = Color.White)
            }

            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = {
                    Text(
                        text = if (state.isTaskActive) "Interrupt, redirect, or type \"stop\"…" else "Ask Dodo anything…",
                        fontSize = 13.5.sp,
                        color = DodoColors.TextMuted,
                    )
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DodoColors.Accent,
                    unfocusedBorderColor = DodoColors.Border,
                    focusedTextColor = DodoColors.TextPrimary,
                    unfocusedTextColor = DodoColors.TextPrimary,
                    focusedContainerColor = DodoColors.Background,
                    unfocusedContainerColor = DodoColors.Background,
                ),
            )

            IconButton(
                onClick = onSend,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(DodoColors.AccentDeep),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send prompt", tint = Color.White)
            }

            if (state.isTaskActive || state.pendingConfirmation != null) {
                IconButton(
                    onClick = onStop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(DodoColors.Rose),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = Color.White)
                }
            }
        }
    }
}
