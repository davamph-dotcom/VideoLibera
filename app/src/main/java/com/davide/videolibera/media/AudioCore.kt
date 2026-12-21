package com.davide.videolibera.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Audio PCM float interleaved. Codice originale AudioLibera.
 * Il progetto vive in RAM float: limite dichiarato ~20 minuti stereo 48kHz
 * (largeHeap attivo); le operazioni lavorano a chunk dove possibile.
 */
class PcmAudio(
    val name: String,
    val sampleRate: Int,
    val channels: Int,
    val data: FloatArray,
) {
    val frames: Int get() = if (channels == 0) 0 else data.size / channels
    val durationSec: Double get() = if (sampleRate == 0) 0.0 else frames.toDouble() / sampleRate
    fun copy(name: String = this.name, data: FloatArray = this.data.copyOf(),
             sampleRate: Int = this.sampleRate, channels: Int = this.channels) =
        PcmAudio(name, sampleRate, channels, data)
    fun channelData(ch: Int): FloatArray {
        val out = FloatArray(frames)
        var i = ch; var j = 0
        while (j < frames) { out[j++] = data[i]; i += channels }
        return out
    }
    fun monoMix(): FloatArray {
        if (channels == 1) return data.copyOf()
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) s += data[f * channels + c]
            out[f] = s / channels
        }
        return out
    }
}

fun fmtTime(sec: Double): String {
    if (sec.isNaN() || sec < 0) return "0:00.000"
    val m = (sec / 60).toInt(); val s = sec - m * 60
    return "%d:%06.3f".format(m, s)
}
fun dbToLin(db: Double) = 10.0.pow(db / 20.0)
fun linToDb(x: Double) = if (x <= 1e-12) -120.0 else 20.0 * log10(x)

// ---------- Decodifica import (MediaExtractor + MediaCodec) ----------

/** Decodifica WAV/MP3/FLAC/M4A/AAC/OGG ecc. a PCM float. */
fun decodeAudio(ctx: Context, uri: Uri, name: String,
                onProgress: (Float) -> Unit = {}): PcmAudio {
    val extractor = MediaExtractor()
    extractor.setDataSource(ctx, uri, null)
    var track = -1; var format: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val f = extractor.getTrackFormat(i)
        val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
        if (mime.startsWith("audio/")) { track = i; format = f; break }
    }
    require(track >= 0 && format != null) { "Nessuna traccia audio nel file" }
    extractor.selectTrack(track)
    val mime = format.getString(MediaFormat.KEY_MIME)!!
    val sr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val ch = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
    val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION))
        format.getLong(MediaFormat.KEY_DURATION) else 0L
    val codec = try {
        MediaCodec.createDecoderByType(mime)
    } catch (e: Exception) {
        throw IllegalStateException(
            "Nessun decoder audio per $mime su questo telefono " +
            "(Opus/Vorbis dipendono dal sistema): ${e.message}")
    }
    // FIX v1.2.3 (distorsione VoceLibera->AudioLibera sul vivo): NON chiedere
    // uscita float e non fidarsi della richiesta. Alcuni decoder (WAV sul
    // vivo V2610) accettano KEY_PCM_ENCODING=FLOAT in configure ma poi
    // consegnano PCM16: reinterpretare quei byte come float32 produce
    // valori enormi/asimmetrici, durata dimezzata e waveform tutta rossa.
    // Configura col formato originale e leggi l'encoding REALE da
    // INFO_OUTPUT_FORMAT_CHANGED (default PCM16, come VoceLibera).
    try {
        codec.configure(format, null, null, 0)
        codec.start()
    } catch (e: Exception) {
        runCatching { codec.release() }; extractor.release()
        throw IllegalStateException(
            "Decoder audio $mime non avviabile per questo file " +
            "(${sr} Hz, $ch canali): ${e.message}")
    }
    var floatOut = false
    var outChannels = ch
    var outSr = sr
    // Buffer unico preallocato dalla durata dichiarata (+5%): niente
    // lista di chunk + copia finale che raddoppia la RAM (WAV 3:21
    // stereo = ~71 MB float; duplicati = rischio OOM all'import).
    val estFrames = if (durationUs > 0) (durationUs / 1_000_000.0 * sr * 1.05).toLong()
                    else 1_000_000L
    var data = FloatArray((estFrames * ch).coerceIn(1024, 200_000_000).toInt())
    var total = 0
    val info = MediaCodec.BufferInfo()
    var inputDone = false; var outputDone = false
    var guard = 0
    while (!outputDone && guard++ < 2_000_000) {
        if (!inputDone) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf = codec.getInputBuffer(idx)!!
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) {
                    codec.queueInputBuffer(idx, 0, 0, 0,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(idx, 0, size,
                        extractor.sampleTime, 0)
                    if (durationUs > 0)
                        onProgress((extractor.sampleTime.toFloat() / durationUs)
                            .coerceIn(0f, 1f))
                    extractor.advance()
                }
            }
        }
        val outIdx = codec.dequeueOutputBuffer(info, 10_000)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val of = codec.outputFormat
            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                outChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    .coerceAtLeast(1)
            if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                outSr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            floatOut = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                of.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                android.media.AudioFormat.ENCODING_PCM_FLOAT
        } else if (outIdx >= 0) {
            if (info.size > 0) {
                val buf = codec.getOutputBuffer(outIdx)!!
                buf.position(info.offset); buf.limit(info.offset + info.size)
                buf.order(ByteOrder.LITTLE_ENDIAN)
                val raw: FloatArray = if (floatOut) {
                    val fb = buf.asFloatBuffer()
                    FloatArray(fb.remaining()).also { fb.get(it) }
                } else {
                    val sb = buf.asShortBuffer()
                    FloatArray(sb.remaining()) { sb.get(it) / 32768f }
                }
                val framesIn = if (outChannels > 0) raw.size / outChannels else 0
                val arr = FloatArray(framesIn * ch)
                for (f in 0 until framesIn) for (c in 0 until ch) {
                    val v = raw[f * outChannels + min(c, outChannels - 1)]
                    arr[f * ch + c] = if (v.isFinite()) v else 0f
                }
                // Se il decoder ha dato più canali del dichiarato, tronca a ch.
                if (total + arr.size > data.size) {
                    var cap = data.size
                    while (cap < total + arr.size) cap = cap * 3 / 2 + 1024
                    data = data.copyOf(cap)
                }
                arr.copyInto(data, total); total += arr.size
            }
            codec.releaseOutputBuffer(outIdx, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                outputDone = true
        }
    }
    runCatching { codec.stop() }; codec.release(); extractor.release()
    val frames = total / ch
    val trimmed = data.copyOf(frames * ch)
    require(frames > 0) { "Decodifica vuota: formato non supportato dal telefono" }
    return PcmAudio(name, outSr, ch, trimmed)
}

