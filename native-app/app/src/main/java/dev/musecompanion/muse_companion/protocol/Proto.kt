package dev.musecompanion.muse_companion.protocol

import java.io.ByteArrayOutputStream

/** Protobuf wire codec — port of proto.dart (Muse Gadget SDK). */

class ProtoError(message: String) : Exception(message)

const val WIRE_VARINT = 0
const val WIRE_FIXED64 = 1
const val WIRE_DELIMITED = 2
const val WIRE_FIXED32 = 5

private fun validFieldNumber(n: Long): Boolean =
    n != 0L && n <= (1L shl 29) - 1 && !(n in 19000..19999)

fun encodeVarint(value: Long): ByteArray {
    require(value >= 0) { "varint value must be non-negative" }
    val out = ByteArrayOutputStream()
    var v = value
    while (true) {
        val byte = (v and 0x7f).toInt()
        v = v ushr 7
        if (v != 0L) {
            out.write(byte or 0x80)
        } else {
            out.write(byte)
            return out.toByteArray()
        }
    }
}

/** Encode a signed value as its unsigned 64-bit wire form. */
fun encodeVarintUnsigned(value: Long): ByteArray {
    val out = ByteArrayOutputStream()
    var v = value
    while (true) {
        val byte = (v and 0x7f).toInt()
        v = v ushr 7
        if (v != 0L) {
            out.write(byte or 0x80)
        } else {
            out.write(byte)
            return out.toByteArray()
        }
    }
}

fun encodeKey(fieldNumber: Int, wireType: Int): ByteArray {
    if (!validFieldNumber(fieldNumber.toLong())) throw ProtoError("invalid field number")
    if (wireType !in intArrayOf(WIRE_VARINT, WIRE_FIXED64, WIRE_DELIMITED, WIRE_FIXED32)) {
        throw ProtoError("invalid wire type")
    }
    return encodeVarint(((fieldNumber shl 3) or wireType).toLong())
}

fun varintField(fieldNumber: Int, value: Long): ByteArray =
    encodeKey(fieldNumber, WIRE_VARINT) + encodeVarint(value)

fun int64Field(fieldNumber: Int, value: Long): ByteArray =
    encodeKey(fieldNumber, WIRE_VARINT) + encodeVarintUnsigned(value)

fun int32Field(fieldNumber: Int, value: Int): ByteArray =
    encodeKey(fieldNumber, WIRE_VARINT) + encodeVarintUnsigned(value.toLong())

fun uint32Field(fieldNumber: Int, value: Long): ByteArray {
    if (value < 0 || value > 0xffffffffL) throw ProtoError("uint32 value out of range")
    return varintField(fieldNumber, value)
}

fun boolField(fieldNumber: Int, value: Boolean): ByteArray =
    varintField(fieldNumber, if (value) 1 else 0)

fun delimitedField(fieldNumber: Int, payload: ByteArray): ByteArray =
    encodeKey(fieldNumber, WIRE_DELIMITED) + encodeVarint(payload.size.toLong()) + payload

fun stringField(fieldNumber: Int, value: String): ByteArray =
    delimitedField(fieldNumber, value.toByteArray(Charsets.UTF_8))

fun bytesField(fieldNumber: Int, value: ByteArray): ByteArray =
    delimitedField(fieldNumber, value)

class ReadResult<T>(val value: T, val offset: Int)

fun readVarint(data: ByteArray, offset: Int): ReadResult<Long> {
    var value = 0L
    var shift = 0
    var pos = offset
    for (i in 0 until 10) {
        if (pos >= data.size) throw ProtoError("truncated varint")
        val byte = data[pos].toInt() and 0xff
        pos += 1
        if (i == 9 && (byte and 0xfe) != 0) throw ProtoError("malformed varint")
        value = value or ((byte and 0x7f).toLong() shl shift)
        if ((byte and 0x80) == 0) return ReadResult(value, pos)
        shift += 7
    }
    throw ProtoError("malformed varint")
}

class KeyResult(val fieldNumber: Int, val wireType: Int, val offset: Int)

fun readKey(data: ByteArray, offset: Int): KeyResult {
    val key = readVarint(data, offset)
    val fieldNumber = (key.value ushr 3)
    val wireType = (key.value and 0x07).toInt()
    if (!validFieldNumber(fieldNumber)) throw ProtoError("invalid field number")
    if (wireType !in intArrayOf(WIRE_VARINT, WIRE_FIXED64, WIRE_DELIMITED, WIRE_FIXED32)) {
        throw ProtoError("invalid wire type")
    }
    return KeyResult(fieldNumber.toInt(), wireType, key.offset)
}

fun readDelimited(data: ByteArray, offset: Int): ReadResult<ByteArray> {
    val length = readVarint(data, offset)
    val end = length.offset + length.value
    if (length.value < 0 || end > data.size) throw ProtoError("truncated delimited field")
    return ReadResult(data.copyOfRange(length.offset, end.toInt()), end.toInt())
}

fun skipField(data: ByteArray, offset: Int, wireType: Int): Int {
    return when (wireType) {
        WIRE_VARINT -> readVarint(data, offset).offset
        WIRE_FIXED64 -> {
            val end = offset + 8
            if (end > data.size) throw ProtoError("truncated fixed64 field")
            end
        }
        WIRE_DELIMITED -> readDelimited(data, offset).offset
        WIRE_FIXED32 -> {
            val end = offset + 4
            if (end > data.size) throw ProtoError("truncated fixed32 field")
            end
        }
        else -> throw ProtoError("invalid wire type")
    }
}

fun decodeInt64(raw: Long): Long = raw

fun decodeInt32(raw: Long): Int {
    if (raw < -(1L shl 31) || raw > (1L shl 31) - 1) throw ProtoError("int32 value out of range")
    return raw.toInt()
}

fun decodeUint32(raw: Long): Long {
    if (raw < 0 || raw > 0xffffffffL) throw ProtoError("uint32 value out of range")
    return raw
}
