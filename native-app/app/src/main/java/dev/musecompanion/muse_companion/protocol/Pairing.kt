package dev.musecompanion.muse_companion.protocol

import android.util.Base64
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * BLE pairing protocol v5, device side — port of pairing.dart + p256.dart.
 * Community mode: pairing_auth "none", policy confirm_app. The key
 * schedule was verified against the SDK golden vector
 * (app/test/testdata/link_pairing_v5.json) before porting.
 */

const val PAIRING_VERSION = 5
const val PAIRING_MODEL = "hatch_link"
const val PAIRING_SUITE = "p256-hkdf-sha256-aes-gcm-v1"
const val POLICY_BUTTON = "confirm_press"
const val POLICY_APP = "confirm_app"
const val AUTH_OFFICIAL = "fleet_ecdsa_p256_v1"
const val AUTH_COMMUNITY = "none"
const val BUTTON_CONFIRM_TIMEOUT_S = 60
const val RECORD_LABEL = "hatch-link ble setup v1"
const val SESSION_ID_LABEL = "hatch-link session id v1"
const val CLIENT_FINISHED_TIMEOUT_S = 60.0
const val CONFIRMED_TIMEOUT_S = 120.0
const val PROVISIONING_TIMEOUT_S = 120.0
const val ERROR_INVALID_HELLO = "error_pairing_invalid_hello"
const val ERROR_DECRYPT = "error_pairing_decrypt"

class PairingError(val status: String) : Exception(status)

fun b64urlEncode(data: ByteArray): String =
    Base64.encodeToString(data, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

fun b64urlDecode(text: Any?, maxChars: Int = 4096): ByteArray {
    if (text !is String || text.isEmpty() || text.length > maxChars) {
        throw IllegalArgumentException("invalid base64url length")
    }
    if (text.length % 4 == 1 || !text.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
        throw IllegalArgumentException("invalid base64url")
    }
    val padded = text + "=".repeat((-text.length) % 4)
    return Base64.decode(padded, Base64.URL_SAFE)
}

fun parseCounter(text: Any?): Int {
    if (text !is String || text.isEmpty() || !text.all { it.isDigit() }) {
        throw IllegalArgumentException("invalid counter")
    }
    return text.toIntOrNull() ?: throw IllegalArgumentException("counter overflow")
}

/** Canonical v5 transcript; SHA-256 of it is the transcript_hash. */
fun buildTranscript(
    community: Boolean,
    authEpoch: Int,
    policy: String,
    deviceId: String,
    nodeId: String,
    mac: String,
    firmwareVersion: String,
    mobilePub: String,
    devicePub: String,
    mobileNonce: String,
    deviceNonce: String,
): String {
    val button = policy == POLICY_BUTTON
    if (!(button || (community && policy == POLICY_APP))) {
        throw IllegalArgumentException("unsupported pairing policy: $policy")
    }
    if (community && authEpoch != 0 || !community && authEpoch <= 0) {
        throw IllegalArgumentException("invalid auth epoch: $authEpoch")
    }
    val fields = listOf(deviceId, nodeId, mac, firmwareVersion, mobilePub, devicePub, mobileNonce, deviceNonce)
    if (fields.any { it.isEmpty() }) {
        throw IllegalArgumentException("transcript fields must be non-empty")
    }
    return listOf(
        "hatch-link-pairing-v$PAIRING_VERSION",
        "version=$PAIRING_VERSION",
        "initiator_role=mobile",
        "responder_role=link",
        "device_id=$deviceId",
        "node_id=$nodeId",
        "mac=$mac",
        "model=$PAIRING_MODEL",
        "firmware_version=$firmwareVersion",
        "selected_cipher_suite=$PAIRING_SUITE",
        "pairing_auth=${if (community) AUTH_COMMUNITY else AUTH_OFFICIAL}",
        "pairing_auth_epoch=$authEpoch",
        "pairing_policy=$policy",
        "confirm_timeout_seconds=${if (button) BUTTON_CONFIRM_TIMEOUT_S else 0}",
        "mobile_pub=$mobilePub",
        "device_pub=$devicePub",
        "mobile_nonce=$mobileNonce",
        "device_nonce=$deviceNonce",
    ).joinToString("\n")
}

private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    var previous = ByteArray(0)
    var counter = 1
    while (out.size() < length) {
        previous = hmacSha256(prk, previous + info + byteArrayOf(counter.toByte()))
        out.write(previous)
        counter += 1
    }
    return out.toByteArray().copyOf(length)
}

class SessionKeys(
    val mobileTxKey: ByteArray,
    val mobileRxKey: ByteArray,
    val sessionId: ByteArray,
)

