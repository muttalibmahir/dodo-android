package com.dodo.agent.ui.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dodo.agent.R
import com.dodo.agent.accessibility.DodoAccessibilityService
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by DodoStateBus.state.collectAsState()
    val settings by preferences.settings.collectAsState()
    var promptText by remember { mutableStateOf("") }

    // Keep Accessibility status strictly in sync with Android OS whenever returning to Dodo
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val enabled = DodoAccessibilityService.isServiceEnabledInSystem(context)
                DodoStateBus.setAccessibilityEnabled(enabled)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    fun dispatchPrompt(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        submitHomePrompt(context, clean)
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
                    Image(
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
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
                        dispatchPrompt(clean)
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
                    } else if (DodoAccessibilityService.getInstance() == null) {
                        DodoStateBus.pushLiveEvent(
                            AgentPhase.ERROR,
                            "Enable Accessibility (Dodo Hands-Free Assistant) first to use voice commands.",
                        )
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
            // Subtle banner if Accessibility Service is currently off (one tap to turn on)
            if (!state.isAccessibilityEnabled) {
                Surface(
                    color = DodoColors.Amber.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, DodoColors.Amber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Turn on Accessibility to let Dodo tap, scroll & show the floating button.",
                            color = Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DodoColors.Amber),
                        ) {
                            Text("Enable", color = Color(0xFF090E1A), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            val orbPrimary = when (state.phase) {
                AgentPhase.AWAITING_CONFIRMATION -> DodoColors.Amber
                AgentPhase.COMPLETED -> DodoColors.Mint
                AgentPhase.STOPPED, AgentPhase.ERROR, AgentPhase.PAUSED_THERMAL -> DodoColors.Rose
                else -> DodoColors.Accent
            }
            val pulseFast = state.isVoiceCapturing || state.isTaskActive

            AnimatedDodoOrb(
                size = if (state.recentEvents.isEmpty()) 112.dp else 76.dp,
                primaryColor = orbPrimary,
                pulseFast = pulseFast,
            )

            Spacer(Modifier.height(12.dp))

            Text(
                text = state.liveStatusText,
                color = DodoColors.TextPrimary,
                fontSize = 15.sp,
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

            // Always show quick templates when idle so user can tap anytime
            if (!state.isTaskActive) {
                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    listOf("Open Settings", "Open Camera", "Open Wi-Fi", "Go Home").forEach { sample ->
                        Surface(
                            color = DodoColors.Surface,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, DodoColors.Border),
                            modifier = Modifier.clickable { dispatchPrompt(sample) },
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
            }

            if (state.recentEvents.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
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
                        text = "Tap floating Dodo button while running",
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
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun submitHomePrompt(context: Context, prompt: String) {
    // Always display what the user typed or tapped immediately in the Live Activity feed
    DodoStateBus.pushLiveEvent(AgentPhase.USER_PROMPT, prompt)

    val service = DodoAccessibilityService.getInstance()
    if (service != null) {
        DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(prompt, fromVoice = false))
        return
    }

    // Fallback when AccessibilityService isn't turned on yet: still execute "Open <app>" directly!
    val openMatch = Regex("""^(?:open|launch|start)\s+([a-z0-9 ._-]+)$""", RegexOption.IGNORE_CASE)
        .find(prompt.trim())
    if (openMatch != null) {
        val target = openMatch.groupValues[1].trim()
        val result = DodoAccessibilityService.launchAppByNameOrPackage(context, target)
        if (result.succeeded) {
            DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Done: ${result.detail}")
        } else {
            DodoStateBus.pushLiveEvent(AgentPhase.ERROR, result.detail)
        }
        return
    }

    DodoStateBus.pushLiveEvent(
        AgentPhase.ERROR,
        "Accessibility Service is off — tap Enable above so Dodo can perform \"$prompt\" on screen.",
    )
}

@Composable
private fun LiveStepFeedCard(event: LiveStepEvent) {
    val isUser = event.phase == AgentPhase.USER_PROMPT
    val badgeColor = when (event.phase) {
        AgentPhase.USER_PROMPT -> DodoColors.Accent
        AgentPhase.ACTING -> DodoColors.Accent
        AgentPhase.AWAITING_CONFIRMATION -> DodoColors.Amber
        AgentPhase.COMPLETED -> DodoColors.Mint
        AgentPhase.STOPPED, AgentPhase.ERROR -> DodoColors.Rose
        else -> DodoColors.TextSecondary
    }
    Surface(
        color = if (isUser) DodoColors.Accent.copy(alpha = 0.14f) else DodoColors.Surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (isUser) DodoColors.Accent.copy(alpha = 0.45f) else DodoColors.Border),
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
                    text = if (isUser) "YOU" else event.phase.name.replace('_', ' '),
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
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
