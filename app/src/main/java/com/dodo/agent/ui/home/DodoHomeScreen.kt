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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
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
import com.dodo.agent.model.TaskTurn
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
    val listState = rememberLazyListState()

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

    // Auto-scroll smoothly to the latest command turn or newly recorded action
    val turnCount = state.conversationTurns.size
    val lastTurnActions = state.conversationTurns.lastOrNull()?.actions?.size ?: 0
    val lastTurnFinished = state.conversationTurns.lastOrNull()?.isFinished ?: false
    LaunchedEffect(turnCount, lastTurnActions, lastTurnFinished) {
        if (turnCount > 0) {
            listState.animateScrollToItem(turnCount - 1)
        }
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

    val liveRuntimeLabel = remember(state.isAccessibilityEnabled, state.isModelLoading, state.activeModelId, selectedModelName) {
        when {
            !state.isAccessibilityEnabled -> "Enable Accessibility in Settings"
            state.isModelLoading -> "Loading $selectedModelName…"
            state.activeModelId.isNotBlank() && state.activeModelId != "unloaded" -> state.activeModelId
            else -> "On-Device · $selectedModelName"
        }
    }

    val statusDotColor = when {
        !state.isAccessibilityEnabled -> DodoColors.Amber
        state.isModelLoading -> DodoColors.Accent
        state.activeModelId.contains("error", ignoreCase = true) ||
            state.activeModelId.contains("fallback", ignoreCase = true) -> DodoColors.Amber
        else -> DodoColors.Mint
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
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                ) {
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
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(statusDotColor))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = liveRuntimeLabel,
                                color = DodoColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Surface(
                    color = DodoColors.Surface,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, DodoColors.Border),
                    modifier = Modifier.size(40.dp),
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                            tint = DodoColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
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
                        DodoStateBus.beginConversationTurn("Voice command")
                        DodoStateBus.finishActiveTurn(
                            "Enable Accessibility (Dodo Hands-Free Assistant) first to use voice commands.",
                            isError = true,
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
                            text = "Turn on Accessibility to let Dodo see the screen, tap & run tasks.",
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

            // Inline banner when Dodo asks the user a quick clarification question (ASK_USER)
            state.pendingClarification?.let { clarification ->
                Surface(
                    color = DodoColors.Accent.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, DodoColors.Accent.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = "DODO ASKS",
                            color = DodoColors.Accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = clarification.question,
                            color = DodoColors.TextPrimary,
                            fontSize = 13.5.sp,
                            lineHeight = 18.sp,
                        )
                        Text(
                            text = "Speak or type your answer below to continue.",
                            color = DodoColors.TextMuted,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
            }

            val orbPrimary = when (state.phase) {
                AgentPhase.AWAITING_CONFIRMATION, AgentPhase.AWAITING_USER_ANSWER -> DodoColors.Amber
                AgentPhase.COMPLETED -> DodoColors.Mint
                AgentPhase.STOPPED, AgentPhase.ERROR, AgentPhase.PAUSED_THERMAL -> DodoColors.Rose
                else -> DodoColors.Accent
            }
            val pulseFast = state.isVoiceCapturing || state.isTaskActive || state.isModelLoading

            if (state.conversationTurns.isEmpty()) {
                Spacer(Modifier.weight(0.35f))

                AnimatedDodoOrb(
                    size = 104.dp,
                    primaryColor = orbPrimary,
                    pulseFast = pulseFast,
                )

                Spacer(Modifier.height(16.dp))

                Text(
                    text = if (state.isModelLoading) {
                        "Warming up $selectedModelName…"
                    } else {
                        state.liveStatusText
                    },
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
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                Spacer(Modifier.height(20.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    listOf("Open Settings", "Set timer for 5 minutes", "Open Wi-Fi", "Go Home").forEach { sample ->
                        Surface(
                            color = DodoColors.Surface,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, DodoColors.Border),
                            modifier = Modifier.clickable { dispatchPrompt(sample) },
                        ) {
                            Text(
                                text = sample,
                                color = DodoColors.TextSecondary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.weight(0.65f))
            } else {
                // Compact live indicator pill ONLY while actively running, listening, or warming up
                AnimatedVisibility(
                    visible = state.isTaskActive || state.isVoiceCapturing || state.liveTranscript.isNotBlank(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Surface(
                        color = DodoColors.Surface,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, DodoColors.Border),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AnimatedDodoOrb(
                                size = 24.dp,
                                primaryColor = orbPrimary,
                                pulseFast = pulseFast,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = if (state.liveTranscript.isNotBlank()) {
                                    "\"${state.liveTranscript}\""
                                } else {
                                    state.liveStatusText
                                },
                                color = if (state.liveTranscript.isNotBlank()) DodoColors.Accent else DodoColors.TextSecondary,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Minimal conversation thread: user command pill + sleek executed action list
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(state.conversationTurns, key = { it.id }) { turn ->
                        MinimalTaskTurnRow(turn)
                    }
                }
            }
        }
    }
}

private fun submitHomePrompt(context: Context, prompt: String) {
    // If Dodo is waiting for an answer to ASK_USER, reply directly into the suspended step!
    DodoStateBus.state.value.pendingClarification?.let { pending ->
        DodoStateBus.emitCommand(UserCommandEvent.ClarificationAnswer(pending.clarificationId, prompt))
        return
    }

    val isCurrentlyActive = DodoStateBus.state.value.isTaskActive
    if (!isCurrentlyActive) {
        DodoStateBus.beginConversationTurn(prompt)
    }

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
        DodoStateBus.recordActiveTurnAction(result.detail, succeeded = result.succeeded)
        DodoStateBus.finishActiveTurn(
            summary = if (result.succeeded) "Done." else result.detail,
            isError = !result.succeeded,
        )
        return
    }

    DodoStateBus.finishActiveTurn(
        summary = "Turn on Accessibility above so Dodo can run \"$prompt\" on screen.",
        isError = true,
    )
}

/**
 * Ultra-minimal command & action trail view:
 * - Right-aligned user command pill
 * - Left-aligned clean action list showing only real steps taken (`✓` / `✕` / `→`)
 *   plus a concise single-line live status or final outcome.
 */
@Composable
private fun MinimalTaskTurnRow(turn: TaskTurn) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // User command pill (right-aligned)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                color = DodoColors.Accent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = 18.dp,
                    bottomEnd = 4.dp,
                ),
                border = BorderStroke(1.dp, DodoColors.Accent.copy(alpha = 0.35f)),
                modifier = Modifier.widthIn(max = 290.dp),
            ) {
                Text(
                    text = turn.userCommand,
                    color = DodoColors.TextPrimary,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }

        // Dodo minimal action trail (left-aligned, subtle indicator rail)
        val railColor = when {
            turn.isError -> DodoColors.Rose.copy(alpha = 0.7f)
            turn.isFinished -> DodoColors.Mint.copy(alpha = 0.7f)
            else -> DodoColors.Accent.copy(alpha = 0.7f)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 24.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .width(2.5.dp)
                    .height(
                        ((turn.actions.size.coerceAtLeast(1) * 22) + if (turn.finalSummary != null || turn.liveDetail.isNotBlank()) 18 else 0)
                            .coerceIn(18, 220).dp
                    )
                    .clip(RoundedCornerShape(99.dp))
                    .background(railColor),
            )
            Spacer(Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                turn.actions.forEach { item ->
                    val (glyph, glyphColor) = when (item.succeeded) {
                        true -> "✓" to DodoColors.Mint
                        false -> "✕" to DodoColors.Rose
                        null -> "→" to DodoColors.Accent
                    }
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = glyph,
                            color = glyphColor,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(16.dp),
                        )
                        Text(
                            text = item.text,
                            color = if (item.succeeded == false) DodoColors.TextMuted else DodoColors.TextPrimary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }

                if (!turn.isFinished && turn.liveDetail.isNotBlank()) {
                    Text(
                        text = turn.liveDetail,
                        color = DodoColors.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }

                turn.finalSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                    // Avoid repeating the exact same text if the last action already said it
                    val duplicateOfLastAction = turn.actions.lastOrNull()?.text.equals(summary, ignoreCase = true)
                    if (!duplicateOfLastAction) {
                        Text(
                            text = summary,
                            color = if (turn.isError) Color(0xFFFCA5A5) else DodoColors.TextSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = if (turn.actions.isNotEmpty()) 2.dp else 0.dp),
                        )
                    }
                }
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
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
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
                        text = when {
                            state.pendingClarification != null -> "Reply to Dodo's question…"
                            state.isTaskActive -> "Interrupt, redirect, or type \"stop\"…"
                            else -> "Ask Dodo anything…"
                        },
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