/** Derive (mobileTxKey, mobileRxKey, sessionId) from the ECDH secret. */
fun deriveSessionKeys(
    ecdhSecret: ByteArray,
    mobileNonce: ByteArray,
    deviceNonce: ByteArray,
    transcriptHash: ByteArray,
): SessionKeys {
    val salt = sha256Bytes(mobileNonce + deviceNonce + transcriptHash)
    val prk = hmacSha256(salt, ecdhSecret)
    val sessionSecret = hkdfExpand(prk, RECORD_LABEL.toByteArray(Charsets.UTF_8), 32)
    val mobileTx = hkdfExpand(sessionSecret, "mobile->device".toByteArray(Charsets.UTF_8), 32)
    val mobileRx = hkdfExpand(sessionSecret, "device->mobile".toByteArray(Charsets.UTF_8), 32)
    val sessionId = sha256Bytes(
        SESSION_ID_LABEL.toByteArray(Charsets.UTF_8) + transcriptHash + ecdhSecret
    ).copyOf(16)
    return SessionKeys(mobileTx, mobileRx, sessionId)
}

fun recordNonce(direction: Int, counter: Int): ByteArray {
    val nonce = ByteArray(12)
    nonce[0] = direction.toByte()
    for (i in 0..7) {
        nonce[11 - i] = (counter.toLong() ushr (8 * i)).toByte()
    }
    return nonce
}

fun recordAad(sessionIdB64: String, direction: Int, counter: Int): ByteArray {
    val arrow = if (direction == 0) "m2d" else "d2m"
    return "$RECORD_LABEL|$sessionIdB64|$arrow|$counter".toByteArray(Charsets.UTF_8)
}

// ---- P-256 (JCE) ----

private val ecSpec: ECParameterSpec by lazy {
    val gen = KeyPairGenerator.getInstance("EC")
    gen.initialize(ECGenParameterSpec("secp256r1"))
    val kp = gen.generateKeyPair()
    (kp.public as ECPublicKey).params
}

class P256KeyPair(val d: BigInteger, val x: ByteArray, val y: ByteArray)

private fun bigIntTo32(value: BigInteger): ByteArray {
    val raw = value.toByteArray()
    val out = ByteArray(32)
    val src = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
    System.arraycopy(src, 0, out, 32 - src.size, src.size)
    return out
}

fun generateP256KeyPair(): P256KeyPair {
    val gen = KeyPairGenerator.getInstance("EC")
    gen.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
    val kp = gen.generateKeyPair()
    val pub = kp.public as ECPublicKey
    val priv = kp.private as ECPrivateKey
    return P256KeyPair(
        priv.s,
        bigIntTo32(pub.w.affineX),
        bigIntTo32(pub.w.affineY),
    )
}

fun p256IsOnCurve(x: ByteArray, y: ByteArray): Boolean {
    return try {
        val kf = KeyFactory.getInstance("EC")
        val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
        kf.generatePublic(ECPublicKeySpec(point, ecSpec))
        true
    } catch (e: Exception) {
        false
    }
}

fun p256Ecdh(d: BigInteger, x: ByteArray, y: ByteArray): ByteArray {
    val kf = KeyFactory.getInstance("EC")
    val priv = kf.generatePrivate(ECPrivateKeySpec(d, ecSpec))
    val pub = kf.generatePublic(
        ECPublicKeySpec(ECPoint(BigInteger(1, x), BigInteger(1, y)), ecSpec)
    )
    val agreement = KeyAgreement.getInstance("ECDH")
    agreement.init(priv)
    agreement.doPhase(pub, true)
    val secret = agreement.generateSecret()
    // The reference uses the raw X coordinate (32 bytes).
    return if (secret.size > 32) secret.copyOfRange(secret.size - 32, secret.size)
    else if (secret.size < 32) ByteArray(32 - secret.size) + secret
    else secret
}

private fun aesGcmRecord(
    key: ByteArray,
    nonce: ByteArray,
    aad: ByteArray,
    input: ByteArray,
    encrypt: Boolean,
): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(
        if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
        SecretKeySpec(key, "AES"),
        GCMParameterSpec(128, nonce),
    )
    if (aad.isNotEmpty()) cipher.updateAAD(aad)
    return cipher.doFinal(input)
}

enum class PairingState { IDLE, WAIT_CLIENT_FINISHED, READY, PROVISIONING }

