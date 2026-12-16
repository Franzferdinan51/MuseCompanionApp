package dev.musecompanion.muse_companion.service

import dev.musecompanion.muse_companion.protocol.ChunkAssembler
import dev.musecompanion.muse_companion.protocol.Credentials
import dev.musecompanion.muse_companion.protocol.Identity
import dev.musecompanion.muse_companion.protocol.PairingError
import dev.musecompanion.muse_companion.protocol.PairingSession
import dev.musecompanion.muse_companion.protocol.ProvisionFailed
import dev.musecompanion.muse_companion.protocol.encodeChunks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * BLE setup command handling — port of ble_setup.dart. Messages are
 * handled one at a time, in arrival order, and every send happens
 * under one lock so encrypted record counters reach the phone in
 * order.
 */

val SENSITIVE_ACTIONS = setOf(
    "provision", "provision_v2", "wifi_scan", "ota", "device.ota",
    "unpair", "set_wifi", "set_auth",
)

val PLAINTEXT_STATUSES = setOf(
    "error_encryption_required", "error_pairing_invalid_hello",
    "error_pairing_unavailable", "error_pairing_decrypt",
)

const val DISCONNECT_AFTER_ERROR_MS = 300L

interface SetupTransport {
    suspend fun sendPackets(packets: List<ByteArray>)
    fun mtu(): Int
    fun disconnect(delayMs: Long)
}

interface SetupNetwork {
    suspend fun isOnline(): Boolean
    fun currentConnectionEntry(): JSONObject
}

enum class SetupEventKind {
    STARTED, HELLO_RECEIVED, PAIRING_CONFIRMED, WIFI_CONNECTING,
    WIFI_CONNECTED, WIFI_FAILED, PROVISIONING, AUTH_OK, FAILED,
    CLIENT_DISCONNECTED,
}

class SetupEvent(val kind: SetupEventKind, val detail: String = "")

