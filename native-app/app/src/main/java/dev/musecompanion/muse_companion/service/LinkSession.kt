package dev.musecompanion.muse_companion.service

import dev.musecompanion.muse_companion.protocol.ApplicationResponse
import dev.musecompanion.muse_companion.protocol.BodyChunk
import dev.musecompanion.muse_companion.protocol.ChatAttachment
import dev.musecompanion.muse_companion.protocol.ChatEvent
import dev.musecompanion.muse_companion.protocol.DecryptedFrame
import dev.musecompanion.muse_companion.protocol.DecryptedFrameKind
import dev.musecompanion.muse_companion.protocol.Header
import dev.musecompanion.muse_companion.protocol.NdjsonEventDecoder
import dev.musecompanion.muse_companion.protocol.NoiseTransport
import dev.musecompanion.muse_companion.protocol.NoiseXXInitiator
import dev.musecompanion.muse_companion.protocol.buildChatRequest
import dev.musecompanion.muse_companion.protocol.parseInvoke
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One control session with a Muse VM — port of link_client.dart.
 * WebSocket to /v1/noise with the per-VM bearer, Noise XX inside the
 * socket, then HTTP-semantics streams: POST /link-control (register,
 * invokes, results), POST /chat/subscribe (NDJSON reply events),
 * POST /chat/stream (outbound chat), GET /identity.
 */

const val NOISE_PATH = "/v1/noise"
const val CONTROL_PATH = "/link-control"
const val CHAT_PATH = "/chat/stream"
const val IDENTITY_PATH = "/identity"
const val APP_ID = "musegadget"
const val REQUEST_TIMEOUT_MS = 60_000L
const val MAX_RESPONSE_BYTES = 1024 * 1024
const val HANDSHAKE_TIMEOUT_MS = 20_000L
const val MAX_CONCURRENT_INVOKES = 4
const val MAX_INBOUND_MESSAGE = 4 * 1024 * 1024

enum class Outcome { CLOSED, AUTH_REJECTED, FORBIDDEN, UNPAIRED, STOPPED }

fun interface PromptGateway {
    /** Ask the user; returns true when approved. */
    suspend fun request(
        serverPromptId: String,
        title: String,
        body: String,
        ttlSeconds: Int,
    ): Boolean
}

interface PromptCloser {
    fun closePrompt(serverPromptId: String)
}

class DeviceDescription(
    val nodeId: String,
    val displayName: String,
    val version: String,
    val commands: JSONObject,
    val platform: String = "android",
    val deviceFamily: String = "companion",
    val modelId: String = "companion-app",
) {
    fun registerParams(): JSONObject {
        val params = JSONObject()
        params.put("node_id", nodeId)
        params.put("display_name", displayName)
        params.put("platform", platform)
        params.put("version", version)
        params.put("device_family", deviceFamily)
        params.put("model_id", modelId)
        params.put("is_wakeup_supported", false)
        params.put("commands_v2", commands)
        return params
    }
}

fun encodeMessage(obj: JSONObject): ByteArray {
    val data = obj.toString().toByteArray(Charsets.UTF_8)
    val out = ByteArray(4 + data.size)
    ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(0, data.size)
    System.arraycopy(data, 0, out, 4, data.size)
    return out
}

/** Splits the control stream into length-prefixed JSON messages. */
class MessageDecoder {
    private val bytes = mutableListOf<Byte>()

    val isEmpty: Boolean get() = bytes.isEmpty()

    fun feed(data: ByteArray): List<JSONObject> {
        if (bytes.isEmpty() && data.isNotEmpty() &&
            (data[0] == 0x7B.toByte() || data[0] == 0x5B.toByte())
        ) {
            bareJsonMessages(data)?.let { return it }
        }
        for (b in data) bytes.add(b)
        val messages = mutableListOf<JSONObject>()
        while (bytes.size >= 4) {
            val length = (bytes[0].toInt() and 0xff) or
                ((bytes[1].toInt() and 0xff) shl 8) or
                ((bytes[2].toInt() and 0xff) shl 16) or
                ((bytes[3].toInt() and 0xff) shl 24)
            if (length < 0 || length > MAX_INBOUND_MESSAGE) {
                throw IllegalArgumentException("inbound message too large: $length")
            }
            if (bytes.size < 4 + length) break
            val raw = ByteArray(length) { bytes[4 + it] }
            repeat(4 + length) { bytes.removeAt(0) }
            if (raw.isEmpty()) continue
            try {
                val message = JSONObject(String(raw, Charsets.UTF_8))
                messages.add(message)
            } catch (e: Exception) {
                continue
            }
        }
        return messages
    }
}

