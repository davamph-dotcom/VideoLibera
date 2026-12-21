package com.davide.videolibera.media

import de.sciss.jump3r.lowlevel.LameEncoder
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Export AudioLibera: WAV (originale), FLAC (encoder originale con frame
 * verbatim, lossless vero), MP3 via jump3r/LAME LGPL-2.1.
 * Dither TPDF dichiarato quando si riduce a 16/24 bit da float.
 */

private fun quantize(v: Float, bits: Int, dither: Boolean, rnd: Random): Int {
    val scale = (1 shl (bits - 1)).toDouble()
    var x = v.toDouble() * scale
    if (dither) x += rnd.nextDouble() - rnd.nextDouble() // TPDF +-1 LSB
    return x.roundToInt().coerceIn(-(1 shl (bits - 1)), (1 shl (bits - 1)) - 1)
}

fun writeWav(a: PcmAudio, bits: Int, dither: Boolean, out: OutputStream) {
    // bits: 16, 24, 32 (32 = float IEEE)
    val bytesPerSample = bits / 8
    val dataBytes = a.data.size.toLong() * bytesPerSample
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((36 + dataBytes).toInt())
        put("WAVE".toByteArray()); put("fmt ".toByteArray()); putInt(16)
        putShort(if (bits == 32) 3 else 1); putShort(a.channels.toShort())
        putInt(a.sampleRate); putInt(a.sampleRate * a.channels * bytesPerSample)
        putShort((a.channels * bytesPerSample).toShort()); putShort(bits.toShort())
        put("data".toByteArray()); putInt(dataBytes.toInt())
    }
    out.write(header.array())
    val rnd = Random(12345)
    val buf = ByteBuffer.allocate(8192 * 4).order(ByteOrder.LITTLE_ENDIAN)
    var i = 0
    while (i < a.data.size) {
        buf.clear()
        val n = minOf(8192, a.data.size - i)
        for (j in 0 until n) {
            val v = a.data[i + j]
            when (bits) {
                16 -> buf.putShort(quantize(v, 16, dither, rnd).toShort())
                24 -> {
                    val q = quantize(v, 24, dither, rnd)
                    buf.put((q and 0xFF).toByte()); buf.put(((q shr 8) and 0xFF).toByte())
                    buf.put(((q shr 16) and 0xFF).toByte())
                }
                else -> buf.putFloat(v)
            }
        }
        out.write(buf.array(), 0, buf.position()); i += n
    }
    out.flush()
}

// ---------- FLAC verbatim (lossless, nessuna compressione) ----------

private class BitWriter {
    val bytes = ByteArrayOutputStream()
    private var acc = 0; private var bits = 0
    fun write(value: Int, count: Int) = write(value.toLong(), count)
    fun write(value: Long, count: Int) {
        for (i in count - 1 downTo 0) {
            acc = (acc shl 1) or (((value shr i) and 1L).toInt()); bits++
            if (bits == 8) { bytes.write(acc); acc = 0; bits = 0 }
        }
    }
    fun align() { if (bits > 0) write(0, 8 - bits) }
    fun toByteArray(): ByteArray { align(); return bytes.toByteArray() }
}

private fun crc8(data: ByteArray, len: Int): Int {
    var crc = 0
    for (i in 0 until len) {
        crc = crc xor (data[i].toInt() and 0xFF)
        repeat(8) { crc = if (crc and 0x80 != 0) (crc shl 1) xor 0x07 else crc shl 1 }
        crc = crc and 0xFF
    }
    return crc
}
private fun crc16(data: ByteArray): Int {
    var crc = 0
    for (b in data) {
        crc = crc xor ((b.toInt() and 0xFF) shl 8)
        repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x8005 else crc shl 1 }
        crc = crc and 0xFFFF
    }
    return crc
}

/** Numero codificato UTF-8 stile FLAC (fino a 36 bit). */
private fun writeUtf8(w: BitWriter, value: Long) {
    when {
        value < 0x80 -> w.write(value, 8)
        value < 0x800 -> { w.write(0xC0L or (value shr 6), 8); w.write(0x80L or (value and 0x3FL), 8) }
        value < 0x10000 -> {
            w.write(0xE0L or (value shr 12), 8)
            w.write(0x80L or ((value shr 6) and 0x3FL), 8); w.write(0x80L or (value and 0x3FL), 8)
        }
        value < 0x200000 -> {
            w.write(0xF0L or (value shr 18), 8)
            for (s in intArrayOf(12, 6, 0)) w.write(0x80L or ((value shr s) and 0x3FL), 8)
        }
        value < 0x4000000 -> {
            w.write(0xF8L or (value shr 24), 8)
            for (s in intArrayOf(18, 12, 6, 0)) w.write(0x80L or ((value shr s) and 0x3FL), 8)
        }
        value < 0x80000000L -> {
            w.write(0xFCL or (value shr 30), 8)
            for (s in intArrayOf(24, 18, 12, 6, 0)) w.write(0x80L or ((value shr s) and 0x3FL), 8)
        }
        else -> {
            w.write(0xFE, 8)
            for (s in intArrayOf(30, 24, 18, 12, 6, 0)) w.write(0x80L or ((value shr s) and 0x3FL), 8)
        }
    }
}

