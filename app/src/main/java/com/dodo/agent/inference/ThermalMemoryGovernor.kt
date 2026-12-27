package com.dodo.agent.inference

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.model.AcceleratorBackend
import com.dodo.agent.model.ModelTierConfig
import com.dodo.agent.model.ThermalProfile

/**
 * Adaptive thermal & RAM governor using Android ADPF (`PowerManager.getThermalHeadroom` API 30+)
 * and `ActivityManager.MemoryInfo`.
 */
class ThermalMemoryGovernor(private val context: Context) {

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    fun selectModelTier(): ModelTierConfig {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalGb = memInfo.totalMem / (1024L * 1024L * 1024L)
        val preferredBackend = detectPreferredBackend()

        return when {
            totalGb >= 12L -> ModelTierConfig(
                modelId = "gemma4-e4b-q4",
                kvQuantization = "Q8_0",
                maxContextTokens = 4096,
                unifiedAudioVision = true,
                lazyVisionModelId = null,
                preferredBackend = preferredBackend,
            )
            totalGb >= 8L -> ModelTierConfig(
                modelId = "gemma4-e2b-q4",
                kvQuantization = "Q4_0",
                maxContextTokens = 3072,
                unifiedAudioVision = true,
                lazyVisionModelId = null,
                preferredBackend = preferredBackend,
            )
            else -> ModelTierConfig(
                modelId = "qwen3.5-2b-q4",
                kvQuantization = "Q4_0",
                maxContextTokens = 2048,
                unifiedAudioVision = false,
                lazyVisionModelId = "smolvlm2-500m-q4",
                preferredBackend = if (preferredBackend == AcceleratorBackend.NPU) AcceleratorBackend.GPU else preferredBackend,
            )
        }
    }

    fun currentThermalProfile(): Pair<ThermalProfile, Float> {
        val headroom = runCatching { powerManager.getThermalHeadroom(10) }.getOrDefault(Float.NaN)
        val profile = if (!headroom.isNaN() && headroom >= 0f) {
            mapHeadroom(headroom)
        } else {
            mapThermalStatus(powerManager.currentThermalStatus)
        }
        val reportedHeadroom = if (headroom.isNaN()) estimateHeadroomFromStatus(powerManager.currentThermalStatus) else headroom
        DodoStateBus.setThermal(profile, reportedHeadroom)
        return profile to reportedHeadroom
    }

    fun startMonitoring(inferenceClient: InferenceServiceClient) {
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            val profile = mapThermalStatus(status)
            DodoStateBus.setThermal(profile, estimateHeadroomFromStatus(status))
            if (profile == ThermalProfile.TREE_ONLY_ECO || profile == ThermalProfile.DUTY_CYCLED) {
                inferenceClient.unloadVisionEncoder()
            } else if (profile == ThermalProfile.PAUSED) {
                inferenceClient.unloadAllWeights()
            }
        }
        thermalListener = listener
        powerManager.addThermalStatusListener(listener)
        currentThermalProfile()
    }

    fun stopMonitoring() {
        thermalListener?.let { powerManager.removeThermalStatusListener(it) }
        thermalListener = null
    }

    fun onTrimMemory(level: Int, inferenceClient: InferenceServiceClient) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            inferenceClient.unloadVisionEncoder()
            inferenceClient.clearNonPinnedKvCache()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            inferenceClient.unloadAllWeights()
        }
    }

    private fun detectPreferredBackend(): AcceleratorBackend {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".lowercase()
        } else {
            Build.HARDWARE.lowercase()
        }
        return when {
            soc.contains("qti") || soc.contains("qualcomm") || soc.contains("snapdragon") ||
                soc.contains("tensor") || soc.contains("mediatek") -> AcceleratorBackend.NPU
            else -> AcceleratorBackend.GPU
        }
    }

    companion object {
        fun mapHeadroom(headroom: Float): ThermalProfile = when {
            headroom >= 0.95f -> ThermalProfile.PAUSED
            headroom >= 0.85f -> ThermalProfile.DUTY_CYCLED
            headroom >= 0.70f -> ThermalProfile.TREE_ONLY_ECO
            else -> ThermalProfile.FULL
        }

        fun mapThermalStatus(status: Int): ThermalProfile = when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalProfile.PAUSED
            status == PowerManager.THERMAL_STATUS_MODERATE -> ThermalProfile.DUTY_CYCLED
            status == PowerManager.THERMAL_STATUS_LIGHT -> ThermalProfile.TREE_ONLY_ECO
            else -> ThermalProfile.FULL
        }

        private fun estimateHeadroomFromStatus(status: Int): Float = when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> 0.98f
            status == PowerManager.THERMAL_STATUS_MODERATE -> 0.88f
            status == PowerManager.THERMAL_STATUS_LIGHT -> 0.74f
            else -> 0.35f
        }
    }
}