private fun bareJsonMessages(data: ByteArray): List<JSONObject>? {
    val text = String(data, Charsets.UTF_8)
    try {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) return listOf(JSONObject(trimmed))
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
        return null
    } catch (e: Exception) {
        val parsed = mutableListOf<JSONObject>()
        var lines = 0
        for (line in text.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
            try {
                val decoded = JSONObject(trimmed)
                lines += 1
                parsed.add(decoded)
            } catch (e2: Exception) {
                return null
            }
        }
        if (lines == 0) return null
        return parsed
    }
}

/** Pulls invoke objects out of a byte chunk (NDJSON or length-prefixed). */
fun invokeMapsIn(data: ByteArray): List<JSONObject> {
    val found = mutableListOf<JSONObject>()
    fun consider(decoded: Any?) {
        if (decoded !is JSONObject) return
        if (parseInvoke(decoded) != null) found.add(decoded)
    }
    if (data.size >= 4) {
        var offset = 0
        while (offset + 4 <= data.size) {
            val length = (data[offset].toInt() and 0xff) or
                ((data[offset + 1].toInt() and 0xff) shl 8) or
                ((data[offset + 2].toInt() and 0xff) shl 16) or
                ((data[offset + 3].toInt() and 0xff) shl 24)
            if (length <= 0 || length > MAX_INBOUND_MESSAGE) break
            if (offset + 4 + length > data.size) break
            try {
                consider(
                    JSONObject(
                        String(data, offset + 4, length, Charsets.UTF_8)
                    )
                )
            } catch (e: Exception) {
                break
            }
            offset += 4 + length
        }
    }
    val text = String(data, Charsets.UTF_8)
    for (line in text.split('\n')) {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) continue
        try {
            consider(JSONObject(trimmed))
        } catch (e: Exception) {
            continue
        }
    }
    return found
}

fun noiseUrl(noiseHost: String, vmId: String): String {
    val encoded = java.net.URLEncoder.encode(vmId, "UTF-8")
        .replace("+", "%20")
    return "wss://$noiseHost$NOISE_PATH?vm_id=$encoded"
}

