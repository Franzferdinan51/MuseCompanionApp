package dev.musecompanion.muse_companion.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import dev.musecompanion.muse_companion.data.SecureStore
import dev.musecompanion.muse_companion.data.SettingsStore
import dev.musecompanion.muse_companion.phone.BridgeResult
import dev.musecompanion.muse_companion.phone.MuseBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Adapts the callback-style BridgeResult to a suspending call. */
suspend fun awaitBridge(block: (BridgeResult) -> Unit): Any? =
    suspendCancellableCoroutine { cont ->
        block(object : BridgeResult {
            override fun success(value: Any?) {
                if (cont.isActive) cont.resume(value)
            }

            override fun error(code: String, message: String?, details: Any?) {
                if (cont.isActive) {
                    cont.resumeWithException(IllegalStateException(message ?: code))
                }
            }

            override fun notImplemented() {
                if (cont.isActive) {
                    cont.resumeWithException(UnsupportedOperationException("not implemented"))
                }
            }
        })
    }

/**
 * Plays spoken-reply WAV bytes from the gateway (port of the Dart
 * audioplayers path): a short-lived MediaPlayer over a temp file.
 */
class SpokenPlayer(private val context: Context) {
    private var player: MediaPlayer? = null

    @Synchronized
    fun playWav(wav: ByteArray) {
        stop()
        try {
            val file = File(context.cacheDir, "spoken_reply.wav")
            file.writeBytes(wav)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { stop() }
            mp.setOnErrorListener { _, _, _ -> stop(); true }
            mp.prepare()
            mp.start()
            player = mp
        } catch (_: Exception) {
            // Playback is best-effort; the text reply is already on screen.
        }
    }

    @Synchronized
    fun stop() {
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
    }
}

/**
 * Plays raw PCM16 through an AudioTrack (used by the local/OpenRouter
 * TTS paths when they return PCM, and as a fallback player).
 */
class PcmPlayer {
    @Volatile
    private var track: AudioTrack? = null

    fun play(pcm: ByteArray, rate: Int) {
        stop()
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(pcm.size, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        t.play()
        t.write(pcm, 0, pcm.size)
    }

    fun stop() {
        try {
            track?.stop()
        } catch (_: Exception) {
        }
        try {
            track?.release()
        } catch (_: Exception) {
        }
        track = null
    }
}

/**
 * Routes text-to-speech by the voice_provider setting (port of
 * openrouter_tts.dart + the bridge TTS path):
 *  - "android" (default): the phone bridge's Android TTS.
 *  - "openrouter": OpenRouter /api/v1/audio/speech with the stored key.
 *  - "local": an OpenAI-style /v1/audio/speech on the configured base.
 */
class TtsRouter(
    private val context: Context,
    private val bridge: MuseBridge,
    private val settings: SettingsStore,
    private val secure: SecureStore,
    private val spokenPlayer: SpokenPlayer,
) {
    private val http = OkHttpClient()
    private val pcmPlayer = PcmPlayer()

    suspend fun speak(text: String) {
        if (text.isBlank()) return
        val s = settings.loadSettings()
        if (!s.speakReplies) return
        when (s.voiceProvider) {
            "openrouter" -> {
                val key = secure.read(SecureStore.KEY_OPENROUTER_API_KEY)
                if (!key.isNullOrEmpty()) {
                    if (speakOpenAiStyle(
                            url = "https://openrouter.ai/api/v1/audio/speech",
                            key = key,
                            model = s.openRouterModel ?: "",
                            voice = s.openRouterVoice,
                            text = text,
                        )
                    ) return
                }
                speakAndroid(text)
            }
            "local" -> {
                val base = (s.localTtsBase ?: "").trimEnd('/')
                if (base.isNotEmpty()) {
                    if (speakOpenAiStyle(
                            url = "$base/v1/audio/speech",
                            key = "not-needed",
                            model = "",
                            voice = s.openRouterVoice,
                            text = text,
                        )
                    ) return
                }
                speakAndroid(text)
            }
            else -> speakAndroid(text)
        }
    }

    private suspend fun speakAndroid(text: String) {
        val s = settings.loadSettings()
        val voice = s.speechVoice
        if (!voice.isNullOrEmpty()) {
            runCatching {
                awaitBridge { r -> bridge.callDirect("setSpeechVoice", mapOf("name" to voice), r) }
            }
        }
        runCatching {
            awaitBridge { r -> bridge.callDirect("speak", mapOf("text" to text), r) }
        }
    }

    /** OpenAI-style speech endpoint; plays the returned audio bytes. */
    private suspend fun speakOpenAiStyle(
        url: String,
        key: String,
        model: String,
        voice: String?,
        text: String,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject()
                .put("input", text)
                .put("response_format", "mp3")
            if (model.isNotEmpty()) body.put("model", model)
            if (!voice.isNullOrEmpty()) body.put("voice", voice)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val bytes = response.body?.bytes() ?: return@withContext false
                if (bytes.isEmpty()) return@withContext false
                playAudioBytes(bytes)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun playAudioBytes(bytes: ByteArray) {
        // MP3/WAV containers both play through the WAV temp-file player
        // path (MediaPlayer sniffs the container itself).
        spokenPlayer.playWav(bytes)
    }

    fun stop() {
        spokenPlayer.stop()
        pcmPlayer.stop()
        bridge.callDirect("stopSpeak", emptyMap(), object : BridgeResult {
            override fun success(value: Any?) = Unit
            override fun error(code: String, message: String?, details: Any?) = Unit
            override fun notImplemented() = Unit
        })
    }
}

/**
 * Hold-to-talk / timed recording through the phone bridge
 * (startRecording/stopRecording return WAV bytes at 16 kHz).
 */
class VoiceRecorder(private val bridge: MuseBridge) {

    @Volatile
    var recording: Boolean = false
        private set

    fun start() {
        bridge.callDirect("startRecording", emptyMap(), object : BridgeResult {
            override fun success(value: Any?) {
                recording = true
            }

            override fun error(code: String, message: String?, details: Any?) {
                recording = false
            }

            override fun notImplemented() {
                recording = false
            }
        })
    }

    suspend fun stop(): ByteArray? {
        recording = false
        val value = runCatching {
            awaitBridge { r -> bridge.callDirect("stopRecording", emptyMap(), r) }
        }.getOrNull()
        return value as? ByteArray
    }

    suspend fun amplitude(): Double {
        val value = runCatching {
            awaitBridge { r -> bridge.callDirect("recordingAmplitude", emptyMap(), r) }
        }.getOrNull()
        return (value as? Number)?.toDouble() ?: 0.0
    }

    /** Timed one-shot recording (voice.listen): clamps to 1..20 s. */
    suspend fun recordWav(seconds: Int): ByteArray? {
        val clamped = seconds.coerceIn(1, 20)
        val value = runCatching {
            awaitBridge { r ->
                bridge.callDirect("recordWav", mapOf("seconds" to clamped), r)
            }
        }.getOrNull()
        return value as? ByteArray
    }
}

/** Simple deferred-based bridge call helper for one-shot results. */
suspend fun <T> bridgeCall(block: (BridgeResult) -> Unit): T? {
    val deferred = CompletableDeferred<Any?>()
    block(object : BridgeResult {
        override fun success(value: Any?) {
            deferred.complete(value)
        }

        override fun error(code: String, message: String?, details: Any?) {
            deferred.completeExceptionally(IllegalStateException(message ?: code))
        }

        override fun notImplemented() {
            deferred.completeExceptionally(UnsupportedOperationException("not implemented"))
        }
    })
    @Suppress("UNCHECKED_CAST")
    return deferred.await() as T?
}
