package dev.musecompanion.muse_companion

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import dev.musecompanion.muse_companion.agent.AgentMemoryStore
import dev.musecompanion.muse_companion.agent.LocalAgent
import dev.musecompanion.muse_companion.data.ActivityLog
import dev.musecompanion.muse_companion.data.CanvasStore
import dev.musecompanion.muse_companion.data.CardStore
import dev.musecompanion.muse_companion.data.ChatHistory
import dev.musecompanion.muse_companion.data.ChatOutbox
import dev.musecompanion.muse_companion.data.ChatStore
import dev.musecompanion.muse_companion.data.CompanionHealth
import dev.musecompanion.muse_companion.data.DisplayCardState
import dev.musecompanion.muse_companion.data.InteractiveCardStore
import dev.musecompanion.muse_companion.data.MediaQueueStore
import dev.musecompanion.muse_companion.data.SceneStore
import dev.musecompanion.muse_companion.data.SecureStore
import dev.musecompanion.muse_companion.data.SensorReader
import dev.musecompanion.muse_companion.data.SettingsStore
import dev.musecompanion.muse_companion.data.StagePose
import dev.musecompanion.muse_companion.data.StageStore
import dev.musecompanion.muse_companion.data.VisionAnalyzer
import dev.musecompanion.muse_companion.data.WorkspaceFiles
import dev.musecompanion.muse_companion.data.activityCaption
import dev.musecompanion.muse_companion.data.captionFromReply
import dev.musecompanion.muse_companion.data.speakableReply
import dev.musecompanion.muse_companion.executor.CommandExecutor
import dev.musecompanion.muse_companion.integrations.HomeConfig
import dev.musecompanion.muse_companion.integrations.MqttBridge
import dev.musecompanion.muse_companion.phone.MuseBridge
import dev.musecompanion.muse_companion.protocol.ChatAttachment
import dev.musecompanion.muse_companion.protocol.Credentials
import dev.musecompanion.muse_companion.protocol.Identity
import dev.musecompanion.muse_companion.protocol.PairingSession
import dev.musecompanion.muse_companion.protocol.ProvisionFailed
import dev.musecompanion.muse_companion.protocol.apiRoot
import dev.musecompanion.muse_companion.protocol.fetchVmsWithStatus
import dev.musecompanion.muse_companion.protocol.generateMac
import dev.musecompanion.muse_companion.protocol.httpsImageUrlInReply
import dev.musecompanion.muse_companion.protocol.isOnline
import dev.musecompanion.muse_companion.protocol.isValidIdentityMac
import dev.musecompanion.muse_companion.service.ApprovalManager
import dev.musecompanion.muse_companion.service.LinkForegroundService
import dev.musecompanion.muse_companion.service.LinkService
import dev.musecompanion.muse_companion.service.LinkState
import dev.musecompanion.muse_companion.service.PromptCloser
import dev.musecompanion.muse_companion.service.PromptGateway
import dev.musecompanion.muse_companion.service.SecurePairingStore
import dev.musecompanion.muse_companion.service.SetupController
import dev.musecompanion.muse_companion.service.SetupEvent
import dev.musecompanion.muse_companion.service.SetupNetwork
import dev.musecompanion.muse_companion.service.SetupTransport
import dev.musecompanion.muse_companion.voice.LiveMode
import dev.musecompanion.muse_companion.voice.SpokenPlayer
import dev.musecompanion.muse_companion.voice.TtsRouter
import dev.musecompanion.muse_companion.voice.VoiceNoteSender
import dev.musecompanion.muse_companion.voice.VoiceRecorder
import dev.musecompanion.muse_companion.voice.WakeWordService
import dev.musecompanion.muse_companion.voice.awaitBridge
import io.flutter.plugin.common.BinaryMessenger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Application object: builds the object graph once (stores, bridges,
 * executor, link service, BLE setup, local agent) so the foreground
 * service and the UI share one link, one chat history, and one stage.
 */
class MuseNativeApp : Application() {

