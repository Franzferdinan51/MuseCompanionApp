package dev.musecompanion.muse_companion.voice

import android.content.Context
import dev.musecompanion.muse_companion.phone.BridgeResult
import dev.musecompanion.muse_companion.phone.MuseBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

enum class WakeWordStatus { OFF, NO_PERMISSION, LOADING, ERROR, LISTENING, PAUSED }

/**
 * openWakeWord streaming inference (port of wake_word.dart):
 *   1. melspectrogram.tflite — 16 kHz PCM -> mel frames (32 bins)
 *   2. embedding_model.tflite — 76-frame windows -> 96-dim embeddings
 *   3. hey_jarvis_v0.1.tflite — last 16 embeddings -> score 0..1
 * Audio accumulates in 1280-sample (80 ms) chunks.
 */
class OpenWakeWordEngine(private val context: Context) {
    private var melspec: Interpreter? = null
    private var embedding: Interpreter? = null
    private var classifier: Interpreter? = null

    private val rawBuffer = ArrayDeque<Int>()
    private val melspecBuffer = ArrayDeque<FloatArray>()
    private val featureBuffer = ArrayDeque<FloatArray>()
    private val remainder = ArrayDeque<Int>()
    private var framesProcessed = 0

    val isLoaded: Boolean
        get() = melspec != null && embedding != null && classifier != null

    fun load() {
        if (isLoaded) return
        melspec = Interpreter(loadAsset("wake_word/melspectrogram.tflite"))
        embedding = Interpreter(loadAsset("wake_word/embedding_model.tflite"))
        classifier = Interpreter(loadAsset("wake_word/hey_jarvis_v0.1.tflite"))
        // The melspec model takes a variable-length input; fix it to our
        // chunk size once (reflection: some TFLite builds hide the
        // resize API from Kotlin; a fixed-shape model ignores this).
        try {
            melspec!!.javaClass
                .getMethod(
                    "resizeInputTensor",
                    Int::class.javaPrimitiveType,
                    IntArray::class.java,
                )
                .invoke(melspec, 0, intArrayOf(1, FRAME_SAMPLES + MELSPEC_OVERLAP))
        } catch (_: Exception) {
        }
        melspec!!.allocateTensors()
    }

    private fun loadAsset(path: String): MappedByteBuffer {
        val afd = context.assets.openFd(path)
        FileInputStream(afd.fileDescriptor).use { input ->
            return input.channel.map(
                FileChannel.MapMode.READ_ONLY,
                afd.startOffset,
                afd.declaredLength,
            )
        }
    }

    fun reset() {
        rawBuffer.clear()
        melspecBuffer.clear()
        featureBuffer.clear()
        remainder.clear()
        framesProcessed = 0
    }

    fun close() {
        melspec?.close()
        embedding?.close()
        classifier?.close()
        melspec = null
        embedding = null
        classifier = null
        reset()
    }

    /** Feed 16 kHz int16 PCM; returns the latest score when a frame ran. */
    fun process(samples: ShortArray): Double? {
        if (!isLoaded) return null
        val input = IntArray(remainder.size + samples.size)
        var i = 0
        for (v in remainder) input[i++] = v
        for (v in samples) input[i++] = v.toInt()
        remainder.clear()

        var lastScore: Double? = null
        var offset = 0
        while (offset + FRAME_SAMPLES <= input.size) {
            val chunk = input.copyOfRange(offset, offset + FRAME_SAMPLES)
            offset += FRAME_SAMPLES
            lastScore = processChunk(chunk)
        }
        if (offset < input.size) {
            for (j in offset until input.size) remainder.addLast(input[j])
        }
        return lastScore
    }

    private fun processChunk(chunk: IntArray): Double {
        for (v in chunk) rawBuffer.addLast(v)

        // 1. Melspectrogram over the newest audio (+ overlap).
        val windowStart = maxOf(0, rawBuffer.size - FRAME_SAMPLES - MELSPEC_OVERLAP)
        val padded = FloatArray(FRAME_SAMPLES + MELSPEC_OVERLAP)
        var idx = 0
        for (v in rawBuffer) {
            if (idx >= windowStart && idx - windowStart < padded.size) {
                padded[idx - windowStart] = v.toFloat()
            }
            idx++
        }
        while (rawBuffer.size > FRAME_SAMPLES * 4) rawBuffer.removeFirst()
        val melOut = runMelspec(padded)
        for (frame in melOut) {
            for (j in frame.indices) frame[j] = frame[j] / 10f + 2f
            melspecBuffer.addLast(frame)
        }
        while (melspecBuffer.size > 970) melspecBuffer.removeFirst()

        // 2. Embeddings: 76-frame windows, step 8, from the newest frames.
        val melList = melspecBuffer.toList()
        var s = 0
        while (s < melOut.size) {
            val end = melList.size - s
            val start = end - EMBEDDING_WINDOW
            if (start >= 0) {
                featureBuffer.addLast(runEmbedding(melList.subList(start, end)))
            }
            s += EMBEDDING_STEP
        }
        while (featureBuffer.size > FEATURE_HISTORY) featureBuffer.removeFirst()

        // 3. Classifier over the last 16 embeddings.
        framesProcessed++
        if (framesProcessed <= WARMUP_FRAMES) return 0.0
        if (featureBuffer.size < CLASSIFIER_FRAMES) return 0.0
        val feats = featureBuffer.toList().takeLast(CLASSIFIER_FRAMES)
        return runClassifier(feats)
    }

