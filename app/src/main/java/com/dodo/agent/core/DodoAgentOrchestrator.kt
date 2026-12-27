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
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.storage.TaskCheckpointStore
import com.dodo.agent.voice.InterruptionIntent
import com.dodo.agent.voice.InterruptionIntentClassifier
import com.dodo.agent.voice.NaturalVoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Core Observe -> Plan -> Safety/Confirm -> Act -> Verify autonomous task loop for Dodo.
 */
class DodoAgentOrchestrator(
    private val service: DodoAccessibilityService,
    private val perception: ScreenPerceptionEngine,
    private val inputGuard: InputGuard,
    private val governor: ThermalMemoryGovernor,
    private val inferenceClient: InferenceServiceClient,
    private val voiceController: NaturalVoiceController,
    private val checkpointStore: TaskCheckpointStore,
    private val preferences: DodoPreferences? = null,
) {
    private var scope: CoroutineScope? = null
    private var activeTaskJob: Job? = null
    private var idleUnloadJob: Job? = null

    @Volatile
    private var activeCheckpoint: TaskCheckpoint? = null

    private val confirmationWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private fun speakIfEnabled(message: String, flushPrevious: Boolean = true) {
        if (preferences?.settings?.value?.voiceRepliesEnabled != false) {
            voiceController.speak(message, flushPrevious)
        }
    }

    fun startListeningForCommands(coroutineScope: CoroutineScope) {
        scope = coroutineScope
        coroutineScope.launch {
            DodoStateBus.commands.collect { event ->
                handleCommandEvent(event)
            }
        }
        coroutineScope.launch {
            inputGuard.abortEpoch.collect {
                inferenceClient.abortActiveDecode()
            }
        }
    }

    private fun handleCommandEvent(event: UserCommandEvent) {
        when (event) {
            is UserCommandEvent.ToggleVoiceMic -> voiceController.toggleActiveListening()
            is UserCommandEvent.RequestHardStop -> stopActiveTask(spokenReply = "Stopped.")
            is UserCommandEvent.RequestPause -> {
                inputGuard.pauseByUser()
                speakIfEnabled("Paused. Tell me when to continue.")
                DodoStateBus.updateActiveTurnStatus("Paused — say \"continue\" or tap Resume")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused")
            }
            is UserCommandEvent.RequestResume -> {
                inputGuard.resumeByUser()
                speakIfEnabled("Continuing now.")
                DodoStateBus.updateActiveTurnStatus("Continuing…")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Continuing…")
            }
            is UserCommandEvent.ConfirmationDecision -> {
                confirmationWaiters.remove(event.proposalId)?.complete(event.approved)
                DodoStateBus.setPendingConfirmation(null)
            }
            is UserCommandEvent.SubmitPrompt -> handleUserPrompt(event.text, event.fromVoice)
        }
    }

    private fun handleUserPrompt(rawText: String, fromVoice: Boolean) {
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
                speakIfEnabled("Okay, holding on.")
                DodoStateBus.updateActiveTurnStatus("Paused by user")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused")
            }
            is InterruptionIntent.Resume -> {
                inputGuard.resumeByUser()
                speakIfEnabled("Got it, continuing.")
                DodoStateBus.updateActiveTurnStatus("Continuing…")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Continuing…")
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
                val cp = activeCheckpoint
                val reply = if (cp != null) {
                    "Working on ${cp.currentGoal}. Continuing now."
                } else {
                    "I'm ready whenever you are."
                }
                speakIfEnabled(reply)
                DodoStateBus.updateActiveTurnStatus(reply)
            }
            is InterruptionIntent.RedirectSteering -> {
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
                    DodoStateBus.updateState { it.copy(currentGoal = updatedGoal, steeringRevision = rev) }
                    DodoStateBus.recordActiveTurnAction("Updated: ${intent.instruction}", succeeded = true)
                    speakIfEnabled("Got it—updated the plan and continuing.")
                } else {
                    if (fromVoice) DodoStateBus.beginConversationTurn(intent.instruction)
                    startNewTask(intent.instruction, fromVoice)
                }
            }
            is InterruptionIntent.NewTask -> {
                if (fromVoice) DodoStateBus.beginConversationTurn(intent.goal)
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
        DodoStateBus.finishActiveTurn("Stopped by you", isError = false)
        DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Stopped")
        speakIfEnabled(spokenReply)
        scheduleIdleMemoryEviction()
    }

    private suspend fun runCoreLoop(initialCheckpoint: TaskCheckpoint) {
        var checkpoint = initialCheckpoint
        var needsVisualInspection = false
        var consecutiveFailures = 0

        try {
            // If Gemma 4 / selected .litertlm model is still warming up, wait cleanly up to 20s
            var waitedMs = 0L
            while (DodoStateBus.state.value.isModelLoading && waitedMs < 20_000L) {
                if (inputGuard.isHardStopped()) return
                DodoStateBus.updateActiveTurnStatus("Loading on-device model…")
                DodoStateBus.pushLiveEvent(AgentPhase.PLANNING, "Loading on-device model…")
                delay(300L)
                waitedMs += 300L
            }

            for (step in checkpoint.stepIndex until MAX_STEPS) {
                if (inputGuard.isHardStopped()) return

                while (inputGuard.isVoiceBargeInActive() || inputGuard.isPausedByUser()) {
                    if (inputGuard.isHardStopped()) return
                    delay(120L)
                }

                activeCheckpoint?.let { latest ->
                    if (latest.steeringRevision > checkpoint.steeringRevision) {
                        checkpoint = latest
                        consecutiveFailures = 0
                    }
                }

                // 0. Thermal governor check
                val (thermalProfile, _) = governor.currentThermalProfile()
                if (thermalProfile == ThermalProfile.PAUSED) {
                    val paused = checkpoint.copy(status = "PAUSED_THERMAL", updatedAtMs = System.currentTimeMillis())
                    activeCheckpoint = paused
                    checkpointStore.enqueueSave(paused)
                    inferenceClient.unloadAllWeights()
                    DodoStateBus.finishActiveTurn("Paused to keep your phone cool", isError = true)
                    DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_THERMAL, "Paused — phone is warm", stepIndex = step)
                    speakIfEnabled("Your phone is getting warm, so I paused safely.")
                    return
                }

                // 1. OBSERVE — automatically attach screenshot when multimodal VLM (Gemma 4) is active inside an app!
                DodoStateBus.updateActiveTurnStatus("Looking at screen…")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Looking at screen…", stepIndex = step)
                inputGuard.consumePhysicalInterruption()
                inputGuard.consumeFreshObservationRequirement()

                val vlmActive = inferenceClient.isMultimodalVisionReady()
                val capturePixels = thermalProfile == ThermalProfile.FULL &&
                    (needsVisualInspection || (vlmActive && step > 0))

                val obs = perception.captureObservation(
                    includeScreenshot = capturePixels,
                    maxVisualTiles = if (thermalProfile == ThermalProfile.FULL) 128 else 64,
                )

                if (obs.isSecureOrBlocked) {
                    DodoStateBus.finishActiveTurn("Protected screen (${obs.blockReason}) — please handle manually", isError = false)
                    DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Protected screen", stepIndex = step)
                    speakIfEnabled("This screen is protected. Please complete this step yourself.")
                    return
                }

                // 2. PLAN
                DodoStateBus.updateActiveTurnStatus("Planning next step…")
                DodoStateBus.pushLiveEvent(AgentPhase.PLANNING, "Planning next step…", stepIndex = step)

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
                    DodoStateBus.finishActiveTurn(proposal.humanReadableSummary, isError = false)
                    DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, proposal.humanReadableSummary, stepIndex = step)
                    speakIfEnabled(proposal.spokenUpdate ?: "Done.")
                    return
                }

                if (proposal.kind == ActionKind.REQUEST_INSPECTION) {
                    if (!needsVisualInspection && thermalProfile == ThermalProfile.FULL) {
                        needsVisualInspection = true
                        continue
                    } else {
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.finishActiveTurn("Finished available steps", isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Finished", stepIndex = step)
                        return
                    }
                }

                // 3. SAFETY & FRESHNESS GATE
                val verdict = SafetyPolicyGate.evaluate(proposal, obs)
                if (!verdict.allowed) {
                    DodoStateBus.updateState { it.copy(activeTaskId = null) }
                    DodoStateBus.finishActiveTurn("Blocked: ${verdict.reason}", isError = true)
                    DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Blocked", stepIndex = step)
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
                if (!isFresh) continue

                val enforceConfirm = preferences?.settings?.value?.confirmSensitiveActions != false
                if (verdict.requiresUserConfirmation && enforceConfirm) {
                    val approved = awaitUserConfirmation(proposal, obs, verdict.reason, step)
                    if (!approved) {
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.finishActiveTurn("Cancelled: ${proposal.humanReadableSummary}", isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Cancelled", stepIndex = step)
                        speakIfEnabled("Okay, I won't do that.")
                        return
                    }
                    if (strictElementCheck && !inputGuard.isProposalCurrent(obs.displayGeneration, obs.steeringRevision)) {
                        continue
                    }
                }

                // 4. ACT
                DodoStateBus.recordActiveTurnAction(proposal.humanReadableSummary, succeeded = null)
                DodoStateBus.updateActiveTurnStatus(proposal.humanReadableSummary)
                DodoStateBus.pushLiveEvent(
                    phase = AgentPhase.ACTING,
                    message = proposal.humanReadableSummary,
                    stepIndex = step,
                    highlightBounds = proposal.targetBounds,
                    highlightLabel = proposal.humanReadableSummary,
                )
                proposal.spokenUpdate?.let { speakIfEnabled(it, flushPrevious = false) }
                checkpointStore.enqueuePendingAction(checkpoint.taskId, proposal.proposalId, proposal.humanReadableSummary)

                val exec = service.executeProposal(proposal, obs)
                if (exec.interruptedByUser) continue
                if (exec.succeeded) {
                    checkpointStore.enqueueMarkPendingApplied(proposal.proposalId)
                }

                // 5. VERIFY (give launched apps time to actually appear & render feeds/stories!)
                DodoStateBus.updateState { it.copy(activeHighlightBounds = null, activeHighlightLabel = null) }
                if (proposal.kind == ActionKind.OPEN_APP && exec.succeeded) {
                    DodoStateBus.updateActiveTurnStatus("Waiting for app to load…")
                    waitForAppLaunchSettle(previousPackage = obs.packageName)
                } else {
                    delay(if (thermalProfile == ThermalProfile.DUTY_CYCLED) 850L else 550L)
                }

                val postObs = perception.captureObservation(includeScreenshot = false)
                val verified = verifyTransition(proposal, before = obs, after = postObs, execSucceeded = exec.succeeded)

                if (verified) {
                    needsVisualInspection = false
                    consecutiveFailures = 0
                    val doneLabel = exec.detail.takeIf { it.isNotBlank() } ?: proposal.humanReadableSummary
                    DodoStateBus.recordActiveTurnAction(doneLabel, succeeded = true)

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
                        DodoStateBus.finishActiveTurn(doneLabel, isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, doneLabel, stepIndex = step + 1)
                        return
                    }
                } else {
                    // Record FAILED attempt in history so Gemma 4 / planner immediately adapts instead of repeating!
                    consecutiveFailures++
                    val failDetail = exec.detail.ifBlank { "no visible change" }
                    DodoStateBus.recordActiveTurnAction("${proposal.humanReadableSummary} ($failDetail)", succeeded = false)

                    val updatedWithFailure = checkpoint.copy(
                        recentSteps = checkpoint.recentSteps + StepRecord(
                            stepIndex = step + 1,
                            actionSummary = "${proposal.humanReadableSummary} [FAILED: $failDetail — try TAP/TAP_PCT on screen instead]",
                            verified = false,
                        ),
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    checkpoint = updatedWithFailure
                    activeCheckpoint = updatedWithFailure

                    if (consecutiveFailures > MAX_RETRIES_PER_STEP) {
                        activeCheckpoint = null
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        val errMsg = "Couldn't finish: $failDetail"
                        DodoStateBus.finishActiveTurn(errMsg, isError = true)
                        DodoStateBus.pushLiveEvent(AgentPhase.ERROR, errMsg, stepIndex = step)
                        speakIfEnabled("I couldn't complete that step. Could you guide me?")
                        return
                    }
                    needsVisualInspection = true
                }
            }

            activeCheckpoint = null
            DodoStateBus.updateState { it.copy(activeTaskId = null) }
            DodoStateBus.finishActiveTurn("Reached step limit", isError = false)
            DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Reached step limit")
            speakIfEnabled("I reached my step limit. Let me know if you want me to keep going.")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            activeCheckpoint = null
            DodoStateBus.updateState { it.copy(activeTaskId = null) }
            val msg = "Paused safely: ${t.localizedMessage ?: t.javaClass.simpleName}"
            DodoStateBus.finishActiveTurn(msg, isError = true)
            DodoStateBus.pushLiveEvent(AgentPhase.ERROR, msg)
        } finally {
            inferenceClient.clearNonPinnedKvCache()
            inferenceClient.unloadVisionEncoder()
            voiceController.armContinuousBargeIn(false)
            DodoStateBus.updateState { it.copy(activeHighlightBounds = null, activeHighlightLabel = null) }
            scheduleIdleMemoryEviction()
        }
    }

    /**
     * Waits for the newly launched target app to become foreground and finish its initial render
     * (crucial for heavy social/media apps like Facebook, Instagram, and YouTube).
     */
    private suspend fun waitForAppLaunchSettle(previousPackage: String) {
        var elapsed = 0L
        while (elapsed < 1600L) {
            delay(200L)
            elapsed += 200L
            val curPkg = runCatching { service.rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
            if (curPkg.isNotBlank() && curPkg != previousPackage && curPkg != service.packageName) {
                break
            }
        }
        // Extra settle window so stories/feeds render their UI nodes and pixels
        delay(1000L)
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
        DodoStateBus.updateActiveTurnStatus("Waiting for your confirmation: ${proposal.humanReadableSummary}")
        DodoStateBus.pushLiveEvent(
            phase = AgentPhase.AWAITING_CONFIRMATION,
            message = "Confirm: ${proposal.humanReadableSummary}?",
            stepIndex = stepIndex,
            highlightBounds = proposal.targetBounds,
            highlightLabel = "Confirm: ${proposal.humanReadableSummary}",
        )
        speakIfEnabled("Before I ${proposal.humanReadableSummary}, should I go ahead? Say yes or tap approve.")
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
