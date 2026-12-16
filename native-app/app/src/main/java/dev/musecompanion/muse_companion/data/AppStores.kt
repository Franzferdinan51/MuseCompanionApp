package dev.musecompanion.muse_companion.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Timestamped link/command/voice events for the Activity + Diagnostics screens. */
class ActivityLog {
    data class Entry(val atMs: Long, val category: String, val text: String)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    @Synchronized
    fun log(category: String, text: String) {
        val next = _entries.value + Entry(System.currentTimeMillis(), category, text)
        _entries.value = if (next.size > MAX) next.takeLast(MAX) else next
    }

    fun clear() {
        _entries.value = emptyList()
    }

    fun formatted(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return _entries.value.joinToString("\n") { "${fmt.format(Date(it.atMs))} [${it.category}] ${it.text}" }
    }

    companion object {
        private const val MAX = 500
    }
}

/** Companion stage poses (avatar_life.dart / avatar_motion.dart). */
enum class StagePose { BOOT, IDLE, LISTENING, THINKING, SPEAKING, ERROR, OFF, SHUTDOWN }

/**
 * The character stage state: the drawn character image (display.draw_url),
 * the gateway profile face, the caption (companion.set_status), the
 * current pose and whether the character is the placeholder.
 */
class StageStore(private val filesDir: File, private val settings: SettingsStore) {
    data class StageState(
        val caption: String = "",
        val pose: StagePose = StagePose.IDLE,
        val characterPath: String? = null,
        val facePng: ByteArray? = null,
        val faceProfile: String? = null,
        val isPlaceholder: Boolean = true,
        val speakingText: String = "",
    )

    private val _state = MutableStateFlow(
        StageState(caption = settings.loadStatus())
    )
    val state: StateFlow<StageState> = _state

    init {
        val cached = File(filesDir, "character_image.bin")
        if (cached.exists()) {
            _state.value = _state.value.copy(characterPath = cached.absolutePath, isPlaceholder = false)
        }
    }

    fun setCaption(text: String) {
        val trimmed = text.take(4000)
        _state.value = _state.value.copy(caption = trimmed)
        settings.saveStatus(trimmed)
    }

    fun setPose(pose: StagePose) {
        _state.value = _state.value.copy(pose = pose)
    }

    fun setSpeakingText(text: String) {
        _state.value = _state.value.copy(speakingText = text)
    }

    /** display.draw_url result: the downloaded image becomes the character. */
    fun setCharacter(bytes: ByteArray) {
        val f = File(filesDir, "character_image.bin")
        f.writeBytes(bytes)
        _state.value = _state.value.copy(characterPath = f.absolutePath, isPlaceholder = false)
    }

    /** display.show_animation: back to the placeholder; caption is kept. */
    fun clearCharacter() {
        File(filesDir, "character_image.bin").delete()
        _state.value = _state.value.copy(characterPath = null, isPlaceholder = true)
    }

    /** Gateway profile face (PNG bytes), or null to reset to the mascot. */
    fun setFace(png: ByteArray?, profile: String?) {
        _state.value = _state.value.copy(facePng = png, faceProfile = profile)
    }
}

/** A display card pushed by the gateway (`display` message / display.show_card). */
data class DisplayCardState(
    val title: String? = null,
    val body: String? = null,
    val items: List<String> = emptyList(),
    val progress: Int? = null,
    val qr: String? = null,
    val cardId: String? = null,
    val shownAtMs: Long = System.currentTimeMillis(),
)

class CardStore {
    private val _card = MutableStateFlow<DisplayCardState?>(null)
    val card: StateFlow<DisplayCardState?> = _card

    fun show(card: DisplayCardState) {
        _card.value = card
    }

    fun clear() {
        _card.value = null
    }

    fun status(): JSONObject = JSONObject().apply {
        val c = _card.value
        put("showing", c != null)
        if (c != null) {
            put("title", c.title ?: "")
            if (c.cardId != null) put("id", c.cardId)
            put("shown_at_ms", c.shownAtMs)
        }
    }
}

/** One queued media item (media.enqueue). */
data class MediaItem(
    val id: String,
    val kind: String, // image | audio | video
    val source: String, // URL or local path
    val title: String? = null,
)

/** The media queue + playback cursor (media_queue.dart). */
class MediaQueueStore {
    private val _items = MutableStateFlow<List<MediaItem>>(emptyList())
    val items: StateFlow<List<MediaItem>> = _items
    private val _index = MutableStateFlow(-1)
    val index: StateFlow<Int> = _index
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing

    fun enqueue(item: MediaItem) {
        _items.value = _items.value + item
        if (_index.value < 0) _index.value = 0
    }

    /** Inserts directly after the current track (media.enqueue next:true). */
    fun enqueueNext(item: MediaItem) {
        val at = (_index.value + 1).coerceIn(0, _items.value.size)
        _items.value = _items.value.toMutableList().apply { add(at, item) }
        if (_index.value < 0) _index.value = 0
    }

    fun jumpTo(i: Int) {
        if (i in _items.value.indices) _index.value = i
    }

    fun current(): MediaItem? = _items.value.getOrNull(_index.value)
    fun next(): MediaItem? {
        if (_index.value + 1 < _items.value.size) _index.value += 1
        return current()
    }

    fun previous(): MediaItem? {
        if (_index.value > 0) _index.value -= 1
        return current()
    }

