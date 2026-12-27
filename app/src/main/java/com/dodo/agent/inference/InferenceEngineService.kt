package com.dodo.agent.inference

import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.File

/**
 * Runs inside isolated `android:process=":inference"`.
 *
 * Isolating native LLM/VLM memory here guarantees Android's Low Memory Killer (`lmkd`)
 * can reclaim model weights under extreme RAM pressure without ever killing DodoAccessibilityService
 * or losing task checkpoints.
 */
class InferenceEngineService : Service() {

    private lateinit var engine: LocalModelEngine

    private val binder = object : IDodoInferenceService.Stub() {
        override fun configureModel(modelId: String, kvQuant: String, maxContextTokens: Int, backend: String) {
            val modelsDir = File(filesDir, "models").apply { mkdirs() }
            engine.load(modelsDir, modelId, kvQuant, maxContextTokens, backend)
        }

        override fun inferActionOpcode(
            goal: String,
            compactHistory: String,
            sanitizedTree: String,
            jpegFrame: ByteArray?,
            maxTokens: Int,
            thermalProfile: String,
        ): String {
            return engine.inferOpcode(
                goal = goal,
                compactHistory = compactHistory,
                sanitizedTree = sanitizedTree,
                jpegFrame = jpegFrame,
                maxTokens = maxTokens,
                thermalProfile = thermalProfile,
            )
        }

        override fun abortActiveDecode() {
            engine.abortDecode()
        }

        override fun unloadVisionEncoder() {
            engine.unloadVisionEncoder()
        }

        override fun clearNonPinnedKvCache() {
            engine.clearNonPinnedKvCache()
        }

        override fun unloadAllWeights() {
            engine.unloadAll()
        }

        override fun getLoadedModelId(): String = engine.loadedModelId
    }

    override fun onCreate() {
        super.onCreate()
        engine = HybridLocalModelEngine(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            engine.unloadVisionEncoder()
            engine.clearNonPinnedKvCache()
        }
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            engine.unloadAll()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.unloadAll()
    }
}
