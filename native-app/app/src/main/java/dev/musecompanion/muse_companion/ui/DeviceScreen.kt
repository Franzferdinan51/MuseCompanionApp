package dev.musecompanion.muse_companion.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.data.CompanionHealth
import org.json.JSONObject

/**
 * The Device screen: live health (battery/model/OS), and the system
 * switches the companion depends on — battery exemption, notification
 * access, screen control (accessibility), and app settings.
 */
@Composable
fun DeviceScreen(app: MuseNativeApp) {
    val context = LocalContext.current
    var health by remember { mutableStateOf<JSONObject?>(null) }

    LaunchedEffect(Unit) {
        health = CompanionHealth(context, "0.3.2").health()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Device", style = MaterialTheme.typography.headlineSmall)
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Health", style = MaterialTheme.typography.titleMedium)
                val h = health
                if (h == null) {
                    Text("Reading…")
                } else {
                    Text("Battery: ${h.opt("battery_level")}%  •  charging: ${h.optBoolean("charging")}")
                    Text("Model: ${h.optString("model")}")
                    Text("OS: ${h.optString("os")}")
                    Text("App: ${h.optString("app_version")}")
                }
                MuseButton(onClick = { health = CompanionHealth(context, "0.3.2").health() }) {
                    Text("Refresh")
                }
            }
        }
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("System switches", style = MaterialTheme.typography.titleMedium)
                MuseButton(
                    onClick = {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${context.packageName}"))
                        context.startActivity(intent)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Battery exemption (keep the link alive)") }
                MuseButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Notification access") }
                MuseButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Screen control (accessibility)") }
                MuseButton(
                    onClick = {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:${context.packageName}"))
                        context.startActivity(intent)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("App settings & permissions") }
                MuseButton(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Speech / TTS settings") }
            }
        }
    }
}
