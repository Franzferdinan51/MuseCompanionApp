package dev.musecompanion.muse_companion.phone

import io.flutter.plugin.common.ChannelHub
import java.util.concurrent.Executors

/**
 * App-side facade over the ported PhoneBridge.
 *
 * The Flutter build's PhoneBridge registers on the MethodChannel
 * `dev.musecompanion/phone`; Dart called it, and the native port's
 * [ChannelHub] plays Dart's role. This facade restores the callback
 * surface the executor / voice code was written against
 * (callDirect / runCommand / wake-word stream), running the blocking
 * channel calls on a background pool.
 */
class MuseBridge {
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "muse-bridge").apply { isDaemon = true }
    }

    @Volatile
    private var wakeHandle: AutoCloseable? = null

    fun callDirect(method: String, args: Map<String, Any?>, result: BridgeResult) {
        pool.execute {
            try {
                val value = ChannelHub.invokeBlocking(PHONE_CHANNEL, method, args)
                result.success(value)
            } catch (e: ChannelHub.ChannelException) {
                if (e.code == "notImplemented") {
                    result.notImplemented()
                } else {
                    result.error(e.code, e.message, null)
                }
            } catch (e: Exception) {
                result.error("phone", e.message ?: e.javaClass.simpleName, null)
            }
        }
    }

    /** The bridge's `run` method: dispatch one phone or usb command. */
    fun runCommand(name: String, params: Map<String, Any?>, result: BridgeResult) {
        callDirect("run", mapOf("command" to name, "params" to params), result)
    }

    /** Subscribe to the wake-word PCM event channel. */
    fun startWakeWordStream(events: BridgeResult) {
        stopWakeWordStream()
        wakeHandle = try {
            ChannelHub.listen(WAKE_WORD_CHANNEL) { event -> events.success(event) }
        } catch (e: Exception) {
            events.error("audio", e.message, null)
            null
        }
    }

    fun stopWakeWordStream() {
        try {
            wakeHandle?.close()
        } catch (_: Exception) {
        }
        wakeHandle = null
    }

    companion object {
        const val PHONE_CHANNEL = "dev.musecompanion/phone"
        const val WAKE_WORD_CHANNEL = "dev.musecompanion/phone/wake_word_audio"
    }
}
