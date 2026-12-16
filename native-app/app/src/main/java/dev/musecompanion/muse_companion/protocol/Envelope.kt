package dev.musecompanion.muse_companion.protocol

import java.io.ByteArrayOutputStream

/** Service envelopes — port of envelope.dart (protobuf wire). */

enum class ServiceType(val value: Int) {
    DAEMON(0), SENTINEL(1), VAULT(2), AUTH(3);

    companion object {
        fun fromValue(value: Int): ServiceType =
            entries.firstOrNull { it.value == value }
                ?: throw ProtoError("unknown service type")
    }
}

enum class ResetCode(val value: Int) {
    UNSPECIFIED(0), CANCELLED(1), TIMEOUT(2), PROTOCOL_ERROR(3),
    REFUSED_STREAM(4), INTERNAL_ERROR(5), SERVICE_UNAVAILABLE(6);

    companion object {
        fun fromValue(value: Int): ResetCode =
            entries.firstOrNull { it.value == value }
                ?: throw ProtoError("unknown reset code")
    }
}

data class Header(val key: String, val value: String)

data class ApplicationRequest(
    val verb: String = "",
    val path: String = "",
    val headers: List<Header> = emptyList(),
    val body: ByteArray? = null,
    val endBody: Boolean = false,
)

data class ApplicationResponse(
    val status: Int = 0,
    val headers: List<Header> = emptyList(),
    val body: ByteArray? = null,
    val endBody: Boolean = false,
)

data class BodyChunk(val data: ByteArray? = null, val endBody: Boolean = false)

data class Reset(val code: ResetCode = ResetCode.UNSPECIFIED, val reason: String = "")

enum class ServiceFrameKind { REQUEST, RESPONSE, BODY_CHUNK, RESET }

class ServiceFrame private constructor(
    val streamId: Long,
    val kind: ServiceFrameKind?,
    val value: Any?,
) {
    companion object {
        fun request(streamId: Long, request: ApplicationRequest) =
            ServiceFrame(streamId, ServiceFrameKind.REQUEST, request)

        fun response(streamId: Long, response: ApplicationResponse) =
            ServiceFrame(streamId, ServiceFrameKind.RESPONSE, response)

        fun bodyChunk(streamId: Long, chunk: BodyChunk) =
            ServiceFrame(streamId, ServiceFrameKind.BODY_CHUNK, chunk)

        fun reset(streamId: Long, reset: Reset) =
            ServiceFrame(streamId, ServiceFrameKind.RESET, reset)

        fun empty(streamId: Long) = ServiceFrame(streamId, null, null)
    }

    val request: ApplicationRequest? get() = value as? ApplicationRequest
    val response: ApplicationResponse? get() = value as? ApplicationResponse
    val bodyChunk: BodyChunk? get() = value as? BodyChunk
    val reset: Reset? get() = value as? Reset
}

data class ServiceRequest(val service: ServiceType = ServiceType.DAEMON, val payload: ByteArray? = null)
data class ServiceResponse(val payload: ByteArray? = null)

private fun decodeString(value: ByteArray): String =
    try {
        String(value, Charsets.UTF_8)
    } catch (e: Exception) {
        throw ProtoError("invalid utf-8 string: $e")
    }

fun encodeHeader(header: Header): ByteArray {
    val out = ByteArrayOutputStream()
    if (header.key.isNotEmpty()) out.write(stringField(1, header.key))
    if (header.value.isNotEmpty()) out.write(stringField(2, header.value))
    return out.toByteArray()
}

fun decodeHeader(data: ByteArray): Header {
    var key = ""
    var value = ""
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("Header.key wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                key = decodeString(raw.value)
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("Header.value wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                value = decodeString(raw.value)
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return Header(key, value)
}

fun encodeApplicationRequest(request: ApplicationRequest): ByteArray {
    val out = ByteArrayOutputStream()
    if (request.verb.isNotEmpty()) out.write(stringField(1, request.verb))
    if (request.path.isNotEmpty()) out.write(stringField(2, request.path))
    for (header in request.headers) out.write(delimitedField(3, encodeHeader(header)))
    val body = request.body
    if (body != null && body.isNotEmpty()) out.write(bytesField(4, body))
    if (request.endBody) out.write(boolField(5, true))
    return out.toByteArray()
}

fun decodeApplicationRequest(data: ByteArray): ApplicationRequest {
    var verb = ""
    var path = ""
    val headers = mutableListOf<Header>()
    var body = ByteArray(0)
    var endBody = false
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationRequest.verb wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                verb = decodeString(raw.value)
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationRequest.path wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                path = decodeString(raw.value)
            }
            3 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationRequest.headers wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                headers.add(decodeHeader(raw.value))
            }
            4 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationRequest.body wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                body = raw.value
            }
            5 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("ApplicationRequest.end_body wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                endBody = raw.value != 0L
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return ApplicationRequest(verb, path, headers, body, endBody)
}

fun encodeApplicationResponse(response: ApplicationResponse): ByteArray {
    val out = ByteArrayOutputStream()
    if (response.status != 0) out.write(int32Field(1, response.status))
    for (header in response.headers) out.write(delimitedField(2, encodeHeader(header)))
    val body = response.body
    if (body != null && body.isNotEmpty()) out.write(bytesField(3, body))
    if (response.endBody) out.write(boolField(4, true))
    return out.toByteArray()
}

