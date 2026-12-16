package dev.musecompanion.muse_companion.protocol

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/** Noise transport chunk framing — port of framing.dart. */

const val MAX_CHUNK_PAYLOAD = 65489
const val MAX_PENDING_ASSEMBLIES = 16
const val MAX_TOTAL_CHUNKS = 256
const val MAX_ASSEMBLY_BYTES = 16 * 1024 * 1024
const val ASSEMBLY_TTL_MS = 60_000L

data class NoiseTransportFrame(
    val chunkId: Long = 0,
    val chunkIndex: Int = 0,
    val totalChunks: Int = 1,
    val payload: ByteArray? = null,
)

fun encodeNoiseFrame(frame: NoiseTransportFrame): ByteArray {
    val out = ByteArrayOutputStream()
    if (frame.chunkId != 0L) out.write(int64Field(1, frame.chunkId))
    if (frame.chunkIndex != 0) out.write(uint32Field(2, frame.chunkIndex.toLong()))
    if (frame.totalChunks != 0) out.write(uint32Field(3, frame.totalChunks.toLong()))
    val payload = frame.payload
    if (payload != null && payload.isNotEmpty()) out.write(bytesField(4, payload))
    return out.toByteArray()
}

fun decodeNoiseFrame(data: ByteArray): NoiseTransportFrame {
    var chunkId = 0L
    var chunkIndex = 0
    var totalChunks = 1
    var payload = ByteArray(0)
    var offset = 0
    while (offset < data.size) {
        val k = readKey(data, offset)
        offset = k.offset
        when (k.fieldNumber) {
            1 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("NoiseTransportFrame.chunk_id wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                chunkId = decodeInt64(raw.value)
            }
            2 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("NoiseTransportFrame.chunk_index wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                chunkIndex = decodeUint32(raw.value).toInt()
            }
            3 -> {
                if (k.wireType != WIRE_VARINT) throw ProtoError("NoiseTransportFrame.total_chunks wrong wire type")
                val raw = readVarint(data, offset); offset = raw.offset
                totalChunks = decodeUint32(raw.value).toInt()
            }
            4 -> {
                if (k.wireType != WIRE_DELIMITED) throw ProtoError("NoiseTransportFrame.payload wrong wire type")
                val raw = readDelimited(data, offset); offset = raw.offset
                payload = raw.value
            }
            else -> offset = skipField(data, offset, k.wireType)
        }
    }
    return NoiseTransportFrame(chunkId, chunkIndex, totalChunks, payload)
}

private val frameRandom = SecureRandom()

fun encodeNoiseFrames(data: ByteArray, chunkId: Long? = null): List<ByteArray> {
    val selectedId = chunkId ?: frameRandom.nextLong()
    val totalChunks =
        if (data.isEmpty()) 1 else (data.size + MAX_CHUNK_PAYLOAD - 1) / MAX_CHUNK_PAYLOAD
    if (totalChunks > MAX_TOTAL_CHUNKS) {
        throw IllegalArgumentException(
            "payload too large for noise framing (${data.size} bytes, $totalChunks chunks)"
        )
    }
    if (data.isEmpty()) {
        return listOf(
            encodeNoiseFrame(NoiseTransportFrame(selectedId, 0, 1, ByteArray(0)))
        )
    }
    val frames = mutableListOf<ByteArray>()
    for (index in 0 until totalChunks) {
        val start = index * MAX_CHUNK_PAYLOAD
        val end = minOf(start + MAX_CHUNK_PAYLOAD, data.size)
        frames.add(
            encodeNoiseFrame(
                NoiseTransportFrame(
                    selectedId, index, totalChunks,
                    data.copyOfRange(start, end),
                )
            )
        )
    }
    return frames
}

/** Reassembles chunked Noise transport frames; poisoned by any bad frame. */
class NoiseFrameDecoder {
    private class Assembly(val total: Int, val createdAt: Long) {
        val chunks = mutableMapOf<Int, ByteArray>()
        var totalBytes = 0
    }

    private val pending = mutableMapOf<Long, Assembly>()
    private var poisoned = false

    fun decode(frameBytes: ByteArray): ByteArray? {
        if (poisoned) throw IllegalStateException("NoiseFrameDecoder: poisoned after prior failure")
        try {
            val frame = decodeNoiseFrame(frameBytes)
            if (frame.totalChunks < 1 || frame.totalChunks > MAX_TOTAL_CHUNKS) {
                throw IllegalArgumentException("invalid totalChunks: ${frame.totalChunks}")
            }
            if (frame.chunkIndex < 0 || frame.chunkIndex >= frame.totalChunks) {
                throw IllegalArgumentException("chunkIndex out of range")
            }
            val payload = frame.payload ?: ByteArray(0)
            if (payload.size > MAX_CHUNK_PAYLOAD) {
                throw IllegalArgumentException("payload too large for noise frame")
            }
            evictExpired()
            var assembly = pending[frame.chunkId]
            if (assembly == null) {
                if (pending.size >= MAX_PENDING_ASSEMBLIES) {
                    throw IllegalArgumentException("too many pending noise frame assemblies")
                }
                assembly = Assembly(frame.totalChunks, System.currentTimeMillis())
                pending[frame.chunkId] = assembly
            }
            if (assembly.total != frame.totalChunks) {
                pending.remove(frame.chunkId)
                throw IllegalArgumentException("inconsistent totalChunks for chunkId")
            }
            if (assembly.chunks.containsKey(frame.chunkIndex)) {
                pending.remove(frame.chunkId)
                throw IllegalArgumentException("duplicate chunkIndex ${frame.chunkIndex}")
            }
            assembly.totalBytes += payload.size
            if (assembly.totalBytes > MAX_ASSEMBLY_BYTES) {
                pending.remove(frame.chunkId)
                throw IllegalArgumentException("assembly exceeded byte budget")
            }
            assembly.chunks[frame.chunkIndex] = payload
            if (assembly.chunks.size < assembly.total) return null
            pending.remove(frame.chunkId)
            if (assembly.total == 1) return assembly.chunks[0]
            val out = ByteArrayOutputStream()
            for (i in 0 until assembly.total) {
                out.write(assembly.chunks[i]!!)
            }
            return out.toByteArray()
        } catch (e: Exception) {
            poisoned = true
            throw e
        }
    }

    private fun evictExpired() {
        val now = System.currentTimeMillis()
        val expired = pending.entries
            .filter { now - it.value.createdAt > ASSEMBLY_TTL_MS }
            .map { it.key }
        for (id in expired) pending.remove(id)
    }
}
