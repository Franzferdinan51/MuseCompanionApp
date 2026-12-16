package dev.musecompanion.muse_companion.service

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Media helpers for the gadget flows (port of hermes_media.dart):
 * gateway face frames arrive as raw little-endian RGB565 and are
 * converted to PNG; spoken replies arrive as raw PCM16 and are wrapped
 * as WAV for players that need a container.
 */

/** Encodes tightly packed LE RGB565 pixels (width x height) as an RGB PNG. */
fun rgb565ToPng(rgb565: ByteArray, width: Int, height: Int): ByteArray? {
    if (width <= 0 || height <= 0) return null
    if (rgb565.size < width * height * 2) return null
    val raw = ByteArray(height * (1 + width * 3))
    var src = 0
    var dst = 0
    for (y in 0 until height) {
        raw[dst++] = 0 // filter: none
        for (x in 0 until width) {
            val v = (rgb565[src].toInt() and 0xFF) or ((rgb565[src + 1].toInt() and 0xFF) shl 8)
            src += 2
            val r5 = (v shr 11) and 0x1F
            val g6 = (v shr 5) and 0x3F
            val b5 = v and 0x1F
            raw[dst++] = ((r5 shl 3) or (r5 shr 2)).toByte()
            raw[dst++] = ((g6 shl 2) or (g6 shr 4)).toByte()
            raw[dst++] = ((b5 shl 3) or (b5 shr 2)).toByte()
        }
    }
    val deflater = Deflater()
    deflater.setInput(raw)
    deflater.finish()
    val idatBuf = ByteArray(raw.size + 1024)
    val idatLen = deflater.deflate(idatBuf)
    deflater.end()
    val idat = idatBuf.copyOf(idatLen)

    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
    ihdr.putInt(width)
    ihdr.putInt(height)
    ihdr.put(8) // bit depth
    ihdr.put(2) // colour type: truecolour RGB
    ihdr.put(0)
    ihdr.put(0)
    ihdr.put(0)
    writeChunk(out, "IHDR", ihdr.array())
    writeChunk(out, "IDAT", idat)
    writeChunk(out, "IEND", ByteArray(0))
    return out.toByteArray()
}

private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
    val len = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
    out.write(len)
    val typeBytes = type.toByteArray(Charsets.US_ASCII)
    out.write(typeBytes)
    out.write(data)
    val crc = CRC32()
    crc.update(typeBytes)
    crc.update(data)
    out.write(
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc.value.toInt()).array()
    )
}

/** Wraps raw PCM16 mono samples as a WAV byte array. */
fun wavBytesForPcm(pcm: ByteArray, rate: Int): ByteArray {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII))
    header.putInt(36 + pcm.size)
    header.put("WAVE".toByteArray(Charsets.US_ASCII))
    header.put("fmt ".toByteArray(Charsets.US_ASCII))
    header.putInt(16)
    header.putShort(1) // PCM
    header.putShort(1) // mono
    header.putInt(rate)
    header.putInt(rate * 2) // byte rate
    header.putShort(2) // block align
    header.putShort(16) // bits per sample
    header.put("data".toByteArray(Charsets.US_ASCII))
    header.putInt(pcm.size)
    return header.array() + pcm
}

/** Extracts the PCM16 payload from a WAV byte array (bridge recordings). */
fun pcmFromWav(wav: ByteArray): ByteArray {
    if (wav.size < 44) return wav
    // Walk chunks to find "data" (robust to extra fmt chunks).
    var offset = 12
    while (offset + 8 <= wav.size) {
        val id = String(wav, offset, 4, Charsets.US_ASCII)
        val size = ByteBuffer.wrap(wav, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (id == "data") {
            val start = offset + 8
            val end = minOf(start + size, wav.size)
            return wav.copyOfRange(start, end)
        }
        offset += 8 + size + (size and 1)
    }
    return wav.copyOfRange(44, wav.size)
}
