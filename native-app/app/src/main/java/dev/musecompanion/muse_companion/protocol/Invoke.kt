package dev.musecompanion.muse_companion.protocol

import org.json.JSONObject

/** Invoke parsing — port of invoke.dart (all three wire shapes). */

private val CONTROL_METHODS = setOf(
    "link.register", "link.heartbeat", "link.result", "link.ping",
)

class ParsedInvoke(
    /** Original id (string or number) so the reply matches what the VM sent. */
    val id: Any,
    val command: String,
    val params: JSONObject,
    val timeoutMs: Int?,
    /** "res" when the request was a typed req, so the reply carries type. */
    val replyType: String?,
)

fun parseInvoke(message: JSONObject): ParsedInvoke? {
    val method = if (message.has("method")) message.optString("method") else null
    if (!message.has("id") || message.isNull("id")) return null
    val rawId = message.get("id")
    if (rawId !is String && rawId !is Number) return null
    if (rawId.toString().isEmpty()) return null
    val id: Any = if (rawId is Double && rawId % 1.0 == 0.0) rawId.toLong() else rawId

    val wrapped = method == "link.invoke" || method == "device.invoke" ||
        method == "invoke"
    var command: Any? = if (message.has("command")) message.get("command") else null
    var params: Any? = if (message.has("params")) message.get("params") else null
    if (wrapped) {
        if (command !is String || command.isEmpty()) {
            val paramsMap = params as? JSONObject
            if (paramsMap != null) {
                val nested = listOf("command", "name", "method")
                    .firstNotNullOfOrNull { key ->
                        paramsMap.optString(key).ifEmpty { null }
                    }
                if (nested != null) {
                    command = nested
                    val inner = listOf("params", "args", "arguments")
                        .firstNotNullOfOrNull { key ->
                            paramsMap.optJSONObject(key)
                        }
                    params = inner ?: JSONObject()
                }
            }
        }
    } else if (method != null && method.contains(".") &&
        method !in CONTROL_METHODS
    ) {
        command = method
    } else {
        return null
    }
    val name = command as? String ?: ""
    if (name.isEmpty() && !wrapped) return null
    val type = if (message.has("type")) message.optString("type") else null
    val timeoutRaw = when {
        message.has("timeout_ms") && !message.isNull("timeout_ms") ->
            message.get("timeout_ms")
        message.has("timeout") && !message.isNull("timeout") ->
            message.get("timeout")
        else -> null
    }
    return ParsedInvoke(
        id = id,
        command = name,
        params = params as? JSONObject ?: JSONObject(),
        timeoutMs = (timeoutRaw as? Number)?.let {
            Math.round(it.toDouble()).toInt()
        },
        replyType = if (type == "req") "res" else null,
    )
}
