package com.dodo.agent.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.InputGuard
import com.dodo.agent.core.UserCommandEvent
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Natural conversational full-duplex voice controller:
 *  - Uses on-device offline STT (`EXTRA_PREFER_OFFLINE = true`) and Android offline TTS
 *  - When the user begins speaking while Dodo is talking or working, Dodo immediately stops
 *    speaking (`tts.stop()`) and pauses step dispatch to listen (`inputGuard.onVoiceBargeInStart()`)
 *  - Unless the user says "Stop", Dodo responds naturally and continues the active task seamlessly
 */
class NaturalVoiceController(
    private val context: Context,
    private val inputGuard: InputGuard,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private val ttsReady = AtomicBoolean(false)
    private val isSpeaking = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)
    private val continuousConversationArmed = AtomicBoolean(false)

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(1.06f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking.set(true)
                    }

                    override fun onDone(utteranceId: String?) {
                        isSpeaking.set(false)
                        if (continuousConversationArmed.get() && !isListening.get()) {
                            mainHandler.postDelayed({ startOfflineListening() }, 180L)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking.set(false)
                    }
                })
                ttsReady.set(true)
            }
        }
    }

    fun speak(message: String, flushPrevious: Boolean = true) {
        if (message.isBlank() || !ttsReady.get()) return
        // Do not talk over the user if they are currently speaking
        if (inputGuard.isVoiceBargeInActive()) return
        val mode = if (flushPrevious) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(message, mode, null, UUID.randomUUID().toString())
    }

    fun stopSpeakingImmediately() {
        isSpeaking.set(false)
        runCatching { tts?.stop() }
    }

    fun armContinuousBargeIn(enabled: Boolean) {
        continuousConversationArmed.set(enabled)
        if (enabled && !isListening.get()) {
            mainHandler.post { startOfflineListening() }
        } else if (!enabled) {
            mainHandler.post { stopListeningInternal() }
        }
    }

    fun toggleActiveListening() {
        if (isListening.get()) {
            continuousConversationArmed.set(false)
            mainHandler.post { stopListeningInternal() }
            inputGuard.onVoiceBargeInEnd()
        } else {
            // Natural barge-in: immediately stop speaking when user taps mic or triggers "Hey Dodo"
            stopSpeakingImmediately()
            continuousConversationArmed.set(true)
            mainHandler.post { startOfflineListening() }
        }
    }

    fun onWakeWordDetected() {
        stopSpeakingImmediately()
        if (DodoStateBus.state.value.isTaskActive) {
            inputGuard.onVoiceBargeInStart()
        }
        continuousConversationArmed.set(true)
        mainHandler.post { startOfflineListening() }
    }

    fun release() {
        continuousConversationArmed.set(false)
        mainHandler.post {
            stopListeningInternal()
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
        stopSpeakingImmediately()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun startOfflineListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return
        if (isListening.get()) return

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(recognitionListener)
            }
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }

        isListening.set(true)
        DodoEarcons.playListenStart()
        DodoStateBus.setVoiceStatus(
            wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
            voiceCapturing = true,
            transcript = "Listening…",
        )
        runCatching { speechRecognizer?.startListening(intent) }.onFailure {
            isListening.set(false)
            inputGuard.onVoiceBargeInEnd()
        }
    }

    private fun stopListeningInternal() {
        isListening.set(false)
        runCatching { speechRecognizer?.stopListening() }
        DodoStateBus.setVoiceStatus(
            wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
            voiceCapturing = false,
            transcript = "",
        )
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() {
            // NATURAL BARGE-IN: User started speaking -> immediately stop talking & listen!
            stopSpeakingImmediately()
            if (DodoStateBus.state.value.isTaskActive) {
                inputGuard.onVoiceBargeInStart()
            }
            DodoStateBus.setVoiceStatus(
                wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
                voiceCapturing = true,
                transcript = "Listening to you…",
            )
        }

        override fun onRmsChanged(rmsdB: Float) {
            // Instant speech-onset barge-in if user speaks loudly while TTS is talking
            if (isSpeaking.get() && rmsdB > 6.5f) {
                stopSpeakingImmediately()
                if (DodoStateBus.state.value.isTaskActive) {
                    inputGuard.onVoiceBargeInStart()
                }
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            isListening.set(false)
        }

        override fun onError(error: Int) {
            isListening.set(false)
            // Always release barge-in pause so the ongoing task continues seamlessly after silence
            inputGuard.onVoiceBargeInEnd()
            DodoStateBus.setVoiceStatus(
                wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
                voiceCapturing = false,
                transcript = "",
            )
            if (continuousConversationArmed.get() && DodoStateBus.state.value.isTaskActive) {
                mainHandler.postDelayed({ startOfflineListening() }, 450L)
            }
        }

        override fun onResults(results: Bundle?) {
            isListening.set(false)
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()

            DodoStateBus.setVoiceStatus(
                wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
                voiceCapturing = false,
                transcript = text,
            )

            if (text.isNotEmpty()) {
                dispatchRecognizedUtterance(text)
            } else {
                inputGuard.onVoiceBargeInEnd()
            }

            if (continuousConversationArmed.get() && DodoStateBus.state.value.isTaskActive && !isSpeaking.get()) {
                mainHandler.postDelayed({ startOfflineListening() }, 350L)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                DodoStateBus.setVoiceStatus(
                    wakeWordListening = DodoStateBus.state.value.isWakeWordListening,
                    voiceCapturing = true,
                    transcript = partial,
                )
                // Ultra-fast partial "stop" detection so Dodo halts immediately mid-sentence
                if (InterruptionIntentClassifier.classify(partial, isTaskActive = true, isAwaitingConfirmation = false)
                    is InterruptionIntent.HardStop
                ) {
                    stopSpeakingImmediately()
                    inputGuard.triggerHardStop()
                    DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun dispatchRecognizedUtterance(text: String) {
        val current = DodoStateBus.state.value

        // If Dodo asked a clarification question, route the user's answer right back into the waiting step!
        current.pendingClarification?.let { pending ->
            inputGuard.onVoiceBargeInEnd()
            val stopCheck = InterruptionIntentClassifier.classify(text, isTaskActive = true, isAwaitingConfirmation = false)
            if (stopCheck is InterruptionIntent.HardStop) {
                stopSpeakingImmediately()
                inputGuard.triggerHardStop()
                DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
            } else {
                DodoStateBus.emitCommand(UserCommandEvent.ClarificationAnswer(pending.clarificationId, text))
            }
            return
        }

        val intent = InterruptionIntentClassifier.classify(
            rawUtterance = text,
            isTaskActive = current.isTaskActive,
            isAwaitingConfirmation = current.pendingConfirmation != null,
        )

        when (intent) {
            is InterruptionIntent.HardStop -> {
                stopSpeakingImmediately()
                inputGuard.triggerHardStop()
                DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
            }
            is InterruptionIntent.ConfirmYes -> {
                inputGuard.onVoiceBargeInEnd()
                current.pendingConfirmation?.let {
                    DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(it.proposal.proposalId, true))
                }
            }
            is InterruptionIntent.ConfirmNo -> {
                inputGuard.onVoiceBargeInEnd()
                current.pendingConfirmation?.let {
                    DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(it.proposal.proposalId, false))
                }
            }
            is InterruptionIntent.Pause -> {
                inputGuard.onVoiceBargeInEnd()
                DodoStateBus.emitCommand(UserCommandEvent.RequestPause)
            }
            is InterruptionIntent.Resume -> {
                inputGuard.onVoiceBargeInEnd()
                DodoStateBus.emitCommand(UserCommandEvent.RequestResume)
            }
            is InterruptionIntent.SideConversation,
            is InterruptionIntent.RedirectSteering,
            is InterruptionIntent.NewTask -> {
                inputGuard.onVoiceBargeInEnd()
                DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(text = text, fromVoice = true))
            }
        }
    }
}
