package dev.musecompanion.muse_companion.protocol

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Chat turns on a Muse gadget session — port of chat_events.dart. */

const val CHAT_SUBSCRIBE_PATH = "/chat/subscribe"

class ChatAttachment(
    val mimeType: String,
    val filename: String,
    val bytes: ByteArray,
)

class ChatEvent(
    val event: String,
    val seq: Int?,
    val payload: JSONObject,
    val raw: JSONObject,
)

/**
 * Body of POST /chat/stream. All turns use output_modality "text";
 * voice notes send the transcript as the message with the WAV attached.
 */
fun buildChatRequest(
    message: String,
    deviceId: String,
    sessionId: String? = null,
    attachments: List<ChatAttachment> = emptyList(),
): JSONObject {
    val body = JSONObject()
    body.put("message", message)
    body.put("output_modality", "text")
    body.put("device_id", deviceId)
    if (!sessionId.isNullOrEmpty()) body.put("session_id", sessionId)
    if (attachments.isNotEmpty()) {
        val items = JSONArray()
        for (item in attachments) {
            val entry = JSONObject()
            entry.put("type", "file")
            entry.put("mime_type", item.mimeType)
            entry.put("filename", item.filename)
            entry.put(
                "data_base64",
                Base64.encodeToString(item.bytes, Base64.NO_WRAP),
            )
            items.put(entry)
        }
        body.put("items", items)
    }
    return body
}

/** Splits a byte stream into chat events, keeping split UTF-8 intact. */
class NdjsonEventDecoder {
    private val buffer = ByteArrayOutputStream()
    private var sequence = 0

    fun add(data: ByteArray): List<ChatEvent> {
        buffer.write(data)
        val events = mutableListOf<ChatEvent>()
        val bytes = buffer.toByteArray()
        var start = 0
        var i = 0
        while (i < bytes.size) {
            if (bytes[i] == 0x0A.toByte()) {
                val line = String(bytes, start, i - start, Charsets.UTF_8)
                val event = parseChatEventLine(line, sequence)
                if (event != null) {
                    if (event.seq != null) sequence = event.seq
                    events.add(event)
                }
                start = i + 1
            }
            i++
        }
        buffer.reset()
        if (start < bytes.size) buffer.write(bytes, start, bytes.size - start)
        if (buffer.size() > 1024 * 1024) {
            buffer.reset()
            throw IllegalStateException("chat event exceeds size limit")
        }
        return events
    }

    fun flush(): List<ChatEvent> {
        if (buffer.size() == 0) return emptyList()
        val line = String(buffer.toByteArray(), Charsets.UTF_8)
        buffer.reset()
        val event = parseChatEventLine(line, sequence) ?: return emptyList()
        if (event.seq != null) sequence = event.seq
        return listOf(event)
    }
}

/** Parses one NDJSON line. Null for acks, blanks, and replays. */
fun parseChatEventLine(line: String, sequence: Int = 0): ChatEvent? {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return null
    val raw = try {
        JSONObject(trimmed)
    } catch (e: Exception) {
        return null
    }
    if (raw.optString("type") != "event") return null
    var seqValue: Int? = null
    if (raw.has("seq") && raw.get("seq") is Number) {
        seqValue = (raw.get("seq") as Number).toInt()
        if (seqValue > 0 && seqValue <= sequence) return null
    }
    val name = raw.optString("event")
    if (name.isEmpty()) return null
    val payload = raw.optJSONObject("payload") ?: JSONObject()
    return ChatEvent(name, seqValue, payload, raw)
}

private val AVATAR_KEYS = listOf(
    "avatar_url", "avatar", "image_url", "image", "portrait_url",
    "portrait", "character_url", "character_image", "picture_url",
    "picture", "photo_url", "photo", "icon_url",
)

/** Pulls a character image URL out of a GET /identity result, if any. */
fun avatarUrlFromIdentity(result: JSONObject): String? {
    urlForKeys(result)?.let { return it }
    val keys = result.keys()
    while (keys.hasNext()) {
        val value = result.get(keys.next())
        if (value is JSONObject) {
            urlForKeys(value)?.let { return it }
        } else if (value is JSONArray) {
            for (i in 0 until value.length()) {
                val item = value.optJSONObject(i) ?: continue
                urlForKeys(item)?.let { return it }
            }
        }
    }
    return null
}

private fun urlForKeys(map: JSONObject): String? {
    val keys = map.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (key.lowercase() !in AVATAR_KEYS) continue
        val url = asImageUrl(map.get(key))
        if (url != null) return url
    }
    return null
}

private fun asImageUrl(value: Any?): String? {
    if (value !is String || value.isEmpty()) return null
    if (value.startsWith("https://") || value.startsWith("http://")) return value
    if (value.startsWith("data:image/") || value.startsWith("data:model/")) return value
    return null
}

private val REPLY_IMAGE_EXTENSIONS = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif")

/** The first https image URL in a finished chat reply, if any. */
fun httpsImageUrlInReply(text: String): String? {
    val lower = text.lowercase()
    var from = 0
    while (from < lower.length) {
        val at = lower.indexOf("https://", from)
        if (at < 0) return null
        val raw = trimUrlTail(text.substring(at, urlEnd(text, at)))
        val uri = try {
            java.net.URI(raw)
        } catch (e: Exception) {
            null
        }
        if (uri != null && uri.scheme == "https" && !uri.host.isNullOrEmpty() &&
            isReplyImagePath(uri.path ?: "")
        ) {
            return raw
        }
        from = at + "https://".length
    }
    return null
}

private fun urlEnd(text: String, start: Int): Int {
    var i = start
    while (i < text.length) {
        val c = text[i]
        if (c.code <= 32 || c == '"' || c == '\'' || c == '<' || c == '>') break
        i++
    }
    return i
}

private fun trimUrlTail(raw: String): String {
    var value = raw
    while (value.isNotEmpty()) {
        val last = value.last()
        if (".,;:!?".contains(last)) {
            value = value.dropLast(1)
            continue
        }
        if (last == ')' && unbalanced(value, '(', ')')) {
            value = value.dropLast(1)
            continue
        }
        if (last == ']' && unbalanced(value, '[', ']')) {
            value = value.dropLast(1)
            continue
        }
        break
    }
    return value
}

private fun unbalanced(value: String, open: Char, close: Char): Boolean {
    var depth = 0
    for (char in value) {
        if (char == open) depth++ else if (char == close) depth--
    }
    return depth < 0
}

private fun isReplyImagePath(path: String): Boolean {
    val lower = path.lowercase()
    return REPLY_IMAGE_EXTENSIONS.any { lower.endsWith(it) }
}