/** One device's pairing state (the phone is the responder/device). */
class PairingSession(
    private val nodeId: String,
    private val deviceId: String,
    private val mac: String,
    firmwareVersion: String,
    private val sdkToken: String? = null,
    private val clock: () -> Double = {
        System.currentTimeMillis() / 1000.0
    },
    private val randomBytes: (Int) -> ByteArray = { n ->
        ByteArray(n).also { SecureRandom().nextBytes(it) }
    },
) {
    private val firmwareVersion: String =
        firmwareVersion.ifEmpty { "unknown" }

    private var generation = 0
    private var stateInternal = PairingState.IDLE
    private var deadline = 0.0
    private var rxKey: ByteArray? = null
    private var txKey: ByteArray? = null
    private var sessionIdB64 = ""
    private var rxCounter = 0
    private var txCounter = 0

    fun deviceInfo(): Map<String, Any?> = mapOf(
        "device_id" to deviceId,
        "mac" to mac,
        "model" to PAIRING_MODEL,
        "pairing_protocol" to PAIRING_VERSION,
        "pairing_auth" to AUTH_COMMUNITY,
        "pairing_auth_epoch" to 0,
        "pairing_policy" to POLICY_APP,
    )

    val state: PairingState
        get() {
            expireLocked()
            return stateInternal
        }

    val confirmed: Boolean
        get() = state == PairingState.READY || state == PairingState.PROVISIONING

    fun isCurrent(gen: Int): Boolean = gen != 0 && gen == generation

    fun reset() = resetLocked()

    /** Start a session from pairing_client_hello; returns pairing_ready. */
    fun handleHello(message: Map<String, Any?>): Map<String, Any?> {
        val version = message["version"]
        if (version is Boolean || version !is Number || version.toInt() != PAIRING_VERSION ||
            message["pairing_auth"] != AUTH_COMMUNITY ||
            message["pairing_policy"] != POLICY_APP
        ) {
            throw PairingError(ERROR_INVALID_HELLO)
        }
        resetLocked()
        val mobilePub: ByteArray
        val mobileNonce: ByteArray
        try {
            mobilePub = b64urlDecode(message["mobile_pub"])
            mobileNonce = b64urlDecode(message["mobile_nonce"])
            if (mobilePub.size != 65 || mobilePub[0].toInt() != 0x04 ||
                mobileNonce.size != 16 ||
                !p256IsOnCurve(
                    mobilePub.copyOfRange(1, 33),
                    mobilePub.copyOfRange(33, 65),
                )
            ) {
                throw IllegalArgumentException("invalid hello key material")
            }
        } catch (e: IllegalArgumentException) {
            resetLocked()
            throw PairingError(ERROR_INVALID_HELLO)
        }
        val deviceKey = generateP256KeyPair()
        val devicePub = uncompressedPoint(deviceKey)
        val deviceNonce = randomBytes(16)
        val transcript = buildTranscript(
            community = true,
            authEpoch = 0,
            policy = POLICY_APP,
            deviceId = deviceId,
            nodeId = nodeId,
            mac = mac,
            firmwareVersion = this.firmwareVersion,
            mobilePub = b64urlEncode(mobilePub),
            devicePub = b64urlEncode(devicePub),
            mobileNonce = b64urlEncode(mobileNonce),
            deviceNonce = b64urlEncode(deviceNonce),
        )
        val transcriptHash = sha256Bytes(transcript.toByteArray(Charsets.UTF_8))
        val ecdhSecret = try {
            p256Ecdh(
                deviceKey.d,
                mobilePub.copyOfRange(1, 33),
                mobilePub.copyOfRange(33, 65),
            )
        } catch (e: IllegalArgumentException) {
            resetLocked()
            throw PairingError(ERROR_INVALID_HELLO)
        }
        val keys = deriveSessionKeys(ecdhSecret, mobileNonce, deviceNonce, transcriptHash)
        rxKey = keys.mobileTxKey
        txKey = keys.mobileRxKey
        sessionIdB64 = b64urlEncode(keys.sessionId)
        rxCounter = 0
        txCounter = 0
        stateInternal = PairingState.WAIT_CLIENT_FINISHED
        deadline = clock() + CLIENT_FINISHED_TIMEOUT_S
        return mapOf(
            "type" to "pairing_ready",
            "version" to PAIRING_VERSION,
            "device_id" to deviceId,
            "node_id" to nodeId,
            "mac" to mac,
            "model" to PAIRING_MODEL,
            "firmware_version" to this.firmwareVersion,
            "pairing_auth" to AUTH_COMMUNITY,
            "pairing_auth_epoch" to 0,
            "pairing_policy" to POLICY_APP,
            "device_pub" to b64urlEncode(devicePub),
            "device_nonce" to b64urlEncode(deviceNonce),
            "transcript_hash" to b64urlEncode(transcriptHash),
            "session_id" to sessionIdB64,
        )
    }

    /** Open one mobile-to-device pairing_encrypted record. */
    fun decrypt(envelope: Map<String, Any?>): String {
        if (expireLocked() || stateInternal == PairingState.IDLE) {
            resetLocked()
            throw PairingError(ERROR_DECRYPT)
        }
        val plaintext: String
        try {
            if (envelope["session_id"] != sessionIdB64) {
                throw IllegalArgumentException("wrong session")
            }
            val counter = parseCounter(envelope["counter"])
            if (counter != rxCounter) {
                throw IllegalArgumentException("unexpected counter")
            }
            val ciphertext = b64urlDecode(envelope["ciphertext"], 16384)
            val tag = b64urlDecode(envelope["tag"])
            if (tag.size != 16) throw IllegalArgumentException("invalid tag length")
            val plain = aesGcmRecord(
                rxKey!!,
                recordNonce(0, counter),
                recordAad(sessionIdB64, 0, counter),
                ciphertext + tag,
                encrypt = false,
            )
            plaintext = String(plain, Charsets.UTF_8)
        } catch (e: Exception) {
            resetLocked()
            throw PairingError(ERROR_DECRYPT)
        }
        rxCounter += 1
        return plaintext
    }

    /**
     * Confirm after the first decrypted record (exactly
     * {"action":"pairing_client_finished"}). Returns the generation,
     * or 0 after clearing the session.
     */
    fun handleClientFinished(command: Map<String, Any?>): Int {
        val ok = command.size == 1 &&
            command["action"] == "pairing_client_finished" &&
            !expireLocked() &&
            stateInternal == PairingState.WAIT_CLIENT_FINISHED &&
            rxCounter == 1
        if (!ok) {
            resetLocked()
            return 0
        }
        advanceGenerationLocked()
        stateInternal = PairingState.READY
        deadline = clock() + CONFIRMED_TIMEOUT_S
        return generation
    }

    fun markProvisioning(): Int {
        if (!expireLocked() && stateInternal == PairingState.READY) {
            advanceGenerationLocked()
            stateInternal = PairingState.PROVISIONING
            deadline = clock() + PROVISIONING_TIMEOUT_S
        }
        return if (stateInternal == PairingState.PROVISIONING) generation else 0
    }

    fun extendProvisioning(gen: Int): Boolean {
        val valid = provisioningLocked(gen)
        if (valid) deadline = clock() + PROVISIONING_TIMEOUT_S
        return valid
    }

    fun provisioningValid(gen: Int): Boolean = provisioningLocked(gen)

    /** Run [save] if the provisioning session is still valid. */
    fun commitProvisioning(gen: Int, save: () -> Boolean): Boolean {
        if (!provisioningLocked(gen)) return false
        return save()
    }

    /** Seal a device-to-mobile record; null when no active session. */
    fun encryptJson(plaintext: String, gen: Int = 0): Map<String, Any?>? {
        if ((gen != 0 && gen != generation) || expireLocked() ||
            stateInternal == PairingState.IDLE
        ) {
            return null
        }
        val counter = txCounter
        val sealed = aesGcmRecord(
            txKey!!,
            recordNonce(1, counter),
            recordAad(sessionIdB64, 1, counter),
            plaintext.toByteArray(Charsets.UTF_8),
            encrypt = true,
        )
        txCounter += 1
        val cipherBytes = sealed.copyOf(sealed.size - 16)
        val tagBytes = sealed.copyOfRange(sealed.size - 16, sealed.size)
        return mapOf(
            "type" to "pairing_encrypted",
            "session_id" to sessionIdB64,
            "counter" to counter.toString(),
            "ciphertext" to b64urlEncode(cipherBytes),
            "tag" to b64urlEncode(tagBytes),
        )
    }

    fun encryptStatus(status: String, gen: Int = 0): Map<String, Any?>? {
        val message = mutableMapOf<String, Any?>("type" to "status", "status" to status)
        if (!sdkToken.isNullOrEmpty() && status == "pairing_confirmed") {
            message["sdk_token"] = sdkToken
        }
        return encryptJson(org.json.JSONObject(message as Map<*, *>).toString(), gen)
    }

    private fun provisioningLocked(gen: Int): Boolean =
        gen != 0 && gen == generation && !expireLocked() &&
            stateInternal == PairingState.PROVISIONING

    private fun advanceGenerationLocked() {
        generation += 1
    }

    private fun resetLocked() {
        advanceGenerationLocked()
        clearLocked()
    }

    private fun clearLocked() {
        stateInternal = PairingState.IDLE
        deadline = 0.0
        rxKey = null
        txKey = null
        sessionIdB64 = ""
        rxCounter = 0
        txCounter = 0
    }

    private fun expireLocked(): Boolean {
        if (stateInternal == PairingState.IDLE || clock() <= deadline) return false
        clearLocked()
        return true
    }
}

private fun uncompressedPoint(keyPair: P256KeyPair): ByteArray {
    val out = ByteArray(65)
    out[0] = 0x04
    System.arraycopy(keyPair.x, 0, out, 1, 32)
    System.arraycopy(keyPair.y, 0, out, 33, 32)
    return out
}
