package com.dodo.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.dodo.agent.core.DodoAgentOrchestrator
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.InputGuard
import com.dodo.agent.core.UserCommandEvent
import com.dodo.agent.inference.InferenceServiceClient
import com.dodo.agent.inference.ThermalMemoryGovernor
import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.SwipeDirection
import com.dodo.agent.overlay.DodoOverlayController
import com.dodo.agent.storage.TaskCheckpointStore
import com.dodo.agent.voice.NaturalVoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

data class ActionExecResult(
    val succeeded: Boolean,
    val interruptedByUser: Boolean = false,
    val partialTypedChars: Int = 0,
    val detail: String = "",
)

/**
 * Core Android AccessibilityService for Dodo.
 *
 * Responsibilities:
 *  - Hybrid screen perception (`ScreenPerceptionEngine`)
 *  - Node-first action dispatch + gesture fallback (`dispatchGesture`)
 *  - Live visual highlight overlay + floating bottom prompt bar (`DodoOverlayController`)
 *  - Coordinated orchestration with isolated `:inference` service and natural voice controller
 */
class DodoAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val inputGuard = InputGuard()
    private lateinit var perception: ScreenPerceptionEngine
    private lateinit var checkpointStore: TaskCheckpointStore
    private lateinit var governor: ThermalMemoryGovernor
    private lateinit var inferenceClient: InferenceServiceClient
    private lateinit var voiceController: NaturalVoiceController
    private lateinit var overlayController: DodoOverlayController
    private lateinit var orchestrator: DodoAgentOrchestrator

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance.set(this)
        DodoStateBus.setAccessibilityEnabled(true)

        val appPrefs = (application as? com.dodo.agent.DodoApplication)?.preferences
        perception = ScreenPerceptionEngine(this, inputGuard)
        checkpointStore = TaskCheckpointStore(this)
        governor = ThermalMemoryGovernor(this)
        inferenceClient = InferenceServiceClient(this, governor, appPrefs)
        voiceController = NaturalVoiceController(this, inputGuard)
        overlayController = DodoOverlayController(this)
        orchestrator = DodoAgentOrchestrator(
            service = this,
            perception = perception,
            inputGuard = inputGuard,
            governor = governor,
            inferenceClient = inferenceClient,
            voiceController = voiceController,
            checkpointStore = checkpointStore,
            preferences = appPrefs,
        )

        inferenceClient.bind()
        governor.startMonitoring(inferenceClient)
        overlayController.attach(serviceScope)
        orchestrator.startListeningForCommands(serviceScope)

        if (appPrefs != null) {
            serviceScope.launch {
                appPrefs.settings.collect {
                    inferenceClient.reloadSelectedModel()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (!inputGuard.isAgentActing()) {
                    inputGuard.bumpDisplayGeneration()
                }
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                inputGuard.onPhysicalUserTouch()
            }
        }
    }

    override fun onInterrupt() {
        inputGuard.triggerHardStop()
        voiceController.stopSpeakingImmediately()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        inputGuard.bumpDisplayGeneration()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::governor.isInitialized && ::inferenceClient.isInitialized) {
            governor.onTrimMemory(level, inferenceClient)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activeInstance.compareAndSet(this, null)
        DodoStateBus.setAccessibilityEnabled(false)
        if (::overlayController.isInitialized) overlayController.detach()
        if (::voiceController.isInitialized) voiceController.release()
        if (::governor.isInitialized) governor.stopMonitoring()
        if (::inferenceClient.isInitialized) inferenceClient.unbind()
        serviceScope.cancel()
    }

    suspend fun captureScreen(includeScreenshot: Boolean, maxTiles: Int): ScreenObservation =
        perception.captureObservation(includeScreenshot, maxTiles)

    fun cancelActiveGestures() {
        // Android cancels active gestures automatically when a new zero-duration gesture or stop occurs;
        // InputGuard also prevents further dispatch immediately.
    }

    suspend fun executeProposal(proposal: ActionProposal, obs: ScreenObservation): ActionExecResult {
        if (!inputGuard.beginAgentAction(obs.displayGeneration, obs.steeringRevision)) {
            return ActionExecResult(succeeded = false, interruptedByUser = true, detail = "Stale or interrupted")
        }

        return try {
            when (proposal.kind) {
                ActionKind.BACK -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_BACK), detail = "Back")
                ActionKind.HOME -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_HOME), detail = "Home")
                ActionKind.RECENTS -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_RECENTS), detail = "Recents")
                ActionKind.OPEN_APP -> launchAppByNameOrPackage(proposal.packageName.orEmpty())
                ActionKind.TAP -> executeTap(proposal)
                ActionKind.LONG_PRESS -> executeLongPress(proposal)
                ActionKind.TYPE -> executeType(proposal)
                ActionKind.SWIPE -> executeSwipe(proposal.swipeDirection ?: SwipeDirection.UP)
                ActionKind.WAIT -> ActionExecResult(true, detail = "Waited")
                ActionKind.REQUEST_INSPECTION, ActionKind.FINISH -> ActionExecResult(true)
            }
        } finally {
            inputGuard.endAgentAction()
        }
    }

    fun launchAppByNameOrPackage(query: String): ActionExecResult {
        val pm = packageManager
        // Direct package match first
        pm.getLaunchIntentForPackage(query)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            return ActionExecResult(true, detail = "Launched $query")
        }

        // Friendly app-label match across installed launcher apps
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val target = query.trim().lowercase()
        val match = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label == target || label.contains(target) || info.activityInfo.packageName.lowercase().contains(target)
        } ?: return ActionExecResult(false, detail = "App '$query' not found")

        val pkg = match.activityInfo.packageName
        val launchIntent = pm.getLaunchIntentForPackage(pkg)
            ?: return ActionExecResult(false, detail = "No launch intent for $pkg")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
        return ActionExecResult(true, detail = "Opened ${match.loadLabel(pm)}")
    }

    private suspend fun executeTap(proposal: ActionProposal): ActionExecResult {
        val root = rootInActiveWindow
        try {
            if (proposal.targetNodeId != null) {
                val node = perception.findNodeForExecution(root, proposal.targetNodeId)
                if (node != null) {
                    try {
                        var clickable: AccessibilityNodeInfo? = node
                        while (clickable != null && !clickable.isClickable) {
                            clickable = clickable.parent
                        }
                        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return ActionExecResult(true, detail = "Clicked node #${proposal.targetNodeId}")
                        }
                    } finally {
                        node.recycle()
                    }
                }
            }
        } finally {
            root?.recycle()
        }

        val x = proposal.targetPointX ?: proposal.targetBounds?.centerX
            ?: return ActionExecResult(false, detail = "No tap target coordinates")
        val y = proposal.targetPointY ?: proposal.targetBounds?.centerY
            ?: return ActionExecResult(false, detail = "No tap target coordinates")
        val ok = dispatchTapGesture(x, y, durationMs = 65L)
        return ActionExecResult(ok, detail = "Tapped (${x.toInt()}, ${y.toInt()})")
    }

    private suspend fun executeLongPress(proposal: ActionProposal): ActionExecResult {
        val x = proposal.targetPointX ?: proposal.targetBounds?.centerX
            ?: return ActionExecResult(false, detail = "No long-press target")
        val y = proposal.targetPointY ?: proposal.targetBounds?.centerY
            ?: return ActionExecResult(false, detail = "No long-press target")
        val ok = dispatchTapGesture(x, y, durationMs = 650L)
        return ActionExecResult(ok, detail = "Long-pressed (${x.toInt()}, ${y.toInt()})")
    }

    private suspend fun executeType(proposal: ActionProposal): ActionExecResult {
        val text = proposal.textToType ?: return ActionExecResult(false, detail = "Empty text")
        val root = rootInActiveWindow ?: return ActionExecResult(false, detail = "No active window")
        try {
            val target = proposal.targetNodeId?.let { perception.findNodeForExecution(root, it) }
                ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return ActionExecResult(false, detail = "No editable field found")

            try {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                return ActionExecResult(
                    succeeded = ok,
                    partialTypedChars = if (ok) text.length else 0,
                    detail = if (ok) "Typed ${text.length} chars" else "ACTION_SET_TEXT rejected",
                )
            } finally {
                target.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private suspend fun executeSwipe(direction: SwipeDirection): ActionExecResult {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        val dx = dm.widthPixels * 0.35f
        val dy = dm.heightPixels * 0.30f

        val (startX, startY, endX, endY) = when (direction) {
            SwipeDirection.UP -> listOf(cx, cy + dy, cx, cy - dy)
            SwipeDirection.DOWN -> listOf(cx, cy - dy, cx, cy + dy)
            SwipeDirection.LEFT -> listOf(cx + dx, cy, cx - dx, cy)
            SwipeDirection.RIGHT -> listOf(cx - dx, cy, cx + dx, cy)
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        val ok = dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
        return ActionExecResult(ok, detail = "Swiped $direction")
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!accepted && cont.isActive) cont.resume(false)
        }

    fun triggerVoiceToggle() {
        if (::voiceController.isInitialized) {
            voiceController.toggleActiveListening()
        }
    }

    companion object {
        private val activeInstance = AtomicReference<DodoAccessibilityService?>(null)

        fun getInstance(): DodoAccessibilityService? = activeInstance.get()

        fun submitPromptFromUi(text: String) {
            DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(text = text, fromVoice = false))
        }
    }
}