fun newUuid(): String {
    val random = SecureRandom()
    val bytes = ByteArray(16) { random.nextInt(256).toByte() }
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-" +
        "${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

class LinkSession(
    noiseHost: String,
    vmId: String,
    private val vmAuthToken: String,
    private val device: DeviceDescription,
    private val runCommand: suspend (String, JSONObject, Int?) -> JSONObject,
    private val userAgent: String,
    private val promptGateway: PromptGateway,
    private val promptCloser: PromptCloser,
    private val heartbeatIntervalMs: Long = 60_000,
) {
    private val url: String = noiseUrl(noiseHost, vmId)

    var onStatus: ((String) -> Unit)? = null
    var onRegistered: (() -> Unit)? = null
    var onDisplayCard: ((String, String, Int) -> Unit)? = null
    var onNotice: ((String) -> Unit)? = null
    var onWorkingStatus: ((String) -> Unit)? = null
    var onSubscribed: (() -> Unit)? = null
    var onChatEvent: ((ChatEvent) -> Unit)? = null
    var onIdentity: ((JSONObject) -> Unit)? = null

    var registeredAt: Long? = null
        private set
    var agentName: String? = null
        private set

    private class PendingRequest {
        val done = CompletableDeferred<Pair<Int, ByteArray>>()
        var status = 0
        val body = ByteArrayOutputStream()
        var onChunk: ((Int, ByteArray, Boolean) -> Unit)? = null

        fun onFrame(frame: DecryptedFrame) {
            if (done.isCompleted) return
            if (frame.kind == DecryptedFrameKind.RESET) {
                done.completeExceptionally(
                    IllegalStateException("stream reset: ${frame.reset?.reason ?: ""}")
                )
                return
            }
            val data: ByteArray
            val ended: Boolean
            if (frame.kind == DecryptedFrameKind.RESPONSE) {
                val response = frame.response!!
                status = response.status
                data = response.body ?: ByteArray(0)
                ended = response.endBody
            } else {
                val chunk = frame.bodyChunk!!
                data = chunk.data ?: ByteArray(0)
                ended = chunk.endBody
            }
            val handler = onChunk
            if (handler != null) {
                handler(status, data, ended)
                if (ended) done.complete(status to ByteArray(0))
                return
            }
            body.write(data)
            if (body.size() > MAX_RESPONSE_BYTES) {
                done.completeExceptionally(
                    IllegalArgumentException("response too large")
                )
            } else if (ended) {
                done.complete(status to body.toByteArray())
            }
        }
    }

    private val requests = ConcurrentHashMap<Long, PendingRequest>()
    private val invokeSemaphore = Semaphore(MAX_CONCURRENT_INVOKES)
    private val sendMutex = Mutex()
    private val sideDecoders = ConcurrentHashMap<Long, MessageDecoder>()

    @Volatile
    private var transport: NoiseTransport? = null

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var alive = true
    private var streamId = 0L
    private var registerId = ""
    private var subscribeAttempts = 0

    @Volatile
    private var subscribeOpen = false
    private var heartbeatJob: Job? = null

    suspend fun run(
        scope: CoroutineScope,
        stopSignal: CompletableDeferred<Unit>,
    ): Outcome {
        val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val upgradeStatus = CompletableDeferred<Int?>()
        val client = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $vmAuthToken")
            .header("User-Agent", userAgent)
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                upgradeStatus.complete(response.code)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                incoming.trySend(bytes.toByteArray())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                incoming.trySend(text.toByteArray(Charsets.UTF_8))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!upgradeStatus.isCompleted) {
                    upgradeStatus.complete(response?.code)
                }
                incoming.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                incoming.close()
            }
        }
        val ws = client.newWebSocket(request, listener)
        webSocket = ws
        val status = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { upgradeStatus.await() }
        if (status != null && (status == 401 || status == 403)) {
            ws.cancel()
            return if (status == 401) Outcome.AUTH_REJECTED else Outcome.FORBIDDEN
        }
        try {
            val noiseTransport = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) {
                handshake(incoming)
            } ?: throw IllegalStateException("handshake timed out")
            transport = noiseTransport
            openControlStream()
            val readJob = scope.launch { readLoop(incoming) }
            val stopJob = scope.launch {
                stopSignal.await()
                ws.close(1000, "stopped")
                incoming.close()
            }
            readJob.join()
            stopJob.cancel()
            return if (stopSignal.isCompleted) Outcome.STOPPED else readOutcome
        } catch (e: Exception) {
            onStatus?.invoke("session failed: ${e.message}")
            return Outcome.CLOSED
        } finally {
            alive = false
            heartbeatJob?.cancel()
            for (request in requests.values) {
                if (!request.done.isCompleted) {
                    request.done.completeExceptionally(
                        IllegalStateException("session ended")
                    )
                }
            }
            requests.clear()
            ws.close(1000, null)
        }
    }

    @Volatile
    private var readOutcome: Outcome = Outcome.CLOSED

    private suspend fun handshake(incoming: Channel<ByteArray>): NoiseTransport {
        val initiator = NoiseXXInitiator()
        initiator.initialize()
        sendRaw(initiator.writeMessage1())
        val msg2 = incoming.receive()
        initiator.readMessage2(msg2)
        sendRaw(initiator.writeMessage3())
        val (send, recv) = initiator.split()
        return NoiseTransport(send, recv)
    }

    private fun sendRaw(data: ByteArray) {
        val ws = webSocket ?: throw IllegalStateException("socket closed")
        if (!ws.send(data.toByteString())) {
            throw IllegalStateException("socket closed")
        }
    }

    private suspend fun sendFrames(frames: List<ByteArray>) {
        sendMutex.withLock {
            for (frame in frames) sendRaw(frame)
        }
    }

    private suspend fun openControlStream() {
        val t = transport!!
        val encrypted = t.startStreamRequest("POST", CONTROL_PATH)
        streamId = encrypted.streamId
        sendFrames(encrypted.frames)
        registerId = newUuid()
        val register = JSONObject()
        register.put("type", "req")
        register.put("id", registerId)
        register.put("method", "link.register")
        register.put("params", device.registerParams())
        send(register)
        onStatus?.invoke("registered")
    }

    suspend fun send(message: JSONObject) {
        val t = transport ?: return
        val frames = t.encryptBodyChunk(streamId, encodeMessage(message))
        sendFrames(frames)
    }

    /** Post a user message to the Muse (reply arrives via onChatEvent). */
    suspend fun sendChat(
        message: String,
        sessionId: String? = null,
        attachments: List<ChatAttachment> = emptyList(),
    ): JSONObject {
        val t = transport
            ?: return JSONObject().put("ok", false)
                .put("error", "not connected to the Muse")
        if (message.trim().isEmpty() && attachments.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "message is empty")
        }
        return try {
            val requestBody = buildChatRequest(
                message = message,
                deviceId = device.nodeId,
                sessionId = sessionId,
                attachments = attachments,
            )
            val body = requestBody.toString().toByteArray(Charsets.UTF_8)
            val headers = listOf(
                Header("Content-Type", "application/json"),
                Header("x-request-id", newUuid()),
                Header("x-app-id", APP_ID),
            )
            val encrypted = t.encryptHttpRequest("POST", CHAT_PATH, body, headers = headers)
            val request = PendingRequest()
            requests[encrypted.streamId] = request
            try {
                sendFrames(encrypted.frames)
                val (status, response) = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                    request.done.await()
                } ?: throw IllegalStateException("request timed out")
                var decoded: Any? = null
                if (response.isNotEmpty()) {
                    decoded = try {
                        JSONObject(String(response, Charsets.UTF_8))
                    } catch (e: Exception) {
                        var text = String(response, Charsets.UTF_8)
                        if (text.length > 2000) text = text.substring(0, 2000)
                        text
                    }
                }
                val result = JSONObject()
                result.put("ok", status in 200..299)
                result.put("status", status)
                if (decoded != null) result.put("response", decoded)
                result
            } finally {
                requests.remove(encrypted.streamId)
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "send failed")
        }
    }

    private suspend fun readLoop(incoming: Channel<ByteArray>) {
        val decoder = MessageDecoder()
        val t = transport!!
        for (raw in incoming) {
            val frame = try {
                t.decryptFrame(raw)
            } catch (e: Exception) {
                readOutcome = Outcome.CLOSED
                return
            } ?: continue
            if (frame.streamId != streamId) {
                val pending = requests[frame.streamId]
                if (pending != null) {
                    pending.onFrame(frame)
                    if (frame.kind == DecryptedFrameKind.BODY_CHUNK ||
                        frame.kind == DecryptedFrameKind.RESPONSE
                    ) {
                        val bytes = if (frame.kind == DecryptedFrameKind.BODY_CHUNK) {
                            frame.bodyChunk?.data
                        } else {
                            frame.response?.body
                        }
                        if (bytes != null && bytes.isNotEmpty()) {
                            dispatchInvokeMaps(invokeMapsIn(bytes), frame.streamId)
                        }
                    }
                    continue
                }
                if (frame.kind == DecryptedFrameKind.BODY_CHUNK) {
                    val data = frame.bodyChunk?.data ?: ByteArray(0)
                    val side = sideDecoders.getOrPut(frame.streamId) { MessageDecoder() }
                    try {
                        val outcome = dispatchAll(side.feed(data), frame.streamId)
                        if (outcome != null) {
                            readOutcome = outcome
                            return
                        }
                    } catch (e: IllegalArgumentException) {
                        sideDecoders.remove(frame.streamId)
                    }
                }
                continue
            }
            if (frame.kind == DecryptedFrameKind.RESET) {
                readOutcome = Outcome.CLOSED
                return
            }
            val data: ByteArray
            if (frame.kind == DecryptedFrameKind.RESPONSE) {
                val response = frame.response!!
                if (response.status >= 400) {
                    readOutcome = if (response.status == 403) {
                        Outcome.FORBIDDEN
                    } else {
                        Outcome.CLOSED
                    }
                    return
                }
                data = response.body ?: ByteArray(0)
            } else {
                data = frame.bodyChunk?.data ?: ByteArray(0)
            }
            val messages = try {
                decoder.feed(data)
            } catch (e: IllegalArgumentException) {
                readOutcome = Outcome.CLOSED
                return
            }
            val outcome = dispatchAll(messages, null)
            if (outcome != null) {
                readOutcome = outcome
                return
            }
        }
        readOutcome = Outcome.CLOSED
    }

    private var sessionScope: CoroutineScope? = null

    fun attachScope(scope: CoroutineScope) {
        sessionScope = scope
    }

    private fun dispatchAll(
        messages: List<JSONObject>,
        sourceStream: Long?,
    ): Outcome? {
        for (message in messages) {
            val outcome = handle(message, sourceStream)
            if (outcome != null) return outcome
        }
        return null
    }

    private fun dispatchInvokeMaps(messages: List<JSONObject>, sourceStream: Long) {
        for (message in messages) handle(message, sourceStream)
    }

    private fun handle(message: JSONObject, sourceStream: Long?): Outcome? {
        if (handleTypedMessage(message)) return null
        val method = if (message.has("method")) message.optString("method") else null
        val eventName = if (message.has("event")) message.optString("event") else null
        if (method != null) {
            onStatus?.invoke(
                if (sourceStream == null) "in:$method" else "in:$method stream:$sourceStream"
            )
        } else if (eventName != null) {
            onStatus?.invoke("in:$eventName")
        }
        val messageId = if (message.has("id")) message.get("id").toString() else null
        if (messageId == registerId && method == null) {
            if (!message.has("error") || message.isNull("error")) {
                registeredAt = System.currentTimeMillis()
                onRegistered?.invoke()
                val scope = sessionScope
                if (scope != null) {
                    scope.launch { send(JSONObject().put("method", "link.heartbeat")) }
                    heartbeatJob?.cancel()
                    heartbeatJob = scope.launch {
                        while (alive) {
                            delay(heartbeatIntervalMs)
                            try {
                                send(JSONObject().put("method", "link.heartbeat"))
                            } catch (e: Exception) {
                                break
                            }
                        }
                    }
                    scope.launch { openChatSubscription() }
                }
                requestIdentity()
            }
            return null
        }
        val event = if (message.has("event")) message.optString("event") else null
        if (event == "link.unpaired" || event == "node.unpaired") {
            return Outcome.UNPAIRED
        }
        val parsed = parseInvoke(message)
        if (parsed != null) {
            val scope = sessionScope
            if (scope != null) {
                scope.launch { invoke(parsed, sourceStream) }
            }
        }
        return null
    }

    private fun handleTypedMessage(message: JSONObject): Boolean {
        val type = if (message.has("type")) message.optString("type") else null
            ?: return false
        when (type) {
            "prompt" -> {
                val id = message.optString("id")
                if (id.isEmpty()) return true
                val title = message.optString("title").ifEmpty { "Confirm?" }
                val text = message.optString("text")
                val ttlS = if (message.has("ttl_s")) {
                    message.optInt("ttl_s", 300)
                } else {
                    300
                }
                onStatus?.invoke("in:prompt:$id")
                val scope = sessionScope
                if (scope != null) {
                    scope.launch {
                        val approved = promptGateway.request(
                            id, title, text, ttlS.coerceIn(5, 600),
                        )
                        val reply = JSONObject()
                        reply.put("type", "prompt.reply")
                        reply.put("id", id)
                        reply.put("answer", if (approved) "yes" else "no")
                        try {
                            send(reply)
                        } catch (e: Exception) {
                            // Session ended; nothing to answer.
                        }
                        onStatus?.invoke("prompt:$id:${if (approved) "yes" else "no"}")
                    }
                }
                return true
            }
            "prompt.close" -> {
                val id = message.optString("id")
                if (id.isNotEmpty()) {
                    promptCloser.closePrompt(id)
                    onStatus?.invoke("in:prompt.close:$id")
                }
                return true
            }
            "display" -> {
                val title = message.optString("title")
                val body = message.optString("body")
                val ttlS = if (message.has("ttl_s")) message.optInt("ttl_s", 0) else 0
                onStatus?.invoke("in:display")
                onDisplayCard?.invoke(title, body, ttlS)
                return true
            }
            "notice" -> {
                val text = message.optString("text")
                onStatus?.invoke("in:notice")
                onNotice?.invoke(text)
                return true
            }
            "status" -> {
                val text = message.optString("text")
                onWorkingStatus?.invoke(text)
                return true
            }
        }
        return false
    }

    private suspend fun invoke(
        invoke: dev.musecompanion.muse_companion.protocol.ParsedInvoke,
        sourceStream: Long?,
    ) {
        onStatus?.invoke("invoke:${invoke.command}")
        invokeSemaphore.acquire()
        val result: JSONObject = try {
            if (invoke.command.isEmpty()) {
                JSONObject().put("ok", false).put("error", "invoke had no command")
            } else {
                val budget = (invoke.timeoutMs ?: 30000).coerceIn(1000, 120000)
                withTimeoutOrNull(budget.toLong()) {
                    runCommand(invoke.command, invoke.params, invoke.timeoutMs)
                } ?: JSONObject().put("ok", false)
                    .put("error", "command timed out on the phone")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "command failed")
        } finally {
            invokeSemaphore.release()
        }
        val reply = JSONObject()
        reply.put("method", "link.result")
        reply.put("id", invoke.id)
        if (invoke.replyType != null) reply.put("type", invoke.replyType)
        val keys = result.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            reply.put(key, result.get(key))
        }
        try {
            send(reply)
            if (sourceStream != null && sourceStream != streamId) {
                val t = transport
                if (t != null) {
                    val frames = t.encryptBodyChunk(sourceStream, encodeMessage(reply))
                    sendFrames(frames)
                }
            }
            val ok = result.optBoolean("ok", false)
            onStatus?.invoke("result:${invoke.command}:${if (ok) "ok" else "error"}")
        } catch (e: Exception) {
            onStatus?.invoke("result failed: ${e.message}")
        }
    }

    private fun requestIdentity() {
        val scope = sessionScope ?: return
        scope.launch {
            try {
                val t = transport ?: return@launch
                val encrypted = t.encryptHttpRequest("GET", IDENTITY_PATH)
                val request = PendingRequest()
                requests[encrypted.streamId] = request
                try {
                    sendFrames(encrypted.frames)
                    val (status, response) = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                        request.done.await()
                    } ?: return@launch
                    if (status == 200 && response.isNotEmpty()) {
                        val decoded = JSONObject(String(response, Charsets.UTF_8))
                        val result = decoded.optJSONObject("result") ?: return@launch
                        val name = result.optString("name")
                        if (name.isNotEmpty()) {
                            agentName = name
                            onStatus?.invoke("identity:$name")
                        }
                        onIdentity?.invoke(result)
                    }
                } finally {
                    requests.remove(encrypted.streamId)
                }
            } catch (e: Exception) {
                // Identity is best-effort.
            }
        }
    }

    private suspend fun openChatSubscription() {
        if (subscribeOpen || transport == null || webSocket == null) return
        if (subscribeAttempts >= 3) return
        subscribeAttempts += 1
        val t = transport!!
        val body = "{}".toByteArray(Charsets.UTF_8)
        val headers = listOf(
            Header("Content-Type", "application/json"),
            Header("Accept", "application/x-ndjson"),
            Header("x-request-id", newUuid()),
            Header("x-app-id", APP_ID),
        )
        val encrypted = t.encryptHttpRequest(
            "POST",
            dev.musecompanion.muse_companion.protocol.CHAT_SUBSCRIBE_PATH,
            body,
            headers = headers,
        )
        val request = PendingRequest()
        val decoder = NdjsonEventDecoder()
        request.onChunk = { status, data, ended ->
            if (status >= 400) {
                onStatus?.invoke("subscribe:$status")
            } else {
                if (data.isNotEmpty()) {
                    try {
                        for (event in decoder.add(data)) {
                            onChatEvent?.invoke(event)
                        }
                    } catch (e: IllegalStateException) {
                        onStatus?.invoke("subscribe:${e.message}")
                    }
                }
                if (ended) {
                    for (event in decoder.flush()) {
                        onChatEvent?.invoke(event)
                    }
                    subscribeOpen = false
                }
            }
        }
        requests[encrypted.streamId] = request
        subscribeOpen = true
        var announced = false
        try {
            sendFrames(encrypted.frames)
            onStatus?.invoke("subscribed")
            announced = true
            onSubscribed?.invoke()
            request.done.await()
        } catch (e: Exception) {
            onStatus?.invoke("subscribe ended: ${e.message}")
        } finally {
            requests.remove(encrypted.streamId)
            subscribeOpen = false
        }
        if (!announced && subscribeAttempts >= 3) {
            onSubscribed?.invoke()
        }
        if (alive && registeredAt != null && subscribeAttempts < 3) {
            delay(1000)
            if (alive && registeredAt != null) {
                openChatSubscription()
            }
        }
    }
}
