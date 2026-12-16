package dev.musecompanion.muse_companion

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.musecompanion.muse_companion.service.LinkForegroundService
import dev.musecompanion.muse_companion.ui.MuseRoot
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

/**
 * The single activity: hosts the Compose UI, starts the link +
 * foreground service, tracks foreground state (approval dialogs vs
 * notifications), and routes share intents into the Muse chat.
 */
class MainActivity : ComponentActivity() {

    private val app: MuseNativeApp get() = MuseNativeApp.instance

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.attachActivity(this)
        requestRuntimePermissions()
        app.startLink()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                app.appInForeground = true
            }

            override fun onStop(owner: LifecycleOwner) {
                app.appInForeground = false
            }
        })
        lifecycleScope.launch {
            app.settings.settingsFlow.collectLatest { settings ->
                if (settings.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        handleShareIntent(intent)
        setContent { MuseRoot(app) }
    }

    /**
     * Runtime permissions the app needs up front: BLUETOOTH_CONNECT /
     * ADVERTISE gate BLE pairing and the Android 14+ connectedDevice
     * foreground service; mic/camera/notifications gate voice, vision,
     * and approval prompts.
     */
    private fun requestRuntimePermissions() {
        val wanted = arrayOf(
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.BLUETOOTH_ADVERTISE,
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.CAMERA,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
        val missing = wanted.filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1001)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    /** "Share to Muse": text shares post as chat; image shares attach. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val stream = intent.parcelableUri(Intent.EXTRA_STREAM)
                when {
                    stream != null -> {
                        val copied = copySharedImage(stream)
                        if (copied != null) {
                            app.sendChat(
                                text ?: "",
                                copied.absolutePath,
                                intent.type ?: "image/*",
                                copied.name,
                            )
                        }
                    }
                    !text.isNullOrBlank() -> app.sendChat(text)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = intent.parcelableUriList(Intent.EXTRA_STREAM)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
                var first = true
                for (uri in uris) {
                    val copied = copySharedImage(uri) ?: continue
                    app.sendChat(
                        if (first) text else "",
                        copied.absolutePath,
                        intent.type ?: "image/*",
                        copied.name,
                    )
                    first = false
                }
            }
        }
    }

    private fun copySharedImage(uri: Uri): File? {
        return try {
            val dir = app.attachmentsDir()
            val file = File(dir, "shared-${System.currentTimeMillis()}.jpg")
            contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            file
        } catch (e: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.parcelableUri(key: String): Uri? =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(key, Uri::class.java)
        } else {
            getParcelableExtra(key) as? Uri
        }

    @Suppress("DEPRECATION")
    private fun Intent.parcelableUriList(key: String): List<Uri> =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getParcelableArrayListExtra(key, Uri::class.java) ?: emptyList()
        } else {
            getParcelableArrayListExtra<Uri>(key) ?: emptyList()
        }
}