fun decodeApplicationResponse(data: ByteArray): ApplicationResponse {
    var status = 0
    val headers = mutableListOf<Header>()
    var body = ByteArray(0)
    var endBody = false
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("ApplicationResponse.status wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                status = decodeInt32(raw.value)
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationResponse.headers wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                headers.add(decodeHeader(raw.value))
            }
            3 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ApplicationResponse.body wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                body = raw.value
            }
            4 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("ApplicationResponse.end_body wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                endBody = raw.value != 0L
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return ApplicationResponse(status, headers, body, endBody)
}

fun encodeBodyChunk(chunk: BodyChunk): ByteArray {
    val out = ByteArrayOutputStream()
    val data = chunk.data
    if (data != null && data.isNotEmpty()) out.write(bytesField(1, data))
    if (chunk.endBody) out.write(boolField(2, true))
    return out.toByteArray()
}

fun decodeBodyChunk(data: ByteArray): BodyChunk {
    var chunkData = ByteArray(0)
    var endBody = false
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("BodyChunk.data wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                chunkData = raw.value
            }
            2 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("BodyChunk.end_body wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                endBody = raw.value != 0L
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return BodyChunk(chunkData, endBody)
}

fun encodeReset(reset: Reset): ByteArray {
    val out = ByteArrayOutputStream()
    if (reset.code != ResetCode.UNSPECIFIED) out.write(int32Field(1, reset.code.value))
    if (reset.reason.isNotEmpty()) out.write(stringField(2, reset.reason))
    return out.toByteArray()
}

fun decodeReset(data: ByteArray): Reset {
    var code = ResetCode.UNSPECIFIED
    var reason = ""
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("Reset.code wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                code = ResetCode.fromValue(decodeInt32(raw.value))
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("Reset.reason wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                reason = decodeString(raw.value)
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return Reset(code, reason)
}

fun encodeServiceFrame(frame: ServiceFrame): ByteArray {
    val out = ByteArrayOutputStream()
    if (frame.streamId != 0L) out.write(int64Field(1, frame.streamId))
    val kind = frame.kind ?: run {
        if (frame.value != null) throw ProtoError("ServiceFrame value provided without kind")
        return out.toByteArray()
    }
    when (kind) {
        ServiceFrameKind.REQUEST -> out.write(
            delimitedField(2, encodeApplicationRequest(frame.request ?: throw ProtoError("request value has wrong type")))
        )
        ServiceFrameKind.RESPONSE -> out.write(
            delimitedField(3, encodeApplicationResponse(frame.response ?: throw ProtoError("response value has wrong type")))
        )
        ServiceFrameKind.BODY_CHUNK -> out.write(
            delimitedField(4, encodeBodyChunk(frame.bodyChunk ?: throw ProtoError("body_chunk value has wrong type")))
        )
        ServiceFrameKind.RESET -> out.write(
            delimitedField(5, encodeReset(frame.reset ?: throw ProtoError("reset value has wrong type")))
        )
    }
    return out.toByteArray()
}

fun decodeServiceFrame(data: ByteArray): ServiceFrame {
    var streamId = 0L
    var kind: ServiceFrameKind? = null
    var value: Any? = null
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("ServiceFrame.stream_id wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                streamId = decodeInt64(raw.value)
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceFrame.request wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                kind = ServiceFrameKind.REQUEST; value = decodeApplicationRequest(raw.value)
            }
            3 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceFrame.response wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                kind = ServiceFrameKind.RESPONSE; value = decodeApplicationResponse(raw.value)
            }
            4 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceFrame.body_chunk wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                kind = ServiceFrameKind.BODY_CHUNK; value = decodeBodyChunk(raw.value)
            }
            5 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceFrame.reset wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                kind = ServiceFrameKind.RESET; value = decodeReset(raw.value)
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    if (kind == null) return ServiceFrame.empty(streamId)
    return when (kind) {
        ServiceFrameKind.REQUEST -> ServiceFrame.request(streamId, value as ApplicationRequest)
        ServiceFrameKind.RESPONSE -> ServiceFrame.response(streamId, value as ApplicationResponse)
        ServiceFrameKind.BODY_CHUNK -> ServiceFrame.bodyChunk(streamId, value as BodyChunk)
        ServiceFrameKind.RESET -> ServiceFrame.reset(streamId, value as Reset)
    }
}

fun encodeServiceRequest(request: ServiceRequest): ByteArray {
    val out = ByteArrayOutputStream()
    if (request.service != ServiceType.DAEMON) {
        out.write(varintField(1, request.service.value.toLong()))
    }
    val payload = request.payload
    if (payload != null && payload.isNotEmpty()) out.write(bytesField(2, payload))
    return out.toByteArray()
}

fun decodeServiceRequest(data: ByteArray): ServiceRequest {
    var service = ServiceType.DAEMON
    var payload = ByteArray(0)
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("ServiceRequest.service wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                service = ServiceType.fromValue(raw.value.toInt())
            }
            2 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceRequest.payload wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                payload = raw.value
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return ServiceRequest(service, payload)
}

fun encodeServiceResponse(response: ServiceResponse): ByteArray {
    val payload = response.payload
    if (payload == null || payload.isEmpty()) return ByteArray(0)
    return bytesField(1, payload)
}

fun decodeServiceResponse(data: ByteArray): ServiceResponse {
    var payload = ByteArray(0)
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("ServiceResponse.payload wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                payload = raw.value
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return ServiceResponse(payload)
}
