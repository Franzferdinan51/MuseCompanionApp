package dev.musecompanion.muse_companion.service

import dev.musecompanion.muse_companion.protocol.ChatAttachment
import dev.musecompanion.muse_companion.protocol.ChatEvent
import dev.musecompanion.muse_companion.protocol.Identity
import dev.musecompanion.muse_companion.protocol.apiRoot
import dev.musecompanion.muse_companion.protocol.avatarUrlFromIdentity
import dev.musecompanion.muse_companion.protocol.fetchVmsWithStatus
import dev.musecompanion.muse_companion.protocol.museUserAgent
import dev.musecompanion.muse_companion.protocol.refreshDeviceToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.pow
import kotlin.random.Random

/**
 * The connection loop — port of service.dart (GadgetService).
 * Load pairing → refresh token if ≥ 3 h old → fetch VMs → connect to
 * the default VM → serve until the session ends → exponential backoff.
 */

const val DEFAULT_NOISE_HOST = "hatch.metaaivm.com"
const val BACKOFF_BASE_S = 2.0
const val BACKOFF_MAX_S = 60.0
const val AUTH_BACKOFF_MIN_S = 15.0
const val HEALTHY_SESSION_S = 30.0
const val UNPAIRED_POLL_S = 30.0
const val TOKEN_REFRESH_AGE_S = 3 * 3600.0
const val TOKEN_RETRY_S = 300.0

enum class LinkState { UNPAIRED, CONNECTING, CONNECTED, WAITING, STOPPED }

class DisplayCardEvent(val title: String, val body: String, val ttlSeconds: Int)

interface PairingStore {
    fun load(): JSONObject?
    fun save(pairing: JSONObject)
    fun delete()
}

class Backoff {
    var failures = 0
    var floor = 0.0

    fun nextDelay(): Double {
        var delay = BACKOFF_BASE_S * (2.0).pow(failures)
        if (delay > BACKOFF_MAX_S) delay = BACKOFF_MAX_S
        failures += 1
        delay *= 0.8 + 0.4 * Random.nextDouble()
        return maxOf(delay, floor)
    }

    fun reset() {
        failures = 0
        floor = 0.0
    }
}

/** The first message the companion sends its Muse after pairing. */
const val INTRO_MESSAGE =
    "Initialize Muse Companion as my companion display and phone. " +
        "Redraw your own Muse avatar and send it with " +
        "display.draw_url: a full-color PNG, JPEG, WebP or GIF, as sharp as " +
        "you can make it. The phone fits that picture inside a fixed round " +
        "stage. It blinks, looks around, " +
        "and moves through idle, listening, thinking, speaking, boot, and " +
        "shutdown, the way a full-UI Muse board does. A short tap pets the " +
        "portrait. Holding it sends you a voice note, and the bezel fills for " +
        "that hold. Do not send the " +
        "default gadget character. A GLB URL still displays, but the pixel " +
        "portrait is the one to send. " +
        "Keep the character visible and set the caption with companion.set_status " +
        "to your current activity. Use short plain text with Unicode and emoji " +
        "where they help. You can see through the phone camera with vision.capture, listen " +
        "with voice.listen, and use the phone.* commands registered on this " +
        "device (open links, launch apps, notifications, messages, contacts, " +
        "calendar, location, alarms, timers, clipboard, flashlight, volume, " +
        "ringer, brightness, rotation, vibration, and spoken replies). " +
        "A USB drive plugged in over OTG shows up in usb.list_volumes; " +
        "browse it with usb.list_files and read files with usb.read_file. " +
        "USB serial devices (dev boards, routers, 3D printers, radios, ...) " +
        "show up in usb.serial_list; open one with usb.serial_open and talk " +
        "to it with usb.serial_write_line and usb.serial_read_lines. " +
        "Once Screen control is on, phone.screenshot shows you the screen, " +
        "phone.ui reads it, and phone.tap, phone.swipe, phone.type, and " +
        "phone.press use it. " +
        "Wi-Fi, Bluetooth, NFC, and airplane mode open the system panel. " +
        "Each reply you write is shown as the caption under the " +
        "character, the way a Muse screen does, and spoken when the phone is " +
        "set to. If already set up, refresh the character and current status. " +
        "Tell me if a command fails."

