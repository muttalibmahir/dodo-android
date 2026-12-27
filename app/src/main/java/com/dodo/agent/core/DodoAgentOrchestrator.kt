package com.dodo.agent.core

import com.dodo.agent.accessibility.DodoAccessibilityService
import com.dodo.agent.accessibility.ScreenPerceptionEngine
import com.dodo.agent.inference.InferenceServiceClient
import com.dodo.agent.inference.ThermalMemoryGovernor
import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.PendingConfirmation
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.StepRecord
import com.dodo.agent.model.TaskCheckpoint
import com.dodo.agent.model.ThermalProfile
import com.dodo.agent.safety.SafetyPolicyGate
import com.dodo.agent.storage.TaskCheckpointStore
import com.dodo.agent.voice.InterruptionIntent
import com.dodo.agent.voice.InterruptionIntentClassifier
import com.dodo.agent.voice.NaturalVoiceController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Core Observe -> Plan -> Safety/Confirm -> Act -> Verify loop for Dodo.
 *
 * Key properties:
 *  - 100% on-device execution via isolated `:inference` process
 *  - Real-time live progress & visual target highlighting via `DodoStateBus`
 *  - Natural conversational interruptions: user can speak or type in the floating bottom bar
 *    at any moment; side questions are answered and work continues automatically; steering updates
 *    bump `steeringRevision`; saying "Stop" halts immediately
 */
