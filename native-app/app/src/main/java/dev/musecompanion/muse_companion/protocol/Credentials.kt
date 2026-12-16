package dev.musecompanion.muse_companion.protocol

/** Provisioning credentials delivered over the BLE setup session. */
class Credentials(
    val accessToken: String,
    val refreshToken: String,
    val username: String,
    val apiUrl: String,
    val apiUrlV2: String,
    val noiseHost: String,
)

/** Setup could not finish; [status] is what the app is told. */
class ProvisionFailed(val status: String) : Exception(status)
