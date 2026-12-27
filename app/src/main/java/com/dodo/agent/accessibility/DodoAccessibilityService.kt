package com.dodo.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Path
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.dodo.agent.DodoApplication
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

        val appPrefs = (application as? DodoApplication)?.preferences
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

        // Reload model ONLY when selectedModelId actually changes (on IO dispatcher — never block main thread!)
        if (appPrefs != null) {
            serviceScope.launch(Dispatchers.IO) {
                appPrefs.settings
                    .map { it.selectedModelId }
                    .distinctUntilChanged()
                    .collect {
                        inferenceClient.reloadSelectedModel()
                    }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()

        // Ignore Dodo's own UI/overlay events and SystemUI status updates so Dodo never invalidates itself!
        if (pkg == packageName || pkg == "com.android.systemui") return

        when (event.eventType) {
            // Only bump displayGeneration on actual foreground window transitions, not noisy content ticks
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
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
        if (::voiceController.isInitialized) {
            voiceController.stopSpeakingImmediately()
        }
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

    fun cancelActiveGestures() = Unit

    suspend fun executeProposal(proposal: ActionProposal, obs: ScreenObservation): ActionExecResult {
        val requiresStrictDisplayGen = proposal.kind in setOf(
            ActionKind.TAP,
            ActionKind.LONG_PRESS,
            ActionKind.TYPE,
        )
        val expectedGen = if (requiresStrictDisplayGen) {
            obs.displayGeneration
        } else {
            inputGuard.currentDisplayGeneration()
        }

        if (!inputGuard.beginAgentAction(expectedGen, obs.steeringRevision)) {
            return ActionExecResult(succeeded = false, interruptedByUser = true, detail = "Stale or interrupted")
        }

        return try {
            when (proposal.kind) {
                ActionKind.BACK -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_BACK), detail = "Back")
                ActionKind.HOME -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_HOME), detail = "Home")
                ActionKind.RECENTS -> ActionExecResult(performGlobalAction(GLOBAL_ACTION_RECENTS), detail = "Recents")
                ActionKind.OPEN_APP -> launchAppByNameOrPackage(this, proposal.packageName.orEmpty())
                ActionKind.TAP -> executeTap(proposal)
                ActionKind.LONG_PRESS -> executeLongPress(proposal)
                ActionKind.TYPE -> executeType(proposal)
                ActionKind.SWIPE -> executeSwipe(proposal.swipeDirection ?: SwipeDirection.UP)
                ActionKind.WAIT -> ActionExecResult(true, detail = "Waited")
                ActionKind.REQUEST_INSPECTION, ActionKind.FINISH -> ActionExecResult(true)
            }
        } catch (t: Throwable) {
            ActionExecResult(succeeded = false, detail = "Action error: ${t.localizedMessage ?: "unknown"}")
        } finally {
            inputGuard.endAgentAction()
        }
    }

    private suspend fun executeTap(proposal: ActionProposal): ActionExecResult {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (proposal.targetNodeId != null && root != null) {
            val node = perception.findNodeForExecution(root, proposal.targetNodeId)
            if (node != null) {
                var clickable: AccessibilityNodeInfo? = node
                var depth = 0
                while (clickable != null && !clickable.isClickable && depth < 6) {
                    clickable = runCatching { clickable.parent }.getOrNull()
                    depth++
                }
                if (clickable != null && runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                    return ActionExecResult(true, detail = "Clicked node #${proposal.targetNodeId}")
                }
            }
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
        val root = runCatching { rootInActiveWindow }.getOrNull()
            ?: return ActionExecResult(false, detail = "No active window")

        val target = proposal.targetNodeId?.let { perception.findNodeForExecution(root, it) }
            ?: runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: return ActionExecResult(false, detail = "No editable field found")

        runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
        return ActionExecResult(
            succeeded = ok,
            partialTypedChars = if (ok) text.length else 0,
            detail = if (ok) "Typed ${text.length} chars" else "ACTION_SET_TEXT rejected",
        )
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
            moveTo(startX.coerceAtLeast(1f), startY.coerceAtLeast(1f))
            lineTo(endX.coerceAtLeast(1f), endY.coerceAtLeast(1f))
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
            val accepted = runCatching {
                dispatchGesture(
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
            }.getOrDefault(false)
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

        fun isServiceEnabledInSystem(context: Context): Boolean {
            if (activeInstance.get() != null) return true
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
            val enabled = runCatching {
                am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            }.getOrDefault(emptyList())
            return enabled.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
        }

        /**
         * Safe app/system launcher usable both from AccessibilityService and as fallback from Activity.
         */
        fun launchAppByNameOrPackage(context: Context, rawQuery: String): ActionExecResult {
            val query = rawQuery.trim()
            val lower = query.lowercase()

            // Built-in reliable Android system intents (work on every OEM regardless of app label)
            val systemIntent: Intent? = when (lower) {
                "settings", "setting", "phone settings" -> Intent(Settings.ACTION_SETTINGS)
                "wifi", "wi-fi", "wifi settings", "wi-fi settings" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                "bluetooth", "bluetooth settings" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                "display", "display settings" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                "sound", "sound settings" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                "accessibility", "accessibility settings" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                else -> null
            }

            if (systemIntent != null) {
                systemIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val launched = runCatching { context.startActivity(systemIntent); true }.getOrDefault(false)
                if (launched) return ActionExecResult(true, detail = "Opened $query")
            }

            val pm = context.packageManager

            // Direct package name match
            pm.getLaunchIntentForPackage(query)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                if (ok) return ActionExecResult(true, detail = "Launched $query")
            }

            // Friendly launcher app label match
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = runCatching { pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL) }
                .getOrDefault(emptyList())

            val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(lower, ignoreCase = true) }
                ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().startsWith(lower) }
                ?: apps.firstOrNull {
                    it.loadLabel(pm).toString().lowercase().contains(lower) ||
                        it.activityInfo.packageName.lowercase().contains(lower)
                }
                ?: return ActionExecResult(false, detail = "App '$query' not found on device")

            val pkg = match.activityInfo.packageName
            val launchIntent = pm.getLaunchIntentForPackage(pkg)
                ?: return ActionExecResult(false, detail = "Cannot launch $pkg")
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { context.startActivity(launchIntent); true }.getOrDefault(false)
            return if (ok) {
                ActionExecResult(true, detail = "Opened ${match.loadLabel(pm)}")
            } else {
                ActionExecResult(false, detail = "Android blocked launching ${match.loadLabel(pm)}")
            }
        }
    }
}