fun writeFlac(a: PcmAudio, bits: Int, dither: Boolean, out: OutputStream,
              onProgress: (Float) -> Unit = {}) {
    require(bits == 16 || bits == 24)
    val blockSize = 4096
    out.write("fLaC".toByteArray())
    // STREAMINFO (34 byte), ultimo blocco metadata
    val si = BitWriter()
    si.write(blockSize.toLong(), 16)  // min blocksize
    si.write(blockSize.toLong(), 16)  // max blocksize
    si.write(0, 24); si.write(0, 24)  // min/max framesize: sconosciuti
    si.write(a.sampleRate.toLong(), 20)
    si.write((a.channels - 1).toLong(), 3)
    si.write((bits - 1).toLong(), 5)
    si.write(a.frames.toLong(), 36)
    repeat(16) { si.write(0, 8) }     // MD5 non calcolato (0 = non impostato)
    val siBytes = si.toByteArray()
    out.write(0x80); out.write(0); out.write(0); out.write(siBytes.size)
    out.write(siBytes)
    val rnd = Random(6789)
    var frameStart = 0
    while (frameStart < a.frames) {
        val count = minOf(blockSize, a.frames - frameStart)
        val header = BitWriter()
        header.write(0x3FFE, 14)      // sync
        header.write(0, 1)            // reserved
        header.write(1, 1)            // variable blocksize stream
        header.write(0x7, 4)          // blocksize: 16 bit (n-1) in coda
        header.write(0, 4)            // sample rate da STREAMINFO
        header.write((a.channels - 1).toLong(), 4)
        header.write(0, 3)            // bps da STREAMINFO
        header.write(0, 1)            // reserved
        writeUtf8(header, frameStart.toLong()) // sample number
        header.write((count - 1).toLong(), 16)
        val headerBytes = header.toByteArray()
        val frame = BitWriter()
        for (c in 0 until a.channels) {
            frame.write(0, 1)         // padding
            frame.write(0x01, 6)      // subframe verbatim
            frame.write(0, 1)         // wasted bits flag
            for (f in 0 until count) {
                val q = quantize(a.data[(frameStart + f) * a.channels + c],
                    bits, dither, rnd)
                frame.write(q.toLong() and ((1L shl bits) - 1), bits)
            }
        }
        val frameBytes = ByteArrayOutputStream().apply {
            write(headerBytes); write(crc8(headerBytes, headerBytes.size))
            write(frame.toByteArray())
        }.toByteArray()
        out.write(frameBytes)
        val crc = crc16(frameBytes)
        out.write((crc shr 8) and 0xFF); out.write(crc and 0xFF)
        frameStart += count
        onProgress(frameStart.toFloat() / a.frames)
    }
    out.flush()
}

// ---------- MP3 via jump3r (LAME LGPL-2.1) ----------

fun writeMp3(a: PcmAudio, bitrateKbps: Int, out: OutputStream,
             onProgress: (Float) -> Unit = {}) {
    require(bitrateKbps in 64..320)
    val format = javax.sound.sampled.AudioFormat(
        a.sampleRate.toFloat(), 16, a.channels, true, false)
    val mode = if (a.channels == 1) LameEncoder.CHANNEL_MODE_MONO
               else LameEncoder.CHANNEL_MODE_JOINT_STEREO
    val encoder = LameEncoder(format, bitrateKbps, mode,
        LameEncoder.QUALITY_HIGH, false) // CBR dichiarato
    try {
        val pcm = ByteArray(8192 * a.channels * 2)
        val mp3 = ByteArray(encoder.getMP3BufferSize())
        var frame = 0
        while (frame < a.frames) {
            val count = minOf(8192, a.frames - frame)
            val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            for (f in 0 until count) for (c in 0 until a.channels) {
                val v = a.data[(frame + f) * a.channels + c]
                bb.putShort((v * 32767f).roundToInt()
                    .coerceIn(-32768, 32767).toShort())
            }
            val bytes = count * a.channels * 2
            val encoded = encoder.encodeBuffer(pcm, 0, bytes, mp3)
            if (encoded > 0) out.write(mp3, 0, encoded)
            frame += count
            onProgress(frame.toFloat() / a.frames)
        }
        val tail = encoder.encodeFinish(mp3)
        if (tail > 0) out.write(mp3, 0, tail)
    } finally {
        encoder.close()
    }
    out.flush()
}
