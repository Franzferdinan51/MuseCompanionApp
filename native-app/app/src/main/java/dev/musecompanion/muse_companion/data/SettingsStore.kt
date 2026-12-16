package dev.musecompanion.muse_companion.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

/**
 * Companion settings — port of CompanionSettings in model.dart.
 * Persisted under the muse_settings_ prefix, matching the Flutter build.
 */
data class MuseSettings(
    val theme: String = "system",
    val keepScreenOn: Boolean = false,
    val speakReplies: Boolean = true,
    val allowCalls: Boolean = false,
    val allowSendSms: Boolean = false,
    val speechVolume: Int = 80,
    val speechVoice: String = "",
    val cameraFacing: String = "back",
    val autoCaptureEnabled: Boolean = false,
    val autoCaptureIntervalMinutes: Int = 60,
    val adbInfoSharingEnabled: Boolean = false,
    val usbStorageEnabled: Boolean = true,
    val usbSerialEnabled: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val wakeWordModel: String = "hey_jarvis",
    val wakeWordSensitivity: Double = 0.5,
    val lmStudioEnabled: Boolean = false,
    val lmStudioUrl: String = "http://100.68.208.113:1234",
    val lmStudioModel: String = "",
    val lmStudioChatModel: String = "",
    val lmStudioAgentModel: String = "",
    val systemOneEnabled: Boolean = false,
    val systemOneUrl: String = "http://100.68.208.113:8765",
    val voiceProvider: String = "android",
    val openRouterModel: String = "fish-audio/s2.1-pro-free:free",
    val openRouterVoice: String = "",
    val localTtsBase: String = "http://192.168.1.96:8799",
    val homeAssistantEnabled: Boolean = false,
    val homeAssistantBaseUrl: String = "",
    val mqttEnabled: Boolean = false,
    val mqttHost: String = "",
    val mqttPort: Int = 1883,
    val mqttUsername: String = "",
    val mqttTopicPrefix: String = "muse/",
)

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("muse_companion_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settingsFlow: StateFlow<MuseSettings> = _settings

    fun current(): MuseSettings = _settings.value

    private fun key(field: String) = "muse_settings_$field"

    fun loadSettings(): MuseSettings {
        fun bool(field: String, default: Boolean) =
            if (prefs.contains(key(field))) prefs.getBoolean(key(field), default) else default
        fun str(field: String, default: String) =
            prefs.getString(key(field), default) ?: default
        fun int(field: String, default: Int) =
            if (prefs.contains(key(field))) prefs.getInt(key(field), default) else default
        fun dbl(field: String, default: Double) =
            if (prefs.contains(key(field))) {
                prefs.getFloat(key(field), default.toFloat()).toDouble()
            } else {
                default
            }
        return MuseSettings(
            theme = str("theme", "system"),
            keepScreenOn = bool("keep_screen_on", false),
            speakReplies = bool("speak_replies", true),
            allowCalls = bool("allow_calls", false),
            allowSendSms = bool("allow_send_sms", false),
            speechVolume = int("speech_volume", 80),
            speechVoice = str("speech_voice", ""),
            cameraFacing = str("camera_facing", "back"),
            autoCaptureEnabled = bool("auto_capture_enabled", false),
            autoCaptureIntervalMinutes = int("auto_capture_interval_minutes", 60),
            adbInfoSharingEnabled = bool("adb_info_sharing_enabled", false),
            usbStorageEnabled = bool("usb_storage_enabled", true),
            usbSerialEnabled = bool("usb_serial_enabled", true),
            wakeWordEnabled = bool("wake_word_enabled", false),
            wakeWordModel = str("wake_word_model", "hey_jarvis"),
            wakeWordSensitivity = dbl("wake_word_sensitivity", 0.5),
            lmStudioEnabled = bool("lm_studio_enabled", false),
            lmStudioUrl = str("lm_studio_url", "http://100.68.208.113:1234"),
            lmStudioModel = str("lm_studio_model", ""),
            lmStudioChatModel = str("lm_studio_chat_model", ""),
            lmStudioAgentModel = str("lm_studio_agent_model", ""),
            systemOneEnabled = bool("system_one_enabled", false),
            systemOneUrl = str("system_one_url", "http://100.68.208.113:8765"),
            voiceProvider = str("voice_provider", "android"),
            openRouterModel = str("openrouter_model", "fish-audio/s2.1-pro-free:free"),
            openRouterVoice = str("openrouter_voice", ""),
            localTtsBase = str("local_tts_base", "http://192.168.1.96:8799"),
            homeAssistantEnabled = bool("home_assistant_enabled", false),
            homeAssistantBaseUrl = str("home_assistant_base_url", ""),
            mqttEnabled = bool("mqtt_enabled", false),
            mqttHost = str("mqtt_host", ""),
            mqttPort = int("mqtt_port", 1883),
            mqttUsername = str("mqtt_username", ""),
            mqttTopicPrefix = str("mqtt_topic_prefix", "muse/"),
        )
    }

    fun updateSettings(transform: (MuseSettings) -> MuseSettings) {
        val next = transform(_settings.value)
        val e = prefs.edit()
        e.putString(key("theme"), next.theme)
        e.putBoolean(key("keep_screen_on"), next.keepScreenOn)
        e.putBoolean(key("speak_replies"), next.speakReplies)
        e.putBoolean(key("allow_calls"), next.allowCalls)
        e.putBoolean(key("allow_send_sms"), next.allowSendSms)
        e.putInt(key("speech_volume"), next.speechVolume)
        e.putString(key("speech_voice"), next.speechVoice)
        e.putString(key("camera_facing"), next.cameraFacing)
        e.putBoolean(key("auto_capture_enabled"), next.autoCaptureEnabled)
        e.putInt(key("auto_capture_interval_minutes"), next.autoCaptureIntervalMinutes)
        e.putBoolean(key("adb_info_sharing_enabled"), next.adbInfoSharingEnabled)
        e.putBoolean(key("usb_storage_enabled"), next.usbStorageEnabled)
        e.putBoolean(key("usb_serial_enabled"), next.usbSerialEnabled)
        e.putBoolean(key("wake_word_enabled"), next.wakeWordEnabled)
        e.putString(key("wake_word_model"), next.wakeWordModel)
        e.putFloat(key("wake_word_sensitivity"), next.wakeWordSensitivity.toFloat())
        e.putBoolean(key("lm_studio_enabled"), next.lmStudioEnabled)
        e.putString(key("lm_studio_url"), next.lmStudioUrl)
        e.putString(key("lm_studio_model"), next.lmStudioModel)
        e.putString(key("lm_studio_chat_model"), next.lmStudioChatModel)
        e.putString(key("lm_studio_agent_model"), next.lmStudioAgentModel)
        e.putBoolean(key("system_one_enabled"), next.systemOneEnabled)
        e.putString(key("system_one_url"), next.systemOneUrl)
        e.putString(key("voice_provider"), next.voiceProvider)
        e.putString(key("openrouter_model"), next.openRouterModel)
        e.putString(key("openrouter_voice"), next.openRouterVoice)
        e.putString(key("local_tts_base"), next.localTtsBase)
        e.putBoolean(key("home_assistant_enabled"), next.homeAssistantEnabled)
        e.putString(key("home_assistant_base_url"), next.homeAssistantBaseUrl)
        e.putBoolean(key("mqtt_enabled"), next.mqttEnabled)
        e.putString(key("mqtt_host"), next.mqttHost)
        e.putInt(key("mqtt_port"), next.mqttPort)
        e.putString(key("mqtt_username"), next.mqttUsername)
        e.putString(key("mqtt_topic_prefix"), next.mqttTopicPrefix)
        e.apply()
        _settings.value = next
    }

    // -- Small standalone state (same keys as the Flutter build) --

    fun loadStatus(): String = prefs.getString("muse_last_status", null) ?: ""

    fun saveStatus(value: String) {
        prefs.edit().putString("muse_last_status", value).apply()
    }

    fun loadIntroSent(): Boolean = prefs.getBoolean("muse_intro_sent", false)

    fun saveIntroSent(sent: Boolean) {
        prefs.edit().putBoolean("muse_intro_sent", sent).apply()
    }

    fun loadAlwaysAllowed(): Set<String> {
        val raw = prefs.getString("muse_always_allowed_tools", null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        } catch (e: Exception) {
            emptySet()
        }
    }

    fun saveAlwaysAllowed(tools: Set<String>) {
        val arr = JSONArray()
        for (tool in tools) arr.put(tool)
        prefs.edit().putString("muse_always_allowed_tools", arr.toString()).apply()
    }
}
