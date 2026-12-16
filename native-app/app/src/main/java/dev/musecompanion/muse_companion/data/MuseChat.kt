package dev.musecompanion.muse_companion.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Captions for the companion screen — port of captions.dart. */

const val CAPTION_LIMIT = 240
const val SPOKEN_LIMIT = 500

fun captionFromReply(text: String): String = clipText(cleanText(text), CAPTION_LIMIT)

fun speakableReply(text: String): String = clipText(cleanText(text), SPOKEN_LIMIT)

private fun clipText(text: String, limit: Int): String {
    if (text.length <= limit) return text
    return text.substring(0, limit - 1).trimEnd() + "…"
}

private fun cleanText(text: String): String {
    var value = text.replace(Regex("```[\\s\\S]*?```"), " ")
    value = value.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)")) { it.groupValues[1] }
    value = value.replace(Regex("[*_~`#>]+"), "")
    value = value.replace(Regex("\\s+"), " ").trim()
    return value
}

/** Short line for an agent.status activity code, or null when empty. */
fun activityCaption(code: String): String? {
    val key = code.trim().lowercase().replace(' ', '_')
    if (key.isEmpty()) return null
    toolLabel(key)?.let { return it }
    val known = mapOf(
        "thinking" to "Thinking…",
        "working" to "Working…",
        "searching" to "Searching…",
        "reading" to "Reading…",
        "writing" to "Writing…",
        "listening" to "Listening…",
        "speaking" to "Speaking…",
        "browsing" to "Looking something up…",
        "using_tool" to "Using a tool…",
        "tool" to "Using a tool…",
        "waiting" to "Waiting…",
    )
    known[key]?.let { return it }
    val words = key.split('_').filter { it.isNotEmpty() }.joinToString(" ")
    if (words.isEmpty()) return null
    return words.replaceFirstChar { it.uppercase() }
}

/** Message history for the Chat screen — port of chat.dart. */

enum class ChatStatus { SENDING, SENT, FAILED, QUEUED }
enum class ChatRole { USER, ASSISTANT }

data class ChatMessage(
    val id: Int,
    var text: String,
    val sentAt: Long,
    var status: ChatStatus,
    var error: String = "",
    val role: ChatRole = ChatRole.USER,
    var streaming: Boolean = false,
    val serverId: String? = null,
    val attachmentBytes: ByteArray? = null,
    val attachmentMime: String? = null,
    val attachmentName: String? = null,
    val canvasDocId: String? = null,
    val canvasTitle: String? = null,
    val canvasUpdated: Boolean = false,
) {
    val hasAudio: Boolean
        get() = attachmentBytes != null && (attachmentMime ?: "").startsWith("audio/")
    val hasImage: Boolean
        get() = attachmentBytes != null && (attachmentMime ?: "").startsWith("image/")
}

class ChatHistory(private val maxMessages: Int = 100) {
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messagesFlow: StateFlow<List<ChatMessage>> = _messages
    private var nextId = 1

    var onAssistantDone: ((String) -> Unit)? = null
    var onCaption: ((String) -> Unit)? = null
    var onActivity: ((String) -> Unit)? = null
    var onHeard: ((String) -> Unit)? = null

    var activity: String = ""
        private set

    var lastReply: String? = null
        private set

    val messages: List<ChatMessage> get() = _messages.value

    val assistantStreaming: Boolean
        get() = _messages.value.any { it.role == ChatRole.ASSISTANT && it.streaming }

    private fun emit() {
        _messages.value = _messages.value.toList()
    }

    private fun add(message: ChatMessage) {
        val list = _messages.value.toMutableList()
        list.add(message)
        while (list.size > maxMessages) list.removeAt(0)
        _messages.value = list
    }

    fun addSending(
        text: String,
        attachmentBytes: ByteArray? = null,
        attachmentMime: String? = null,
        attachmentName: String? = null,
    ): Int {
        val message = ChatMessage(
            id = nextId++,
            text = text,
            sentAt = System.currentTimeMillis(),
            status = ChatStatus.SENDING,
            attachmentBytes = attachmentBytes,
            attachmentMime = attachmentMime,
            attachmentName = attachmentName,
        )
        add(message)
        return message.id
    }

