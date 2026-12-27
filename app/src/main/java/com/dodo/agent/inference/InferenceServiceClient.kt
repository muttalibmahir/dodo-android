package com.dodo.agent.inference

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.SwipeDirection
import com.dodo.agent.model.ThermalProfile
import com.dodo.agent.storage.DodoPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Bound client to the isolated `:inference` process.
 * All Binder IPC calls run strictly on `Dispatchers.IO` so the Android Main thread never blocks.
 */
class InferenceServiceClient(
    private val context: Context,
    private val governor: ThermalMemoryGovernor,
    private val preferences: DodoPreferences? = null,
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val remoteRef = AtomicReference<IDodoInferenceService?>(null)
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = IDodoInferenceService.Stub.asInterface(service)
            remoteRef.set(stub)
            ioScope.launch { applyConfiguredModel(stub) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteRef.set(null)
            DodoStateBus.updateState { it.copy(activeModelId = "restarting…") }
            bind()
        }
    }

    fun reloadSelectedModel() {
        ioScope.launch {
            remoteRef.get()?.let { applyConfiguredModel(it) }
        }
    }

    private fun applyConfiguredModel(stub: IDodoInferenceService) {
        val tier = governor.selectModelTier()
        val chosenModelId = preferences?.settings?.value?.selectedModelId ?: tier.modelId
        val isDownloadable = chosenModelId != "builtin-starter"
        if (isDownloadable) {
            DodoStateBus.setModelStatus("Loading $chosenModelId…", loading = true)
        }
        runCatching {
            stub.configureModel(
                chosenModelId,
                tier.kvQuantization,
                tier.maxContextTokens,
                tier.preferredBackend.name,
            )
            DodoStateBus.setModelStatus(stub.loadedModelId, loading = false)
        }.onFailure {
            DodoStateBus.setModelStatus("Fallback (engine busy)", loading = false)
        }
    }

    fun isMultimodalVisionReady(): Boolean {
        val label = DodoStateBus.state.value.activeModelId.lowercase()
        return label.contains("vision") && label.contains("ready")
    }

    fun bind() {
        if (!bound) {
            val intent = Intent(context, InferenceEngineService::class.java)
            bound = runCatching {
                context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
        }
    }

    fun unbind() {
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
            remoteRef.set(null)
        }
        ioScope.cancel()
    }

    /**
     * Zero-LLM deterministic fast path for clear single-step local commands (<50 ms, zero heat).
     * Multi-step commands containing " and " / " then " fall through to the planner loop.
     */
    fun tryFastLocalRoute(goal: String, obs: ScreenObservation, stepIndex: Int): ActionProposal? {
        if (stepIndex > 0) return null
        val lower = goal.trim().lowercase()
        if (lower.contains(" and ") || lower.contains(" then ")) return null

        return when {
            lower in setOf("go back", "back") -> ActionProposal(
                kind = ActionKind.BACK,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go back",
                spokenUpdate = "Going back.",
            )
            lower in setOf("go home", "home", "home screen") -> ActionProposal(
                kind = ActionKind.HOME,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go to Home screen",
                spokenUpdate = "Going home.",
            )
            lower in setOf("recent apps", "recents", "app switcher") -> ActionProposal(
                kind = ActionKind.RECENTS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Open recent apps",
                spokenUpdate = "Opening recent apps.",
            )
            lower in setOf("scroll down", "swipe up", "page down") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.UP,
                humanReadableSummary = "Scroll down",
                spokenUpdate = "Scrolling down.",
            )
            lower in setOf("scroll up", "swipe down", "page up") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.DOWN,
                humanReadableSummary = "Scroll up",
                spokenUpdate = "Scrolling up.",
            )
            lower in setOf("swipe left", "next page") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.LEFT,
                humanReadableSummary = "Swipe left",
            )
            lower in setOf("swipe right", "previous page") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.RIGHT,
                humanReadableSummary = "Swipe right",
            )
            Regex("""^(?:open|launch|start)\s+([a-z0-9 ._-]+)$""").matches(lower) -> {
                val app = Regex("""^(?:open|launch|start)\s+([a-z0-9 ._-]+)$""").find(lower)!!.groupValues[1].trim()
                ActionProposal(
                    kind = ActionKind.OPEN_APP,
                    sourceFrameId = obs.frameId,
                    displayGeneration = obs.displayGeneration,
                    steeringRevision = obs.steeringRevision,
                    packageName = app,
                    humanReadableSummary = "Open $app",
                    spokenUpdate = "Opening $app.",
                )
            }
            else -> null
        }
    }

    suspend fun inferAction(
        goal: String,
        compactHistory: String,
        obs: ScreenObservation,
        thermalProfile: ThermalProfile,
    ): ActionProposal = withContext(Dispatchers.IO) {
        val remote = remoteRef.get()
        if (remote == null) {
            bind()
            // Run immediate lightweight local fallback so commands still work while :inference warms up
            val fallbackOpcode = LocalTreeHeuristicPlanner.plan(goal, compactHistory, obs.toCompactPromptText())
            return@withContext ActionOpcodeParser.parse(fallbackOpcode, obs)
        }

        val maxTokens = when (thermalProfile) {
            ThermalProfile.FULL -> 48
            ThermalProfile.TREE_ONLY_ECO -> 28
            ThermalProfile.DUTY_CYCLED -> 20
            ThermalProfile.PAUSED -> 0
        }

        val opcode = runCatching {
            remote.inferActionOpcode(
                goal,
                compactHistory,
                obs.toCompactPromptText(),
                if (thermalProfile == ThermalProfile.FULL) obs.compressedJpegBytes else null,
                maxTokens,
                thermalProfile.name,
            )
        }.getOrElse {
            LocalTreeHeuristicPlanner.plan(goal, compactHistory, obs.toCompactPromptText())
        }

        ActionOpcodeParser.parse(opcode, obs)
    }

    fun abortActiveDecode() {
        ioScope.launch { runCatching { remoteRef.get()?.abortActiveDecode() } }
    }

    fun unloadVisionEncoder() {
        ioScope.launch { runCatching { remoteRef.get()?.unloadVisionEncoder() } }
    }

    fun clearNonPinnedKvCache() {
        ioScope.launch { runCatching { remoteRef.get()?.clearNonPinnedKvCache() } }
    }

    fun unloadAllWeights() {
        ioScope.launch {
            runCatching {
                remoteRef.get()?.unloadAllWeights()
                DodoStateBus.updateState { it.copy(activeModelId = "unloaded (idle)") }
            }
        }
    }
}
