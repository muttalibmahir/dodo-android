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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Bound client to the isolated `:inference` process with:
 *  - Zero-LLM local fast intent router (<50 ms, zero heat)
 *  - Auto-rebind if Android's `lmkd` ever evicts `:inference`
 *  - Explicit memory lifecycle controls (vision unload, KV clear, idle weight eviction)
 */
class InferenceServiceClient(
    private val context: Context,
    private val governor: ThermalMemoryGovernor,
    private val preferences: com.dodo.agent.storage.DodoPreferences? = null,
) {
    private val remoteRef = AtomicReference<IDodoInferenceService?>(null)
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = IDodoInferenceService.Stub.asInterface(service)
            remoteRef.set(stub)
            applyConfiguredModel(stub)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteRef.set(null)
            DodoStateBus.updateState { it.copy(activeModelId = "restarting…") }
            bind()
        }
    }

    fun reloadSelectedModel() {
        remoteRef.get()?.let { applyConfiguredModel(it) }
    }

    private fun applyConfiguredModel(stub: IDodoInferenceService) {
        val tier = governor.selectModelTier()
        val chosenModelId = preferences?.settings?.value?.selectedModelId ?: tier.modelId
        runCatching {
            stub.configureModel(
                chosenModelId,
                tier.kvQuantization,
                tier.maxContextTokens,
                tier.preferredBackend.name,
            )
            DodoStateBus.updateState { it.copy(activeModelId = stub.loadedModelId) }
        }
    }

    fun bind() {
        if (!bound) {
            val intent = Intent(context, InferenceEngineService::class.java)
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
    }

    fun unbind() {
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
            remoteRef.set(null)
        }
    }

    /**
     * Zero-LLM deterministic fast path for trivial commands — saves battery & avoids waking the VLM.
     */
    fun tryFastLocalRoute(goal: String, obs: ScreenObservation, stepIndex: Int): ActionProposal? {
        if (stepIndex > 0) return null
        val lower = goal.trim().lowercase()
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
            lower in setOf("scroll down", "swipe up") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.UP,
                humanReadableSummary = "Scroll down",
                spokenUpdate = "Scrolling down.",
            )
            lower in setOf("scroll up", "swipe down") -> ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = SwipeDirection.DOWN,
                humanReadableSummary = "Scroll up",
                spokenUpdate = "Scrolling up.",
            )
            Regex("""^(?:open|launch)\s+([a-z0-9 ._-]+)$""").matches(lower) -> {
                val app = Regex("""^(?:open|launch)\s+([a-z0-9 ._-]+)$""").find(lower)!!.groupValues[1].trim()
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
            return@withContext ActionProposal(
                kind = ActionKind.WAIT,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Warming up on-device engine…",
            )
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
        }.getOrElse { "WAIT()" }

        ActionOpcodeParser.parse(opcode, obs)
    }

    fun abortActiveDecode() {
        runCatching { remoteRef.get()?.abortActiveDecode() }
    }

    fun unloadVisionEncoder() {
        runCatching { remoteRef.get()?.unloadVisionEncoder() }
    }

    fun clearNonPinnedKvCache() {
        runCatching { remoteRef.get()?.clearNonPinnedKvCache() }
    }

    fun unloadAllWeights() {
        runCatching {
            remoteRef.get()?.unloadAllWeights()
            DodoStateBus.updateState { it.copy(activeModelId = "unloaded (idle)") }
        }
    }
}