    fun clear() {
        _items.value = emptyList()
        _index.value = -1
        _playing.value = false
    }

    fun setPlaying(playing: Boolean) {
        _playing.value = playing
    }

    fun toJson(): JSONObject = JSONObject().apply {
        val arr = JSONArray()
        _items.value.forEachIndexed { i, item ->
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("kind", item.kind)
                put("source", item.source)
                if (item.title != null) put("title", item.title)
                put("current", i == _index.value)
            })
        }
        put("items", arr)
        put("index", _index.value)
        put("playing", _playing.value)
    }
}

/** Named command sequences (scenes.dart), persisted as JSON. */
class SceneStore(filesDir: File) {
    data class SceneStep(val command: String, val params: JSONObject)
    data class Scene(val name: String, val steps: List<SceneStep>)

    private val file = File(filesDir, "scenes.json")
    private val _scenes = MutableStateFlow<List<Scene>>(load())
    val scenes: StateFlow<List<Scene>> = _scenes

    private fun load(): List<Scene> {
        return try {
            if (!file.exists()) return emptyList()
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val stepsArr = o.optJSONArray("steps") ?: JSONArray()
                val steps = (0 until stepsArr.length()).mapNotNull { j ->
                    val s = stepsArr.optJSONObject(j) ?: return@mapNotNull null
                    SceneStep(
                        s.optString("command"),
                        s.optJSONObject("params") ?: JSONObject(),
                    )
                }
                Scene(o.optString("name"), steps)
            }.filter { it.name.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist() {
        try {
            val arr = JSONArray()
            for (scene in _scenes.value) {
                val steps = JSONArray()
                for (step in scene.steps) {
                    steps.put(JSONObject().put("command", step.command).put("params", step.params))
                }
                arr.put(JSONObject().put("name", scene.name).put("steps", steps))
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    fun save(scene: Scene) {
        _scenes.value = _scenes.value.filter { it.name != scene.name } + scene
        persist()
    }

    fun delete(name: String): Boolean {
        val before = _scenes.value.size
        _scenes.value = _scenes.value.filter { it.name != name }
        persist()
        return _scenes.value.size != before
    }

    fun get(name: String): Scene? = _scenes.value.firstOrNull { it.name == name }
    fun names(): List<String> = _scenes.value.map { it.name }
}

/** One canvas document (canvas_store.dart): sandboxed HTML shown in a WebView. */
data class CanvasDoc(
    val id: String,
    val title: String,
    val html: String,
    val updatedAtMs: Long,
)

class CanvasStore(filesDir: File) {
    private val dir = File(filesDir, "canvas").apply { mkdirs() }
    private val _docs = MutableStateFlow<List<CanvasDoc>>(loadAll())
    val docs: StateFlow<List<CanvasDoc>> = _docs

    private fun loadAll(): List<CanvasDoc> {
        return try {
            dir.listFiles { f -> f.extension == "json" }?.mapNotNull { f ->
                try {
                    val o = JSONObject(f.readText())
                    CanvasDoc(
                        o.optString("id"), o.optString("title", "Canvas"),
                        o.optString("html"), o.optLong("updatedAt", 0),
                    )
                } catch (_: Exception) {
                    null
                }
            }?.sortedByDescending { it.updatedAtMs } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsert(doc: CanvasDoc) {
        try {
            val o = JSONObject()
                .put("id", doc.id).put("title", doc.title)
                .put("html", doc.html).put("updatedAt", doc.updatedAtMs)
            File(dir, "${doc.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")
                .writeText(o.toString())
        } catch (_: Exception) {
        }
        _docs.value = (_docs.value.filter { it.id != doc.id } + doc)
            .sortedByDescending { it.updatedAtMs }
    }

    fun get(id: String): CanvasDoc? = _docs.value.firstOrNull { it.id == id }

    fun delete(id: String) {
        File(dir, "${id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json").delete()
        _docs.value = _docs.value.filter { it.id != id }
    }
}

/**
 * The agent-visible workspace (file.* actions): a sandboxed directory
 * under the app's files dir; paths are relative and traversal-proof.
 */
class WorkspaceFiles(filesDir: File) {
    val root: File = File(filesDir, "workspace").apply { mkdirs() }

    private fun resolve(path: String): File {
        val clean = path.trim().trimStart('/')
        val f = File(root, clean).canonicalFile
        require(f.path.startsWith(root.canonicalFile.path)) { "path escapes workspace" }
        return f
    }

    fun list(path: String): JSONArray {
        val dir = resolve(path)
        val arr = JSONArray()
        if (!dir.exists()) return arr
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            arr.put(JSONObject().apply {
                put("name", f.name)
                put("path", f.relativeTo(root).path)
                put("directory", f.isDirectory)
                put("size", if (f.isFile) f.length() else 0)
                put("modified_ms", f.lastModified())
            })
        }
        return arr
    }

    fun read(path: String): String = resolve(path).readText()

    fun readBytes(path: String): ByteArray = resolve(path).readBytes()

    fun write(path: String, content: String) {
        val f = resolve(path)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    fun writeBytes(path: String, bytes: ByteArray) {
        val f = resolve(path)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
    }

    fun delete(path: String): Boolean {
        val f = resolve(path)
        return if (f.isDirectory) f.deleteRecursively() else f.delete()
    }
}
