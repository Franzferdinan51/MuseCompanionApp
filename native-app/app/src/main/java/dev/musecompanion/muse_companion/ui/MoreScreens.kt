package dev.musecompanion.muse_companion.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.voice.LivePhase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The More tab: secondary screens of the companion. */
@Composable
fun MoreMenuScreen(onOpen: (MoreScreen) -> Unit) {
    val items = listOf(
        MoreScreen.ACTIVITY to "Activity log",
        MoreScreen.MEDIA to "Media queue",
        MoreScreen.MEMORY to "Agent memory & approvals",
        MoreScreen.CANVAS to "Canvas documents",
        MoreScreen.LIVE to "Live (hands-free)",
        MoreScreen.DIAGNOSTICS to "Diagnostics",
        MoreScreen.SETTINGS to "Settings",
        MoreScreen.PAIRING to "Pairing",
    )
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("More", style = MaterialTheme.typography.headlineSmall) }
        items(items) { (screen, label) ->
            MuseCard(Modifier.fillMaxWidth().clickable { onOpen(screen) }) {
                Text(label, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun ScreenScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("Back") }
        }
        content()
    }
}

/** Activity: the in-app event log (link, commands, notices, errors). */
@Composable
fun ActivityScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val entries by app.activity.entries.collectAsState()
    ScreenScaffold("Activity", onBack) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MuseButton(onClick = { app.activity.clear() }) { Text("Clear") }
        }
        val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(entries.asReversed()) { entry ->
                Text(
                    "${fmt.format(Date(entry.atMs))}  [${entry.category}] ${entry.text}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Media: the media queue with transport controls. */
@Composable
fun MediaScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val items by app.mediaQueue.items.collectAsState()
    val index by app.mediaQueue.index.collectAsState()
    val playing by app.mediaQueue.playing.collectAsState()
    ScreenScaffold("Media", onBack) {
        Text("Now playing: ${items.getOrNull(index)?.title ?: items.getOrNull(index)?.source ?: "—"}")
        Text("State: ${if (playing) "playing" else "stopped"} • ${items.size} queued")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MuseButton(onClick = {
                app.runExecutor("media.control", org.json.JSONObject().put("action", "previous"))
            }) { Text("Prev") }
            MuseButton(onClick = {
                app.runExecutor(
                    "media.control",
                    org.json.JSONObject().put("action", if (playing) "pause" else "resume"),
                )
            }) { Text(if (playing) "Pause" else "Resume") }
            MuseButton(onClick = {
                app.runExecutor("media.control", org.json.JSONObject().put("action", "next"))
            }) { Text("Next") }
            MuseButton(onClick = {
                app.runExecutor("media.control", org.json.JSONObject().put("action", "stop"))
            }) { Text("Stop") }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(items) { item ->
                Text(
                    "${if (item == items.getOrNull(index)) "▶ " else ""}${item.title ?: item.source}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * Agent memory: the on-device agent's remembered facts, the
 * persisted status line, and the always-allow approval list with
 * per-tool revoke.
 */
@Composable
fun MemoryScreen(app: MuseNativeApp, onBack: () -> Unit) {
    var allowed by remember { mutableStateOf(app.settings.loadAlwaysAllowed()) }
    var facts by remember { mutableStateOf(app.memory.all()) }
    val status = app.settings.loadStatus()
    ScreenScaffold("Agent memory", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Last status", style = MaterialTheme.typography.titleMedium)
                    Text(status.ifEmpty { "—" })
                }
            }
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Remembered facts", style = MaterialTheme.typography.titleMedium)
                    val keys = facts.keys()
                    var any = false
                    while (keys.hasNext()) {
                        val key = keys.next()
                        any = true
                        Text("$key: ${facts.optString(key)}")
                    }
                    if (!any) Text("Nothing remembered yet.")
                }
            }
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Conversation", style = MaterialTheme.typography.titleMedium)
                    MuseButton(onClick = {
                        app.chatHistory.clearAll()
                        app.chatStore.save(app.chatHistory)
                    }) { Text("Clear chat history") }
                }
            }
            MuseCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Always-allowed tools", style = MaterialTheme.typography.titleMedium)
                    if (allowed.isEmpty()) Text("None.")
                    allowed.forEach { tool ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(tool)
                            TextButton(onClick = {
                                val next = allowed - tool
                                app.settings.saveAlwaysAllowed(next)
                                allowed = next
                            }) { Text("Revoke") }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Canvas: versioned HTML documents the agent writes. Documents render
 * in a sandboxed WebView (no JS bridges, no file access) — this is
 * the one WebView in the app, justified because canvas documents are
 * arbitrary agent-authored HTML/SVG, exactly as in the Flutter build.
 */
@Composable
fun CanvasScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val docs by app.canvas.docs.collectAsState()
    var openId by remember { mutableStateOf<String?>(null) }
    ScreenScaffold("Canvas", onBack) {
        val open = docs.firstOrNull { it.id == openId }
        if (open != null) {
            Text(open.title, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { openId = null }) { Text("All documents") }
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        webViewClient = WebViewClient()
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                    }
                },
                update = { it.loadDataWithBaseURL(null, open.html, "text/html", "utf-8", null) },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            if (docs.isEmpty()) Text("No canvas documents yet.")
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(docs) { doc ->
                    MuseCard(Modifier.fillMaxWidth().clickable { openId = doc.id }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(doc.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(doc.updatedAtMs)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Live: the hands-free conversation loop with its phase + stop. */
@Composable
fun LiveScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val phase by app.liveMode.phase.collectAsState()
    ScreenScaffold("Live", onBack) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Phase: ${phase.name.lowercase()}")
            Text(
                "Listen → silence → send → think → speak → listen. " +
                    "The mic is never open while Muse thinks or speaks. " +
                    "Auto-ends after 5 minutes without speech.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MuseButton(
                    onClick = { app.liveMode.start() },
                    enabled = phase == LivePhase.IDLE || phase == LivePhase.ENDED,
                ) { Text("Start live") }
                MuseButton(
                    onClick = { app.liveMode.stop() },
                    enabled = phase != LivePhase.IDLE && phase != LivePhase.ENDED,
                ) { Text("Stop") }
            }
        }
    }
}

/** Diagnostics: link counters, identity, and the raw activity tail. */
@Composable
fun DiagnosticsScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val linkState by app.link.linkState.collectAsState()
    val statusDetail by app.link.statusDetail.collectAsState()
    ScreenScaffold("Diagnostics", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Link state: ${linkState.name.lowercase()} ($statusDetail)")
            Text("Node id: ${app.identity.nodeId}")
            Text("Device id: ${app.identity.deviceId}")
            Text("Registered: ${app.link.isRegistered}")
            Text("Invokes run: ${app.link.invokesSeen}")
            Text("Results sent: ${app.link.resultsSent}")
            Text("Last command: ${app.link.lastCommand}")
            Text("Last result: ${app.link.lastCommandResult}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MuseButton(onClick = {
                    app.stopLink()
                    app.startLink()
                }) { Text("Reconnect") }
                MuseButton(onClick = { app.stopLink() }) { Text("Stop link") }
            }
            Text("Link log", style = MaterialTheme.typography.titleMedium)
            val log by app.link.linkLog.collectAsState()
            log.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
            Text("Activity", style = MaterialTheme.typography.titleMedium)
            Text(
                app.activity.formatted().ifEmpty { "—" },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * Pairing: the BLE setup wizard. The phone advertises as a BLE
 * peripheral; the Muse app connects, runs the v5 pairing handshake,
 * and provisions the device tokens over the encrypted session.
 */
@Composable
fun PairingScreen(app: MuseNativeApp, onBack: () -> Unit) {
    val linkState by app.link.linkState.collectAsState()
    val advertising by app.bleAdvertising.collectAsState()
    val events = remember { mutableStateListOf<String>() }
    LaunchedEffect(Unit) {
        app.setupEvents.collect { event ->
            events += event.kind.name.lowercase().replace('_', ' ') +
                if (event.detail.isNotEmpty()) " — ${event.detail}" else ""
        }
    }
    ScreenScaffold("Pairing", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (linkState) {
                dev.musecompanion.muse_companion.service.LinkState.CONNECTED ->
                    Text("Paired and connected. Nothing to do here.")
                dev.musecompanion.muse_companion.service.LinkState.UNPAIRED ->
                    Text("Not paired yet. Start advertising, then pair from the Muse app on the other device.")
                else -> Text("Link: ${linkState.name.lowercase()}")
            }
            Text("BLE name: ${app.identity.bleName}")
            Text("Node id: ${app.identity.nodeId}")
            Text("Device id: ${app.identity.deviceId}")
            Text(
                "Bluetooth: ${if (app.bluetoothOn) "on" else "off"} • " +
                    "BLE peripheral: ${if (app.bleSupported) "supported" else "not available"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MuseButton(
                    onClick = { app.startBle() },
                    enabled = !advertising,
                ) { Text("Start advertising") }
                MuseButton(
                    onClick = { app.stopBle() },
                    enabled = advertising,
                ) { Text("Stop") }
            }
            if (advertising) {
                Text(
                    "Advertising… approve the pairing on the Muse app when it connects.",
                    color = MuseGold,
                )
            }
            if (events.isNotEmpty()) {
                Text("Setup progress", style = MaterialTheme.typography.titleMedium)
                events.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
            }
            MuseButton(onClick = { app.unpair() }) { Text("Remove pairing") }
        }
    }
}
