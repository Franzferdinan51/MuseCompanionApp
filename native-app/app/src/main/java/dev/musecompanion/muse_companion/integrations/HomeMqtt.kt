package dev.musecompanion.muse_companion.integrations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class HomeIntegrationException(message: String) : Exception(message)

/**
 * Resolved home-integration config (port of HomeIntegrationConfig):
 * built from settings + secrets by the executor.
 */
data class HomeConfig(
    val homeEnabled: Boolean = false,
    val homeBaseUrl: String = "",
    val homeToken: String = "",
    val mqttEnabled: Boolean = false,
    val mqttHost: String = "",
    val mqttPort: Int = 1883,
    val mqttUsername: String = "",
    val mqttPassword: String = "",
    val mqttTopicPrefix: String = "muse/",
) {
    fun status(): JSONObject = JSONObject()
        .put("home_assistant_enabled", homeEnabled)
        .put("home_assistant_configured", homeBaseUrl.isNotEmpty() && homeToken.isNotEmpty())
        .put("mqtt_enabled", mqttEnabled)
        .put("mqtt_configured", mqttHost.isNotEmpty())
        .put("mqtt_topic_prefix", mqttTopicPrefix)
}

/** Prefixes a relative MQTT topic with the configured prefix. */
fun resolveMqttTopic(prefix: String, topic: String): String {
    val cleanPrefix = prefix.trim().trim('/')
    val cleanTopic = topic.trim().trim('/')
    if (cleanPrefix.isEmpty()) return cleanTopic
    if (cleanTopic.startsWith("$cleanPrefix/")) return cleanTopic
    return "$cleanPrefix/$cleanTopic"
}

/**
 * Home Assistant REST client (port of HomeAssistant in
 * home_integrations.dart): GET /api/states[/entity], POST
 * /api/services/<domain>/<service> with a long-lived token.
 */
class HomeAssistant(baseUrl: String, private val token: String) {
    private val base = baseUrl.trimEnd('/')
    private val http = OkHttpClient()

    private fun request(path: String): Request.Builder =
        Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")

    /** All states, or one entity's state when [entityId] is given. */
    suspend fun states(entityId: String?): JSONArray = withContext(Dispatchers.IO) {
        val path = if (entityId.isNullOrEmpty()) "/api/states" else "/api/states/$entityId"
        http.newCall(request(path).get().build()).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw HomeIntegrationException(
                    "Home Assistant returned ${response.code}: ${body.take(200)}"
                )
            }
            if (entityId.isNullOrEmpty()) {
                JSONArray(body)
            } else {
                JSONArray().put(JSONObject(body))
            }
        }
    }

    /** Calls a service; returns the changed-states array. */
    suspend fun callService(
        domain: String,
        service: String,
        entityId: String?,
        data: JSONObject,
    ): JSONArray = withContext(Dispatchers.IO) {
        val payload = JSONObject(data.toString())
        if (!entityId.isNullOrEmpty()) payload.put("entity_id", entityId)
        http.newCall(
            request("/api/services/$domain/$service")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
        ).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw HomeIntegrationException(
                    "Home Assistant returned ${response.code}: ${body.take(200)}"
                )
            }
            if (body.isBlank()) JSONArray() else JSONArray(body)
        }
    }
}

/**
 * One-shot MQTT publisher (port of RealMqttPublisher): connect,
 * publish QoS 1, disconnect. Used by mqtt.publish and the HA bridge.
 */
class MqttPublisher {
    suspend fun publish(
        host: String,
        port: Int,
        username: String,
        password: String,
        topic: String,
        message: String,
        retained: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val clientId = "muse-companion-${UUID.randomUUID().toString().take(8)}"
        val client = MqttClient("tcp://$host:$port", clientId, MemoryPersistence())
        try {
            val options = MqttConnectOptions().apply {
                isCleanSession = true
                connectionTimeout = 10
                if (username.isNotEmpty()) {
                    userName = username
                    if (password.isNotEmpty()) setPassword(password.toCharArray())
                }
            }
            client.connect(options)
            val msg = MqttMessage(message.toByteArray(Charsets.UTF_8)).apply {
                qos = 1
                isRetained = retained
            }
            client.publish(topic, msg)
        } catch (e: Exception) {
            throw HomeIntegrationException("MQTT publish failed: ${e.message}")
        } finally {
            try {
                if (client.isConnected) client.disconnect()
            } catch (_: Exception) {
            }
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * Home Assistant MQTT discovery bridge (port of the MqttBridge in
 * home_integrations.dart): publishes discovery configs for the phone's
 * battery/availability sensors under the topic prefix, then state
 * updates on a cadence driven by the service. Kept deliberately small:
 * discovery for battery level + charging + a "last seen" timestamp.
 */
class MqttBridge(private val publisher: MqttPublisher = MqttPublisher()) {

    fun discoveryPayloads(prefix: String, deviceId: String, deviceName: String): List<Pair<String, String>> {
        val device = JSONObject()
            .put("identifiers", JSONArray().put(deviceId))
            .put("name", deviceName)
            .put("manufacturer", "Muse Companion")
            .put("model", "Android companion")
        val battery = JSONObject()
            .put("name", "Battery")
            .put("unique_id", "${deviceId}_battery")
            .put("state_topic", "$prefix/state")
            .put("value_template", "{{ value_json.battery_level }}")
            .put("device_class", "battery")
            .put("unit_of_measurement", "%")
            .put("device", device)
        val charging = JSONObject()
            .put("name", "Charging")
            .put("unique_id", "${deviceId}_charging")
            .put("state_topic", "$prefix/state")
            .put("value_template", "{{ value_json.charging }}")
            .put("device_class", "battery_charging")
            .put("device", device)
        return listOf(
            "homeassistant/sensor/$deviceId/battery/config" to battery.toString(),
            "homeassistant/binary_sensor/$deviceId/charging/config" to charging.toString(),
        )
    }

    suspend fun publishDiscovery(config: HomeConfig, deviceId: String, deviceName: String) {
        for ((topic, payload) in discoveryPayloads(config.mqttTopicPrefix, deviceId, deviceName)) {
            publisher.publish(
                config.mqttHost, config.mqttPort, config.mqttUsername,
                config.mqttPassword, topic, payload, retained = true,
            )
        }
    }

    suspend fun publishState(config: HomeConfig, state: JSONObject) {
        publisher.publish(
            config.mqttHost, config.mqttPort, config.mqttUsername,
            config.mqttPassword, "${config.mqttTopicPrefix}/state", state.toString(),
            retained = false,
        )
    }
}