class SetupController(
    private val pairing: PairingSession,
    private val identity: Identity,
    private val version: String,
    private val transport: SetupTransport,
    private val network: SetupNetwork,
    private val provision: suspend (
        Credentials,
        commit: (save: () -> Boolean) -> Boolean,
    ) -> Unit,
    private val onComplete: (() -> Unit)? = null,
    private val logger: (String) -> Unit = {},
    private val scope: CoroutineScope,
) {
    private val assembler = ChunkAssembler()
    private val inbox = Channel<ByteArray?>(Channel.UNLIMITED)
    private val txMutex = Mutex()
    private val rxMutex = Mutex()

    @Volatile
    private var plaintextBlocked = false

    @Volatile
    private var provisioning = false

    @Volatile
    private var running = false
    private var runJob: Job? = null

    var onEvent: ((SetupEvent) -> Unit)? = null

    private fun emit(kind: SetupEventKind, detail: String = "") {
        onEvent?.invoke(SetupEvent(kind, detail))
    }

    // -- Transport callbacks --

    fun onWrite(packet: ByteArray) {
        val message = assembler.feed(packet)
        if (message != null) inbox.trySend(message)
    }

    fun onDisconnect() {
        logger("BLE client disconnected; clearing pairing session")
        assembler.reset()
        plaintextBlocked = false
        pairing.reset()
        emit(SetupEventKind.CLIENT_DISCONNECTED)
    }

    // -- Lifecycle --

    fun start() {
        if (running) return
        running = true
        emit(SetupEventKind.STARTED)
        runJob = scope.launch {
            for (message in inbox) {
                if (message == null || !running) break
                try {
                    rxMutex.withLock { handleMessage(message, decrypted = false) }
                } catch (e: Exception) {
                    logger("setup command failed: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        running = false
        inbox.trySend(null)
        runJob?.cancel()
    }

    // -- Dispatch --

    suspend fun handleMessage(raw: ByteArray, decrypted: Boolean) {
        val command = try {
            JSONObject(String(raw, Charsets.UTF_8))
        } catch (e: Exception) {
            logger("invalid command JSON (${raw.size} bytes)")
            sendStatus("error_invalid_command")
            return
        }
        val action = command.optString("action")
        logger("RX action: ${action.ifEmpty { "?" }}${if (decrypted) " (encrypted)" else ""}")
        when {
            !decrypted && action == "pairing_client_hello" ->
                handleHello(command)
            !decrypted && action == "pairing_encrypted" ->
                handleRecord(command)
            action == "get_device_info" -> sendJson(deviceInfo())
            !decrypted && plaintextBlocked ->
                logger("plaintext command ignored after pairing started: $action")
            !decrypted && action in SENSITIVE_ACTIONS ->
                sendStatus("error_encryption_required")
            decrypted && action == "pairing_client_finished" ->
                handleClientFinished(command)
            decrypted && action in SENSITIVE_ACTIONS && !pairing.confirmed ->
                sendStatus("error_pairing_confirm_required")
            decrypted && action == "wifi_scan" -> handleWifiScan()
            decrypted && (action == "provision_v2" || action == "provision") ->
                handleProvision(command)
            else -> sendStatus("error_unknown_action")
        }
    }

    fun deviceInfo(): JSONObject {
        val info = JSONObject()
        info.put("type", "device_info")
        info.put("node_id", identity.nodeId)
        info.put("version", version)
        val pairingInfo = pairing.deviceInfo()
        for ((key, value) in pairingInfo) info.put(key, value)
        info.put("build_sha", "")
        info.put("network_ready", true)
        return info
    }

    private suspend fun handleHello(command: JSONObject) {
        val ready = try {
            pairing.handleHello(jsonToMap(command))
        } catch (e: PairingError) {
            sendStatus(e.status)
            return
        }
        plaintextBlocked = true
        emit(SetupEventKind.HELLO_RECEIVED)
        sendJson(mapToJson(ready))
    }

    private suspend fun handleRecord(envelope: JSONObject) {
        val plaintext = try {
            pairing.decrypt(jsonToMap(envelope))
        } catch (e: PairingError) {
            sendStatus(e.status)
            transport.disconnect(DISCONNECT_AFTER_ERROR_MS)
            return
        }
        rxMutex.withLock {
            handleMessage(plaintext.toByteArray(Charsets.UTF_8), decrypted = true)
        }
    }

    private suspend fun handleClientFinished(command: JSONObject) {
        val generation = pairing.handleClientFinished(jsonToMap(command))
        if (generation == 0) {
            sendStatus("error_pairing_decrypt")
            transport.disconnect(DISCONNECT_AFTER_ERROR_MS)
            return
        }
        logger("pairing confirmed (app consent)")
        emit(SetupEventKind.PAIRING_CONFIRMED)
        sendStatus("pairing_confirmed", generation)
    }

    private suspend fun handleWifiScan() {
        val online = network.isOnline()
        val result = JSONObject()
        result.put("type", "wifi_scan_result")
        val networks = org.json.JSONArray()
        if (online) networks.put(network.currentConnectionEntry())
        result.put("networks", networks)
        sendEncryptedJson(result)
    }

    private suspend fun handleProvision(command: JSONObject) {
        fun text(key: String): String = command.optString(key)
        if (text("access_token").isEmpty() || text("refresh_token").isEmpty() ||
            text("token_type") != "device"
        ) {
            sendStatus("error_missing_credentials")
            return
        }
        if (provisioning) {
            sendStatus("error_operation_in_progress")
            return
        }
        val generation = pairing.markProvisioning()
        if (generation == 0) {
            sendStatus("error_pairing_confirm_required")
            return
        }
        provisioning = true
        // The Wi-Fi fields are deliberately dropped: this device only
        // sets up when it is already online.
        val credentials = Credentials(
            accessToken = text("access_token"),
            refreshToken = text("refresh_token"),
            username = text("username"),
            apiUrl = text("api_url"),
            apiUrlV2 = text("api_url_v2"),
            noiseHost = text("noise_host"),
        )
        scope.launch {
            try {
                runProvision(credentials, generation)
            } finally {
                provisioning = false
            }
        }
    }

    private suspend fun runProvision(credentials: Credentials, generation: Int) {
        emit(SetupEventKind.PROVISIONING)
        sendStatus("wifi_connecting", generation)
        emit(SetupEventKind.WIFI_CONNECTING)
        if (!network.isOnline()) {
            pairing.extendProvisioning(generation)
            sendStatus("wifi_failed", generation)
            emit(SetupEventKind.WIFI_FAILED)
            return
        }
        sendStatus("wifi_connected", generation)
        emit(SetupEventKind.WIFI_CONNECTED)
        try {
            provision(credentials) { save -> pairing.commitProvisioning(generation, save) }
        } catch (e: ProvisionFailed) {
            logger("provisioning failed: ${e.status}")
            emit(SetupEventKind.FAILED, e.status)
            sendStatus(e.status, generation)
            transport.disconnect(500)
            return
        }
        sendStatus("auth_ok", generation)
        logger("setup complete")
        emit(SetupEventKind.AUTH_OK)
        onComplete?.invoke()
    }

    // -- Sending --

    suspend fun sendStatus(status: String, generation: Int = 0) {
        txMutex.withLock {
            val envelope = pairing.encryptStatus(status, generation)
            if (envelope != null) {
                sendLocked(JSONObject(envelope as Map<*, *>).toString())
                logger("TX status (encrypted #${envelope["counter"]}): $status")
                return
            }
            if (generation != 0 || plaintextBlocked || status !in PLAINTEXT_STATUSES) {
                logger("TX status suppressed: $status")
                return
            }
            transport.sendPackets(listOf(status.toByteArray(Charsets.UTF_8)))
            logger("TX status: $status")
        }
    }

    suspend fun sendJson(obj: JSONObject) {
        txMutex.withLock {
            sendLocked(obj.toString())
            logger("TX ${obj.optString("type")}")
        }
    }

    suspend fun sendEncryptedJson(obj: JSONObject, generation: Int = 0) {
        txMutex.withLock {
            val envelope = pairing.encryptJson(obj.toString(), generation)
            if (envelope == null) {
                logger("TX ${obj.optString("type")} suppressed: no session")
                return
            }
            sendLocked(JSONObject(envelope as Map<*, *>).toString())
            logger("TX ${obj.optString("type")} (encrypted #${envelope["counter"]})")
        }
    }

    private suspend fun sendLocked(text: String) {
        val packets = encodeChunks(text.toByteArray(Charsets.UTF_8), transport.mtu())
        transport.sendPackets(packets)
    }
}

fun jsonToMap(json: JSONObject): Map<String, Any?> {
    val map = mutableMapOf<String, Any?>()
    val keys = json.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        map[key] = json.get(key)
    }
    return map
}

fun mapToJson(map: Map<String, Any?>): JSONObject {
    val json = JSONObject()
    for ((key, value) in map) {
        json.put(key, value ?: JSONObject.NULL)
    }
    return json
}
