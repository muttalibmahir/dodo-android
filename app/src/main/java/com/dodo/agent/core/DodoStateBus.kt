package com.dodo.agent.core

import com.dodo.agent.model.ActionTrailItem
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.LiveAgentState
import com.dodo.agent.model.LiveStepEvent
import com.dodo.agent.model.PendingClarification
import com.dodo.agent.model.PendingConfirmation
import com.dodo.agent.model.TaskTurn
import com.dodo.agent.model.ThermalProfile
import com.dodo.agent.model.UiRect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed class UserCommandEvent {
    data class SubmitPrompt(val text: String, val fromVoice: Boolean) : UserCommandEvent()
    data class ConfirmationDecision(val proposalId: String, val approved: Boolean) : UserCommandEvent()
    data class ClarificationAnswer(val clarificationId: String, val answer: String) : UserCommandEvent()
    data object RequestHardStop : UserCommandEvent()
    data object RequestPause : UserCommandEvent()
    data object RequestResume : UserCommandEvent()
    data object ToggleVoiceMic : UserCommandEvent()
}

/**
 * Single source of truth connecting the AccessibilityService, Orchestrator,
 * NaturalVoiceController, floating overlay, and minimal Home UI.
 */
object DodoStateBus {
    private val _state = MutableStateFlow(LiveAgentState())
    val state: StateFlow<LiveAgentState> = _state.asStateFlow()

    private val _commands = MutableSharedFlow<UserCommandEvent>(extraBufferCapacity = 32)
    val commands: SharedFlow<UserCommandEvent> = _commands.asSharedFlow()

    fun emitCommand(event: UserCommandEvent) {
        _commands.tryEmit(event)
    }

    fun updateState(transform: (LiveAgentState) -> LiveAgentState) {
        _state.update(transform)
    }

    /** Starts a fresh minimal conversation turn showing the user's command. */
    fun beginConversationTurn(userCommand: String) {
        val clean = userCommand.trim()
        if (clean.isEmpty()) return
        _state.update { current ->
            val turn = TaskTurn(userCommand = clean, liveDetail = "Starting…")
            current.copy(
                conversationTurns = (current.conversationTurns + turn).takeLast(15),
            )
        }
    }

    /** Appends or updates the active turn's live status subtitle without adding noisy cards. */
    fun updateActiveTurnStatus(detail: String) {
        _state.update { current ->
            if (current.conversationTurns.isEmpty()) return@update current
            val last = current.conversationTurns.last()
            if (last.isFinished) return@update current
            val updated = last.copy(liveDetail = detail)
            current.copy(conversationTurns = current.conversationTurns.dropLast(1) + updated)
        }
    }

    /** Records an actual action Dodo performed (e.g., "Opened Facebook", "Tapped Alex's story"). */
    fun recordActiveTurnAction(actionText: String, succeeded: Boolean?) {
        _state.update { current ->
            if (current.conversationTurns.isEmpty()) return@update current
            val last = current.conversationTurns.last()
            val updatedActions = if (last.actions.isNotEmpty() && last.actions.last().succeeded == null) {
                last.actions.dropLast(1) + last.actions.last().copy(text = actionText, succeeded = succeeded)
            } else {
                last.actions + ActionTrailItem(text = actionText, succeeded = succeeded)
            }
            val updated = last.copy(actions = updatedActions.takeLast(12))
            current.copy(conversationTurns = current.conversationTurns.dropLast(1) + updated)
        }
    }

    /** Marks the active conversation turn finished with a concise outcome summary. */
    fun finishActiveTurn(summary: String, isError: Boolean = false) {
        _state.update { current ->
            if (current.conversationTurns.isEmpty()) return@update current
            val last = current.conversationTurns.last()
            val updated = last.copy(
                liveDetail = "",
                finalSummary = summary,
                isError = isError,
                isFinished = true,
            )
            current.copy(conversationTurns = current.conversationTurns.dropLast(1) + updated)
        }
    }

    fun pushLiveEvent(
        phase: AgentPhase,
        message: String,
        stepIndex: Int = _state.value.stepIndex,
        highlightBounds: UiRect? = null,
        highlightLabel: String? = null,
    ) {
        val event = LiveStepEvent(
            stepIndex = stepIndex,
            phase = phase,
            message = message,
            targetBounds = highlightBounds,
        )
        _state.update { current ->
            current.copy(
                phase = phase,
                stepIndex = stepIndex,
                liveStatusText = message,
                activeHighlightBounds = highlightBounds,
                activeHighlightLabel = highlightLabel,
                recentEvents = (current.recentEvents + event).takeLast(40),
            )
        }
    }

    fun setPendingConfirmation(confirmation: PendingConfirmation?) {
        _state.update { it.copy(pendingConfirmation = confirmation) }
    }

    fun setPendingClarification(clarification: PendingClarification?) {
        _state.update { it.copy(pendingClarification = clarification) }
    }

    fun setThermal(profile: ThermalProfile, headroom: Float) {
        _state.update { it.copy(thermalProfile = profile, thermalHeadroom = headroom) }
    }

    fun setAccessibilityEnabled(enabled: Boolean) {
        _state.update { it.copy(isAccessibilityEnabled = enabled) }
    }

    fun setModelStatus(modelLabel: String, loading: Boolean) {
        _state.update { it.copy(activeModelId = modelLabel, isModelLoading = loading) }
    }

    fun setVoiceStatus(wakeWordListening: Boolean, voiceCapturing: Boolean, transcript: String = "") {
        _state.update {
            it.copy(
                isWakeWordListening = wakeWordListening,
                isVoiceCapturing = voiceCapturing,
                liveTranscript = transcript,
            )
        }
    }
}
