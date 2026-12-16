package dev.musecompanion.muse_companion.agent

import android.content.Context
import dev.musecompanion.muse_companion.data.CanvasDoc
import dev.musecompanion.muse_companion.data.CanvasStore
import dev.musecompanion.muse_companion.data.SettingsStore
import dev.musecompanion.muse_companion.executor.CommandExecutor
import dev.musecompanion.muse_companion.service.ApprovalManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The on-device agent — port of lmstudio_client.dart + the
 * ToolsAgent loop: OpenAI tool-calling against a local LM Studio
 * server, tools backed by the same command executor the link uses.
 * SystemOne (when enabled) narrows the offered tool set; any error
 * there fails open to the full set.
 */

class LmTool(
    val name: String,
    val description: String,
    val params: JSONObject,
    val required: List<String>,
    val approvalGated: Boolean,
    val run: suspend (JSONObject) -> String,
)

class AgentMemoryStore(context: Context) {
    private val file = File(context.filesDir, "agent_memory.json")

    private fun load(): JSONObject {
        return try {
            if (file.exists()) JSONObject(file.readText()) else JSONObject()
        } catch (e: Exception) {
            JSONObject()
        }
    }

    private fun save(data: JSONObject) {
        try {
            file.writeText(data.toString())
        } catch (e: Exception) {
            // Memory is best-effort.
        }
    }

    fun remember(key: String, value: String) {
        val data = load()
        data.put(key, value)
        save(data)
    }

    fun recall(key: String): String? {
        val data = load()
        return if (data.has(key)) data.optString(key) else null
    }

    fun all(): JSONObject = load()
}