    fun addLocalAssistant(text: String) {
        add(
            ChatMessage(
                id = nextId++,
                text = text,
                sentAt = System.currentTimeMillis(),
                status = ChatStatus.SENT,
                role = ChatRole.ASSISTANT,
            )
        )
        if (text.trim().isNotEmpty()) {
            lastReply = text
            onCaption?.invoke(text)
            onAssistantDone?.invoke(text)
        }
    }

    fun addCanvasCard(docId: String, title: String, updated: Boolean = false) {
        add(
            ChatMessage(
                id = nextId++,
                text = if (updated) {
                    "Updated canvas document: $title"
                } else {
                    "Canvas document: $title"
                },
                sentAt = System.currentTimeMillis(),
                status = ChatStatus.SENT,
                role = ChatRole.ASSISTANT,
                canvasDocId = docId,
                canvasTitle = title,
                canvasUpdated = updated,
            )
        )
    }

    private fun find(id: Int): ChatMessage? = _messages.value.firstOrNull { it.id == id }

    fun markSent(id: Int) {
        val message = find(id) ?: return
        message.status = ChatStatus.SENT
        message.error = ""
        emit()
    }

    fun markFailed(id: Int, error: String) {
        val message = find(id) ?: return
        message.status = ChatStatus.FAILED
        message.error = error
        emit()
    }

    fun markQueued(id: Int, error: String) {
        val message = find(id) ?: return
        message.status = ChatStatus.QUEUED
        message.error = error
        emit()
    }

    fun markRetrying(id: Int) {
        val message = find(id) ?: return
        message.status = ChatStatus.SENDING
        message.error = ""
        emit()
    }

    fun deleteMessage(id: Int): Boolean {
        val list = _messages.value.toMutableList()
        val removed = list.removeAll { it.id == id }
        if (removed) _messages.value = list
        return removed
    }

    fun findMessage(id: Int): ChatMessage? = find(id)

    fun restoreMessage(message: ChatMessage) {
        add(
            message.copy(
                id = nextId++,
                status = if (message.status == ChatStatus.SENDING) {
                    ChatStatus.SENT
                } else {
                    message.status
                },
                attachmentBytes = null,
            )
        )
    }

    fun clearAll() {
        _messages.value = emptyList()
    }

    fun search(query: String): List<ChatMessage> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return _messages.value.filter { it.text.lowercase().contains(q) }
    }

    /** Fold one /chat/subscribe event into the history. */
    fun applyServerEvent(name: String, payload: JSONObject) {
        fun text(key: String): String? =
            payload.optString(key).ifEmpty { null }
        val role = text("role") ?: text("author")
        if (role == "user" || role == "human" || name == "transcript" ||
            name == "message.user"
        ) {
            val heard = text("transcript") ?: text("display_text") ?:
                text("content") ?: text("text")
            if (heard != null) applyHeard(heard)
            return
        }
        if (name == "agent.status" || name == "task.status") {
            val code = text("activity_code") ?: text("status")
            activity = code ?: ""
            emit()
            if (code != null) onActivity?.invoke(code)
            return
        }
        val serverId = text("message_id") ?: text("id") ?: "assistant"
        when (name) {
            "delta.message_start" -> beginAssistant(serverId)
            "delta.text_append" -> {
                val chunk = text("text")
                if (chunk != null && chunk.isNotEmpty()) {
                    appendAssistant(serverId, chunk)
                }
            }
            "delta.message_done", "message.assistant" -> {
                val full = text("display_text") ?: text("content") ?: text("text")
                finishAssistant(serverId, full)
            }
        }
    }

    private fun byServer(serverId: String): ChatMessage? =
        _messages.value.firstOrNull { it.serverId == serverId }

    private fun createAssistant(serverId: String): ChatMessage {
        val message = ChatMessage(
            id = nextId++,
            text = "",
            sentAt = System.currentTimeMillis(),
            status = ChatStatus.SENDING,
            role = ChatRole.ASSISTANT,
            streaming = true,
            serverId = serverId,
        )
        add(message)
        return message
    }

    private fun beginAssistant(serverId: String) {
        if (byServer(serverId) != null) return
        createAssistant(serverId)
    }

    private fun appendAssistant(serverId: String, chunk: String) {
        val message = byServer(serverId) ?: createAssistant(serverId)
        message.text += chunk
        message.streaming = true
        message.status = ChatStatus.SENDING
        emit()
        if (message.text.trim().isNotEmpty()) onCaption?.invoke(message.text)
    }

    private fun finishAssistant(serverId: String, full: String?) {
        val message = byServer(serverId) ?: createAssistant(serverId)
        if (full != null && full.length >= message.text.length) {
            message.text = full
        }
        val finishedNow = message.streaming || message.status != ChatStatus.SENT
        message.streaming = false
        message.status = ChatStatus.SENT
        emit()
        if (message.text.trim().isNotEmpty()) {
            lastReply = message.text
            onCaption?.invoke(message.text)
        }
        if (finishedNow) onAssistantDone?.invoke(message.text)
    }

    private fun applyHeard(text: String) {
        val list = _messages.value
        for (i in list.indices.reversed()) {
            val message = list[i]
            if (message.role != ChatRole.USER) continue
            if (message.text != "Voice note") return
            message.text = text
            emit()
            onHeard?.invoke(text)
            return
        }
    }
}