// ---------- Resample / canali ----------

/** Resample con sinc finestrato (Blackman), qualità buona per export. */
fun resampleChannel(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
    if (srcRate == dstRate || input.isEmpty()) return input.copyOf()
    val ratio = dstRate.toDouble() / srcRate
    val outLen = max(1, (input.size * ratio).roundToInt())
    val out = FloatArray(outLen)
    val cutoff = min(1.0, ratio)
    val half = 32
    for (i in 0 until outLen) {
        val center = i / ratio
        val start = max(0, (center - half / cutoff).toInt())
        val end = min(input.size - 1, (center + half / cutoff).toInt() + 1)
        var sum = 0.0; var wsum = 0.0
        for (j in start..end) {
            val x = (j - center) * cutoff
            if (abs(x) >= half) continue
            val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
            val t = x / half
            val win = 0.42 + 0.5 * cos(PI * t) + 0.08 * cos(2 * PI * t)
            val w = sinc * win
            sum += input[j] * w; wsum += w
        }
        out[i] = if (wsum != 0.0) (sum / wsum).toFloat() else 0f
    }
    return out
}

fun convertAudio(a: PcmAudio, dstRate: Int, dstChannels: Int): PcmAudio {
    val chans = (0 until a.channels).map { a.channelData(it) }
    val mixed: List<FloatArray> = when {
        dstChannels == a.channels -> chans
        dstChannels == 1 -> listOf(a.monoMix())
        else -> listOf(chans[0], chans[0].copyOf()) // mono -> stereo
    }
    val resampled = mixed.map { resampleChannel(it, a.sampleRate, dstRate) }
    val frames = resampled[0].size
    val out = FloatArray(frames * dstChannels)
    for (f in 0 until frames) for (c in 0 until dstChannels)
        out[f * dstChannels + c] = resampled[c][f]
    return PcmAudio(a.name, dstRate, dstChannels, out)
}

// ---------- Analisi ----------

