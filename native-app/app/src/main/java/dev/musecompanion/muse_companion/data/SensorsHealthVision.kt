package dev.musecompanion.muse_companion.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

/**
 * Sensor snapshot (port of sensors_snapshot.dart): first sample per
 * stream wins, 2 s timeout per sensor, absent hardware reports null.
 * Result: {taken_at, available:{...}, accelerometer, gyroscope,
 * magnetometer} with each axis list [x, y, z] or null.
 */
class SensorReader(private val context: Context) {

    suspend fun read(timeoutMs: Long = 2000): JSONObject {
        val manager =
            context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = firstSample(manager, Sensor.TYPE_ACCELEROMETER, timeoutMs)
        val gyro = firstSample(manager, Sensor.TYPE_GYROSCOPE, timeoutMs)
        val mag = firstSample(manager, Sensor.TYPE_MAGNETIC_FIELD, timeoutMs)
        fun arr(values: FloatArray?): Any =
            if (values == null) JSONObject.NULL
            else JSONArray().apply { values.forEach { put(it.toDouble()) } }
        return JSONObject()
            .put("taken_at", java.time.Instant.now().toString())
            .put(
                "available",
                JSONObject()
                    .put("accelerometer", accel != null)
                    .put("gyroscope", gyro != null)
                    .put("magnetometer", mag != null),
            )
            .put("accelerometer", arr(accel))
            .put("gyroscope", arr(gyro))
            .put("magnetometer", arr(mag))
    }

    private suspend fun firstSample(
        manager: SensorManager,
        type: Int,
        timeoutMs: Long,
    ): FloatArray? {
        val sensor = manager.getDefaultSensor(type) ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        manager.unregisterListener(this)
                        if (cont.isActive) cont.resume(event.values.copyOf(3))
                    }

                    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
                }
                manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                cont.invokeOnCancellation { manager.unregisterListener(listener) }
            }
        }
    }
}

/**
 * Device health (port of AppCompanionHealth.health()):
 * {battery_level, charging, model, os, app_version}.
 */
class CompanionHealth(private val context: Context, private val appVersion: String) {

    fun health(): JSONObject {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.let {
            val raw = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (raw >= 0 && scale > 0) (raw * 100) / scale else null
        }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return JSONObject()
            .put("battery_level", level ?: JSONObject.NULL)
            .put("charging", charging)
            .put("model", Build.MODEL ?: "android")
            .put("os", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("app_version", appVersion)
    }
}

class VisionException(message: String) : Exception(message)

/**
 * On-device image analysis (port of vision_analyze.dart): ML Kit OCR
 * text + barcode scan over a workspace image. Mode: text | barcode |
 * both. Result: {text, barcodes: [{format, value}]}.
 */
class VisionAnalyzer(private val files: WorkspaceFiles) {

    suspend fun analyze(relPath: String, mode: String): JSONObject {
        val normalized = mode.trim().lowercase()
        if (normalized !in setOf("text", "barcode", "both")) {
            throw VisionException("mode must be text, barcode or both")
        }
        val bytes = try {
            files.readBytes(relPath)
        } catch (e: Exception) {
            throw VisionException("image not found: $relPath")
        }
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw VisionException("could not decode image: $relPath")
        val image = InputImage.fromBitmap(bitmap, 0)
        val wantText = normalized != "barcode"
        val wantCodes = normalized != "text"
        var text = ""
        val barcodes = JSONArray()
        if (wantText) {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                text = recognizer.process(image).await().text.trim()
            } catch (e: Exception) {
                throw VisionException("text recognition failed: ${e.message}")
            } finally {
                recognizer.close()
            }
        }
        if (wantCodes) {
            val scanner = BarcodeScanning.getClient()
            try {
                val results = scanner.process(image).await()
                for (barcode in results) {
                    barcodes.put(
                        JSONObject()
                            .put("format", barcode.format.toString())
                            .put("value", barcode.rawValue ?: "")
                    )
                }
            } catch (e: Exception) {
                throw VisionException("barcode scan failed: ${e.message}")
            } finally {
                scanner.close()
            }
        }
        return JSONObject().put("text", text).put("barcodes", barcodes)
    }
}