/** Text-only chat persistence — port of chat_store.dart. */
class ChatStore(context: Context) {
    private val prefs = context.getSharedPreferences(
        "muse_companion_chat", Context.MODE_PRIVATE
    )

    fun save(history: ChatHistory) {
        val arr = JSONArray()
        val meta = JSONObject()
        for (message in history.messages) {
            val entry = JSONObject()
            entry.put("text", message.text)
            entry.put("sentAt", message.sentAt)
            entry.put("role", if (message.role == ChatRole.ASSISTANT) "assistant" else "user")
            entry.put("status", message.status.name.lowercase())
            message.canvasDocId?.let { entry.put("canvasDocId", it) }
            message.canvasTitle?.let { entry.put("canvasTitle", it) }
            entry.put("canvasUpdated", message.canvasUpdated)
            arr.put(entry)
            val pinned = meta.optJSONObject("pinned") ?: JSONObject()
            meta.put("pinned", pinned)
        }
        prefs.edit()
            .putString("chat_history_v1", arr.toString())
            .putString("chat_meta_v1", meta.toString())
            .apply()
    }

    fun restore(history: ChatHistory) {
        val raw = prefs.getString("chat_history_v1", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val entry = arr.getJSONObject(i)
                history.restoreMessage(
                    ChatMessage(
                        id = 0,
                        text = entry.optString("text"),
                        sentAt = entry.optLong("sentAt"),
                        status = ChatStatus.SENT,
                        role = if (entry.optString("role") == "assistant") {
                            ChatRole.ASSISTANT
                        } else {
                            ChatRole.USER
                        },
                        canvasDocId = entry.optString("canvasDocId").ifEmpty { null },
                        canvasTitle = entry.optString("canvasTitle").ifEmpty { null },
                        canvasUpdated = entry.optBoolean("canvasUpdated", false),
                    )
                )
            }
        } catch (e: Exception) {
            // Corrupt history is dropped, as in the Flutter build.
        }
    }
}

/** Offline outbox — port of outbox.dart (chat_outbox_v1). */
class ChatOutbox(context: Context) {
    private val prefs = context.getSharedPreferences(
        "muse_companion_chat", Context.MODE_PRIVATE
    )

    data class Queued(
        val messageId: Int,
        val text: String,
        val sessionId: String?,
        val attachmentMime: String?,
        val attachmentName: String?,
        val attachmentBase64: String?,
    )

    fun load(): List<Queued> {
        val raw = prefs.getString("chat_outbox_v1", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val entry = arr.getJSONObject(i)
                Queued(
                    messageId = entry.optInt("messageId"),
                    text = entry.optString("text"),
                    sessionId = entry.optString("sessionId").ifEmpty { null },
                    attachmentMime = entry.optString("attachmentMime").ifEmpty { null },
                    attachmentName = entry.optString("attachmentName").ifEmpty { null },
                    attachmentBase64 = entry.optString("attachmentBase64").ifEmpty { null },
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(queue: List<Queued>) {
        val arr = JSONArray()
        for (item in queue) {
            val entry = JSONObject()
            entry.put("messageId", item.messageId)
            entry.put("text", item.text)
            entry.put("sessionId", item.sessionId ?: "")
            entry.put("attachmentMime", item.attachmentMime ?: "")
            entry.put("attachmentName", item.attachmentName ?: "")
            entry.put("attachmentBase64", item.attachmentBase64 ?: "")
            arr.put(entry)
        }
        prefs.edit().putString("chat_outbox_v1", arr.toString()).apply()
    }
}
