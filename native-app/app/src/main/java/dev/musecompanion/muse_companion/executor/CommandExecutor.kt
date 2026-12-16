package dev.musecompanion.muse_companion.executor

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.util.Base64
import dev.musecompanion.muse_companion.data.CardButton
import dev.musecompanion.muse_companion.data.CompanionHealth
import dev.musecompanion.muse_companion.data.InteractiveCardStore
import dev.musecompanion.muse_companion.data.MediaItem
import dev.musecompanion.muse_companion.data.MediaQueueStore
import dev.musecompanion.muse_companion.data.SceneStore
import dev.musecompanion.muse_companion.data.SecureStore
import dev.musecompanion.muse_companion.data.SensorReader
import dev.musecompanion.muse_companion.data.SettingsStore
import dev.musecompanion.muse_companion.data.StageStore
import dev.musecompanion.muse_companion.data.VisionAnalyzer
import dev.musecompanion.muse_companion.data.VisionException
import dev.musecompanion.muse_companion.data.WorkspaceFiles
import dev.musecompanion.muse_companion.integrations.HomeAssistant
import dev.musecompanion.muse_companion.integrations.HomeConfig
import dev.musecompanion.muse_companion.integrations.HomeIntegrationException
import dev.musecompanion.muse_companion.integrations.MqttPublisher
import dev.musecompanion.muse_companion.integrations.resolveMqttTopic
import dev.musecompanion.muse_companion.phone.BridgeResult
import dev.musecompanion.muse_companion.phone.MuseBridge
import dev.musecompanion.muse_companion.voice.VoiceRecorder
import dev.musecompanion.muse_companion.voice.awaitBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Port of CompanionCommandExecutor (commands.dart): runs the gadget
 * action catalogue. Returns {ok, payload} semantics: [Result.ok] with a
 * [Result.payload] the service unwraps into action.result, or an error
 * string. App-layer commands are handled here; phone.* / usb.* delegate
 * to the phone bridge's dispatch.
 */
