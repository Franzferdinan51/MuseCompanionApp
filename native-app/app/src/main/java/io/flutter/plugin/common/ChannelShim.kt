package io.flutter.plugin.common

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Minimal in-process stand-ins for the Flutter plugin channel types.
 *
 * The companion's Kotlin bridges (PhoneBridge, GadgetBlePeripheral
 * wiring) were written against Flutter's MethodChannel/EventChannel.
 * The native port keeps those bridge files byte-identical and routes
 * their channel calls through this hub instead: [ChannelHub.invoke]
 * plays the role Dart used to play.
 */
class BinaryMessenger

class MethodCall(val method: String, val arguments: Any?) {
    @Suppress("UNCHECKED_CAST")
    fun <T> argument(key: String): T? {
        val args = arguments as? Map<*, *> ?: return null
        return args[key] as? T
    }
}

class MethodChannel(
    @Suppress("UNUSED_PARAMETER") messenger: BinaryMessenger,
    val name: String,
) {
    interface Result {
        fun success(result: Any?)
        fun error(errorCode: String, errorMessage: String?, errorDetails: Any?)
        fun notImplemented()
    }

    @Volatile
    var handler: ((MethodCall, Result) -> Unit)? = null
        private set

    fun setMethodCallHandler(handler: (MethodCall, Result) -> Unit) {
        this.handler = handler
        ChannelHub.registerMethodChannel(this)
    }
}

class EventChannel(
    @Suppress("UNUSED_PARAMETER") messenger: BinaryMessenger,
    val name: String,
) {
    interface EventSink {
        fun success(event: Any?)
        fun error(errorCode: String, errorMessage: String?, errorDetails: Any?)
        fun endOfStream()
    }

    interface StreamHandler {
        fun onListen(arguments: Any?, events: EventSink)
        fun onCancel(arguments: Any?)
    }

    @Volatile
    var streamHandler: StreamHandler? = null
        private set

    fun setStreamHandler(handler: StreamHandler) {
        this.streamHandler = handler
        ChannelHub.registerEventChannel(this)
    }
}

/** Routes channel calls between the app and the ported bridges. */
object ChannelHub {
    private val methodChannels = ConcurrentHashMap<String, MethodChannel>()
    private val eventChannels = ConcurrentHashMap<String, EventChannel>()

    fun registerMethodChannel(channel: MethodChannel) {
        methodChannels[channel.name] = channel
    }

    fun registerEventChannel(channel: EventChannel) {
        eventChannels[channel.name] = channel
    }

    class ChannelException(val code: String, message: String?) :
        Exception(message ?: code)

    /** Invoke a method on a registered channel; waits for the result. */
    fun invokeBlocking(
        channelName: String,
        method: String,
        arguments: Any?,
        timeoutMs: Long = 65_000,
    ): Any? {
        val channel = methodChannels[channelName]
            ?: throw ChannelException("missing", "no channel $channelName")
        val handler = channel.handler
            ?: throw ChannelException("missing", "no handler for $channelName")
        val future = CompletableFuture<Any?>()
        val result = object : MethodChannel.Result {
            override fun success(result: Any?) {
                future.complete(result)
            }

            override fun error(
                errorCode: String,
                errorMessage: String?,
                errorDetails: Any?,
            ) {
                future.completeExceptionally(
                    ChannelException(errorCode, errorMessage)
                )
            }

            override fun notImplemented() {
                future.completeExceptionally(
                    ChannelException("notImplemented", "$method not implemented")
                )
            }
        }
        handler(MethodCall(method, arguments), result)
        return future.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Start listening on an event channel; close the handle to stop. */
    fun listen(
        channelName: String,
        onEvent: (Any?) -> Unit,
    ): AutoCloseable {
        val channel = eventChannels[channelName]
            ?: throw ChannelException("missing", "no channel $channelName")
        val handler = channel.streamHandler
            ?: throw ChannelException("missing", "no stream handler $channelName")
        val sink = object : EventChannel.EventSink {
            override fun success(event: Any?) {
                onEvent(event)
            }

            override fun error(
                errorCode: String,
                errorMessage: String?,
                errorDetails: Any?,
            ) {
            }

            override fun endOfStream() {}
        }
        handler.onListen(null, sink)
        return AutoCloseable { handler.onCancel(null) }
    }
}
