package com.dodo.agent.core

import com.dodo.agent.accessibility.DodoAccessibilityService
import com.dodo.agent.accessibility.ScreenPerceptionEngine
import com.dodo.agent.inference.InferenceServiceClient
import com.dodo.agent.inference.ThermalMemoryGovernor
import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.PendingClarification
import com.dodo.agent.model.PendingConfirmation
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.StepRecord
import com.dodo.agent.model.TaskCheckpoint
import com.dodo.agent.model.ThermalProfile
import com.dodo.agent.model.UiRect
import com.dodo.agent.safety.SafetyPolicyGate
import com.dodo.agent.storage.DodoMemoryStore
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.storage.TaskCheckpointStore
import com.dodo.agent.voice.DodoEarcons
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
 * Core Observe -> Reflex -> Plan -> Safety/Confirm -> Act -> Verify autonomous task loop for Dodo:
 *  - v0.1.5: Set-of-Mark vision tags, Android Intent shortcuts, Obstacle reflexes, close-up INSPECT crops
 *  - v0.1.6: Sub-goal decomposition, Screen-diff stuck recovery, interactive ASK_USER, clipboard context
 *  - v0.1.7: On-device learned playbooks, personal alias memory, quiet pro voice + subtle earcons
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
    private val memoryStore: DodoMemoryStore? = null,
) {
    private var scope: CoroutineScope? = null
    private var activeTaskJob: Job? = null
    private var idleUnloadJob: Job? = null

    @Volatile
    private var activeCheckpoint: TaskCheckpoint? = null

    private val confirmationWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val clarificationWaiters = ConcurrentHashMap<String, CompletableDeferred<String>>()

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
                speakIfEnabled("Paused.")
                DodoStateBus.updateActiveTurnStatus("Paused — say \"continue\" or tap Resume")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused")
            }
            is UserCommandEvent.RequestResume -> {
                inputGuard.resumeByUser()
                speakIfEnabled("Continuing.")
                DodoStateBus.updateActiveTurnStatus("Continuing…")
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Continuing…")
            }
            is UserCommandEvent.ConfirmationDecision -> {
                confirmationWaiters.remove(event.proposalId)?.complete(event.approved)
                DodoStateBus.setPendingConfirmation(null)
            }
            is UserCommandEvent.ClarificationAnswer -> {
                clarificationWaiters.remove(event.clarificationId)?.complete(event.answer)
                DodoStateBus.setPendingClarification(null)
            }
            is UserCommandEvent.SubmitPrompt -> handleUserPrompt(event.text, event.fromVoice)
        }
    }

    private fun handleUserPrompt(rawText: String, fromVoice: Boolean) {
        val currentState = DodoStateBus.state.value

        // If Dodo is waiting for the user's answer to an ASK_USER clarification, route directly!
        currentState.pendingClarification?.let { pending ->
            val stopCheck = InterruptionIntentClassifier.classify(rawText, isTaskActive = true, isAwaitingConfirmation = false)
            if (stopCheck is InterruptionIntent.HardStop) {
                stopActiveTask(spokenReply = "Stopped.")
            } else {
                clarificationWaiters.remove(pending.clarificationId)?.complete(rawText.trim())
                DodoStateBus.setPendingClarification(null)
            }
            return
        }

        val intent = InterruptionIntentClassifier.classify(
            rawUtterance = rawText,
            isTaskActive = activeTaskJob?.isActive == true,
            isAwaitingConfirmation = currentState.pendingConfirmation != null,
        )

        when (intent) {
            is InterruptionIntent.HardStop -> stopActiveTask(spokenReply = "Stopped.")
            is InterruptionIntent.Pause -> {
                inputGuard.pauseByUser()
                speakIfEnabled("Paused.")
                DodoStateBus.updateActiveTurnStatus("Paused by user")
                DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Paused")
            }
            is InterruptionIntent.Resume -> {
                inputGuard.resumeByUser()
                speakIfEnabled("Continuing.")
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
                    "Ready whenever you are."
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
                        subGoals = existing.subGoals + intent.instruction,
                        steeringRevision = rev,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    activeCheckpoint = updated
                    checkpointStore.enqueueSave(updated)
                    DodoStateBus.updateState { it.copy(currentGoal = updatedGoal, steeringRevision = rev) }
                    DodoStateBus.recordActiveTurnAction("Updated: ${intent.instruction}", succeeded = true)
                    speakIfEnabled("Got it, adjusting.")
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

    private fun startNewTask(rawGoal: String, fromVoice: Boolean) {
        idleUnloadJob?.cancel()
        activeTaskJob?.cancel()
        confirmationWaiters.values.forEach { it.complete(false) }
        confirmationWaiters.clear()
        clarificationWaiters.values.forEach { it.complete("") }
        clarificationWaiters.clear()
        DodoStateBus.setPendingConfirmation(null)
        DodoStateBus.setPendingClarification(null)

        // Check natural personal memory teaching: e.g. "remember that my home is 123 George St"
        DodoMemoryStore.parseRememberCommand(rawGoal)?.let { (key, value) ->
            memoryStore?.putAlias(key, value)
            val reply = "Saved \"$key\" → \"$value\" on-device."
            DodoStateBus.recordActiveTurnAction("Remembered $key = $value", succeeded = true)
            DodoStateBus.finishActiveTurn(reply, isError = false)
            DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, reply)
            DodoEarcons.playTaskDone()
            speakIfEnabled("Got it. I'll remember $key is $value.")
            return
        }

        // Expand personal aliases (e.g. "navigate to home" -> "navigate to 123 George St")
        val aliases = memoryStore?.currentAliases().orEmpty()
        val resolvedGoal = AndroidIntentRouter.applyAliases(rawGoal.trim(), aliases)
        val subGoals = SubGoalPlanner.decompose(resolvedGoal)

        inputGuard.resetForNewTask()
        val taskId = UUID.randomUUID().toString()
        val rev = inputGuard.currentSteeringRevision()
        val checkpoint = TaskCheckpoint(
            taskId = taskId,
            originalGoal = rawGoal,
            currentGoal = resolvedGoal,
            stepIndex = 0,
            steeringRevision = rev,
            status = "RUNNING",
            lastProposalId = null,
            recentSteps = emptyList(),
            subGoals = subGoals,
            currentSubGoalIndex = 0,
        )
        activeCheckpoint = checkpoint
        checkpointStore.enqueueSave(checkpoint)

        DodoStateBus.updateState {
            it.copy(
                activeTaskId = taskId,
                currentGoal = resolvedGoal,
                stepIndex = 0,
                steeringRevision = rev,
            )
        }

        if (fromVoice && preferences?.settings?.value?.continuousBargeInEnabled != false) {
            voiceController.armContinuousBargeIn(true)
        }

        activeTaskJob = scope?.launch {
            runCoreLoop(checkpoint, aliases)
        }
    }

    private fun stopActiveTask(spokenReply: String) {
        inputGuard.triggerHardStop()
        voiceController.stopSpeakingImmediately()
        voiceController.armContinuousBargeIn(false)
        service.cancelActiveGestures()

        confirmationWaiters.values.forEach { it.complete(false) }
        confirmationWaiters.clear()
        clarificationWaiters.values.forEach { it.complete("") }
        clarificationWaiters.clear()
        DodoStateBus.setPendingConfirmation(null)
        DodoStateBus.setPendingClarification(null)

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

    private suspend fun runCoreLoop(
        initialCheckpoint: TaskCheckpoint,
        aliases: Map<String, String>,
    ) {
        var checkpoint = initialCheckpoint
        var needsVisualInspection = false
        var pendingInspectCrop: UiRect? = null
        var consecutiveFailures = 0
        var stuckCount = 0
        var lastActionSummary = ""
        var lastActivePackage = ""
        val playbookHint = memoryStore?.findBestPlaybookHint(checkpoint.currentGoal)

        try {
            // 0A. Instant Power-User Android Intent Shortcut (<100 ms, zero model latency!)
            val intentShortcut = AndroidIntentRouter.resolveDirectShortcut(checkpoint.currentGoal, aliases)
            if (intentShortcut != null) {
                val prevPkg = runCatching { service.rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
                if (AndroidIntentRouter.launchShortcut(service, intentShortcut)) {
                    DodoStateBus.recordActiveTurnAction(intentShortcut.summary, succeeded = true)
                    if (intentShortcut.completesWholeTask) {
                        activeCheckpoint = null
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.finishActiveTurn(intentShortcut.summary, isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, intentShortcut.summary, stepIndex = 1)
                        DodoEarcons.playTaskDone()
                        speakIfEnabled(intentShortcut.spokenReply)
                        return
                    } else {
                        // Multi-step goal started via Intent (e.g. "search youtube for lofi and play first video")
                        DodoStateBus.updateActiveTurnStatus("Waiting for app to load…")
                        waitForAppLaunchSettle(previousPackage = prevPkg)
                        checkpoint = checkpoint.copy(
                            stepIndex = 1,
                            currentSubGoalIndex = (checkpoint.currentSubGoalIndex + 1).coerceAtMost((checkpoint.subGoals.size - 1).coerceAtLeast(0)),
                            recentSteps = listOf(StepRecord(1, intentShortcut.summary, verified = true)),
                        )
                        activeCheckpoint = checkpoint
                    }
                }
            }

            // 0B. If Gemma 4 / selected .litertlm model is still warming up, wait cleanly up to 20s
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
                        stuckCount = 0
                    }
                }

                // 0C. Thermal governor check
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

                // 1. OBSERVE — attach Set-of-Mark annotated screenshot (or close-up crop!) when multimodal VLM is ready
                DodoStateBus.updateActiveTurnStatus(
                    if (pendingInspectCrop != null) "Zooming in on screen…" else "Looking at screen…",
                )
                DodoStateBus.pushLiveEvent(AgentPhase.OBSERVING, "Looking at screen…", stepIndex = step)
                inputGuard.consumePhysicalInterruption()
                inputGuard.consumeFreshObservationRequirement()

                val vlmActive = inferenceClient.isMultimodalVisionReady()
                val capturePixels = thermalProfile == ThermalProfile.FULL &&
                    (needsVisualInspection || pendingInspectCrop != null || (vlmActive && (step > 0 || isCurrentScreenContextGoal(checkpoint.currentGoal))))

                val cropToUse = pendingInspectCrop
                pendingInspectCrop = null

                val obs = perception.captureObservation(
                    includeScreenshot = capturePixels,
                    maxVisualTiles = if (thermalProfile == ThermalProfile.FULL) 128 else 64,
                    inspectCropRect = cropToUse,
                    annotateSetOfMark = true,
                )
                if (obs.packageName.isNotBlank() && obs.packageName != service.packageName) {
                    lastActivePackage = obs.packageName
                }

                if (obs.isSecureOrBlocked) {
                    DodoStateBus.finishActiveTurn("Protected screen (${obs.blockReason}) — please handle manually", isError = false)
                    DodoStateBus.pushLiveEvent(AgentPhase.PAUSED_USER, "Protected screen", stepIndex = step)
                    DodoEarcons.playNeedsAttention()
                    speakIfEnabled("This screen is protected. Please complete this step yourself.")
                    return
                }

                // 1B. Obstacle Reflex Layer — auto-dismiss harmless popups/ads/cookies in <5 ms
                val autoDismiss = preferences?.settings?.value?.autoDismissPopups != false
                val reflexProposal = if (autoDismiss && step > 0) {
                    ObstacleReflexEngine.detectSafeObstacleDismissal(obs, checkpoint.currentGoal)
                } else {
                    null
                }

                // 2. PLAN
                val proposal = if (reflexProposal != null) {
                    reflexProposal
                } else {
                    DodoStateBus.updateActiveTurnStatus("Planning next step…")
                    DodoStateBus.pushLiveEvent(AgentPhase.PLANNING, "Planning next step…", stepIndex = step)

                    val richContextHistory = buildRichPlanningHistory(
                        checkpoint = checkpoint,
                        playbookHint = playbookHint,
                        stuckCount = stuckCount,
                        lastActionSummary = lastActionSummary,
                    )

                    inferenceClient.tryFastLocalRoute(checkpoint.currentGoal, obs, step)
                        ?: inferenceClient.inferAction(
                            goal = checkpoint.currentGoal,
                            compactHistory = richContextHistory,
                            obs = obs,
                            thermalProfile = thermalProfile,
                        )
                }

                if (inputGuard.isHardStopped()) return

                // Handle FINISH
                if (proposal.kind == ActionKind.FINISH) {
                    val done = checkpoint.copy(
                        stepIndex = step,
                        status = "COMPLETED",
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    activeCheckpoint = null
                    checkpointStore.enqueueSave(done)
                    recordPlaybookIfMultiStep(done, lastActivePackage)
                    DodoStateBus.updateState { it.copy(activeTaskId = null) }
                    DodoStateBus.finishActiveTurn(proposal.humanReadableSummary, isError = false)
                    DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, proposal.humanReadableSummary, stepIndex = step)
                    DodoEarcons.playTaskDone()
                    speakIfEnabled(proposal.spokenUpdate ?: "Done.")
                    return
                }

                // Handle Skydive-style Close-Up INSPECT crop
                if (proposal.kind == ActionKind.REQUEST_INSPECTION) {
                    if (thermalProfile == ThermalProfile.FULL && (!needsVisualInspection || proposal.inspectCropBounds != null)) {
                        needsVisualInspection = true
                        pendingInspectCrop = proposal.inspectCropBounds
                        DodoStateBus.recordActiveTurnAction(proposal.humanReadableSummary, succeeded = true)
                        continue
                    } else {
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.finishActiveTurn("Finished available steps", isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Finished", stepIndex = step)
                        return
                    }
                }

                // Handle interactive ASK_USER clarification
                if (proposal.kind == ActionKind.ASK_USER) {
                    val question = proposal.questionForUser?.takeIf { it.isNotBlank() }
                        ?: "Which option would you like me to choose?"
                    val answer = awaitUserClarification(question, step)
                    if (answer.isBlank() || inputGuard.isHardStopped()) return
                    DodoStateBus.recordActiveTurnAction("You answered: \"$answer\"", succeeded = true)
                    checkpoint = checkpoint.copy(
                        userClarifications = checkpoint.userClarifications + "Q: $question -> A: $answer",
                        updatedAtMs = System.currentTimeMillis(),
                    )
                    activeCheckpoint = checkpoint
                    stuckCount = 0
                    continue
                }

                // 3. SAFETY & FRESHNESS GATE
                val verdict = SafetyPolicyGate.evaluate(proposal, obs)
                if (!verdict.allowed) {
                    DodoStateBus.updateState { it.copy(activeTaskId = null) }
                    DodoStateBus.finishActiveTurn("Blocked: ${verdict.reason}", isError = true)
                    DodoStateBus.pushLiveEvent(AgentPhase.STOPPED, "Blocked", stepIndex = step)
                    DodoEarcons.playNeedsAttention()
                    speakIfEnabled("I stopped because ${verdict.reason}.")
                    return
                }

                val strictElementCheck = proposal.kind in setOf(
                    ActionKind.TAP,
                    ActionKind.LONG_PRESS,
                    ActionKind.TYPE,
                    ActionKind.TYPE_AND_SUBMIT,
                    ActionKind.COPY_NODE,
                    ActionKind.PASTE_INTO_NODE,
                )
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
                        speakIfEnabled("Okay, cancelled.")
                        return
                    }
                    if (strictElementCheck && !inputGuard.isProposalCurrent(obs.displayGeneration, obs.steeringRevision)) {
                        continue
                    }
                }

                // 4. ACT (quiet execution — no chatty narration on every routine tap)
                val beforeFp = ScreenDiffVerifier.fingerprint(obs)
                DodoStateBus.recordActiveTurnAction(proposal.humanReadableSummary, succeeded = null)
                DodoStateBus.updateActiveTurnStatus(proposal.humanReadableSummary)
                DodoStateBus.pushLiveEvent(
                    phase = AgentPhase.ACTING,
                    message = proposal.humanReadableSummary,
                    stepIndex = step,
                    highlightBounds = proposal.targetBounds,
                    highlightLabel = proposal.humanReadableSummary,
                )
                checkpointStore.enqueuePendingAction(checkpoint.taskId, proposal.proposalId, proposal.humanReadableSummary)

                val exec = service.executeProposal(proposal, obs)
                if (exec.interruptedByUser) continue
                if (exec.succeeded) {
                    checkpointStore.enqueueMarkPendingApplied(proposal.proposalId)
                }

                // 5. VERIFY with structural before/after screen-diff
                DodoStateBus.updateState { it.copy(activeHighlightBounds = null, activeHighlightLabel = null) }
                if (proposal.kind == ActionKind.OPEN_APP && exec.succeeded) {
                    DodoStateBus.updateActiveTurnStatus("Waiting for app to load…")
                    waitForAppLaunchSettle(previousPackage = obs.packageName)
                } else {
                    delay(if (thermalProfile == ThermalProfile.DUTY_CYCLED) 850L else 550L)
                }

                val postObs = perception.captureObservation(includeScreenshot = false)
                val afterFp = ScreenDiffVerifier.fingerprint(postObs)
                val screenChanged = ScreenDiffVerifier.didScreenChange(beforeFp, afterFp)
                val verified = verifyTransition(proposal, before = obs, after = postObs, execSucceeded = exec.succeeded, screenChanged = screenChanged)

                lastActionSummary = proposal.humanReadableSummary

                if (verified) {
                    needsVisualInspection = false
                    consecutiveFailures = 0
                    stuckCount = 0
                    val doneLabel = exec.detail.takeIf { it.isNotBlank() } ?: proposal.humanReadableSummary
                    DodoStateBus.recordActiveTurnAction(doneLabel, succeeded = true)

                    val nextSubGoalIdx = if (reflexProposal == null && checkpoint.subGoals.size > 1) {
                        (checkpoint.currentSubGoalIndex + 1).coerceAtMost(checkpoint.subGoals.size - 1)
                    } else {
                        checkpoint.currentSubGoalIndex
                    }

                    val updated = checkpoint.copy(
                        stepIndex = step + 1,
                        lastProposalId = proposal.proposalId,
                        currentSubGoalIndex = nextSubGoalIdx,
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

                    val isMultiStepGoal = checkpoint.subGoals.size > 1
                    val isSingleStepAction = !isMultiStepGoal && (
                        proposal.kind in setOf(
                            ActionKind.BACK,
                            ActionKind.HOME,
                            ActionKind.RECENTS,
                            ActionKind.OPEN_NOTIFICATIONS,
                            ActionKind.OPEN_QUICK_SETTINGS,
                            ActionKind.HIDE_KEYBOARD,
                            ActionKind.SWIPE,
                        ) || (step == 0 && proposal.kind == ActionKind.OPEN_APP)
                        )
                    if (isSingleStepAction) {
                        activeCheckpoint = null
                        DodoStateBus.updateState { it.copy(activeTaskId = null) }
                        DodoStateBus.finishActiveTurn(doneLabel, isError = false)
                        DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, doneLabel, stepIndex = step + 1)
                        DodoEarcons.playTaskDone()
                        return
                    }
                } else {
                    consecutiveFailures++
                    if (exec.succeeded && !screenChanged) {
                        stuckCount++
                    }
                    val failTag = if (exec.succeeded && !screenChanged) "NO_EFFECT" else "FAILED"
                    val failDetail = if (exec.succeeded && !screenChanged) {
                        "no screen change"
                    } else {
                        exec.detail.ifBlank { "could not complete" }
                    }
                    DodoStateBus.recordActiveTurnAction("${proposal.humanReadableSummary} ($failDetail)", succeeded = false)

                    val updatedWithFailure = checkpoint.copy(
                        recentSteps = checkpoint.recentSteps + StepRecord(
                            stepIndex = step + 1,
                            actionSummary = "${proposal.humanReadableSummary} [$failTag: $failDetail]",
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
                        DodoEarcons.playNeedsAttention()
                        speakIfEnabled("I got stuck on that step. Could you help me out?")
                        return
                    }
                    needsVisualInspection = true
                }
            }

            activeCheckpoint = null
            DodoStateBus.updateState { it.copy(activeTaskId = null) }
            DodoStateBus.finishActiveTurn("Reached step limit", isError = false)
            DodoStateBus.pushLiveEvent(AgentPhase.COMPLETED, "Reached step limit")
            DodoEarcons.playTaskDone()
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
            DodoStateBus.setPendingClarification(null)
            DodoStateBus.updateState { it.copy(activeHighlightBounds = null, activeHighlightLabel = null) }
            scheduleIdleMemoryEviction()
        }
    }

    private fun buildRichPlanningHistory(
        checkpoint: TaskCheckpoint,
        playbookHint: String?,
        stuckCount: Int,
        lastActionSummary: String,
    ): String = buildString {
        val subGoalBlock = SubGoalPlanner.formatForPrompt(checkpoint.subGoals, checkpoint.currentSubGoalIndex)
        if (subGoalBlock.isNotBlank()) {
            appendLine(subGoalBlock)
        }
        if (!playbookHint.isNullOrBlank()) {
            appendLine(playbookHint)
        }
        if (checkpoint.userClarifications.isNotEmpty()) {
            appendLine("USER_ANSWERS:")
            checkpoint.userClarifications.takeLast(3).forEach { appendLine("  $it") }
        }
        val goalLower = checkpoint.currentGoal.lowercase()
        if (goalLower.contains("paste") || goalLower.contains("copy") || goalLower.contains("clipboard") || goalLower.contains("send")) {
            service.readClipboardPreview()?.let { clip ->
                appendLine("CLIPBOARD_PREVIEW: \"$clip\"")
            }
        }
        val recoveryHint = ScreenDiffVerifier.buildRecoveryHint(stuckCount, lastActionSummary)
        if (recoveryHint.isNotBlank()) {
            appendLine(recoveryHint)
        }
        append(checkpoint.toCompactHistory())
    }.trim()

    private fun recordPlaybookIfMultiStep(done: TaskCheckpoint, targetPackage: String) {
        val verifiedSummaries = done.recentSteps.filter { it.verified }.map { it.actionSummary }
        if (verifiedSummaries.size >= 2) {
            memoryStore?.recordSuccessfulPlaybook(
                goal = done.originalGoal,
                targetPackage = targetPackage,
                verifiedSteps = verifiedSummaries,
            )
        }
    }

    private fun isCurrentScreenContextGoal(goal: String): Boolean {
        val lower = goal.lowercase()
        return lower.contains("this screen") ||
            lower.contains("this page") ||
            lower.contains("summarize") ||
            lower.contains("read this") ||
            lower.contains("what's on") ||
            lower.contains("reply ") ||
            lower.contains("save this")
    }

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
        delay(1000L)
    }

    private suspend fun awaitUserClarification(question: String, stepIndex: Int): String {
        val pending = PendingClarification(question = question)
        val deferred = CompletableDeferred<String>()
        clarificationWaiters[pending.clarificationId] = deferred

        DodoStateBus.setPendingClarification(pending)
        DodoStateBus.recordActiveTurnAction("Asked: $question", succeeded = null)
        DodoStateBus.updateActiveTurnStatus("Waiting for your answer: $question")
        DodoStateBus.pushLiveEvent(
            phase = AgentPhase.AWAITING_USER_ANSWER,
            message = question,
            stepIndex = stepIndex,
        )
        DodoEarcons.playNeedsAttention()
        speakIfEnabled(question)
        voiceController.armContinuousBargeIn(true)

        return try {
            deferred.await()
        } finally {
            clarificationWaiters.remove(pending.clarificationId)
            DodoStateBus.setPendingClarification(null)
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
        DodoStateBus.updateActiveTurnStatus("Confirm: ${proposal.humanReadableSummary}?")
        DodoStateBus.pushLiveEvent(
            phase = AgentPhase.AWAITING_CONFIRMATION,
            message = "Confirm: ${proposal.humanReadableSummary}?",
            stepIndex = stepIndex,
            highlightBounds = proposal.targetBounds,
            highlightLabel = "Confirm: ${proposal.humanReadableSummary}",
        )
        DodoEarcons.playNeedsAttention()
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
        screenChanged: Boolean,
    ): Boolean {
        if (!execSucceeded) return false
        if (proposal.kind in setOf(
                ActionKind.WAIT,
                ActionKind.COPY_NODE,
                ActionKind.OPEN_NOTIFICATIONS,
                ActionKind.OPEN_QUICK_SETTINGS,
                ActionKind.HIDE_KEYBOARD,
            )
        ) {
            return true
        }
        if (proposal.kind == ActionKind.OPEN_APP) return true
        if ((proposal.kind == ActionKind.TYPE || proposal.kind == ActionKind.TYPE_AND_SUBMIT) && !proposal.textToType.isNullOrEmpty()) {
            val fieldText = after.focusedFieldText.orEmpty()
            if (fieldText.contains(proposal.textToType.take(12), ignoreCase = true)) return true
        }
        return screenChanged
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
