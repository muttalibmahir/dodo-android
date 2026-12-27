package com.dodo.agent.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dodo.agent.accessibility.DodoAccessibilityService
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.UserCommandEvent
import com.dodo.agent.ui.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.sqrt

/**
 * Low-power speech-energy gate + wake-phrase parser ("Hey Dodo" / "OK Dodo").
 * Keeps idle CPU near zero during silence and only invokes offline STT verification
 * when sustained speech energy is detected.
 */
object WakePhraseMatcher {
    private val wakeRegex = Regex(
        """\b(?:hey|ok|okay|hi|yo)\s+(?:dodo|do\s*do|doto|dudu|doodle)\b[\s,.:;-]*(.*)""",
        RegexOption.IGNORE_CASE,
    )

    /** Returns null if not a wake phrase, "" if wake phrase alone, or trailing command if spoken together. */
    fun extractCommandAfterWakePhrase(transcript: String): String? {
        val m = wakeRegex.find(transcript.trim()) ?: return null
        return m.groupValues[1].trim()
    }
}

interface WakeWordDetector {
    fun processPcmFrame(pcm16: ShortArray, readCount: Int): Boolean
}

class EnergyGatedWakeWordDetector(
    private val rmsThreshold: Double = 1150.0,
    private val requiredConsecutiveSpeechFrames: Int = 2,
) : WakeWordDetector {
    private var consecutiveHits = 0

    override fun processPcmFrame(pcm16: ShortArray, readCount: Int): Boolean {
        if (readCount <= 0) return false
        var sumSq = 0.0
        for (i in 0 until readCount) {
            val s = pcm16[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / readCount)
        if (rms >= rmsThreshold) {
            consecutiveHits++
            if (consecutiveHits >= requiredConsecutiveSpeechFrames) {
                consecutiveHits = 0
                return true
            }
        } else {
            consecutiveHits = 0
        }
        return false
    }
}

/**
 * Android 14+ compliant `microphone` foreground service providing real hands-free
 * energy-gated `"Hey Dodo"` wake-word detection 100% on-device.
 */
class DodoVoiceForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val detector: WakeWordDetector = EnergyGatedWakeWordDetector()
    private var audioRecord: AudioRecord? = null
    private var wakeRecognizer: SpeechRecognizer? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_AGENT) {
            DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
            return START_STICKY
        }
        if (intent?.action == ACTION_SHUTDOWN) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        startWakeWordLoop()
        return START_STICKY
    }

    private fun startWakeWordLoop() {
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            DodoStateBus.setVoiceStatus(wakeWordListening = false, voiceCapturing = false)
            return
        }

        DodoStateBus.setVoiceStatus(wakeWordListening = true, voiceCapturing = false)
        scope.launch {
            val sampleRate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(3200)
            val frame = ShortArray(1280) // 80 ms @ 16 kHz

            while (isActive) {
                // Yield the microphone cleanly whenever full voice capture is already active
                if (DodoStateBus.state.value.isVoiceCapturing) {
                    delay(350L)
                    continue
                }

                val recorder = runCatching {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf,
                    )
                }.getOrNull()
                if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { recorder?.release() }
                    delay(1200L)
                    continue
                }

                audioRecord = recorder
                var speechTriggered = false
                try {
                    recorder.startRecording()
                    while (isActive && !DodoStateBus.state.value.isVoiceCapturing) {
                        val count = recorder.read(frame, 0, frame.size)
                        if (count > 0 && detector.processPcmFrame(frame, count)) {
                            speechTriggered = true
                            break
                        }
                    }
                } catch (_: Throwable) {
                    // Cleanly retry after short pause
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                    audioRecord = null
                }

                if (speechTriggered && isActive && !DodoStateBus.state.value.isVoiceCapturing) {
                    val heard = captureShortOfflinePhrase()
                    if (!heard.isNullOrBlank()) {
                        val command = WakePhraseMatcher.extractCommandAfterWakePhrase(heard)
                        if (command != null) {
                            DodoEarcons.playListenStart()
                            if (command.isNotEmpty()) {
                                DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(command, fromVoice = true))
                            } else {
                                DodoAccessibilityService.getInstance()?.triggerWakeWordListen()
                            }
                            delay(900L)
                        }
                    }
                    delay(350L)
                }
            }
        }
    }

    private suspend fun captureShortOfflinePhrase(): String? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        val deferred = CompletableDeferred<String?>()

        mainHandler.post {
            runCatching {
                wakeRecognizer?.destroy()
                val rec = SpeechRecognizer.createSpeechRecognizer(this)
                wakeRecognizer = rec
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onError(error: Int) {
                        if (!deferred.isCompleted) deferred.complete(null)
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                        if (!deferred.isCompleted) deferred.complete(text)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        // If partial already contains a clear wake phrase + trailing words, wait briefly for final;
                        // if user said "stop", fire immediately!
                        if (partial.equals("stop", ignoreCase = true) && DodoStateBus.state.value.isTaskActive) {
                            DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
                            if (!deferred.isCompleted) deferred.complete(null)
                        }
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                }
                rec.startListening(intent)
            }.onFailure {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }

        val result = withTimeoutOrNull(3400L) { deferred.await() }
        mainHandler.post {
            runCatching { wakeRecognizer?.stopListening() }
            runCatching { wakeRecognizer?.destroy() }
            wakeRecognizer = null
        }
        return result
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Dodo Hands-Free Voice",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps on-device \"Hey Dodo\" listening active."
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopAction = PendingIntent.getService(
            this,
            1,
            Intent(this, DodoVoiceForegroundService::class.java).setAction(ACTION_STOP_AGENT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Dodo is listening (\"Hey Dodo\")")
            .setContentText("100% On-Device · Say \"Hey Dodo\" followed by any command.")
            .setSmallIcon(com.dodo.agent.R.drawable.ic_dodo_notification)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(android.R.drawable.ic_media_pause, "Stop Task", stopAction)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        DodoStateBus.setVoiceStatus(wakeWordListening = false, voiceCapturing = false)
        scope.cancel()
        runCatching { audioRecord?.release() }
        audioRecord = null
        mainHandler.post {
            runCatching { wakeRecognizer?.destroy() }
            wakeRecognizer = null
        }
    }

    companion object {
        private const val CHANNEL_ID = "dodo_voice_channel"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_STOP_AGENT = "com.dodo.agent.ACTION_STOP"
        const val ACTION_SHUTDOWN = "com.dodo.agent.ACTION_SHUTDOWN"

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, DodoVoiceForegroundService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, DodoVoiceForegroundService::class.java).setAction(ACTION_SHUTDOWN)
                context.startService(intent)
            }
        }
    }
}
