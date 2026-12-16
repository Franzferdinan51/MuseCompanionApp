package dev.musecompanion.muse_companion.protocol

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Noise_XX_25519_AESGCM_SHA256 — port of noise_xx.dart.
 * X25519 runs on BouncyCastle; AES-GCM and SHA-256/HMAC on the JCE.
 */

class NoiseProtocolError(message: String) : Exception(message)

const val NOISE_PROTOCOL_NAME = "Noise_XX_25519_AESGCM_SHA256"
private const val MAX_SAFE_NONCE = (1L shl 53) - 1

fun sha256Bytes(data: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(data)

fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

/** Noise HKDF (two outputs). */
fun noiseHkdf(chainingKey: ByteArray, inputKeyMaterial: ByteArray): Pair<ByteArray, ByteArray> {
    val tempKey = hmacSha256(chainingKey, inputKeyMaterial)
    val output1 = hmacSha256(tempKey, byteArrayOf(1))
    val output2 = hmacSha256(tempKey, output1 + byteArrayOf(2))
    return output1 to output2
}

/** 12-byte AES-GCM nonce: four zero bytes + big-endian counter. */
fun buildNonceIv(nonce: Long): ByteArray {
    if (nonce < 0) throw NoiseProtocolError("nonce outside uint64 range")
    val iv = ByteArray(12)
    for (i in 0..7) {
        iv[11 - i] = (nonce ushr (8 * i)).toByte()
    }
    return iv
}

private val LOW_ORDER_POINTS: List<ByteArray> = listOf(
    "0000000000000000000000000000000000000000000000000000000000000000",
    "0100000000000000000000000000000000000000000000000000000000000000",
    "e0eb7a7c3b41b8ae1656e3faf19fc46ada098d" + "eb9c32b1fd866205165f49b800",
    "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
    "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
).map { hex ->
    ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}

private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

class X25519KeyPair(val privateBytes: ByteArray, val publicBytes: ByteArray)

private val secureRandom = SecureRandom()

fun generateX25519KeyPair(): X25519KeyPair {
    val priv = X25519PrivateKeyParameters(secureRandom)
    val pub = priv.generatePublicKey()
    return X25519KeyPair(priv.encoded, pub.encoded)
}

fun x25519Dh(privateBytes: ByteArray, publicBytes: ByteArray): ByteArray {
    if (publicBytes.size != 32) {
        throw NoiseProtocolError("x25519: invalid public key length")
    }
    for (low in LOW_ORDER_POINTS) {
        if (constantTimeEquals(publicBytes, low)) {
            throw NoiseProtocolError("x25519: rejected low-order public key")
        }
    }
    val agreement = X25519Agreement()
    agreement.init(X25519PrivateKeyParameters(privateBytes, 0))
    val shared = ByteArray(32)
    agreement.calculateAgreement(X25519PublicKeyParameters(publicBytes, 0), shared, 0)
    if (constantTimeEquals(shared, ByteArray(32))) {
        throw NoiseProtocolError("x25519: DH produced all-zeros output")
    }
    return shared
}

private fun aesGcm(key: ByteArray, nonce: Long, ad: ByteArray, input: ByteArray, encrypt: Boolean): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    val spec = GCMParameterSpec(128, buildNonceIv(nonce))
    cipher.init(
        if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
        SecretKeySpec(key, "AES"),
        spec,
    )
    if (ad.isNotEmpty()) cipher.updateAAD(ad)
    return cipher.doFinal(input)
}

/** Noise CipherState over AES-256-GCM. */
class CipherState {
    private var key: ByteArray? = null
    private var nonce = 0L
    private var poisoned = false

    @Synchronized
    fun initializeKey(newKey: ByteArray) {
        assertAlive()
        if (newKey.size != 32) {
            throw NoiseProtocolError("CipherState: AES-GCM key must be 32 bytes")
        }
        key = newKey.copyOf()
        nonce = 0
    }

    fun hasKey(): Boolean = key != null

    private fun assertAlive() {
        if (poisoned) throw NoiseProtocolError("CipherState: poisoned after prior failure")
    }

    private fun nextNonce(): Long {
        if (nonce >= MAX_SAFE_NONCE) {
            poisoned = true
            throw NoiseProtocolError("CipherState: nonce exhausted")
        }
        return nonce++
    }

    @Synchronized
    fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
        assertAlive()
        val k = key ?: return plaintext.copyOf()
        val n = nextNonce()
        return try {
            aesGcm(k, n, ad, plaintext, encrypt = true)
        } catch (e: Exception) {
            poisoned = true
            throw e
        }
    }

    @Synchronized
    fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        assertAlive()
        val k = key ?: return ciphertext.copyOf()
        if (ciphertext.size < 16) {
            poisoned = true
            throw NoiseProtocolError("CipherState: decrypt failed")
        }
        val n = nextNonce()
        return try {
            aesGcm(k, n, ad, ciphertext, encrypt = false)
        } catch (e: Exception) {
            poisoned = true
            throw NoiseProtocolError("CipherState: decrypt failed: ${e.message}")
        }
    }
}