    private fun runMelspec(samples: FloatArray): Array<FloatArray> {
        val interp = melspec!!
        val input = ByteBuffer.allocateDirect(4 * samples.size).order(ByteOrder.nativeOrder())
        val inFloat = input.asFloatBuffer()
        inFloat.put(samples)
        val frames = interp.getOutputTensor(0).shape()[1]
        val output = ByteBuffer.allocateDirect(4 * frames * MELSPEC_BINS).order(ByteOrder.nativeOrder())
        interp.run(input, output)
        output.rewind()
        val outFloat = output.asFloatBuffer()
        return Array(frames) { f ->
            FloatArray(MELSPEC_BINS) { b -> outFloat.get(f * MELSPEC_BINS + b) }
        }
    }

    private fun runEmbedding(window: List<FloatArray>): FloatArray {
        val interp = embedding!!
        val input = ByteBuffer.allocateDirect(4 * EMBEDDING_WINDOW * MELSPEC_BINS)
            .order(ByteOrder.nativeOrder())
        val inFloat = input.asFloatBuffer()
        for (frame in window) inFloat.put(frame)
        val output = ByteBuffer.allocateDirect(4 * EMBEDDING_DIM).order(ByteOrder.nativeOrder())
        interp.run(input, output)
        output.rewind()
        val out = FloatArray(EMBEDDING_DIM)
        output.asFloatBuffer().get(out)
        return out
    }

    private fun runClassifier(features: List<FloatArray>): Double {
        val interp = classifier!!
        val input = ByteBuffer.allocateDirect(4 * CLASSIFIER_FRAMES * EMBEDDING_DIM)
            .order(ByteOrder.nativeOrder())
        val inFloat = input.asFloatBuffer()
        for (f in features) inFloat.put(f)
        val output = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        interp.run(input, output)
        output.rewind()
        return output.asFloatBuffer().get(0).toDouble().coerceIn(0.0, 1.0)
    }

    companion object {
        const val FRAME_SAMPLES = 1280 // 80 ms at 16 kHz
        const val MELSPEC_OVERLAP = 480
        const val MELSPEC_BINS = 32
        const val EMBEDDING_WINDOW = 76
        const val EMBEDDING_STEP = 8
        const val EMBEDDING_DIM = 96
        const val FEATURE_HISTORY = 120
        const val CLASSIFIER_FRAMES = 16
        const val WARMUP_FRAMES = 5
    }
}

/**
 * Wake word service: bridge PCM stream + engine + lifecycle
 * (port of WakeWordService). Detection debounce: 2 s.
 */
class WakeWordService(
    context: Context,
    private val bridge: MuseBridge,
    private val onDetected: () -> Unit,
) {
    private val engine = OpenWakeWordEngine(context)

    private val _status = MutableStateFlow(WakeWordStatus.OFF)
    val status: StateFlow<WakeWordStatus> = _status.asStateFlow()

    @Volatile
    private var wanted = false
    @Volatile
    private var threshold = 0.5
    @Volatile
    private var lastDetectionMs = 0L
    @Volatile
    private var streaming = false

    fun sync(enabled: Boolean, sensitivity: Double) {
        wanted = enabled
        threshold = thresholdFor(sensitivity)
        if (!enabled) {
            stop()
            return
        }
        if (streaming) return
        _status.value = WakeWordStatus.LOADING
        try {
            engine.load()
        } catch (e: Exception) {
            _status.value = WakeWordStatus.ERROR
            return
        }
        streaming = true
        bridge.startWakeWordStream(object : BridgeResult {
            override fun success(value: Any?) {
                val bytes = value as? ByteArray ?: return
                if (!streaming) return
                val samples = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer().get(samples)
                val score = engine.process(samples) ?: return
                if (score >= threshold) {
                    val now = System.currentTimeMillis()
                    if (now - lastDetectionMs >= 2000) {
                        lastDetectionMs = now
                        onDetected()
                    }
                }
            }

            override fun error(code: String, message: String?, details: Any?) {
                _status.value = if (code == "permission") {
                    WakeWordStatus.NO_PERMISSION
                } else {
                    WakeWordStatus.ERROR
                }
            }

            override fun notImplemented() {
                _status.value = WakeWordStatus.ERROR
            }
        })
        _status.value = WakeWordStatus.LISTENING
    }

    fun pause() {
        if (!wanted) return
        bridge.stopWakeWordStream()
        streaming = false
        _status.value = WakeWordStatus.PAUSED
    }

    fun resume() {
        if (!wanted || streaming) return
        sync(true, sensitivityFromThreshold(threshold))
    }

    fun stop() {
        bridge.stopWakeWordStream()
        streaming = false
        engine.reset()
        _status.value = WakeWordStatus.OFF
    }

    companion object {
        /** Sensitivity 0..1 -> threshold (50% == 0.5, openWakeWord default). */
        fun thresholdFor(sensitivity: Double): Double {
            val s = sensitivity.coerceIn(0.0, 1.0)
            return (0.8 - s * 0.6).coerceIn(0.1, 0.9)
        }

        private fun sensitivityFromThreshold(threshold: Double): Double =
            ((0.8 - threshold) / 0.6).coerceIn(0.0, 1.0)
    }
}
