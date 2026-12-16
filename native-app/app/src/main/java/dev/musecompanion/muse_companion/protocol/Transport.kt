package dev.musecompanion.muse_companion.protocol

/** Noise transport over a session — port of transport.dart. */

class EncryptedFrames(val streamId: Long, val frames: List<ByteArray>)

enum class DecryptedFrameKind { RESPONSE, BODY_CHUNK, RESET }

class DecryptedFrame private constructor(
    val kind: DecryptedFrameKind,
    val streamId: Long,
    val value: Any,
) {
    companion object {
        fun response(streamId: Long, response: ApplicationResponse) =
            DecryptedFrame(DecryptedFrameKind.RESPONSE, streamId, response)

        fun bodyChunk(streamId: Long, chunk: BodyChunk) =
            DecryptedFrame(DecryptedFrameKind.BODY_CHUNK, streamId, chunk)

        fun reset(streamId: Long, reset: Reset) =
            DecryptedFrame(DecryptedFrameKind.RESET, streamId, reset)
    }

    val response: ApplicationResponse? get() = value as? ApplicationResponse
    val bodyChunk: BodyChunk? get() = value as? BodyChunk
    val reset: Reset? get() = value as? Reset
}

class NoiseTransport(
    private val send: CipherState,
    private val recv: CipherState,
) {
    private val decoder = NoiseFrameDecoder()
    private var nextStreamId = 1L
    private var dead = false

    private fun assertAlive() {
        if (dead) throw NoiseProtocolError("NoiseTransport: dead after prior failure")
    }

    fun encryptHttpRequest(
        httpMethod: String,
        path: String,
        body: ByteArray? = null,
        service: ServiceType = ServiceType.DAEMON,
        headers: List<Header>? = null,
    ): EncryptedFrames = sendApplicationRequest(
        httpMethod, path, body ?: ByteArray(0), service, headers, endBody = true,
    )

    fun startStreamRequest(
        httpMethod: String,
        path: String,
        service: ServiceType = ServiceType.DAEMON,
        headers: List<Header>? = null,
    ): EncryptedFrames = sendApplicationRequest(
        httpMethod, path, ByteArray(0), service, headers, endBody = false,
    )

    private fun sendApplicationRequest(
        httpMethod: String,
        path: String,
        body: ByteArray,
        service: ServiceType,
        headers: List<Header>?,
        endBody: Boolean,
    ): EncryptedFrames {
        assertAlive()
        try {
            val streamId = nextStreamId++
            val request = ApplicationRequest(
                verb = httpMethod,
                path = path,
                headers = headers ?: emptyList(),
                body = body,
                endBody = endBody,
            )
            val frames = encryptRequest(service, ServiceFrame.request(streamId, request))
            return EncryptedFrames(streamId, frames)
        } catch (e: Exception) {
            dead = true
            throw e
        }
    }

    fun encryptBodyChunk(
        streamId: Long,
        data: ByteArray,
        service: ServiceType = ServiceType.DAEMON,
        endBody: Boolean = false,
    ): List<ByteArray> {
        assertAlive()
        try {
            return encryptRequest(
                service,
                ServiceFrame.bodyChunk(streamId, BodyChunk(data, endBody)),
            )
        } catch (e: Exception) {
            dead = true
            throw e
        }
    }

    fun encryptReset(
        streamId: Long,
        service: ServiceType = ServiceType.DAEMON,
        reason: String = "",
        code: ResetCode = ResetCode.CANCELLED,
    ): List<ByteArray> {
        assertAlive()
        try {
            return encryptRequest(
                service,
                ServiceFrame.reset(streamId, Reset(code, reason)),
            )
        } catch (e: Exception) {
            dead = true
            throw e
        }
    }

    /** Decrypt one inbound frame; null while a message reassembles. */
    fun decryptFrame(ciphertext: ByteArray): DecryptedFrame? {
        assertAlive()
        try {
            val plainFrame = recv.decryptWithAd(ByteArray(0), ciphertext)
            val reassembled = decoder.decode(plainFrame) ?: return null
            val response = decodeServiceResponse(reassembled)
            val payload = response.payload
            if (payload == null || payload.isEmpty()) {
                throw NoiseProtocolError("empty ServiceResponse payload")
            }
            val frame = decodeServiceFrame(payload)
            return when (frame.kind) {
                ServiceFrameKind.RESPONSE -> DecryptedFrame.response(
                    frame.streamId,
                    frame.response ?: throw NoiseProtocolError("invalid response frame"),
                )
                ServiceFrameKind.BODY_CHUNK -> DecryptedFrame.bodyChunk(
                    frame.streamId,
                    frame.bodyChunk ?: throw NoiseProtocolError("invalid body_chunk frame"),
                )
                ServiceFrameKind.RESET -> DecryptedFrame.reset(
                    frame.streamId,
                    frame.reset ?: throw NoiseProtocolError("invalid reset frame"),
                )
                ServiceFrameKind.REQUEST -> throw NoiseProtocolError(
                    "NoiseTransport: unexpected request frame from server"
                )
                null -> null
            }
        } catch (e: Exception) {
            dead = true
            throw e
        }
    }

    private fun encryptRequest(service: ServiceType, frame: ServiceFrame): List<ByteArray> {
        val frameBytes = encodeServiceFrame(frame)
        val requestBytes = encodeServiceRequest(ServiceRequest(service, frameBytes))
        val protoFrames = encodeNoiseFrames(requestBytes)
        return protoFrames.map { send.encryptWithAd(ByteArray(0), it) }
    }
}