    lateinit var settings: SettingsStore
        private set
    lateinit var secure: SecureStore
        private set
    lateinit var identity: Identity
        private set
    lateinit var chatHistory: ChatHistory
        private set
    lateinit var chatStore: ChatStore
        private set
    lateinit var outbox: ChatOutbox
        private set
    lateinit var stage: StageStore
        private set
    lateinit var displayCards: CardStore
        private set
    lateinit var interactiveCards: InteractiveCardStore
        private set
    lateinit var activity: ActivityLog
        private set
    lateinit var files: WorkspaceFiles
        private set
    lateinit var scenes: SceneStore
        private set
    lateinit var canvas: CanvasStore
        private set
    lateinit var mediaQueue: MediaQueueStore
        private set
    lateinit var approvals: ApprovalManager
        private set
    lateinit var spokenPlayer: SpokenPlayer
        private set
    lateinit var memory: AgentMemoryStore
        private set

    lateinit var bridge: MuseBridge
        private set
    lateinit var executor: CommandExecutor
        private set
    lateinit var link: LinkService
        private set
    lateinit var agent: LocalAgent
        private set
    lateinit var tts: TtsRouter
        private set
    lateinit var recorder: VoiceRecorder
        private set
    lateinit var wakeWord: WakeWordService
        private set
    lateinit var liveMode: LiveMode
        private set

    private lateinit var ble: GadgetBlePeripheral
    private lateinit var setup: SetupController
    private lateinit var pairingSession: PairingSession

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    var appInForeground: Boolean = false

    @Volatile
    var graphReady: Boolean = false
        private set

    private val _bleAdvertising = MutableStateFlow(false)
    val bleAdvertising: StateFlow<Boolean> = _bleAdvertising

    private val _setupEvents = MutableSharedFlow<SetupEvent>(extraBufferCapacity = 32)
    val setupEvents: SharedFlow<SetupEvent> = _setupEvents

    private val _activityText = MutableStateFlow("")
    val activityText: StateFlow<String> = _activityText

    private val _noticeText = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val noticeText: SharedFlow<String> = _noticeText

    /** Chat session id, set when the user starts a new session. */
    @Volatile
    var chatSessionId: String? = null
        private set

    fun newChatSession() {
        chatSessionId = UUID.randomUUID().toString()
        activity.log("chat", "new session started")
    }

    /** Records + sends a voice note (recorder stop path). */
    fun sendVoiceNote(wav: ByteArray) {
        val path = saveAttachment(wav, "voice-note.wav")
        sendChat("", path, "audio/wav", "voice-note.wav")
    }

    /** Runs one executor command from the UI (media transport etc.). */
    fun runExecutor(name: String, args: JSONObject) {
        if (!graphReady) return
        appScope.launch { executor.run(name, args, null) }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsStore(this)
        secure = SecureStore(this)
        identity = loadIdentity()
        chatHistory = ChatHistory()
        chatStore = ChatStore(this)
        chatStore.restore(chatHistory)
        outbox = ChatOutbox(this)
        stage = StageStore(filesDir, settings)
        displayCards = CardStore()
        interactiveCards = InteractiveCardStore()
        activity = ActivityLog()
        files = WorkspaceFiles(filesDir)
        scenes = SceneStore(filesDir)
        canvas = CanvasStore(filesDir)
        mediaQueue = MediaQueueStore()
        approvals = ApprovalManager(settings)
        spokenPlayer = SpokenPlayer(this)
        memory = AgentMemoryStore(this)
        wireChatCallbacks()
        wireApprovalNotifications()
    }

    private fun loadIdentity(): Identity {
        val stored = secure.read(SecureStore.KEY_IDENTITY_MAC)
        if (stored != null && isValidIdentityMac(stored)) return Identity(stored)
        val generated = generateMac()
        secure.write(SecureStore.KEY_IDENTITY_MAC, generated)
        return Identity(generated)
    }

    // -- Chat routing ----------------------------------------------------

    private fun wireChatCallbacks() {
        chatHistory.onCaption = { text ->
            stage.setCaption(captionFromReply(text))
        }
        chatHistory.onAssistantDone = { text ->
            stage.setPose(StagePose.IDLE)
            val imageUrl = httpsImageUrlInReply(text)
            if (imageUrl != null && graphReady) {
                appScope.launch { drawCharacter(imageUrl) }
            }
            if (graphReady) {
                val spoken = speakableReply(text)
                if (spoken.isNotEmpty()) {
                    appScope.launch { runCatching { tts.speak(spoken) } }
                }
            }
        }
        chatHistory.onActivity = { code ->
            stage.setPose(poseForActivity(code))
            _activityText.value = activityCaption(code) ?: ""
        }
        chatHistory.onHeard = {
            // The heard transcript already replaced the voice-note
            // bubble inside ChatHistory; nothing extra to do.
        }
    }

