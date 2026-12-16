package dev.musecompanion.muse_companion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp

/**
 * The Dashboard: native link/agent status — connection state, the
 * paired Muse's name, identity, and invoke/result counters. (The
 * Flutter build rendered the same state natively; there is no
 * embedded web dashboard.)
 */
@Composable
fun DashboardScreen(app: MuseNativeApp) {
    val linkState by app.link.linkState.collectAsState()
    val statusDetail by app.link.statusDetail.collectAsState()
    val agentName by app.link.agentNameFlow.collectAsState()
    val settings by app.settings.settingsFlow.collectAsState()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Dashboard", style = MaterialTheme.typography.headlineSmall)
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Link", style = MaterialTheme.typography.titleMedium)
                Text("State: ${linkState.name.lowercase()} ($statusDetail)")
                Text("Agent: ${agentName ?: "—"}")
                Text("Node: ${app.identity.nodeId}")
                Text("Device: ${app.identity.deviceId}")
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
            }
        }
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Companion", style = MaterialTheme.typography.titleMedium)
                Text("Speak replies: ${settings.speakReplies}")
                Text("Wake word: ${settings.wakeWordEnabled} (${settings.wakeWordModel})")
                Text("Auto-capture: ${settings.autoCaptureEnabled}")
                Text("LM Studio: ${settings.lmStudioEnabled} @ ${settings.lmStudioUrl}")
                Text("SystemOne: ${settings.systemOneEnabled}")
            }
        }
    }
}
