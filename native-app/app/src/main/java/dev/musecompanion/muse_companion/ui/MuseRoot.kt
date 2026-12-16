package dev.musecompanion.muse_companion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.data.CompanionHealth
import dev.musecompanion.muse_companion.service.LinkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Root shell — mirrors home_tabs.dart: a slide-in drawer over the
 * glossy backdrop, six primary destinations (Home, Chat, Device,
 * Activity, Media, Settings), the floating bubble top bar, and the
 * secondary screens (Dashboard, Memory, Canvas, Live, Diagnostics,
 * Pairing) as pushed pages. The top bar title on Home is the paired
 * Muse's agent name.
 */
enum class RootTab(val label: String, val icon: ImageVector) {
    COMPANION("Home", Icons.Filled.Home),
    CHAT("Chat", Icons.Filled.Chat),
    DEVICE("Device", Icons.Filled.PhoneAndroid),
    ACTIVITY("Activity", Icons.Filled.ReceiptLong),
    MEDIA("Media", Icons.Filled.PhotoLibrary),
    SETTINGS("Settings", Icons.Filled.Settings),
}

enum class MoreScreen {
    NONE, DASHBOARD, MEMORY, CANVAS, LIVE, DIAGNOSTICS, PAIRING,
    ACTIVITY, MEDIA, SETTINGS
}

@Composable
fun MuseRoot(app: MuseNativeApp) {
    val settings by app.settings.settingsFlow.collectAsState()
    MuseTheme(settings.theme) {
        var tab by remember { mutableStateOf(RootTab.COMPANION) }
        var more by remember { mutableStateOf(MoreScreen.NONE) }
        val linkState by app.link.linkState.collectAsState()
        val agentName by app.link.agentNameFlow.collectAsState()
        val snackbar = remember { SnackbarHostState() }
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        var battery by remember { mutableStateOf<Int?>(null) }

        LaunchedEffect(Unit) {
            app.noticeText.collect { snackbar.showSnackbar(it) }
        }
        LaunchedEffect(Unit) {
            while (true) {
                val health = CompanionHealth(app, "0.3.2").health()
                battery = if (health.has("battery_level") && !health.isNull("battery_level")) {
                    health.optInt("battery_level")
                } else {
                    null
                }
                delay(60_000)
            }
        }
        LaunchedEffect(linkState) {
            if (linkState == LinkState.UNPAIRED) {
                more = MoreScreen.PAIRING
            }
        }

        val profileName = agentName ?: "Juno"

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MuseInk,
                    drawerContentColor = MuseMist,
                ) {
                  Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseLogo(40)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Muse",
                            color = MuseMist,
                            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.W700,
                        )
                    }
                    HorizontalDivider(
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        color = Color.White.copy(alpha = 0.13f),
                    )
                    RootTab.entries.forEach { entry ->
                        val active = tab == entry && more == MoreScreen.NONE
                        DrawerRow(
                            label = entry.label,
                            icon = entry.icon,
                            active = active,
                            onClick = {
                                tab = entry
                                more = MoreScreen.NONE
                                scope.launch { drawerState.close() }
                            },
                        )
                    }
                    HorizontalDivider(
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        color = Color.White.copy(alpha = 0.13f),
                    )
                    Text(
                        "More",
                        color = MuseMist.copy(alpha = 0.6f),
                        modifier = Modifier.padding(start = 28.dp, bottom = 4.dp),
                        style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                    )
                    listOf(
                        MoreScreen.DASHBOARD to "Dashboard",
                        MoreScreen.MEMORY to "Agent memory",
                        MoreScreen.CANVAS to "Canvas",
                        MoreScreen.LIVE to "Live",
                        MoreScreen.DIAGNOSTICS to "Diagnostics",
                        MoreScreen.PAIRING to "Pairing",
                    ).forEach { (screen, label) ->
                        DrawerRow(
                            label = label,
                            icon = null,
                            active = more == screen,
                            onClick = {
                                more = screen
                                scope.launch { drawerState.close() }
                            },
                        )
                    }
                  }
                }
            },
        ) {
            MuseBackdrop {
                Scaffold(
                    containerColor = Color.Transparent,
                    snackbarHost = { SnackbarHost(snackbar) },
                ) { padding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(top = 10.dp),
                    ) {
                        if (more == MoreScreen.NONE) {
                            MuseTopBar(
                                title = if (tab == RootTab.COMPANION) profileName else tab.label,
                                batteryPercent = battery,
                                onMenu = { scope.launch { drawerState.open() } },
                                onDashboard = { more = MoreScreen.DASHBOARD },
                                onToggleTheme = {
                                    val next = when (settings.theme) {
                                        "dark" -> "light"
                                        "light" -> "system"
                                        else -> "dark"
                                    }
                                    app.settings.updateSettings { s -> s.copy(theme = next) }
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Box(Modifier.weight(1f)) {
                            if (more != MoreScreen.NONE) {
                                when (more) {
                                    MoreScreen.DASHBOARD -> DashboardScreen(app)
                                    MoreScreen.MEMORY -> MemoryScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.CANVAS -> CanvasScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.LIVE -> LiveScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.DIAGNOSTICS -> DiagnosticsScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.PAIRING -> PairingScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.ACTIVITY -> ActivityScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.MEDIA -> MediaScreen(app) { more = MoreScreen.NONE }
                                    MoreScreen.SETTINGS -> SettingsScreen(app, { more = MoreScreen.NONE }, { more = MoreScreen.PAIRING })
                                    MoreScreen.NONE -> Unit
                                }
                            } else {
                                when (tab) {
                                    RootTab.COMPANION -> CompanionScreen(app)
                                    RootTab.CHAT -> ChatScreen(app)
                                    RootTab.DEVICE -> DeviceScreen(app)
                                    RootTab.ACTIVITY -> ActivityScreen(app) { }
                                    RootTab.MEDIA -> MediaScreen(app) { }
                                    RootTab.SETTINGS -> SettingsScreen(app, { }, { more = MoreScreen.PAIRING })
                                }
                            }
                        }
                    }
                    ApprovalOverlay(app)
                }
            }
        }
    }
}

@Composable
private fun DrawerRow(
    label: String,
    icon: ImageVector?,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
    ) {
        if (active) {
            MuseBubble(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (icon != null) {
                        Icon(icon, contentDescription = null, tint = MuseIndigo, modifier = Modifier.padding(end = 16.dp))
                    }
                    Text(label, color = MuseMist, fontWeight = FontWeight.W700)
                }
            }
        } else {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MuseMist.copy(alpha = 0.75f),
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
                Text(label, color = MuseMist.copy(alpha = 0.75f), fontWeight = FontWeight.W500)
            }
        }
    }
    Box(Modifier.background(Color.Transparent))
}
