package com.dodo.agent.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DodoUserSettings(
    val onboardingCompleted: Boolean = false,
    val selectedModelId: String = "builtin-starter",
    val voiceRepliesEnabled: Boolean = true,
    val continuousBargeInEnabled: Boolean = true,
    val confirmSensitiveActions: Boolean = true,
    val autoUnloadWhenIdle: Boolean = true,
    val earconsEnabled: Boolean = true,
    val autoDismissPopups: Boolean = true,
)

class DodoPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("dodo_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<DodoUserSettings> = _settings.asStateFlow()

    private fun load(): DodoUserSettings = DodoUserSettings(
        onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_DONE, false),
        selectedModelId = prefs.getString(KEY_SELECTED_MODEL, "builtin-starter") ?: "builtin-starter",
        voiceRepliesEnabled = prefs.getBoolean(KEY_VOICE_REPLIES, true),
        continuousBargeInEnabled = prefs.getBoolean(KEY_BARGE_IN, true),
        confirmSensitiveActions = prefs.getBoolean(KEY_CONFIRM_SENSITIVE, true),
        autoUnloadWhenIdle = prefs.getBoolean(KEY_AUTO_UNLOAD, true),
        earconsEnabled = prefs.getBoolean(KEY_EARCONS, true),
        autoDismissPopups = prefs.getBoolean(KEY_AUTO_DISMISS_POPUPS, true),
    )

    fun update(transform: (DodoUserSettings) -> DodoUserSettings) {
        val next = transform(_settings.value)
        prefs.edit()
            .putBoolean(KEY_ONBOARDING_DONE, next.onboardingCompleted)
            .putString(KEY_SELECTED_MODEL, next.selectedModelId)
            .putBoolean(KEY_VOICE_REPLIES, next.voiceRepliesEnabled)
            .putBoolean(KEY_BARGE_IN, next.continuousBargeInEnabled)
            .putBoolean(KEY_CONFIRM_SENSITIVE, next.confirmSensitiveActions)
            .putBoolean(KEY_AUTO_UNLOAD, next.autoUnloadWhenIdle)
            .putBoolean(KEY_EARCONS, next.earconsEnabled)
            .putBoolean(KEY_AUTO_DISMISS_POPUPS, next.autoDismissPopups)
            .apply()
        _settings.value = next
    }

    fun markOnboardingCompleted() = update { it.copy(onboardingCompleted = true) }
    fun resetOnboarding() = update { it.copy(onboardingCompleted = false) }
    fun selectModel(modelId: String) = update { it.copy(selectedModelId = modelId) }

    companion object {
        private const val KEY_ONBOARDING_DONE = "onboarding_completed"
        private const val KEY_SELECTED_MODEL = "selected_model_id"
        private const val KEY_VOICE_REPLIES = "voice_replies_enabled"
        private const val KEY_BARGE_IN = "continuous_barge_in_enabled"
        private const val KEY_CONFIRM_SENSITIVE = "confirm_sensitive_actions"
        private const val KEY_AUTO_UNLOAD = "auto_unload_when_idle"
        private const val KEY_EARCONS = "earcons_enabled"
        private const val KEY_AUTO_DISMISS_POPUPS = "auto_dismiss_popups"
    }
}