class DodoAgentOrchestrator(
    private val service: DodoAccessibilityService,
    private val perception: ScreenPerceptionEngine,
    private val inputGuard: InputGuard,
    private val governor: ThermalMemoryGovernor,
    private val inferenceClient: InferenceServiceClient,
    private val voiceController: NaturalVoiceController,
    private val checkpointStore: TaskCheckpointStore,
    private val preferences: com.dodo.agent.storage.DodoPreferences? = null,
) {
    private var scope: CoroutineScope? = null
    private var activeTaskJob: Job? = null
    private var idleUnloadJob: Job? = null

    private fun speakIfEnabled(message: String, flushPrevious: Boolean = true) {
        if (preferences?.settings?.value?.voiceRepliesEnabled != false) {
            voiceController.speak(message, flushPrevious)
        }
    }

    @Volatile
    private var activeCheckpoint: TaskCheckpoint? = null

    private val confirmationWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    fun startListeningForCommands(coroutineScope: CoroutineScope) {
        scope = coroutineScope
        coroutineScope.launch {
            DodoStateBus.commands.collect { event ->
                handleCommandEvent(event)
            }
        }
        // Propagate abort signal to isolated `:inference` process immediately
        coroutineScope.launch {
            inputGuard.abortEpoch.collect {
                inferenceClient.abortActiveDecode()
            }
        }
    }

    private fun handleCommandEvent(event: UserCommandEvent) {
        when (event) {
            is UserCommandEvent.ToggleVoiceMic -> voiceController.toggleActiveListening()

            is UserCommandEvent.RequestHardStop -> {
                stopActiveTask(spokenReply = "Stopped.")
            }

            is UserCommandEvent.RequestPause -> {
                inputGuard.pauseByUser()
                voiceController.speak("Paused. Tell me when to continue.")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused — say \"continue\" or type below")
            }

            is UserCommandEvent.RequestResume -> {
                inputGuard.resumeByUser()
                voiceController.speak("Continuing now.")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Resuming task…")
            }

            is UserCommandEvent.ConfirmationDecision -> {
                confirmationWaiters.remove(event.proposalId)?.complete(event.approved)
                DodoStateBus.setPendingConfirmation(null)
            }

            is UserCommandEvent.SubmitPrompt -> {
                handleUserPrompt(event.text, event.fromVoice)
            }
        }
    }

    private fun handleUserPrompt(rawText: String, fromVoice: Boolean) {
        if (fromVoice && rawText.isNotBlank()) {
            DodoStateBus.pushLiveEvent(AgentPhase.USER_PROMPT, rawText.trim())
        }
        val currentState = DodoStateBus.state.value
        val intent = InterruptionIntentClassifier.classify(
            rawUtterance = rawText,
            isTaskActive = activeTaskJob?.isActive == true,
            isAwaitingConfirmation = currentState.pendingConfirmation != null,
        )

        when (intent) {
            is InterruptionIntent.HardStop -> stopActiveTask(spokenReply = "Stopped.")

            is InterruptionIntent.Pause -> {
                inputGuard.pauseByUser()
                voiceController.speak("Okay, holding on.")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused by user")
            }

            is InterruptionIntent.Resume -> {
                inputGuard.resumeByUser()
                voiceController.speak("Got it, continuing.")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Continuing task…")
            }

            is InterruptionIntent.ConfirmYes -> {
                currentState.pendingConfirmation?.let {
                    confirmationWaiters.remove(it.proposal.proposalId)?.complete(true)
                    DodoStateBus.setPendingConfirmation(null)
                }
            }

            is InterruptionIntent.ConfirmNo -> {
                currentState.pendingConfirmation?.let {
                    confirmationWaiters.remove(it.proposal.proposalId)?.complete(false)
                    DodoStateBus.setPendingConfirmation(null)
                }
            }

            is InterruptionIntent.SideConversation -> {
                // Natural conversational reply WITHOUT aborting the ongoing task!
                val cp = activeCheckpoint
                val reply = if (cp != null) {
                    "I'm on step ${cp.stepIndex + 1} working on: ${cp.currentGoal}. Continuing now."
                } else {
                    "I'm ready whenever you are."
                }
                voiceController.speak(reply)
                DodoStateBus.pushLiveEvent(
                    phase = currentState.phase,
                    message = "Replied to you — continuing: ${cp?.currentGoal.orEmpty()}",
                )
            }

            is InterruptionIntent.RedirectSteering -> {
                // Mid-task redirection from voice OR floating bottom prompt box!
                val rev = inputGuard.bumpSteeringRevision()
                val existing = activeCheckpoint
                if (existing != null && activeTaskJob?.isActive == true) {
                    val updatedGoal = "${existing.currentGoal}; also: ${intent.instruction}"
                    val updated = existing.copy(
                        currentGoal = updatedGoal,
                        steeringRevision = rev,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    activeCheckpoint = updated
                    checkpointStore.enqueueSave(updated)
                    DodoStateBus.updateState {
                        it.copy(currentGoal = updatedGoal, steeringRevision = rev)
                    }
                    voiceController.speak("Got it—updated the plan and continuing.")
                    DodoStateBus.pushLiveEvent(
                        phase = AgentPhase.OBSERVING,
                        message = "Updated instruction: ${intent.instruction}",
                    )
                } else {
                    startNewTask(intent.instruction, fromVoice)
                }
            }

            is InterruptionIntent.NewTask -> {
                startNewTask(intent.goal, fromVoice)
            }
        }
    }

    private fun startNewTask(goal: String, fromVoice: Boolean) {
        idleUnloadJob?.cancel()
        activeTaskJob?.cancel()
        confirmationWaiters.values.forEach { it.complete(false) }
        confirmationWaiters.clear()
        DodoStateBus.setPendingConfirmation(null)

        inputGuard.resetForNewTask()
        val taskId = UUID.randomUUID().toString()
        val rev = inputGuard.currentSteeringRevision()
        val checkpoint = TaskCheckpoint(
            taskId = taskId,
            originalGoal = goal,
            currentGoal = goal,
            stepIndex = 0,
            steeringRevision = rev,
            status = "RUNNING",
            lastProposalId = null,
            recentSteps = emptyList(),
        )
        activeCheckpoint = checkpoint
        checkpointStore.enqueueSave(checkpoint)

        DodoStateBus.updateState {
            it.copy(
                activeTaskId = taskId,
                currentGoal = goal,
                stepIndex = 0,
                steeringRevision = rev,
            )
        }

        // Keep full-duplex voice barge-in armed during task execution if enabled
        if (fromVoice && preferences?.settings?.value?.continuousBargeInEnabled != false) {
            voiceController.armContinuousBargeIn(true)
        }
        speakIfEnabled("On it.")

        activeTaskJob = scope?.launch {
            runCoreLoop(checkpoint)
        }
    }

    private fun stopActiveTask(spokenReply: String) {
        inputGuard.triggerHardStop()
        voiceController.stopSpeakingImmediately()
        voiceController.armContinuousBargeIn(false)
        service.cancelActiveGestures()

        confirmationWaiters.values.forEach { it.complete(false) }
        confirmationWaiters.clear()
        DodoStateBus.setPendingConfirmation(null)

        activeTaskJob?.cancel()
        activeTaskJob = null

        activeCheckpoint?.let { cp ->
            checkpointStore.enqueueSave(cp.copy(status = "STOPPED", updatedAtMs = System.currentTimeMillis()))
        }
        activeCheckpoint = null

        DodoStateBus.updateState { it.copy(activeTaskId = null) }
        DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Stopped. Say \"Hey Dodo\" or type a new prompt.")
        voiceController.speak(spokenReply)
        scheduleIdleMemoryEviction()
    }

    private suspend fun runCoreLoop(initialCheckpoint: TaskCheckpoint) {
        var checkpoint = initialCheckpoint
        var needsVisualInspection = false
        var retriesOnCurrentStep = 0

        try {
            for (step in checkpoint.stepIndex until MAX_STEPS) {
                if (inputGuard.isHardStopped()) return

                // Wait seamlessly while user is speaking (natural barge-in) or explicitly paused
                while (inputGuard.isVoiceBargeInActive() || inputGuard.isPausedByUser()) {
                    if (inputGuard.isHardStopped()) return
                    delay(120L)
                }

                // Sync any mid-task steering edits applied while previous step ran
                activeCheckpoint?.let { latest ->
                    if (latest.steeringRevision > checkpoint.steeringRevision) {
                        checkpoint = latest
                        retriesOnCurrentStep = 0
                    }
                }

                // 0. Thermal governor check
                val (thermalProfile, _) = governor.currentThermalProfile()
                if (thermalProfile == ThermalProfile.PAUSED) {
                    val paused = checkpoint.copy(status = "PAUSED_THERMAL", updatedAtMs = System.currentTimeMillis())
                    activeCheckpoint = paused
                    checkpointStore.enqueueSave(paused)
                    inferenceClient.unloadAllWeights()
                    DodoStateBus.pushLiveEvent(
                        AgentPhase.PAUSED_THERMAL,
                        "Paused to let phone cool down — tap Resume when ready.",
                        stepIndex = step,
                    )
                    speakIfEnabled("Your phone is getting warm, so I paused safely. Let me know when to continue.")
                    return
                }

                // 1. OBSERVE (tree-first fast path; visual inspection only when needed & cool)
                DodoStateBus.pushLiveEvent(
                    AgentPhase.OBSERVING,
                    "Step ${step + 1}: Reading screen…",
                    stepIndex = step,
                )
                inputGuard.consumePhysicalInterruption()
                inputGuard.consumeFreshObservationRequirement()

                val allowVision = thermalProfile == ThermalProfile.FULL && needsVisualInspection
                val obs = perception.captureObservation(
                    includeScreenshot = allowVision,
                    maxVisualTiles = if (thermalProfile == ThermalProfile.FULL) 128 else 64,
                )

                if (obs.isSecureOrBlocked) {
                    DodoStateBus.pushLiveEvent(
                        AgentPhase.PAUSED_USER,
                        "Protected screen (${obs.blockReason}) — please complete this step manually.",
                        stepIndex = step,
                    )
                    speakIfEnabled("This screen is protected for your privacy. Please handle this step yourself.")
                    return
                }

                // 2. PLAN (fast zero-LLM route first, then isolated `:inference` engine)
                DodoStateBus.pushLiveEvent(
                    AgentPhase.PLANNING,
                    "Step ${step + 1}: Planning next action…",
                    stepIndex = step,
                )
                val proposal = inferenceClient.tryFastLocalRoute(checkpoint.currentGoal, obs, step)
                    ?: inferenceClient.inferAction(
                        goal = checkpoint.currentGoal,
                        compactHistory = checkpoint.toCompactHistory(),
                        obs = obs,
                        thermalProfile = thermalProfile,
                    )

                if (inputGuard.isHardStopped()) return

                if (proposal.kind == ActionKind.FINISH) {
                    val done = checkpoint.copy(
                        stepIndex = step,
                        status = "COMPLETED",
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    activeCheckpoint = null
                    checkpointStore.enqueueSave(done)
                    DodoStateBus.updateState { it.copy(activeTaskId = null) }
                    DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Done: ${proposal.humanReadableSummary}", stepIndex = step)
                    speakIfEnabled(proposal.spokenUpdate ?: "All done.")
                    return
                }

                if (proposal.kind == ActionKind.REQUEST_INSPECTION) {
                    if (!needsVisualInspection && thermalProfile == ThermalProfile.FULL) {
                        needsVisualInspection = true
                        continue
                    } else {
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.pushLiveEvent(
                            AgentPhase.COMPLETED,
                            "Finished available steps for: ${checkpoint.currentGoal}",
                            stepIndex = step,
                        )
                        speakIfEnabled("I've done what I could on this screen. Let me know what you'd like next.")
                        return
                    }
                }

                // 3. SAFETY & FRESHNESS GATE
                val verdict = SafetyPolicyGate.evaluate(proposal, obs)
                if (!verdict.allowed) {
                    DodoStateBus.updateState { it.copy(activeTaskId = null) }
                    DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Blocked: ${verdict.reason}", stepIndex = step)
                    speakIfEnabled("I stopped because ${verdict.reason}.")
                    return
                }

                val strictElementCheck = proposal.kind in setOf(ActionKind.TAP, ActionKind.LONG_PRESS, ActionKind.TYPE)
                val isFresh = if (strictElementCheck) {
                    inputGuard.isProposalCurrent(obs.displayGeneration, obs.steeringRevision)
                } else {
                    !inputGuard.isHardStopped() &&
                        !inputGuard.isPausedByUser() &&
                        !inputGuard.isVoiceBargeInActive() &&
                        inputGuard.currentSteeringRevision() == obs.steeringRevision
                }
                if (!isFresh) {
                    continue
                }

                // State-bound confirmation for sensitive actions (payments, messages, deletions, permissions)
                val enforceConfirm = preferences?.settings?.value?.confirmSensitiveActions != false
                if (verdict.requiresUserConfirmation && enforceConfirm) {
                    val approved = awaitUserConfirmation(proposal, obs, verdict.reason, step)
                    if (!approved) {
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.pushLiveEvent(
                            AgentPhase.STOPPED,
                            "Cancelled sensitive action: ${proposal.humanReadableSummary}",
                            stepIndex = step,
                        )
                        speakIfEnabled("Okay, I won't do that.")
                        return
                    }
                    if (strictElementCheck && !inputGuard.isProposalCurrent(obs.displayGeneration, obs.steeringRevision)) {
                        DodoStateBus.pushLiveEvent(
                            AgentPhase.OBSERVING,
                            "Screen changed during confirmation — re-checking…",
                            stepIndex = step,
                        )
                        continue
                    }
                }

                // 4. ACT (with live highlight overlay showing exact target in real time!)
                DodoStateBus.pushLiveEvent(
                    phase = AgentPhase.ACTING,
                    message = "Step ${step + 1}: ${proposal.humanReadableSummary}",
                    stepIndex = step,
                    highlightBounds = proposal.targetBounds,
                    highlightLabel = proposal.humanReadableSummary,
                )
                proposal.spokenUpdate?.let { speakIfEnabled(it, flushPrevious = false) }
                checkpointStore.enqueuePendingAction(checkpoint.taskId, proposal.proposalId, proposal.humanReadableSummary)

                val exec = service.executeProposal(proposal, obs)
                if (exec.interruptedByUser) {
                    continue
                }
                if (exec.succeeded) {
                    checkpointStore.enqueueMarkPendingApplied(proposal.proposalId)
                }

                // 5. VERIFY
                DodoStateBus.pushLiveEvent(
                    AgentPhase.VERIFYING,
                    "Step ${step + 1}: ${if (exec.succeeded) exec.detail.ifBlank { "Verifying…" } else exec.detail}",
                    stepIndex = step,
                    highlightBounds = null,
                    highlightLabel = null,
                )
                val settleMs = when {
                    proposal.kind == ActionKind.OPEN_APP -> 950L
                    thermalProfile == ThermalProfile.DUTY_CYCLED -> 850L
                    else -> 480L
                }
                delay(settleMs)

                val postObs = perception.captureObservation(includeScreenshot = false)
                val verified = verifyTransition(proposal, before = obs, after = postObs, execSucceeded = exec.succeeded)

                if (verified) {
                    needsVisualInspection = false
                    retriesOnCurrentStep = 0
                    val updated = checkpoint.copy(
                        stepIndex = step + 1,
                        lastProposalId = proposal.proposalId,
                        recentSteps = checkpoint.recentSteps + StepRecord(
                            stepIndex = step + 1,
                            actionSummary = proposal.humanReadableSummary,
                            verified = true,
                        ),
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    checkpoint = updated
                    activeCheckpoint = updated
                    checkpointStore.enqueueSave(updated)

                    val isMultiStepGoal = checkpoint.currentGoal.lowercase().let {
                        it.contains(" and ") || it.contains(" then ") || it.contains(";")
                    }
                    val isSingleStepAction = !isMultiStepGoal && (
                        proposal.kind in setOf(ActionKind.BACK, ActionKind.HOME, ActionKind.RECENTS, ActionKind.SWIPE) ||
                            (step == 0 && proposal.kind == ActionKind.OPEN_APP)
                        )
                    if (isSingleStepAction) {
                        activeCheckpoint = null
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Done: ${proposal.humanReadableSummary}", stepIndex = step + 1)
                        return
                    }
                } else {
                    retriesOnCurrentStep++
                    if (retriesOnCurrentStep > MAX_RETRIES_PER_STEP) {
                        activeCheckpoint = null
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.pushLiveEvent(
                            AgentPhase.ERROR,
                            "Couldn't complete '${proposal.humanReadableSummary}': ${exec.detail.ifBlank { "screen unchanged" }}",
                            stepIndex = step,
                        )
                        speakIfEnabled("That didn't seem to go through. Could you guide me or take over?")
                        return
                    }
                    needsVisualInspection = true
                }
            }

            activeCheckpoint = null
            DodoStateBus.updateState { it.copy(activeTaskId = null) }
            DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Reached step limit for safety.")
            speakIfEnabled("I reached my step limit. Let me know if you want me to keep going.")
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            activeCheckpoint = null
            DodoStateBus.updateState { it.copy(activeTaskId = null) }
            DodoStateBus.pushLiveEvent(
                AgentPhase.ERROR,
                "Action paused safely: ${t.localizedMessage ?: t.javaClass.simpleName}",
            )
        } finally {
            inferenceClient.clearNonPinnedKvCache()
            inferenceClient.unloadVisionEncoder()
            voiceController.armContinuousBargeIn(false)
            DodoStateBus.updateState { it.copy(activeHighlightBounds = null, activeHighlightLabel = null) }
            scheduleIdleMemoryEviction()
        }
    }

    private suspend fun awaitUserConfirmation(
        proposal: ActionProposal,
        obs: ScreenObservation,
        reason: String,
        stepIndex: Int,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        confirmationWaiters[proposal.proposalId] = deferred

        DodoStateBus.setPendingConfirmation(
            PendingConfirmation(
                proposal = proposal,
                boundDisplayGeneration = obs.displayGeneration,
                boundSteeringRevision = obs.steeringRevision,
                reason = reason,
            )
        )
        DodoStateBus.pushLiveEvent(
            phase = AgentPhase.AWAITING_CONFIRMATION,
            message = "Confirm: ${proposal.humanReadableSummary}?",
            stepIndex = stepIndex,
            highlightBounds = proposal.targetBounds,
            highlightLabel = "Confirm: ${proposal.humanReadableSummary}",
        )
        voiceController.speak("Before I ${proposal.humanReadableSummary}, should I go ahead? Say yes or tap approve.")
        voiceController.armContinuousBargeIn(true)

        return try {
            deferred.await()
        } finally {
            confirmationWaiters.remove(proposal.proposalId)
            DodoStateBus.setPendingConfirmation(null)
        }
    }

    private fun verifyTransition(
        proposal: ActionProposal,
        before: ScreenObservation,
        after: ScreenObservation,
        execSucceeded: Boolean,
    ): Boolean {
        if (!execSucceeded) return false
        if (proposal.kind == ActionKind.WAIT) return true
        if (before.packageName != after.packageName) return true
        if (before.nodes.size != after.nodes.size) return true
        if (proposal.kind == ActionKind.TYPE && !proposal.textToType.isNullOrEmpty()) {
            val fieldText = after.focusedFieldText.orEmpty()
            if (fieldText.contains(proposal.textToType.take(12), ignoreCase = true)) return true
        }
        val beforeSig = before.nodes.take(15).joinToString("|") { "${it.displayLabel()}@${it.bounds.top}" }
        val afterSig = after.nodes.take(15).joinToString("|") { "${it.displayLabel()}@${it.bounds.top}" }
        return beforeSig != afterSig || proposal.kind == ActionKind.OPEN_APP
    }

    private fun scheduleIdleMemoryEviction() {
        idleUnloadJob?.cancel()
        if (preferences?.settings?.value?.autoUnloadWhenIdle == false) return
        idleUnloadJob = scope?.launch {
            delay(IDLE_EVICTION_DELAY_MS)
            if (activeTaskJob?.isActive != true) {
                inferenceClient.unloadAllWeights()
            }
        }
    }

    companion object {
        private const val MAX_STEPS = 20
        private const val MAX_RETRIES_PER_STEP = 2
        private const val IDLE_EVICTION_DELAY_MS = 45_000L
    }
}