class LinkService(
    private val identity: Identity,
    private val commands: JSONObject,
    private val runCommand: suspend (String, JSONObject, Int?) -> JSONObject,
    private val pairingStore: PairingStore,
    private val version: String,
    private val scope: CoroutineScope,
    private val promptGateway: PromptGateway,
    private val promptCloser: PromptCloser,
    private val loadIntroSent: () -> Boolean,
    private val persistIntro: (Boolean) -> Unit,
    var onCharacterUrl: (suspend (String) -> Boolean)? = null,
    private val logger: (String) -> Unit = {},
) {
    private val _linkState = MutableStateFlow(LinkState.STOPPED)
    val linkState: StateFlow<LinkState> = _linkState

    private val _statusDetail = MutableStateFlow("")
    val statusDetail: StateFlow<String> = _statusDetail

    private val _agentName = MutableStateFlow<String?>(null)
    val agentNameFlow: StateFlow<String?> = _agentName

    private val _chatEvents = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 64)
    val chatEvents: SharedFlow<ChatEvent> = _chatEvents

    private val _displayCards = MutableSharedFlow<DisplayCardEvent>(extraBufferCapacity = 16)
    val displayCards: SharedFlow<DisplayCardEvent> = _displayCards

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notices: SharedFlow<String> = _notices

    private val _workingStatus = MutableStateFlow("")
    val workingStatus: StateFlow<String> = _workingStatus

    var invokesSeen = 0
        private set
    var resultsSent = 0
        private set
    var lastCommand = ""
        private set
    var lastCommandResult = ""
        private set

    private val _linkLog = MutableStateFlow<List<String>>(emptyList())
    val linkLog: StateFlow<List<String>> = _linkLog

    @Volatile
    private var stopRequested = false
    private var stopCompleter = CompletableDeferred<Unit>()
    private var sleepCompleter: CompletableDeferred<Unit>? = null
    private var loopJob: Job? = null
    private var current: LinkSession? = null
    private var lastRefreshAttempt = Double.NEGATIVE_INFINITY
    private var sdkToken: String? = null
    private var sdkTokenReportAttempted = false
    private var introSent = loadIntroSent()
    private var introSkipLogged = false

    val isRegistered: Boolean get() = current?.registeredAt != null
    val agentName: String? get() = _agentName.value

    private fun log(message: String) {
        logger(message)
        val line = if (message.length > 180) message.substring(0, 180) else message
        val list = _linkLog.value.toMutableList()
        list.add(line)
        while (list.size > 30) list.removeAt(0)
        _linkLog.value = list
    }

    private fun setState(state: LinkState, detail: String = "") {
        _linkState.value = state
        _statusDetail.value = detail
    }

    fun start() {
        if (loopJob != null) return
        stopRequested = false
        stopCompleter = CompletableDeferred()
        loopJob = scope.launch {
            try {
                runLoop()
            } finally {
                loopJob = null
            }
        }
    }

    suspend fun stop() {
        stopRequested = true
        if (!stopCompleter.isCompleted) stopCompleter.complete(Unit)
        wakeSleeper()
        loopJob?.join()
        setState(LinkState.STOPPED)
    }

    fun stopAsync() {
        stopRequested = true
        if (!stopCompleter.isCompleted) stopCompleter.complete(Unit)
        wakeSleeper()
    }

    /** Cut any current backoff or poll sleep short (pairing wizard). */
    fun wake() = wakeSleeper()

    private fun wakeSleeper() {
        val sleeper = sleepCompleter
        if (sleeper != null && !sleeper.isCompleted) sleeper.complete(Unit)
    }

    fun setSdkToken(token: String?) {
        sdkToken = if (token.isNullOrEmpty()) null else token
        sdkTokenReportAttempted = false
    }

    suspend fun sendChat(
        message: String,
        sessionId: String? = null,
        attachments: List<ChatAttachment> = emptyList(),
    ): JSONObject {
        val session = current
        if (session == null || session.registeredAt == null) {
            return JSONObject().put("ok", false)
                .put("error", "not connected to the Muse")
        }
        return session.sendChat(message, sessionId, attachments)
    }

    fun unpair() {
        pairingStore.delete()
        _agentName.value = null
        clearIntro()
    }

    private fun clearIntro() {
        introSent = false
        introSkipLogged = false
        persistIntro(false)
    }

    private suspend fun runLoop() {
        val backoff = Backoff()
        while (!stopRequested) {
            val pairing = pairingStore.load()
            if (pairing == null) {
                log("not paired; pair from the Muse app to set up")
                setState(LinkState.UNPAIRED)
                sleep(UNPAIRED_POLL_S)
                continue
            }
            val currentPairing = maybeRefresh(pairing, force = false)
            if (currentPairing == null) {
                sleep(TOKEN_RETRY_S)
                continue
            }
            setState(LinkState.CONNECTING, "finding your Muse…")
            val api = apiRoot(currentPairing.optString("api_url_v2"))
            val fetched = fetchVmsWithStatus(
                currentPairing.optString("access_token"),
                root = api,
                version = version,
            )
            if (stopRequested) break
            if (fetched.status == 401) {
                log("device token rejected by the API; refreshing")
                if (maybeRefresh(currentPairing, force = true) == null) {
                    sleep(TOKEN_RETRY_S)
                }
                continue
            }
            val vm = fetched.vms.firstOrNull { it.isDefault }
                ?: fetched.vms.firstOrNull()
            if (vm == null) {
                val delay = backoff.nextDelay()
                log("no VMs leased; retrying")
                setState(LinkState.WAITING, waitingDetail(delay, "no Muse is available"))
                sleep(delay)
                continue
            }
            val (outcome, lasted) = runSession(vm, currentPairing)
            if (stopRequested || outcome == Outcome.STOPPED) break
            if (outcome == Outcome.UNPAIRED) {
                pairingStore.delete()
                _agentName.value = null
                clearIntro()
                log("pairing removed; pair again to set up")
                setState(LinkState.UNPAIRED)
                continue
            }
            if (lasted >= HEALTHY_SESSION_S) backoff.reset()
            if (outcome == Outcome.AUTH_REJECTED || outcome == Outcome.FORBIDDEN) {
                backoff.floor = AUTH_BACKOFF_MIN_S
            }
            val delay = backoff.nextDelay()
            log("reconnecting in ${delay.toInt()}s")
            setState(LinkState.WAITING, waitingDetail(delay, outcomeDetail(outcome)))
            sleep(delay)
        }
    }

    private fun waitingDetail(delay: Double, reason: String): String =
        "$reason — retrying in ${delay.toInt()}s"

    private fun outcomeDetail(outcome: Outcome): String = when (outcome) {
        Outcome.CLOSED -> "connection ended"
        Outcome.AUTH_REJECTED -> "VM credentials refused"
        Outcome.FORBIDDEN -> "not allowed right now"
        Outcome.UNPAIRED -> "unpaired"
        Outcome.STOPPED -> "stopped"
    }

    private suspend fun runSession(
        vm: dev.musecompanion.muse_companion.protocol.LeasedVm,
        pairing: JSONObject,
    ): Pair<Outcome, Double> {
        val device = DeviceDescription(
            nodeId = identity.nodeId,
            displayName = "Muse Companion",
            version = version,
            commands = commands,
        )
        val session = LinkSession(
            noiseHost = pairing.optString("noise_host").ifEmpty { DEFAULT_NOISE_HOST },
            vmId = vm.vmId.ifEmpty { vm.vmName },
            vmAuthToken = vm.vmAuthToken,
            device = device,
            runCommand = runCommand,
            userAgent = museUserAgent(version),
            promptGateway = promptGateway,
            promptCloser = promptCloser,
        )
        session.attachScope(scope)
        session.onStatus = { status ->
            log(status)
            when {
                status.startsWith("identity:") -> {
                    val name = status.substring("identity:".length)
                    _agentName.value = name
                    if (_linkState.value == LinkState.CONNECTED) {
                        setState(LinkState.CONNECTED, name)
                    }
                }
                status.startsWith("invoke:") -> {
                    invokesSeen += 1
                    lastCommand = status.substring("invoke:".length)
                }
                status.startsWith("result:") -> {
                    resultsSent += 1
                    lastCommandResult = status.substring("result:".length)
                }
            }
        }
        session.onIdentity = { result ->
            val url = avatarUrlFromIdentity(result)
            val draw = onCharacterUrl
            if (url != null && draw != null) {
                scope.launch { drawCharacterWithRetry(draw, url) }
            }
        }
        session.onChatEvent = { event -> _chatEvents.tryEmit(event) }
        session.onDisplayCard = { title, body, ttl ->
            _displayCards.tryEmit(DisplayCardEvent(title, body, ttl))
        }
        session.onNotice = { text ->
            if (text.isNotEmpty()) _notices.tryEmit(text)
        }
        session.onWorkingStatus = { text -> _workingStatus.value = text }
        session.onRegistered = {
            setState(LinkState.CONNECTED, _agentName.value ?: "registered")
        }
        session.onSubscribed = {
            scope.launch { introduce(session) }
        }
        log("connecting to ${vm.vmName.ifEmpty { vm.vmId }}")
        setState(LinkState.CONNECTING, "connecting to your Muse…")
        current = session
        setState(LinkState.CONNECTING, "registering…")
        val outcome = try {
            session.run(scope, stopCompleter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("session failed: ${e.message}")
            Outcome.CLOSED
        } finally {
            if (current === session) current = null
        }
        val registeredAt = session.registeredAt
        val lasted = if (registeredAt == null) {
            0.0
        } else {
            (System.currentTimeMillis() - registeredAt) / 1000.0
        }
        log("session ended: ${outcome.name.lowercase()}")
        return outcome to lasted
    }

    private suspend fun drawCharacterWithRetry(
        draw: suspend (String) -> Boolean,
        url: String,
    ) {
        for (attempt in 0 until 3) {
            try {
                if (draw(url)) {
                    log("character drawn from identity")
                    return
                }
                log("character draw not applied, attempt ${attempt + 1}")
            } catch (e: Exception) {
                log("character draw failed, attempt ${attempt + 1}: ${e.message}")
            }
            if (attempt < 2) delay(2000L * (attempt + 1))
        }
        log("character draw failed after 3 attempts; intro will be retried")
        introSent = false
        persistIntro(false)
    }

    private suspend fun introduce(session: LinkSession) {
        if (introSent) {
            if (!introSkipLogged) {
                introSkipLogged = true
                log("setup message already sent")
            }
            return
        }
        if (current !== session || session.registeredAt == null) return
        introSent = true
        val result = session.sendChat(INTRO_MESSAGE)
        if (current !== session) return
        if (result.optBoolean("ok", false)) {
            log("asked the Muse for its character")
            persistIntro(true)
        } else {
            introSent = false
            log(
                "character intro was not accepted: " +
                    (result.optString("error").ifEmpty {
                        result.optInt("status").toString()
                    })
            )
        }
    }

    /**
     * Return current pairing, rotating tokens first if they are due.
     * Null only when a due refresh failed and the old token should not
     * be used yet; the pairing is deleted when it has been revoked.
     */
    private fun maybeRefresh(pairing: JSONObject, force: Boolean): JSONObject? {
        val savedAt = pairing.optDouble("access_token_saved_at", 0.0)
        val age = System.currentTimeMillis() / 1000.0 - savedAt
        val token = sdkToken
        val reportDue = !token.isNullOrEmpty() && !sdkTokenReportAttempted
        val due = force || age >= TOKEN_REFRESH_AGE_S
        if (!due && !reportDue) return pairing
        val now = System.currentTimeMillis() / 1000.0
        if (!force && now - lastRefreshAttempt < TOKEN_RETRY_S) return pairing
        lastRefreshAttempt = now
        if (reportDue) {
            sdkTokenReportAttempted = true
            log("refreshing device token to report the SDK token")
        }
        val refreshed = refreshDeviceToken(
            pairing.optString("refresh_token"),
            identity.nodeId,
            root = apiRoot(pairing.optString("api_url_v2")),
            sdkToken = sdkToken,
            version = version,
        )
        if (refreshed.tokens != null) {
            val next = JSONObject(pairing.toString())
            next.put("access_token", refreshed.tokens["access_token"])
            next.put("refresh_token", refreshed.tokens["refresh_token"])
            next.put(
                "access_token_saved_at",
                System.currentTimeMillis() / 1000,
            )
            pairingStore.save(next)
            log("device token rotated")
            sdkTokenReportAttempted = true
            return next
        }
        if (!due) {
            log("SDK token report refresh failed; keeping the pairing")
            return pairing
        }
        if (refreshed.status == 401) {
            pairingStore.delete()
            clearIntro()
            log("pairing revoked; pair again to set up")
            setState(LinkState.UNPAIRED)
            return null
        }
        return if (force) null else pairing
    }

    private suspend fun sleep(seconds: Double) {
        if (stopRequested) return
        val completer = CompletableDeferred<Unit>()
        sleepCompleter = completer
        try {
            withTimeoutOrNullSafe((seconds * 1000).toLong()) { completer.await() }
        } finally {
            if (sleepCompleter === completer) sleepCompleter = null
        }
    }

    private suspend fun withTimeoutOrNullSafe(
        timeoutMs: Long,
        block: suspend () -> Unit,
    ) {
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block() }
    }
}

/** PairingStore backed by the Keystore-encrypted secure store. */
class SecurePairingStore(
    private val secure: dev.musecompanion.muse_companion.data.SecureStore,
) : PairingStore {
    override fun load(): JSONObject? {
        val raw = secure.read(
            dev.musecompanion.muse_companion.data.SecureStore.KEY_PAIRING_RECORD
        ) ?: return null
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            null
        }
    }

    override fun save(pairing: JSONObject) {
        secure.write(
            dev.musecompanion.muse_companion.data.SecureStore.KEY_PAIRING_RECORD,
            pairing.toString(),
        )
    }

    override fun delete() {
        secure.delete(
            dev.musecompanion.muse_companion.data.SecureStore.KEY_PAIRING_RECORD
        )
    }
}
