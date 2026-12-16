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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.data.SecureStore
import dev.musecompanion.muse_companion.service.LinkState

/**
 * Settings: every persisted field of the Flutter build — pairing,
 * display, voice, permissions the agent holds, camera, USB, LM Studio,
 * SystemOne, Home Assistant, MQTT, wake word, and the secrets (which
 * live in the encrypted SecureStore, never in plain prefs).
 */
@Composable
fun SettingsScreen(app: MuseNativeApp, onBack: () -> Unit, onPairing: () -> Unit) {
    val settings by app.settings.settingsFlow.collectAsState()
    val linkState by app.link.linkState.collectAsState()
    val agentName by app.link.agentNameFlow.collectAsState()
    var sdkToken by remember { mutableStateOf(app.secure.read(SecureStore.KEY_SDK_TOKEN) ?: "") }
    var openRouterKey by remember { mutableStateOf(app.secure.read(SecureStore.KEY_OPENROUTER_API_KEY) ?: "") }
    var haToken by remember { mutableStateOf(app.secure.read(SecureStore.KEY_HOME_ASSISTANT_TOKEN) ?: "") }
    var mqttPassword by remember { mutableStateOf(app.secure.read(SecureStore.KEY_MQTT_PASSWORD) ?: "") }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("Back") }
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsCard("Pairing") {
                Text(
                    when (linkState) {
                        LinkState.CONNECTED -> "Paired with ${agentName ?: "your Muse"}"
                        LinkState.UNPAIRED -> "Not paired"
                        else -> "Link: ${linkState.name.lowercase()}"
                    }
                )
                Text("Node: ${app.identity.nodeId}", style = MaterialTheme.typography.bodySmall)
                Text("Device: ${app.identity.deviceId}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    sdkToken,
                    { sdkToken = it },
                    label = { Text("SDK token (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MuseButton(onClick = { app.setSdkToken(sdkToken.ifEmpty { null }) }) {
                        Text("Save token")
                    }
                    MuseButton(onClick = onPairing) { Text("Pair / re-pair") }
                    MuseButton(onClick = { app.unpair() }) { Text("Unpair") }
                }
            }
            SettingsCard("Display & voice") {
                ToggleRow("Keep screen on", settings.keepScreenOn) {
                    app.settings.updateSettings { s -> s.copy(keepScreenOn = it) }
                }
                ToggleRow("Speak replies", settings.speakReplies) {
                    app.settings.updateSettings { s -> s.copy(speakReplies = it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system", "light", "dark").forEach { theme ->
                        MuseButton(onClick = {
                            app.settings.updateSettings { s -> s.copy(theme = theme) }
                        }) { Text(theme) }
                    }
                }
                Text("Speech volume ${settings.speechVolume}%")
                Slider(
                    value = settings.speechVolume / 100f,
                    onValueChange = { value ->
                        app.settings.updateSettings { s -> s.copy(speechVolume = (value * 100).toInt()) }
                    },
                )
                OutlinedTextField(
                    settings.speechVoice,
                    { v -> app.settings.updateSettings { s -> s.copy(speechVoice = v) } },
                    label = { Text("Speech voice (Android TTS voice name)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.voiceProvider,
                    { v -> app.settings.updateSettings { s -> s.copy(voiceProvider = v) } },
                    label = { Text("Voice provider (android | openrouter | local)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.openRouterModel,
                    { v -> app.settings.updateSettings { s -> s.copy(openRouterModel = v) } },
                    label = { Text("OpenRouter TTS model") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.openRouterVoice,
                    { v -> app.settings.updateSettings { s -> s.copy(openRouterVoice = v) } },
                    label = { Text("OpenRouter / local TTS voice") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.localTtsBase,
                    { v -> app.settings.updateSettings { s -> s.copy(localTtsBase = v) } },
                    label = { Text("Local TTS base URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    openRouterKey,
                    { openRouterKey = it },
                    label = { Text("OpenRouter API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseButton(onClick = {
                    if (openRouterKey.isEmpty()) app.secure.delete(SecureStore.KEY_OPENROUTER_API_KEY)
                    else app.secure.write(SecureStore.KEY_OPENROUTER_API_KEY, openRouterKey)
                }) { Text("Save API key") }
            }
            SettingsCard("Agent permissions") {
                ToggleRow("Allow placing calls", settings.allowCalls) {
                    app.settings.updateSettings { s -> s.copy(allowCalls = it) }
                }
                ToggleRow("Allow sending SMS", settings.allowSendSms) {
                    app.settings.updateSettings { s -> s.copy(allowSendSms = it) }
                }
                ToggleRow("ADB info sharing", settings.adbInfoSharingEnabled) {
                    app.settings.updateSettings { s -> s.copy(adbInfoSharingEnabled = it) }
                }
            }
            SettingsCard("Camera") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("back", "front").forEach { facing ->
                        MuseButton(onClick = {
                            app.settings.updateSettings { s -> s.copy(cameraFacing = facing) }
                        }) { Text(facing) }
                    }
                }
                ToggleRow("Auto-capture photos", settings.autoCaptureEnabled) {
                    app.settings.updateSettings { s -> s.copy(autoCaptureEnabled = it) }
                }
                OutlinedTextField(
                    settings.autoCaptureIntervalMinutes.toString(),
                    { v ->
                        v.toIntOrNull()?.let { minutes ->
                            app.settings.updateSettings { s -> s.copy(autoCaptureIntervalMinutes = minutes) }
                        }
                    },
                    label = { Text("Auto-capture interval (minutes)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsCard("USB") {
                ToggleRow("USB storage (OTG drives)", settings.usbStorageEnabled) {
                    app.settings.updateSettings { s -> s.copy(usbStorageEnabled = it) }
                }
                ToggleRow("USB serial devices", settings.usbSerialEnabled) {
                    app.settings.updateSettings { s -> s.copy(usbSerialEnabled = it) }
                }
            }
            SettingsCard("Local AI (LM Studio)") {
                ToggleRow("Enabled", settings.lmStudioEnabled) {
                    app.settings.updateSettings { s -> s.copy(lmStudioEnabled = it) }
                }
                OutlinedTextField(
                    settings.lmStudioUrl,
                    { v -> app.settings.updateSettings { s -> s.copy(lmStudioUrl = v) } },
                    label = { Text("LM Studio base URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.lmStudioModel,
                    { v -> app.settings.updateSettings { s -> s.copy(lmStudioModel = v) } },
                    label = { Text("Model override (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.lmStudioChatModel,
                    { v -> app.settings.updateSettings { s -> s.copy(lmStudioChatModel = v) } },
                    label = { Text("Chat model (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.lmStudioAgentModel,
                    { v -> app.settings.updateSettings { s -> s.copy(lmStudioAgentModel = v) } },
                    label = { Text("Agent model (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsCard("SystemOne") {
                ToggleRow("Enabled (tool narrowing)", settings.systemOneEnabled) {
                    app.settings.updateSettings { s -> s.copy(systemOneEnabled = it) }
                }
                OutlinedTextField(
                    settings.systemOneUrl,
                    { v -> app.settings.updateSettings { s -> s.copy(systemOneUrl = v) } },
                    label = { Text("SystemOne base URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsCard("Home Assistant") {
                ToggleRow("Enabled", settings.homeAssistantEnabled) {
                    app.settings.updateSettings { s -> s.copy(homeAssistantEnabled = it) }
                }
                OutlinedTextField(
                    settings.homeAssistantBaseUrl,
                    { v -> app.settings.updateSettings { s -> s.copy(homeAssistantBaseUrl = v) } },
                    label = { Text("Base URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    haToken,
                    { haToken = it },
                    label = { Text("Long-lived access token") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseButton(onClick = {
                    if (haToken.isEmpty()) app.secure.delete(SecureStore.KEY_HOME_ASSISTANT_TOKEN)
                    else app.secure.write(SecureStore.KEY_HOME_ASSISTANT_TOKEN, haToken)
                }) { Text("Save token") }
            }
            SettingsCard("MQTT") {
                ToggleRow("Enabled", settings.mqttEnabled) {
                    app.settings.updateSettings { s -> s.copy(mqttEnabled = it) }
                }
                OutlinedTextField(
                    settings.mqttHost,
                    { v -> app.settings.updateSettings { s -> s.copy(mqttHost = v) } },
                    label = { Text("Broker host") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.mqttPort.toString(),
                    { v ->
                        v.toIntOrNull()?.let { p ->
                            app.settings.updateSettings { s -> s.copy(mqttPort = p) }
                        }
                    },
                    label = { Text("Broker port") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    settings.mqttUsername,
                    { v -> app.settings.updateSettings { s -> s.copy(mqttUsername = v) } },
                    label = { Text("Username") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    mqttPassword,
                    { mqttPassword = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseButton(onClick = {
                    if (mqttPassword.isEmpty()) app.secure.delete(SecureStore.KEY_MQTT_PASSWORD)
                    else app.secure.write(SecureStore.KEY_MQTT_PASSWORD, mqttPassword)
                }) { Text("Save password") }
                OutlinedTextField(
                    settings.mqttTopicPrefix,
                    { v -> app.settings.updateSettings { s -> s.copy(mqttTopicPrefix = v) } },
                    label = { Text("Topic prefix") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsCard("Wake word") {
                ToggleRow("Listen for “Hey Jarvis”", settings.wakeWordEnabled) {
                    app.settings.updateSettings { s -> s.copy(wakeWordEnabled = it) }
                    app.syncWakeWord()
                }
                Text("Sensitivity ${(settings.wakeWordSensitivity * 100).toInt()}%")
                Slider(
                    value = settings.wakeWordSensitivity.toFloat(),
                    onValueChange = { value ->
                        app.settings.updateSettings { s -> s.copy(wakeWordSensitivity = value.toDouble()) }
                        app.syncWakeWord()
                    },
                )
                val wakeStatus by app.wakeWord.status.collectAsState()
                Text("Engine: ${wakeStatus.name.lowercase()}")
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    MuseCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