    /** Downloads (or decodes) a character image and puts it on stage. */
    suspend fun drawCharacter(url: String): Boolean {
        val result = executor.run(
            "display.draw_url", JSONObject().put("url", url), 60_000
        )
        return result.ok
    }

    // -- Approval notifications ------------------------------------------

    private fun wireApprovalNotifications() {
        approvals.onNeedsNotification = { request ->
            if (!appInForeground) postApprovalNotification(request.id, request.title, request.text)
        }
        approvals.onRequestCleared = { id ->
            val manager = getSystemService(NotificationManager::class.java)
            manager?.cancel(id.hashCode())
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_APPROVE -> approvals.answer(
                        dev.musecompanion.muse_companion.service.ApprovalChoice.ONCE
                    )
                    ACTION_DENY -> approvals.answer(
                        dev.musecompanion.muse_companion.service.ApprovalChoice.DENY
                    )
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_APPROVE)
            addAction(ACTION_DENY)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    private fun postApprovalNotification(id: String, title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(APPROVAL_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    APPROVAL_CHANNEL, "Approvals",
                    NotificationManager.IMPORTANCE_HIGH,
                )
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val approveIntent = PendingIntent.getBroadcast(
            this, 1, Intent(ACTION_APPROVE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val denyIntent = PendingIntent.getBroadcast(
            this, 2, Intent(ACTION_DENY).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, APPROVAL_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .addAction(0, "Allow once", approveIntent)
            .addAction(0, "Deny", denyIntent)
            .build()
        try {
            manager.notify(id.hashCode(), notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted; the in-app dialog remains.
        }
    }

    // -- Graph (needs an Activity for the phone bridge) -------------------

    fun attachActivity(hostActivity: MainActivity) {
        if (graphReady) return
        val phoneBridge = PhoneBridge(hostActivity)
        phoneBridge.register(BinaryMessenger())
        bridge = MuseBridge()
        tts = TtsRouter(this, bridge, settings, secure, spokenPlayer)
        recorder = VoiceRecorder(bridge)

        executor = CommandExecutor(
            context = this,
            bridge = bridge,
            settings = settings,
            secure = secure,
            stage = stage,
            displayCards = displayCards,
            interactiveCards = interactiveCards,
            files = files,
            scenes = scenes,
            mediaQueue = mediaQueue,
            sensors = SensorReader(this),
            health = CompanionHealth(this, APP_VERSION),
            vision = VisionAnalyzer(files),
            recorder = recorder,
            postToMuse = { message, path, mime, name ->
                postToMuse(message, path, mime, name)
            },
            saveAttachment = { bytes, name -> saveAttachment(bytes, name) },
            runLocalTask = { task -> agent.runTask(task) },
        )
        agent = LocalAgent(this, settings, executor, approvals, canvas, memory)

        val pairingStore = SecurePairingStore(secure)
        link = LinkService(
            identity = identity,
            commands = loadCommandSpecs(),
            runCommand = { name, args, timeoutMs ->
                executor.run(name, args, timeoutMs).rawEnvelope()
            },
            pairingStore = pairingStore,
            version = APP_VERSION,
            scope = appScope,
            promptGateway = PromptGateway { id, title, body, ttl ->
                approvals.request(id, title, body, null, ttl)
            },
            promptCloser = object : PromptCloser {
                override fun closePrompt(serverPromptId: String) {
                    approvals.withdraw(serverPromptId)
                }
            },
            loadIntroSent = { settings.loadIntroSent() },
            persistIntro = { sent -> settings.saveIntroSent(sent) },
            onCharacterUrl = { url -> drawCharacter(url) },
            logger = { message -> activity.log("link", message) },
        )
        link.setSdkToken(secure.read(SecureStore.KEY_SDK_TOKEN))
        wireLinkCollectors()

        interactiveCards.onChoice = { choice -> sendChat(choice.label) }
        liveMode = LiveMode(
            service = object : VoiceNoteSender {
                override suspend fun sendVoiceNote(wav: ByteArray) {
                    val path = saveAttachment(wav, "voice-note.wav")
                    sendChat("", path, "audio/wav", "voice-note.wav")
                }
            },
            recorder = recorder,
            stage = stage,
            scope = appScope,
        )
        wakeWord = WakeWordService(this, bridge) { liveMode.start() }
        syncWakeWord()
        buildSetup(pairingStore)
        startBackgroundLoops()
        graphReady = true
    }

    private fun wireLinkCollectors() {
        appScope.launch {
            link.chatEvents.collect { event ->
                chatHistory.applyServerEvent(event.event, event.payload)
                chatStore.save(chatHistory)
            }
        }
        appScope.launch {
            link.displayCards.collect { card ->
                displayCards.show(
                    DisplayCardState(title = card.title, body = card.body)
                )
                activity.log("display", card.title)
            }
        }
        appScope.launch {
            link.notices.collect { text -> _noticeText.tryEmit(text) }
        }
        appScope.launch {
            var wasConnected = false
            link.linkState.collect { state ->
                val connected = state == LinkState.CONNECTED
                if (connected && !wasConnected) flushOutbox()
                wasConnected = connected
            }
        }
    }

    private suspend fun flushOutbox() {
        val queued = outbox.load()
        if (queued.isEmpty()) return
        val remaining = mutableListOf<ChatOutbox.Queued>()
        for (item in queued) {
            val attachments = item.attachmentBase64?.let { encoded ->
                try {
                    listOf(
                        ChatAttachment(
                            item.attachmentMime ?: "application/octet-stream",
                            item.attachmentName ?: "attachment",
                            Base64.decode(encoded, Base64.DEFAULT),
                        )
                    )
                } catch (e: Exception) {
                    emptyList()
                }
            } ?: emptyList()
            val result = link.sendChat(item.text, item.sessionId, attachments)
            if (result.optBoolean("ok", false)) {
                chatHistory.markSent(item.messageId)
            } else {
                chatHistory.markFailed(item.messageId, result.optString("error"))
                remaining += item
            }
        }
        outbox.save(remaining)
        chatStore.save(chatHistory)
    }

    // -- Chat sending (UI + share intents) ---------------------------------

    fun sendChat(
        text: String,
        attachmentPath: String? = null,
        attachmentMime: String? = null,
        attachmentName: String? = null,
    ) {
        val bytes = attachmentPath?.let { path ->
            try {
                File(path).readBytes()
            } catch (e: Exception) {
                null
            }
        }
        val id = chatHistory.addSending(text, bytes, attachmentMime, attachmentName)
        chatStore.save(chatHistory)
        val attachments = if (bytes != null) {
            listOf(
                ChatAttachment(
                    attachmentMime ?: "application/octet-stream",
                    attachmentName ?: "attachment",
                    bytes,
                )
            )
        } else {
            emptyList()
        }
        appScope.launch {
            if (graphReady && link.isRegistered) {
                val result = link.sendChat(text, chatSessionId, attachments)
                if (result.optBoolean("ok", false)) {
                    chatHistory.markSent(id)
                } else {
                    chatHistory.markFailed(id, result.optString("error"))
                }
            } else {
                val queue = outbox.load().toMutableList()
                queue += ChatOutbox.Queued(
                    messageId = id,
                    text = text,
                    sessionId = null,
                    attachmentMime = attachmentMime,
                    attachmentName = attachmentName,
                    attachmentBase64 = bytes?.let {
                        Base64.encodeToString(it, Base64.NO_WRAP)
                    },
                )
                outbox.save(queue)
                chatHistory.markQueued(id, "waiting for the link")
            }
            chatStore.save(chatHistory)
        }
    }

    /** Executor path: posts only when the link is live (Dart parity). */
    private fun postToMuse(
        message: String,
        attachmentPath: String?,
        attachmentMime: String?,
        attachmentName: String?,
    ): JSONObject {
        if (!graphReady || !link.isRegistered) {
            return JSONObject().put("ok", false)
                .put("error", "not connected to the Muse")
        }
        val bytes = attachmentPath?.let { path ->
            try {
                File(path).readBytes()
            } catch (e: Exception) {
                null
            }
        }
        val attachments = if (bytes != null) {
            listOf(
                ChatAttachment(
                    attachmentMime ?: "application/octet-stream",
                    attachmentName ?: "attachment",
                    bytes,
                )
            )
        } else {
            emptyList()
        }
        val id = chatHistory.addSending(message, bytes, attachmentMime, attachmentName)
        val result = runBlocking { link.sendChat(message, null, attachments) }
        if (result.optBoolean("ok", false)) {
            chatHistory.markSent(id)
        } else {
            chatHistory.markFailed(id, result.optString("error"))
        }
        chatStore.save(chatHistory)
        return result
    }

    fun saveAttachment(bytes: ByteArray, name: String): String {
        val dir = File(filesDir, "chat_attachments").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "${System.currentTimeMillis()}-$safe")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    fun attachmentsDir(): File = File(filesDir, "chat_attachments").apply { mkdirs() }

    // -- Link lifecycle ------------------------------------------------------

    fun startLink() {
        if (!graphReady) return
        link.start()
        LinkForegroundService.start(this)
    }

    fun stopLink() {
        if (graphReady) link.stopAsync()
        LinkForegroundService.stop(this)
    }

    fun unpair() {
        if (graphReady) link.unpair()
        activity.log("link", "pairing removed")
    }

    fun setSdkToken(token: String?) {
        if (token.isNullOrEmpty()) {
            secure.delete(SecureStore.KEY_SDK_TOKEN)
        } else {
            secure.write(SecureStore.KEY_SDK_TOKEN, token)
        }
        if (graphReady) {
            link.setSdkToken(token)
            buildSetup(SecurePairingStore(secure))
        }
    }

    // -- BLE setup -----------------------------------------------------------

    private fun buildSetup(pairingStore: SecurePairingStore) {
        pairingSession = PairingSession(
            nodeId = identity.nodeId,
            deviceId = identity.deviceId,
            mac = identity.mac,
            firmwareVersion = APP_VERSION,
            sdkToken = secure.read(SecureStore.KEY_SDK_TOKEN),
        )
        ble = GadgetBlePeripheral(this, object : GadgetBlePeripheral.Listener {
            override fun onWrite(data: ByteArray, mtu: Int) {
                if (graphReady) setup.onWrite(data)
            }

            override fun onConnected() {
                activity.log("ble", "setup client connected")
            }

            override fun onDisconnected() {
                if (graphReady) setup.onDisconnect()
            }

            override fun onMtu(mtu: Int) = Unit

            override fun onError(message: String) {
                activity.log("ble", "error: $message")
            }
        })
        setup = SetupController(
            pairing = pairingSession,
            identity = identity,
            version = APP_VERSION,
            transport = object : SetupTransport {
                override suspend fun sendPackets(packets: List<ByteArray>) {
                    for ((index, packet) in packets.withIndex()) {
                        if (index > 0) delay(50)
                        ble.notify(packet)
                    }
                }

                override fun mtu(): Int = ble.currentMtu()

                override fun disconnect(delayMs: Long) {
                    appScope.launch {
                        delay(delayMs)
                        ble.disconnect()
                    }
                }
            },
            network = object : SetupNetwork {
                override suspend fun isOnline(): Boolean = isOnline()

                override fun currentConnectionEntry(): JSONObject = JSONObject()
                    .put("ssid", "this phone")
                    .put("state", "connected")
            },
            provision = { credentials, commit ->
                runProvision(credentials, commit, pairingStore)
            },
            onComplete = {
                link.wake()
                appScope.launch {
                    delay(1000)
                    stopBle()
                }
            },
            logger = { message -> activity.log("ble", message) },
            scope = appScope,
        )
        setup.onEvent = { event -> _setupEvents.tryEmit(event) }
        setup.start()
    }

    private suspend fun runProvision(
        credentials: Credentials,
        commit: (save: () -> Boolean) -> Boolean,
        pairingStore: SecurePairingStore,
    ) {
        val fetched = try {
            fetchVmsWithStatus(
                credentials.accessToken,
                root = apiRoot(credentials.apiUrlV2),
                version = APP_VERSION,
            )
        } catch (e: Exception) {
            throw ProvisionFailed("provision_verify_failed")
        }
        if (fetched.status == 401) throw ProvisionFailed("provision_unauthorized")
        if (fetched.status == null) throw ProvisionFailed("provision_verify_failed")
        val record = JSONObject()
            .put("access_token", credentials.accessToken)
            .put("refresh_token", credentials.refreshToken)
            .put("access_token_saved_at", System.currentTimeMillis() / 1000)
            .put("api_url_v2", credentials.apiUrlV2)
            .put("noise_host", credentials.noiseHost)
            .put("username", credentials.username)
        val saved = commit { pairingStore.save(record); true }
        if (!saved) {
            // Session ended after verify; the credentials are proven
            // good, so keep them anyway (Dart parity).
            pairingStore.save(record)
        }
        activity.log("ble", "pairing saved for ${credentials.username}")
    }

    fun startBle() {
        if (!graphReady) return
        val paired = SecurePairingStore(secure).load() != null
        val started = ble.start(
            identity.bleName,
            paired,
            UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c"),
            UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01"),
            UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c"),
        )
        _bleAdvertising.value = started
        if (started) activity.log("ble", "advertising as ${identity.bleName}")
    }

    fun stopBle() {
        if (!graphReady) return
        ble.stop()
        _bleAdvertising.value = false
    }

    val bleSupported: Boolean get() = graphReady && ble.isSupported()
    val bluetoothOn: Boolean get() = graphReady && ble.isBluetoothOn()

    // -- Background loops ------------------------------------------------------

    fun syncWakeWord() {
        if (!graphReady) return
        val s = settings.current()
        wakeWord.sync(s.wakeWordEnabled, s.wakeWordSensitivity)
    }

    private fun startBackgroundLoops() {
        appScope.launch { autoCaptureLoop() }
        appScope.launch { mqttBridgeLoop() }
    }

    private suspend fun autoCaptureLoop() {
        var lastCaptureMs = 0L
        while (true) {
            delay(30_000)
            val s = settings.current()
            if (!s.autoCaptureEnabled) continue
            val intervalMs = s.autoCaptureIntervalMinutes.coerceAtLeast(1) * 60_000L
            if (System.currentTimeMillis() - lastCaptureMs < intervalMs) continue
            lastCaptureMs = System.currentTimeMillis()
            try {
                val jpeg = awaitBridge { r ->
                    bridge.callDirect("captureJpeg", mapOf("facing" to s.cameraFacing), r)
                } as? ByteArray ?: continue
                val path = saveAttachment(jpeg, "auto-capture.jpg")
                val stamp = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", java.util.Locale.US
                ).format(java.util.Date())
                sendChat(
                    "Auto-capture $stamp (${s.cameraFacing} camera)",
                    path, "image/jpeg", "auto-capture.jpg",
                )
            } catch (e: Exception) {
                // Best-effort; the next interval retries.
            }
        }
    }

    private suspend fun mqttBridgeLoop() {
        val bridgeMqtt = MqttBridge()
        var discoverySentFor: String? = null
        while (true) {
            delay(30_000)
            val s = settings.current()
            if (!s.mqttEnabled || s.mqttHost.isEmpty()) continue
            val config = HomeConfig(
                mqttEnabled = true,
                mqttHost = s.mqttHost,
                mqttPort = s.mqttPort,
                mqttUsername = s.mqttUsername,
                mqttPassword = secure.read(SecureStore.KEY_MQTT_PASSWORD) ?: "",
                mqttTopicPrefix = s.mqttTopicPrefix,
            )
            try {
                val deviceId = identity.nodeId
                if (discoverySentFor != deviceId) {
                    bridgeMqtt.publishDiscovery(config, deviceId, "Muse Companion")
                    discoverySentFor = deviceId
                }
                val health = CompanionHealth(this, APP_VERSION).health()
                val state = JSONObject()
                    .put("battery_level", health.opt("battery_level"))
                    .put("charging", health.optBoolean("charging"))
                    .put("last_seen", java.time.Instant.now().toString())
                bridgeMqtt.publishState(config, state)
            } catch (e: Exception) {
                // Broker outages are transient; the next cycle retries.
            }
        }
    }

    private fun loadCommandSpecs(): JSONObject {
        return try {
            val raw = assets.open("command_specs.json").bufferedReader().use { it.readText() }
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    companion object {
        const val APP_VERSION = "0.3.2"
        private const val APPROVAL_CHANNEL = "muse_approvals"
        private const val ACTION_APPROVE = "dev.musecompanion.muse_companion.APPROVE"
        private const val ACTION_DENY = "dev.musecompanion.muse_companion.DENY"

        @Volatile
        lateinit var instance: MuseNativeApp
            private set

        fun instanceOrNull(): MuseNativeApp? =
            if (::instance.isInitialized) instance else null
    }
}

/** Activity-code → stage pose (avatar_motion.dart / agent_status.dart). */
fun poseForActivity(code: String): StagePose = when (code) {
    "listening" -> StagePose.LISTENING
    "speaking" -> StagePose.SPEAKING
    "error", "failed" -> StagePose.ERROR
    "off", "shutdown", "asleep", "sleep" -> StagePose.OFF
    "boot", "starting" -> StagePose.BOOT
    "", "idle", "waiting" -> StagePose.IDLE
    else -> StagePose.THINKING
}
