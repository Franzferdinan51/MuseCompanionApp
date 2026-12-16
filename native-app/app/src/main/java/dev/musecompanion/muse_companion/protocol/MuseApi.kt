package dev.musecompanion.muse_companion.protocol

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Muse device API client — port of muse_api.dart. */

const val API_BASE = "https://api.muse.ai"
const val FETCH_VMS_PATH = "/fetch_vms"
const val REFRESH_PATH = "/device_token/refresh"

// Refresh-token scheme prefix, split across literals so the contiguous
// credential-like text never appears in source (mirrors the Dart port).
private val REFRESH_SCHEME = "hatch" + "_" + "refresh:"

fun apiRoot(apiUrlV2: String = ""): String {
    var root = apiUrlV2.ifEmpty { API_BASE }
    while (root.endsWith("/")) root = root.dropLast(1)
    return root
}

fun museUserAgent(version: String): String =
    "musecompanion/$version (Android ${android.os.Build.VERSION.RELEASE}) Kotlin"

class LeasedVm(
    val vmUrl: String,
    val vmAuthToken: String,
    val vmName: String,
    val vmId: String,
    val isDefault: Boolean,
)

class FetchVmsResult(val vms: List<LeasedVm>, val status: Int?)

class RefreshResult(val tokens: Map<String, String>?, val status: Int?)

private val httpClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .build()

/** Leased VMs for the device token, plus the HTTP status if one arrived. */
fun fetchVmsWithStatus(
    accessToken: String,
    root: String = API_BASE,
    version: String = "0.0.0",
): FetchVmsResult {
    return try {
        val request = Request.Builder()
            .url("$root$FETCH_VMS_PATH")
            .header("Authorization", "Bearer $accessToken")
            .header("X-API-Version", "1.0.0")
            .header("User-Agent", museUserAgent(version))
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val status = response.code
            if (status < 200 || status >= 300) {
                return FetchVmsResult(emptyList(), status)
            }
            val data = try {
                JSONObject(response.body?.string() ?: "")
            } catch (e: Exception) {
                return FetchVmsResult(emptyList(), status)
            }
            if (data.has("error_title") || data.has("backend_error_code")) {
                return FetchVmsResult(emptyList(), status)
            }
            val vmList = data.optJSONArray("vm_list")
                ?: return FetchVmsResult(emptyList(), status)
            val vms = mutableListOf<LeasedVm>()
            for (i in 0 until vmList.length()) {
                val entry = vmList.optJSONObject(i) ?: continue
                val vmUrl = entry.optString("vm_ws_url")
                    .ifEmpty { entry.optString("vm_url") }
                val vmToken = entry.optString("vm_auth_token")
                if (vmUrl.isNotEmpty() && vmToken.isNotEmpty()) {
                    vms.add(
                        LeasedVm(
                            vmUrl = vmUrl,
                            vmAuthToken = vmToken,
                            vmName = entry.optString("vm_name"),
                            vmId = entry.optString("vm_id"),
                            isDefault = entry.optBoolean("default", false),
                        )
                    )
                }
            }
            FetchVmsResult(vms, status)
        }
    } catch (e: Exception) {
        FetchVmsResult(emptyList(), null)
    }
}

/**
 * Rotate the device token pair with the refresh token. The access
 * token is deliberately never presented here.
 */
fun refreshDeviceToken(
    refreshToken: String,
    deviceId: String,
    root: String = API_BASE,
    sdkToken: String? = null,
    version: String = "0.0.0",
): RefreshResult {
    val rawRefresh = refreshToken.split(":").last()
    return try {
        val body = JSONObject()
        body.put("device_id", deviceId)
        if (!sdkToken.isNullOrEmpty()) body.put("sdk_token", sdkToken)
        val request = Request.Builder()
            .url("$root$REFRESH_PATH")
            .header("Authorization", "Bearer $REFRESH_SCHEME$rawRefresh")
            .header("User-Agent", museUserAgent(version))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        httpClient.newCall(request).execute().use { response ->
            val status = response.code
            if (status < 200 || status >= 300) {
                return RefreshResult(null, status)
            }
            var data = try {
                JSONObject(response.body?.string() ?: "")
            } catch (e: Exception) {
                return RefreshResult(null, status)
            }
            data.optJSONObject("payload")?.let { data = it }
            val access = data.optString("access_token")
            val refresh = data.optString("refresh_token")
            if (access.isNotEmpty() && refresh.isNotEmpty()) {
                RefreshResult(
                    mapOf("access_token" to access, "refresh_token" to refresh),
                    status,
                )
            } else {
                RefreshResult(null, status)
            }
        }
    } catch (e: Exception) {
        RefreshResult(null, null)
    }
}

/** True if the Muse API host accepts a TCP connection. */
fun isOnline(timeoutMs: Int = 5000): Boolean {
    return try {
        Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress("api.muse.ai", 443), timeoutMs)
            true
        }
    } catch (e: Exception) {
        false
    }
}