class CommandExecutor(
    private val context: Context,
    private val bridge: MuseBridge,
    private val settings: SettingsStore,
    private val secure: SecureStore,
    private val stage: StageStore,
    private val displayCards: dev.musecompanion.muse_companion.data.CardStore,
    private val interactiveCards: InteractiveCardStore,
    private val files: WorkspaceFiles,
    private val scenes: SceneStore,
    private val mediaQueue: MediaQueueStore,
    private val sensors: SensorReader,
    private val health: CompanionHealth,
    private val vision: VisionAnalyzer,
    private val recorder: VoiceRecorder,
    /** Posts a message (with an optional attachment) to the Muse chat. */
    private val postToMuse: (message: String, attachmentPath: String?, attachmentMime: String?, attachmentName: String?) -> JSONObject,
    private val saveAttachment: (bytes: ByteArray, name: String) -> String,
    /** Runs an on-device agent task (local_ai.run_task). */
    private val runLocalTask: (suspend (String) -> JSONObject)? = null,
) {
    data class Result(val ok: Boolean, val payload: JSONObject?, val error: String?) {
        fun rawEnvelope(): JSONObject = JSONObject()
            .put("ok", ok)
            .put("payload", payload ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)
    }

    private fun ok(payload: JSONObject): Result = Result(true, payload, null)
    private fun err(message: String): Result = Result(false, null, message)

    private val http = OkHttpClient()
    private var mediaPlayer: MediaPlayer? = null
    @Volatile private var mediaState: String = "stopped"

    // -- dispatch ---------------------------------------------------------------

    suspend fun run(name: String, args: JSONObject, timeoutMs: Int?): Result {
        return try {
            when {
                name == "display.draw_url" -> drawUrl(args)
                name == "display.show_animation" -> {
                    stage.clearCharacter()
                    ok(JSONObject().put("status", "placeholder"))
                }
                name == "companion.set_status" || name == "pocket.set_status" ->
                    setStatus(args)
                name == "companion.set_display" -> setDisplay(args)
                name == "device.health" -> ok(health.health())
                name == "vision.capture" -> visionCapture(args)
                name == "voice.listen" -> voiceListen(args)
                name == "voice.stop" -> {
                    bridge.callDirect("stopSpeak", emptyMap(), NoopResult)
                    ok(JSONObject().put("status", "stopped"))
                }
                name.startsWith("file.") -> fileCommand(name, args)
                name.startsWith("scene.") -> sceneCommand(name, args, timeoutMs)
                name == "sensors.read" -> ok(sensors.read())
                name.startsWith("media.") -> mediaCommand(name, args)
                name.startsWith("display.") -> cardCommand(name, args)
                name.startsWith("home.") || name.startsWith("mqtt.") -> homeCommand(name, args)
                name == "vision.analyze" -> visionAnalyze(args)
                name == "local_ai.run_task" -> localTask(args)
                name.startsWith("usb.") -> usbCommand(name, args)
                name.startsWith("phone.") -> phoneCommand(name, args)
                else -> err("unsupported command: $name")
            }
        } catch (e: IllegalArgumentException) {
            err(e.message ?: "bad argument")
        } catch (e: VisionException) {
            err(e.message ?: "vision error")
        } catch (e: HomeIntegrationException) {
            err(e.message ?: "home integration error")
        } catch (e: Exception) {
            err(e.message ?: "command failed")
        }
    }

    // -- app-layer commands -----------------------------------------------------

    private suspend fun drawUrl(args: JSONObject): Result {
        val url = args.optString("url", "")
        if (url.isEmpty()) return err("url is required")
        val bytes: ByteArray = when {
            url.startsWith("http://") || url.startsWith("https://") ->
                withContext(Dispatchers.IO) {
                    http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@withContext null
                        }
                        resp.body?.bytes()
                    }
                } ?: return err("download failed")
            url.startsWith("data:") -> {
                val comma = url.indexOf(',')
                if (comma < 0) return err("malformed data URL")
                try {
                    Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
                } catch (_: Exception) {
                    return err("malformed data URL payload")
                }
            }
            else -> return err("url must be http(s) or a data: URL")
        }
        if (bytes.isEmpty()) return err("empty image")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        stage.setCharacter(bytes)
        return ok(
            JSONObject()
                .put("status", "drawn")
                .put("width", bounds.outWidth)
                .put("height", bounds.outHeight)
                .put("bytes", bytes.size)
                .put("cached", true)
        )
    }

    private fun setStatus(args: JSONObject): Result {
        val text = args.optString("text", "")
        if (text.isEmpty()) return err("text is required")
        val clipped = text.take(MAX_STATUS_CHARS)
        stage.setCaption(clipped)
        settings.saveStatus(clipped)
        val payload = JSONObject().put("status", "ok").put("characters", clipped.length)
        if (clipped.length < text.length) payload.put("truncated", true)
        return ok(payload)
    }

    private fun setDisplay(args: JSONObject): Result {
        val s = settings.current()
        var theme = s.theme
        var keepScreenOn = s.keepScreenOn
        var speakReplies = s.speakReplies
        if (args.has("theme")) {
            val value = args.optString("theme")
            if (value !in listOf("light", "dark", "system")) {
                return err("theme must be light, dark or system")
            }
            theme = value
        }
        if (args.has("keep_screen_on")) {
            if (args.opt("keep_screen_on") !is Boolean) {
                return err("keep_screen_on must be a boolean")
            }
            keepScreenOn = args.optBoolean("keep_screen_on")
        }
        if (args.has("speak_replies")) {
            if (args.opt("speak_replies") !is Boolean) {
                return err("speak_replies must be a boolean")
            }
            speakReplies = args.optBoolean("speak_replies")
        }
        settings.updateSettings {
            it.copy(theme = theme, keepScreenOn = keepScreenOn, speakReplies = speakReplies)
        }
        return ok(JSONObject().put("status", "ok"))
    }

    private suspend fun visionCapture(args: JSONObject): Result {
        val facing = if (args.has("facing")) cameraFacing(args)
        else settings.current().cameraFacing ?: "back"
        stage.setCaption("Looking through the camera")
        val value = awaitBridge { r ->
            bridge.callDirect("captureJpeg", mapOf("facing" to facing), r)
        }
        val bytes = value as? ByteArray ?: return err("the camera returned nothing")
        val prompt = args.optString(
            "prompt",
            "Look at this photo from the phone camera and describe what you see.",
        )
        return postSeen(prompt, bytes, "image/jpeg", "photo.jpg", "photo")
    }

    private suspend fun voiceListen(args: JSONObject): Result {
        val seconds = (args.optInt("seconds", 5)).coerceIn(1, 20)
        val wav = recorder.recordWav(seconds) ?: return err("recording failed")
        return postSeen("", wav, "audio/wav", "voice-note.wav", "voice note")
    }

    /** Mirrors _postSeen: size guards, then the chat post result. */
    private fun postSeen(
        message: String,
        bytes: ByteArray,
        mime: String,
        filename: String,
        kind: String,
    ): Result {
        if (bytes.isEmpty()) return err("the phone returned an empty $kind")
        if (bytes.size > 2 * 1024 * 1024) return err("$kind is too large to send")
        val path = saveAttachment(bytes, filename)
        val posted = postToMuse(message, path, mime, filename)
        if (posted.optBoolean("ok") != true) {
            return err(posted.optString("error", "could not post the $kind"))
        }
        return ok(
            JSONObject()
                .put("status", "posted")
                .put("kind", kind)
                .put("bytes", bytes.size)
        )
    }

    private fun cameraFacing(args: JSONObject): String {
        val requested = args.optString("facing", "")
        if (requested.isNotEmpty()) {
            val value = requested.trim().lowercase()
            if (value == "back" || value == "front") return value
            throw IllegalArgumentException("facing must be back or front")
        }
        return if (settings.current().cameraFacing == "front") "front" else "back"
    }

    // -- file.* -----------------------------------------------------------------

    private fun fileCommand(name: String, args: JSONObject): Result {
        return when (name) {
            "file.list" -> ok(JSONObject().put("entries", files.list(args.optString("path", ""))))
            "file.read" -> {
                val path = args.optString("path", "")
                if (path.isEmpty()) return err("path is required")
                if (args.optString("encoding") == "base64") {
                    val bytes = files.readBytes(path)
                    ok(
                        JSONObject()
                            .put("path", path)
                            .put("encoding", "base64")
                            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            .put("size_bytes", bytes.size)
                    )
                } else {
                    ok(
                        JSONObject()
                            .put("path", path)
                            .put("encoding", "text")
                            .put("content", files.read(path))
                    )
                }
            }
            "file.write" -> {
                val path = args.optString("path", "")
                if (path.isEmpty()) return err("path is required")
                if (!args.has("content")) return err("content is required")
                val content = args.optString("content")
                if (args.optString("encoding") == "base64") {
                    val bytes = try {
                        Base64.decode(content, Base64.DEFAULT)
                    } catch (_: Exception) {
                        return err("content is not valid base64")
                    }
                    files.writeBytes(path, bytes)
                    ok(JSONObject().put("path", path).put("size_bytes", bytes.size))
                } else {
                    val append = args.optBoolean("append", false)
                    val text = if (append) {
                        val existing = try {
                            files.read(path)
                        } catch (_: Exception) {
                            ""
                        }
                        existing + content
                    } else {
                        content
                    }
                    files.write(path, text)
                    ok(
                        JSONObject().put("path", path)
                            .put("size_bytes", text.toByteArray(Charsets.UTF_8).size)
                    )
                }
            }
            "file.delete" -> {
                val path = args.optString("path", "")
                if (path.isEmpty()) return err("path is required")
                ok(JSONObject().put("path", path).put("deleted", files.delete(path)))
            }
            else -> err("unsupported command: $name")
        }
    }

    // -- scene.* ----------------------------------------------------------------

    private suspend fun sceneCommand(name: String, args: JSONObject, timeoutMs: Int?): Result {
        return when (name) {
            "scene.save" -> {
                val id = args.optString("id", "")
                if (id.isEmpty()) return err("id is required")
                val steps = parseSceneSteps(args.optString("steps_json", ""))
                    ?: return err(
                        "steps_json must be a JSON array of {\"command\": ..., \"params\": {...}} steps"
                    )
                if (steps.any { it.command.startsWith("scene.") }) {
                    return err("scenes cannot contain scene.* steps")
                }
                scenes.save(SceneStore.Scene(name = id, steps = steps))
                ok(JSONObject().put("id", id).put("steps", steps.size))
            }
            "scene.list" -> {
                val arr = JSONArray()
                for (scene in scenes.scenes.value) {
                    arr.put(
                        JSONObject()
                            .put("id", scene.name)
                            .put("title", scene.name)
                            .put("steps", scene.steps.size)
                    )
                }
                ok(JSONObject().put("scenes", arr))
            }
            "scene.run" -> {
                val id = args.optString("id", "")
                if (id.isEmpty()) return err("id is required")
                val scene = scenes.get(id) ?: return err("scene not found: $id")
                val results = JSONArray()
                var ran = 0
                for (step in scene.steps) {
                    val r = run(step.command, step.params, timeoutMs)
                    results.put(
                        JSONObject()
                            .put("command", step.command)
                            .put("ok", r.ok)
                            .put("error", r.error ?: JSONObject.NULL)
                    )
                    if (r.ok) ran++
                }
                ok(
                    JSONObject()
                        .put("id", id)
                        .put("steps_run", ran)
                        .put("results", results)
                )
            }
            "scene.delete" -> {
                val id = args.optString("id", "")
                if (id.isEmpty()) return err("id is required")
                ok(JSONObject().put("id", id).put("deleted", scenes.delete(id)))
            }
            else -> err("unsupported command: $name")
        }
    }

    private fun parseSceneSteps(raw: String): List<SceneStore.SceneStep>? {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val steps = mutableListOf<SceneStore.SceneStep>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: return null
                steps += SceneStore.SceneStep(
                    command = item.optString("command"),
                    params = item.optJSONObject("params") ?: JSONObject(),
                )
            }
            steps
        } catch (_: Exception) {
            null
        }
    }

    // -- media.* ----------------------------------------------------------------

    private fun mediaCommand(name: String, args: JSONObject): Result {
        return when (name) {
            "media.enqueue" -> {
                val url = args.optString("url", "")
                if (url.isEmpty()) return err("url is required")
                val item = MediaItem(
                    id = UUID.randomUUID().toString(),
                    kind = "audio",
                    source = url,
                    title = args.optString("title", "").ifEmpty { null },
                )
                if (args.optBoolean("next", false)) {
                    mediaQueue.enqueueNext(item)
                } else {
                    mediaQueue.enqueue(item)
                }
                ok(mediaStatus().put("queue_length", mediaQueue.items.value.size))
            }
            "media.queue" -> {
                val tracks = JSONArray()
                mediaQueue.items.value.forEachIndexed { index, item ->
                    tracks.put(
                        JSONObject()
                            .put("index", index)
                            .put("url", item.source)
                            .put("title", item.title ?: "")
                            .put("mime", "")
                    )
                }
                ok(
                    mediaStatus()
                        .put("queue_length", mediaQueue.items.value.size)
                        .put("tracks", tracks)
                )
            }
            "media.play" -> {
                val index = if (args.has("index")) args.optInt("index") else null
                if (playMedia(index)) ok(mediaStatus()) else err("nothing to play")
            }
            "media.control" -> {
                when (args.optString("action")) {
                    "pause" -> {
                        mediaPlayer?.pause()
                        mediaState = "paused"
                        mediaQueue.setPlaying(false)
                        ok(mediaStatus())
                    }
                    "resume" -> {
                        mediaPlayer?.start()
                        mediaState = "playing"
                        mediaQueue.setPlaying(true)
                        ok(mediaStatus())
                    }
                    "stop" -> {
                        stopMedia()
                        ok(mediaStatus())
                    }
                    "next" -> {
                        mediaQueue.next()
                        playMedia(mediaQueue.index.value)
                        ok(mediaStatus())
                    }
                    "previous" -> {
                        mediaQueue.previous()
                        playMedia(mediaQueue.index.value)
                        ok(mediaStatus())
                    }
                    else -> err("action must be pause, resume, stop, next or previous")
                }
            }
            "media.clear" -> {
                stopMedia()
                mediaQueue.clear()
                ok(mediaStatus())
            }
            else -> err("unsupported command: $name")
        }
    }

    private fun mediaStatus(): JSONObject = JSONObject()
        .put("state", mediaState)
        .put("playing", mediaState == "playing")
        .put("index", mediaQueue.index.value)
        .put("current_title", mediaQueue.current()?.title ?: "")

    private fun playMedia(index: Int?): Boolean {
        val items = mediaQueue.items.value
        if (items.isEmpty()) return false
        val target = index ?: mediaQueue.index.value.takeIf { it >= 0 } ?: 0
        val item = items.getOrNull(target) ?: return false
        mediaQueue.jumpTo(target)
        return try {
            stopMedia()
            val player = MediaPlayer()
            player.setDataSource(item.source)
            player.setOnCompletionListener {
                mediaState = "stopped"
                mediaQueue.setPlaying(false)
            }
            player.setOnErrorListener { _, _, _ ->
                mediaState = "stopped"
                mediaQueue.setPlaying(false)
                true
            }
            player.prepare()
            player.start()
            mediaPlayer = player
            mediaState = "playing"
            mediaQueue.setPlaying(true)
            true
        } catch (_: Exception) {
            mediaState = "stopped"
            false
        }
    }

    private fun stopMedia() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        mediaState = "stopped"
        mediaQueue.setPlaying(false)
    }

    // -- display cards ------------------------------------------------------------

    private fun cardCommand(name: String, args: JSONObject): Result {
        return when (name) {
            "display.show_card" -> {
                val title = args.optString("title", "")
                if (title.isBlank()) return err("title is required")
                val buttons = parseCardButtons(args.optString("buttons_json", ""))
                    ?: return err(
                        "buttons_json must be a JSON array of {\"id\": ..., \"label\": ...} buttons"
                    )
                val ttl = if (args.has("ttl_s")) args.optInt("ttl_s", 60) else 60
                val card = interactiveCards.show(
                    title = title,
                    text = args.optString("text", ""),
                    imageUrl = args.optString("image_url", ""),
                    buttons = buttons,
                    ttlSeconds = ttl,
                )
                ok(card.toJson())
            }
            "display.card_status" -> ok(interactiveCards.status())
            "display.clear_card" -> {
                interactiveCards.clear()
                ok(JSONObject().put("cleared", true))
            }
            "display.show" -> {
                displayCards.show(
                    dev.musecompanion.muse_companion.data.DisplayCardState(
                        title = args.optString("title", "").ifEmpty { null },
                        body = args.optString("body", "").ifEmpty { null },
                    )
                )
                ok(JSONObject().put("status", "shown"))
            }
            else -> err("unsupported command: $name")
        }
    }

    private fun parseCardButtons(raw: String): List<CardButton>? {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val buttons = mutableListOf<CardButton>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: return null
                buttons += CardButton(
                    id = item.optString("id"),
                    label = item.optString("label"),
                )
            }
            buttons
        } catch (_: Exception) {
            null
        }
    }

    // -- home / mqtt ---------------------------------------------------------------

    private fun homeConfig(): HomeConfig {
        val s = settings.current()
        return HomeConfig(
            homeEnabled = s.homeAssistantEnabled,
            homeBaseUrl = s.homeAssistantBaseUrl ?: "",
            homeToken = secure.read(SecureStore.KEY_HOME_ASSISTANT_TOKEN) ?: "",
            mqttEnabled = s.mqttEnabled,
            mqttHost = s.mqttHost ?: "",
            mqttPort = s.mqttPort ?: 1883,
            mqttUsername = s.mqttUsername ?: "",
            mqttPassword = secure.read(SecureStore.KEY_MQTT_PASSWORD) ?: "",
            mqttTopicPrefix = s.mqttTopicPrefix,
        )
    }

    private suspend fun homeCommand(name: String, args: JSONObject): Result {
        val config = homeConfig()
        return when (name) {
            "home.status", "mqtt.status" -> ok(config.status())
            "home.states" -> {
                val assistant = requireHomeAssistant(config)
                    ?: return err(homeAssistantError(config))
                val entity = args.optString("entity_id", "").ifEmpty { null }
                ok(JSONObject().put("states", assistant.states(entity)))
            }
            "home.call" -> {
                val assistant = requireHomeAssistant(config)
                    ?: return err(homeAssistantError(config))
                val domain = args.optString("domain", "")
                val service = args.optString("service", "")
                if (domain.isEmpty()) return err("domain is required")
                if (service.isEmpty()) return err("service is required")
                val data = parseServiceData(args.optString("data_json", ""))
                    ?: return err("data_json must be a JSON object")
                val changed = assistant.callService(
                    domain, service,
                    entityId = args.optString("entity_id", "").ifEmpty { null },
                    data = data,
                )
                ok(JSONObject().put("changed", changed))
            }
            "mqtt.publish" -> {
                if (!config.mqttEnabled) return err("MQTT is disabled in Companion Settings")
                if (config.mqttHost.isEmpty()) {
                    return err("MQTT is not set up: enter the broker host in Settings")
                }
                val topic = args.optString("topic", "")
                if (topic.isEmpty()) return err("topic is required")
                if (!args.has("message")) return err("message is required")
                val full = resolveMqttTopic(config.mqttTopicPrefix, topic)
                MqttPublisher().publish(
                    host = config.mqttHost,
                    port = config.mqttPort,
                    username = config.mqttUsername,
                    password = config.mqttPassword,
                    topic = full,
                    message = args.optString("message"),
                )
                ok(JSONObject().put("topic", full).put("published", true))
            }
            else -> err("unsupported command: $name")
        }
    }

    private fun homeAssistantError(config: HomeConfig): String = when {
        !config.homeEnabled -> "Home Assistant is disabled in Companion Settings"
        else -> "Home Assistant is not set up: enter the base URL and token in Settings"
    }

    private fun requireHomeAssistant(config: HomeConfig): HomeAssistant? {
        if (!config.homeEnabled) return null
        if (config.homeBaseUrl.isEmpty() || config.homeToken.isEmpty()) return null
        return HomeAssistant(config.homeBaseUrl, config.homeToken)
    }

    private fun parseServiceData(raw: String): JSONObject? {
        if (raw.isBlank()) return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun localTask(args: JSONObject): Result {
        val runner = runLocalTask ?: return err("local AI is not available")
        val task = args.optString("task", "")
        if (task.isEmpty()) return err("task is required")
        val payload = runner(task)
        if (payload.has("error")) return err(payload.optString("error"))
        return ok(payload)
    }

    private suspend fun visionAnalyze(args: JSONObject): Result {
        val path = args.optString("path", "")
        if (path.isEmpty()) return err("path is required")
        val analysis = vision.analyze(path, args.optString("mode", "both"))
        return ok(JSONObject(analysis.toString()).put("path", path))
    }

    // -- bridge-delegated commands ---------------------------------------------------

    private suspend fun usbCommand(name: String, args: JSONObject): Result {
        val s = settings.current()
        val storageGroup = name in USB_STORAGE_COMMANDS
        val serialGroup = name in USB_SERIAL_COMMANDS
        if (storageGroup && !s.usbStorageEnabled) {
            return err("USB storage is disabled in Companion Settings")
        }
        if (serialGroup && !s.usbSerialEnabled) {
            return err("USB serial is disabled in Companion Settings")
        }
        return bridgeCommand(name, args)
    }

    private suspend fun phoneCommand(name: String, args: JSONObject): Result {
        val s = settings.current()
        var effective = args
        when (name) {
            "phone.call" -> {
                if (!s.allowCalls) return err("placing calls is off in Companion Settings")
            }
            "phone.sms" -> {
                val wantSend = args.optBoolean("send", false)
                if (!(wantSend && s.allowSendSms) && args.has("send")) {
                    effective = JSONObject(args.toString()).put("send", false)
                }
            }
            "phone.speak" -> {
                if (!s.speakReplies) {
                    return err("voice output is off (Speak replies disabled)")
                }
            }
            "phone.screenshot" -> {
                val result = bridgeCommand(name, args)
                if (!result.ok) return result
                val payload = result.payload ?: return result
                val data = payload.optString("jpeg", "")
                    .ifEmpty { payload.optString("image_b64", "") }
                if (data.isEmpty()) return err("the phone returned an empty screenshot")
                val bytes = try {
                    Base64.decode(data, Base64.DEFAULT)
                } catch (_: Exception) {
                    return err("the phone returned an empty screenshot")
                }
                val prompt = args.optString(
                    "prompt",
                    "Look at this screenshot of the phone and describe what is on the screen.",
                )
                val posted = postSeen(prompt, bytes, "image/jpeg", "screenshot.jpg", "screenshot")
                if (!posted.ok) return posted
                return ok(
                    JSONObject(posted.payload.toString())
                        .put("width", payload.optInt("width"))
                        .put("height", payload.optInt("height"))
                )
            }
        }
        return bridgeCommand(name, effective)
    }

    /** Delegates to the phone bridge dispatch and converts the payload. */
    private suspend fun bridgeCommand(name: String, args: JSONObject): Result {
        val params = jsonToMap(args)
        val value = try {
            awaitBridge { r -> bridge.runCommand(name, params, r) }
        } catch (e: Exception) {
            return err(e.message ?: "command failed")
        }
        return ok(anyToJson(value) as? JSONObject ?: JSONObject().put("value", anyToJson(value)))
    }

    companion object {
        const val MAX_STATUS_CHARS = 4000

        private val USB_STORAGE_COMMANDS = setOf(
            "usb.list_devices", "usb.request_permission", "usb.list_volumes",
            "usb.list_files", "usb.read_file",
        )
        private val USB_SERIAL_COMMANDS = setOf(
            "usb.serial_list", "usb.serial_open", "usb.serial_write",
            "usb.serial_write_line", "usb.serial_read", "usb.serial_read_lines",
            "usb.serial_drain", "usb.serial_set_baud", "usb.serial_set_dtr_rts",
            "usb.serial_port_info", "usb.serial_purge", "usb.serial_close",
        )

        /** Fire-and-forget bridge result sink. */
        object NoopResult : BridgeResult {
            override fun success(value: Any?) = Unit
            override fun error(code: String, message: String?, details: Any?) = Unit
            override fun notImplemented() = Unit
        }
    }
}

/** JSONObject -> Map<String, Any?> (bridge dispatch parameter shape). */
fun jsonToMap(json: JSONObject): Map<String, Any?> {
    val map = mutableMapOf<String, Any?>()
    val keys = json.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        map[key] = jsonToAny(json.get(key))
    }
    return map
}

private fun jsonToAny(value: Any?): Any? = when (value) {
    JSONObject.NULL, null -> null
    is JSONObject -> jsonToMap(value)
    is JSONArray -> List(value.length()) { jsonToAny(value.get(it)) }
    else -> value
}

/** Bridge payload values (maps/lists/bytes) -> JSON values. */
fun anyToJson(value: Any?): Any = when (value) {
    null -> JSONObject.NULL
    is JSONObject -> value
    is JSONArray -> value
    is Map<*, *> -> {
        val obj = JSONObject()
        for ((k, v) in value) obj.put(k.toString(), anyToJson(v))
        obj
    }
    is List<*> -> {
        val arr = JSONArray()
        for (item in value) arr.put(anyToJson(item))
        arr
    }
    is ByteArray -> Base64.encodeToString(value, Base64.NO_WRAP)
    is Number, is Boolean, is String -> value
    else -> value.toString()
}
