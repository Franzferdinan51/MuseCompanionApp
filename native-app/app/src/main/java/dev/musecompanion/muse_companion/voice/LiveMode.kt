package dev.musecompanion.muse_companion.voice

import dev.musecompanion.muse_companion.data.StagePose
import dev.musecompanion.muse_companion.data.StageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Sends a finished voice note to the Muse (implemented by the app). */
interface VoiceNoteSender {
    suspend fun sendVoiceNote(wav: ByteArray)
}

/** Phases of one live session (mirrors live_mode.dart). */
enum class LivePhase { IDLE, STARTING, LISTENING, FINALIZING, THINKING, SPEAKING, PAUSED, ENDED }

/**
 * Live (hands-free) conversation mode — port of live_mode.dart:
 *
 *   LISTEN (mic open) -> 2 s of silence -> FINALIZE (mic stopped, voice
 *   note sent) -> THINK (agent working) -> SPEAK (reply playing, mic
 *   provably closed) -> LISTEN ...
 *
 * The mic is never open while the agent thinks or speaks. The session
 * auto-ends after 5 minutes without speech.
 */
class LiveMode(
    private val service: VoiceNoteSender,
    private val recorder: VoiceRecorder,
    private val stage: StageStore,
    private val scope: CoroutineScope,
) {
    private val _phase = MutableStateFlow(LivePhase.IDLE)
    val phase: StateFlow<LivePhase> = _phase.asStateFlow()

    private var job: Job? = null
    @Volatile private var lastSpeechMs: Long = 0

    fun start() {
        if (job?.isActive == true) return
        _phase.value = LivePhase.STARTING
        job = scope.launch { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        scope.launch { recorder.stop() }
        _phase.value = LivePhase.ENDED
        stage.setPose(StagePose.IDLE)
    }

    private suspend fun loop() {
        lastSpeechMs = System.currentTimeMillis()
        while (true) {
            // LISTEN
            _phase.value = LivePhase.LISTENING
            stage.setPose(StagePose.LISTENING)
            recorder.start()
            var silentMs = 0L
            var heardSpeech = false
            while (true) {
                delay(200)
                if (!isActiveJob()) return
                val amp = recorder.amplitude()
                if (amp > SPEECH_AMPLITUDE) {
                    heardSpeech = true
                    silentMs = 0
                    lastSpeechMs = System.currentTimeMillis()
                } else {
                    silentMs += 200
                }
                if (heardSpeech && silentMs >= SILENCE_MS) break
                if (!heardSpeech && System.currentTimeMillis() - lastSpeechMs > IDLE_TIMEOUT_MS) {
                    stop()
                    return
                }
            }
            // FINALIZE
            _phase.value = LivePhase.FINALIZING
            val wav = recorder.stop()
            stage.setPose(StagePose.THINKING)
            if (wav != null && wav.isNotEmpty()) {
                service.sendVoiceNote(wav)
            }
            // THINK + SPEAK: wait for the turn to finish (pose returns to
            // IDLE via turn.end), with a hard cap.
            _phase.value = LivePhase.THINKING
            val deadline = System.currentTimeMillis() + TURN_TIMEOUT_MS
            var sawActivity = false
            while (System.currentTimeMillis() < deadline) {
                delay(250)
                if (!isActiveJob()) return
                val pose = stage.state.value.pose
                if (pose == StagePose.SPEAKING) {
                    sawActivity = true
                    _phase.value = LivePhase.SPEAKING
                } else if (sawActivity && pose == StagePose.IDLE) {
                    break
                } else if (pose == StagePose.THINKING) {
                    sawActivity = true
                }
            }
        }
    }

    private fun isActiveJob(): Boolean = job?.isActive == true

    companion object {
        const val SPEECH_AMPLITUDE = 0.02
        const val SILENCE_MS = 2000L
        const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L
        const val TURN_TIMEOUT_MS = 120_000L
    }
}
