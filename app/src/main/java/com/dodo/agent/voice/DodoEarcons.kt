package com.dodo.agent.voice

import android.media.AudioManager
import android.media.ToneGenerator

/**
 * Minimal, gentle acoustic earcons (v0.1.7) so hands-free voice interactions feel alive
 * without noisy robotic step-by-step narration:
 *  - Subtle soft chime when Dodo wakes up & starts listening
 *  - Clean soft confirmation tick when a task finishes
 *  - Soft alert tone when Dodo needs user confirmation or asks a question
 */
object DodoEarcons {

    private var enabled: Boolean = true

    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
    }

    fun playListenStart() = playTone(ToneGenerator.TONE_PROP_BEEP, durationMs = 70, volume = 42)

    fun playTaskDone() = playTone(ToneGenerator.TONE_PROP_ACK, durationMs = 85, volume = 45)

    fun playNeedsAttention() = playTone(ToneGenerator.TONE_PROP_PROMPT, durationMs = 110, volume = 50)

    private fun playTone(toneType: Int, durationMs: Int, volume: Int) {
        if (!enabled) return
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, volume)
            tg.startTone(toneType, durationMs)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                { runCatching { tg.release() } },
                (durationMs + 90).toLong(),
            )
        }
    }
}