private class SymmetricState {
    private var ck = ByteArray(32)
    private var h = ByteArray(32)
    private var cipher = CipherState()

    fun initialize() {
        val padded = ByteArray(32)
        val name = NOISE_PROTOCOL_NAME.toByteArray(Charsets.UTF_8)
        System.arraycopy(name, 0, padded, 0, name.size)
        h = padded
        ck = h.copyOf()
        mixHash(ByteArray(0))
    }

    fun mixHash(data: ByteArray) {
        h = sha256Bytes(h + data)
    }

    fun mixKey(inputKeyMaterial: ByteArray) {
        val (newCk, tempK) = noiseHkdf(ck, inputKeyMaterial)
        ck = newCk
        cipher = CipherState()
        cipher.initializeKey(tempK)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ciphertext = cipher.encryptWithAd(h, plaintext)
        mixHash(ciphertext)
        return ciphertext
    }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val plaintext = cipher.decryptWithAd(h, ciphertext)
        mixHash(ciphertext)
        return plaintext
    }

    fun split(): Pair<CipherState, CipherState> {
        val (tempK1, tempK2) = noiseHkdf(ck, ByteArray(0))
        ck = ByteArray(32)
        h = ByteArray(32)
        val c1 = CipherState(); c1.initializeKey(tempK1)
        val c2 = CipherState(); c2.initializeKey(tempK2)
        return c1 to c2
    }

    fun handshakeHash(): ByteArray = h.copyOf()
}

/** Noise XX initiator (the phone side of the VM session handshake). */
class NoiseXXInitiator {
    private val ss = SymmetricState()
    private var e: X25519KeyPair? = null
    private var s: X25519KeyPair? = null
    private var re: ByteArray? = null
    private var rs: ByteArray? = null
    private var phase = 0 // 0 created, 1 initialized, 2 msg1, 3 msg2, 4 msg3, 5 split, 6 dead

    private fun requirePhase(expected: Int, method: String) {
        if (phase == 6) throw NoiseProtocolError("NoiseXX: $method called on dead handshake")
        if (phase != expected) {
            throw NoiseProtocolError("NoiseXX: $method called in wrong phase")
        }
    }

    fun initialize() {
        requirePhase(0, "initialize")
        ss.initialize()
        phase = 1
    }

    fun writeMessage1(): ByteArray {
        requirePhase(1, "writeMessage1")
        try {
            val ephemeral = generateX25519KeyPair()
            e = ephemeral
            ss.mixHash(ephemeral.publicBytes)
            ss.encryptAndHash(ByteArray(0))
            phase = 2
            return ephemeral.publicBytes.copyOf()
        } catch (t: Throwable) {
            phase = 6
            throw t
        }
    }

    fun readMessage2(msg: ByteArray): ByteArray {
        requirePhase(2, "readMessage2")
        if (msg.size < 32 + 48 + 16) {
            phase = 6
            throw NoiseProtocolError("NoiseXX: message 2 too short (${msg.size})")
        }
        try {
            var offset = 0
            val remoteE = msg.copyOfRange(offset, offset + 32)
            re = remoteE
            ss.mixHash(remoteE)
            offset += 32
            val ephemeral = e ?: throw NoiseProtocolError("NoiseXX: missing ephemeral")
            ss.mixKey(x25519Dh(ephemeral.privateBytes, remoteE))
            val remoteS = ss.decryptAndHash(msg.copyOfRange(offset, offset + 48))
            rs = remoteS
            offset += 48
            ss.mixKey(x25519Dh(ephemeral.privateBytes, remoteS))
            val payload = ss.decryptAndHash(msg.copyOfRange(offset, msg.size))
            phase = 3
            return payload
        } catch (t: Throwable) {
            phase = 6
            throw t
        }
    }

    fun writeMessage3(): ByteArray {
        requirePhase(3, "writeMessage3")
        try {
            val staticPair = generateX25519KeyPair()
            s = staticPair
            val encS = ss.encryptAndHash(staticPair.publicBytes)
            val remoteE = re ?: throw NoiseProtocolError("NoiseXX: missing responder ephemeral")
            ss.mixKey(x25519Dh(staticPair.privateBytes, remoteE))
            val encPayload = ss.encryptAndHash(ByteArray(0))
            phase = 4
            return encS + encPayload
        } catch (t: Throwable) {
            phase = 6
            throw t
        }
    }

    fun split(): Pair<CipherState, CipherState> {
        requirePhase(4, "split")
        phase = 5
        val result = ss.split()
        e = null; s = null; re = null; rs = null
        return result
    }

    fun remoteStaticPublicKey(): ByteArray? = rs?.copyOf()

    fun handshakeHash(): ByteArray = ss.handshakeHash()
}
