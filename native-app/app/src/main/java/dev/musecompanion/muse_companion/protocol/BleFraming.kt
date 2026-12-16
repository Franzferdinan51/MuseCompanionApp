package dev.musecompanion.muse_companion.protocol

import java.io.ByteArrayOutputStream

/** BLE chunked framing — port of ble_framing.dart. */

const val CHUNK_MAGIC = 0xfe
const val BLE_HEADER_BYTES = 3
const val MAX_PACKET_BYTES = 160
const val MAX_CHUNKS = 255
const val MAX_MESSAGE_BYTES = 8192
const val DEFAULT_ATT_MTU = 23
const val CHUNK_STAGGER_MS = 50L

/** Split data into framed packets that fit one notification at [mtu]. */
fun encodeChunks(data: ByteArray, mtu: Int = DEFAULT_ATT_MTU): List<ByteArray> {
    var notifyMax = if (mtu > 3) mtu - 3 else 20
    if (notifyMax > MAX_PACKET_BYTES) notifyMax = MAX_PACKET_BYTES
    val usable = notifyMax - BLE_HEADER_BYTES
    val fragments = mutableListOf<ByteArray>()
    var i = 0
    while (i < data.size) {
        val end = minOf(i + usable, data.size)
        fragments.add(data.copyOfRange(i, end))
        i = end
    }
    if (fragments.isEmpty()) fragments.add(ByteArray(0))
    if (fragments.size > MAX_CHUNKS) {
        throw IllegalArgumentException(
            "message needs ${fragments.size} chunks (max $MAX_CHUNKS)"
        )
    }
    val total = fragments.size
    return fragments.mapIndexed { index, fragment ->
        val packet = ByteArray(BLE_HEADER_BYTES + fragment.size)
        packet[0] = CHUNK_MAGIC.toByte()
        packet[1] = index.toByte()
        packet[2] = total.toByte()
        System.arraycopy(fragment, 0, packet, BLE_HEADER_BYTES, fragment.size)
        packet
    }
}

/** Reassembles chunked writes, strictly in order. */
class ChunkAssembler(private val maxBytes: Int = MAX_MESSAGE_BYTES) {
    private val buf = ByteArrayOutputStream()
    private var total = 0
    private var next = 0

    fun reset() {
        buf.reset()
        total = 0
        next = 0
    }

    /** Add one write; returns a complete message once one is available. */
    fun feed(packet: ByteArray): ByteArray? {
        if (packet.size < BLE_HEADER_BYTES ||
            (packet[0].toInt() and 0xff) != CHUNK_MAGIC
        ) {
            return packet.copyOf()
        }
        val index = packet[1].toInt() and 0xff
        val packetTotal = packet[2].toInt() and 0xff
        val fragment = packet.copyOfRange(BLE_HEADER_BYTES, packet.size)
        if (packetTotal == 0) {
            reset()
            return null
        }
        if (index == 0 || packetTotal != total) {
            reset()
            total = packetTotal
        }
        if (index != next || index >= total) {
            reset()
            return null
        }
        if (buf.size() + fragment.size > maxBytes) {
            reset()
            return null
        }
        buf.write(fragment)
        next = index + 1
        if (next < total) return null
        val message = buf.toByteArray()
        reset()
        return message
    }
}