class LocalAgent(
    private val context: Context,
    private val settings: SettingsStore,
    private val executor: CommandExecutor,
    private val approvals: ApprovalManager,
    private val canvas: CanvasStore,
    private val memory: AgentMemoryStore,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val prefs = context.getSharedPreferences(
        "muse_companion_agent", Context.MODE_PRIVATE
    )

    // -- LM Studio plumbing --

    private fun base(): String = settings.current().lmStudioUrl.trimEnd('/')

    suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("${base()}/v1/models")
                .header("Authorization", "Bearer not-needed")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                val data = JSONObject(body).optJSONArray("data") ?: return@withContext emptyList()
                val ids = (0 until data.length()).mapNotNull { i ->
                    data.optJSONObject(i)?.optString("id")?.ifEmpty { null }
                }
                if (ids.isNotEmpty()) {
                    prefs.edit().putString("lm_studio_model_list_cache", JSONArray(ids).toString()).apply()
                }
                ids
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun cachedModels(): List<String> {
        val raw = prefs.getString("lm_studio_model_list_cache", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Role-based model resolution (agent role prefers a `clef` id). */
    suspend fun resolveModel(role: String): String? {
        val s = settings.current()
        val explicit = if (role == "agent") s.lmStudioAgentModel else s.lmStudioChatModel
        if (explicit.isNotEmpty()) return explicit
        if (s.lmStudioModel.isNotEmpty()) return s.lmStudioModel
        var models = listModels()
        if (models.isEmpty()) models = cachedModels()
        if (models.isNotEmpty()) {
            val picked = if (role == "agent") {
                models.firstOrNull { it.contains("clef", ignoreCase = true) } ?: models.first()
            } else {
                models.firstOrNull { !it.contains("clef", ignoreCase = true) } ?: models.first()
            }
            prefs.edit().putString("lm_studio_${role}_model_resolved", picked).apply()
            return picked
        }
        return prefs.getString("lm_studio_${role}_model_resolved", null)
    }

    private suspend fun chatCompletion(
        messages: JSONArray,
        tools: JSONArray?,
        model: String?,
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject()
        body.put("messages", messages)
        if (model != null) body.put("model", model)
        if (tools != null) {
            body.put("tools", tools)
            body.put("tool_choice", "auto")
        }
        val request = Request.Builder()
            .url("${base()}/v1/chat/completions")
            .header("Authorization", "Bearer not-needed")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw IllegalStateException("LM Studio returned ${response.code}: ${text.take(200)}")
            }
            JSONObject(text)
        }
    }

    /** One plain chat turn against LM Studio (Chat screen local mode). */
    suspend fun chat(messages: JSONArray, model: String? = null): String {
        val resolved = model ?: resolveModel("chat")
        val response = chatCompletion(messages, null, resolved)
        val choices = response.optJSONArray("choices") ?: return ""
        val message = choices.optJSONObject(0)?.optJSONObject("message")
        return message?.optString("content") ?: ""
    }

    // -- SystemOne narrowing --

    private suspend fun systemOneNarrow(task: String, tools: List<LmTool>): List<LmTool> {
        val s = settings.current()
        if (!s.systemOneEnabled) return tools
        val ranked = try {
            withContext(Dispatchers.IO) {
                val body = JSONObject().put("task", task)
                val request = Request.Builder()
                    .url("${s.systemOneUrl.trimEnd('/')}/v1/systemone/route")
                    .header("Content-Type", "application/json")
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val parsed = JSONObject(response.body?.string() ?: return@withContext null)
                    val arr = parsed.optJSONObject("route")?.optJSONArray("ranked_tools")
                        ?: parsed.optJSONArray("ranked_tools")
                        ?: return@withContext null
                    val scores = mutableMapOf<String, Double>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val id = item.optString("id")
                        if (id.isNotEmpty()) scores[id] = item.optDouble("relevance", 0.0)
                    }
                    scores
                }
            }
        } catch (e: Exception) {
            null
        } ?: return tools // fail-open

        val byName = tools.associateBy { conceptOf(it.name) }
        val scored = ranked.entries
            .mapNotNull { (id, score) -> byName[id]?.let { it to score } }
            .sortedByDescending { it.second }
        val selected = mutableSetOf<String>()
        for ((tool, score) in scored) {
            if (score >= 0.3) selected += tool.name
        }
        for ((tool, _) in scored.take(5)) selected += tool.name
        for (fallback in listOf("speak_text", "get_device_health")) {
            if (tools.any { it.name == fallback }) selected += fallback
        }
        val narrowed = tools.filter { tool ->
            tool.approvalGated || tool.name.startsWith("memory_") || tool.name in selected
        }
        return narrowed.take(64).ifEmpty { tools }
    }

    private fun conceptOf(toolName: String): String = toolName.replace('_', ' ')

    // -- Tool catalogue --

    private fun execTool(
        name: String,
        description: String,
        params: Map<String, String>,
        required: List<String> = emptyList(),
        gated: Boolean = false,
        command: String,
        mapArgs: (JSONObject) -> JSONObject = { it },
    ): LmTool {
        val properties = JSONObject()
        for ((key, type) in params) {
            properties.put(key, JSONObject().put("type", type))
        }
        return LmTool(name, description, properties, required, gated) { args ->
            val result = executor.run(command, mapArgs(args), 30_000)
            if (result.ok) {
                result.payload?.toString() ?: "{\"ok\":true}"
            } else {
                "error: ${result.error}"
            }
        }
    }

    private fun stringParams(vararg names: String): Map<String, String> =
        names.associateWith { "string" }

    fun tools(): List<LmTool> {
        val list = mutableListOf<LmTool>()
        list += execTool("take_photo", "Take a photo with the phone camera and post it to the chat.",
            stringParams("facing", "prompt"), command = "vision.capture")
        list += execTool("speak_text", "Speak text aloud on the phone.",
            stringParams("text"), listOf("text"), command = "phone.speak")
        list += execTool("get_device_health", "Battery, model, OS and app version.",
            emptyMap(), command = "device.health")
        list += execTool("get_location", "Current phone location.",
            emptyMap(), command = "phone.location")
        list += execTool("list_notifications", "Recent notifications.",
            emptyMap(), command = "phone.notifications")
        list += execTool("set_alarm", "Set an alarm (hour, minute, label).",
            mapOf("hour" to "integer", "minute" to "integer", "label" to "string"),
            listOf("hour", "minute"), gated = true, command = "phone.alarm")
        list += execTool("set_timer", "Set a countdown timer (seconds, label).",
            mapOf("seconds" to "integer", "label" to "string"),
            listOf("seconds"), gated = true, command = "phone.timer")
        list += execTool("show_notification", "Show a notification on the phone.",
            stringParams("title", "text"), listOf("text"), command = "phone.notify")
        list += execTool("open_url", "Open a URL in the browser.",
            stringParams("url"), listOf("url"), gated = true, command = "phone.open_url")
        list += execTool("launch_app", "Launch an app by package name.",
            stringParams("package"), listOf("package"), gated = true, command = "phone.launch_app")
        list += execTool("vibrate", "Vibrate the phone.",
            mapOf("milliseconds" to "integer"), command = "phone.vibrate")
        list += execTool("get_clipboard", "Read the clipboard.",
            emptyMap(), command = "phone.clipboard",
            mapArgs = { JSONObject().put("action", "get") })
        list += execTool("set_clipboard", "Write text to the clipboard.",
            stringParams("text"), listOf("text"), command = "phone.clipboard",
            mapArgs = { JSONObject().put("action", "set").put("text", it.optString("text")) })
        list += execTool("toggle_flashlight", "Turn the flashlight on or off.",
            mapOf("on" to "boolean"), command = "phone.flashlight")
        list += execTool("usb_list_devices", "List USB devices.",
            emptyMap(), command = "usb.list_devices")
        list += execTool("usb_list_volumes", "List USB storage volumes.",
            emptyMap(), command = "usb.list_volumes")
        list += execTool("usb_list_files", "List files on a USB volume.",
            stringParams("volume", "path"), command = "usb.list_files")
        list += execTool("usb_serial_list", "List USB serial devices.",
            emptyMap(), command = "usb.serial_list")
        list += execTool("file_list", "List workspace files.",
            stringParams("path"), command = "file.list")
        list += execTool("file_read", "Read a workspace file.",
            stringParams("path"), listOf("path"), command = "file.read")
        list += execTool("file_write", "Write a workspace file.",
            stringParams("path", "content"), listOf("path", "content"),
            gated = true, command = "file.write")
        list += execTool("scene_save", "Save a named scene (steps_json).",
            stringParams("id", "steps_json"), listOf("id", "steps_json"),
            gated = true, command = "scene.save")
        list += execTool("scene_list", "List saved scenes.",
            emptyMap(), command = "scene.list")
        list += execTool("scene_run", "Run a saved scene.",
            stringParams("id"), listOf("id"), gated = true, command = "scene.run")
        list += execTool("scene_delete", "Delete a saved scene.",
            stringParams("id"), listOf("id"), gated = true, command = "scene.delete")
        list += execTool("sensors_read", "Read accelerometer/gyroscope/magnetometer.",
            emptyMap(), command = "sensors.read")
        list += execTool("media_enqueue", "Enqueue a media URL.",
            stringParams("url", "title"), listOf("url"), command = "media.enqueue")
        list += execTool("media_queue", "Show the media queue.",
            emptyMap(), command = "media.queue")
        list += execTool("media_play", "Play the media queue.",
            emptyMap(), command = "media.play")
        list += execTool("media_control", "pause|resume|stop|next|previous.",
            stringParams("action"), listOf("action"), command = "media.control")
        list += execTool("display_show_card", "Show an interactive card.",
            stringParams("title", "text", "buttons_json"), listOf("title"),
            command = "display.show_card")
        list += execTool("display_card_status", "Current card status.",
            emptyMap(), command = "display.card_status")
        list += execTool("display_clear_card", "Clear the current card.",
            emptyMap(), command = "display.clear_card")
        list += execTool("vision_analyze", "OCR / barcode analysis of a workspace image.",
            stringParams("path", "mode"), listOf("path"), command = "vision.analyze")
        list += execTool("home_status", "Home Assistant / MQTT configuration status.",
            emptyMap(), command = "home.status")
        list += execTool("home_states", "Home Assistant entity states.",
            stringParams("entity_id"), command = "home.states")
        list += execTool("home_call", "Call a Home Assistant service.",
            stringParams("domain", "service", "entity_id", "data_json"),
            listOf("domain", "service"), gated = true, command = "home.call")
        list += execTool("mqtt_status", "MQTT configuration status.",
            emptyMap(), command = "mqtt.status")
        list += execTool("mqtt_publish", "Publish an MQTT message.",
            stringParams("topic", "message"), listOf("topic", "message"),
            gated = true, command = "mqtt.publish")
        list += LmTool(
            "canvas_create", "Create a canvas document (sandboxed HTML).",
            JSONObject().put("title", JSONObject().put("type", "string"))
                .put("html", JSONObject().put("type", "string")),
            listOf("title", "html"), false,
        ) { args ->
            val id = "doc-${System.currentTimeMillis()}"
            canvas.upsert(CanvasDoc(id, args.optString("title", "Canvas"),
                args.optString("html"), System.currentTimeMillis()))
            "{\"id\":\"$id\"}"
        }
        list += LmTool(
            "canvas_update", "Update a canvas document's HTML.",
            JSONObject().put("id", JSONObject().put("type", "string"))
                .put("html", JSONObject().put("type", "string")),
            listOf("id", "html"), false,
        ) { args ->
            val existing = canvas.get(args.optString("id"))
                ?: return@LmTool "error: canvas document not found"
            canvas.upsert(existing.copy(html = args.optString("html"),
                updatedAtMs = System.currentTimeMillis()))
            "{\"id\":\"${existing.id}\"}"
        }
        list += LmTool(
            "canvas_list", "List canvas documents.",
            JSONObject(), emptyList(), false,
        ) {
            val arr = JSONArray()
            for (doc in canvas.docs.value) {
                arr.put(JSONObject().put("id", doc.id).put("title", doc.title))
            }
            JSONObject().put("documents", arr).toString()
        }
        list += LmTool(
            "memory_remember", "Remember a fact under a key.",
            JSONObject().put("key", JSONObject().put("type", "string"))
                .put("value", JSONObject().put("type", "string")),
            listOf("key", "value"), false,
        ) { args ->
            memory.remember(args.optString("key"), args.optString("value"))
            "{\"remembered\":true}"
        }
        list += LmTool(
            "memory_recall", "Recall remembered facts (one key, or all).",
            JSONObject().put("key", JSONObject().put("type", "string")),
            emptyList(), false,
        ) { args ->
            val key = args.optString("key")
            if (key.isEmpty()) {
                memory.all().toString()
            } else {
                val value = memory.recall(key)
                if (value == null) "error: nothing remembered under $key"
                else JSONObject().put(key, value).toString()
            }
        }
        return list
    }

    private fun toolSpec(tool: LmTool): JSONObject {
        val function = JSONObject()
            .put("name", tool.name)
            .put("description", tool.description)
            .put("parameters", JSONObject()
                .put("type", "object")
                .put("properties", tool.params)
                .put("required", JSONArray(tool.required)))
        return JSONObject().put("type", "function").put("function", function)
    }

    // -- Agent loop --

    suspend fun runTask(task: String): JSONObject {
        val s = settings.current()
        if (!s.lmStudioEnabled) {
            return JSONObject().put("error", "LM Studio is disabled in Companion Settings")
        }
        val allTools = tools()
        val offered = systemOneNarrow(task, allTools)
        val byName = offered.associateBy { it.name }
        val model = resolveModel("agent")
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content",
            "You are the on-device agent for the Muse Companion phone app. " +
                "Use the tools to complete the user's task, then answer briefly."))
        messages.put(JSONObject().put("role", "user").put("content", task))
        val specs = JSONArray()
        for (tool in offered) specs.put(toolSpec(tool))
        var finalText = ""
        try {
            for (round in 0 until 10) {
                val response = chatCompletion(messages, specs, model)
                val choices = response.optJSONArray("choices")
                    ?: return JSONObject().put("error", "LM Studio returned no choices")
                val message = choices.optJSONObject(0)?.optJSONObject("message")
                    ?: return JSONObject().put("error", "LM Studio returned no message")
                messages.put(message)
                finalText = message.optString("content")
                val calls = message.optJSONArray("tool_calls")
                if (calls == null || calls.length() == 0) break
                for (i in 0 until calls.length()) {
                    val call = calls.optJSONObject(i) ?: continue
                    val function = call.optJSONObject("function") ?: continue
                    val name = function.optString("name")
                    val args = try {
                        JSONObject(function.optString("arguments", "{}"))
                    } catch (e: Exception) {
                        JSONObject()
                    }
                    val tool = byName[name]
                    val output: String = when {
                        tool == null -> "error: unknown tool $name"
                        tool.approvalGated && !approvals.request(
                            id = "local-$name-${System.currentTimeMillis()}",
                            title = "Local agent wants to use $name",
                            text = args.toString(),
                            toolName = name,
                            ttlSeconds = 60,
                        ) -> "denied: the user did not approve $name"
                        else -> try {
                            tool.run(args)
                        } catch (e: Exception) {
                            "error: ${e.message}"
                        }
                    }
                    messages.put(JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.optString("id"))
                        .put("content", output))
                }
            }
        } catch (e: Exception) {
            return JSONObject().put("error", e.message ?: "agent failed")
        }
        return JSONObject()
            .put("status", "done")
            .put("response", finalText)
            .put("model", model ?: JSONObject.NULL)
    }
}
