package com.davide.videolibera.media

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.davide.videolibera.AppState
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Fluidifica 30 -> 60 fps con interpolazione di movimento classica
 * (block matching + warp YUV, vedi MotionCore). Niente AI dichiarata,
 * niente frame duplicati spacciati per interpolazione: gli intermedi
 * sono sintetizzati dal moto stimato; sui tagli scena si ripete il
 * fotogramma precedente invece di fare morph tra scene.
 *
 * Pipeline: MediaCodec decode in Image YUV420 -> moto su luminanza
 * ridotta -> warp parallelo a piena risoluzione direttamente nei
 * piani dell'Image dell'encoder -> MediaMuxer. Audio PCM ricodificato
 * AAC con la stessa durata/sincronia del convertitore normale.
 * Solo SDR 8 bit, rotazione 0: HDR 10 bit dichiarato non supportato
 * qui (la conversione normale resta la strada), mai degradato in
 * silenzio.
 */

private class YuvFrame(
    val w: Int, val h: Int,
    val y: ByteArray, val u: ByteArray, val v: ByteArray,
    val ptsUs: Long,
) {
    val cw get() = (w + 1) / 2
    val ch get() = (h + 1) / 2
}

private fun copyPlane(image: Image, plane: Int, w: Int, h: Int): ByteArray {
    val p = image.planes[plane]
    val buf = p.buffer.duplicate()
    val out = ByteArray(w * h)
    for (yy in 0 until h) {
        var pos = yy * p.rowStride
        val row = yy * w
        for (xx in 0 until w) {
            out[row + xx] = buf.get(pos)
            pos += p.pixelStride
        }
    }
    return out
}

fun interpolateVideo(ctx: Context, info: MediaInfo, opt: VideoOptions,
                     onProgress: (Float) -> Unit,
                     cancelled: () -> Boolean): File {
    require(!opt.webm) { "Fluidifica disponibile in MP4 H.264/HEVC" }
    require(info.rotation % 360 == 0 && opt.rotationDeg % 360 == 0) {
        "Fluidifica: video ruotato non supportato in questa versione, " +
            "usa la conversione normale"
    }
    require(info.fps in 18f..32f) {
        "Fluidifica pensata per sorgenti 24-30 fps (questa: " +
            "${info.fps} fps)"
    }
    val quality = opt.interpolateQuality
    val outFps = 60
    val vMime = if (opt.hevc) MediaFormat.MIMETYPE_VIDEO_HEVC
        else MediaFormat.MIMETYPE_VIDEO_AVC
    val encCap = encoderCapability(vMime, opt.outW, opt.outH, outFps)
    AppState.addLog("Fluidifica ${info.name}: ${info.summary()} -> " +
        "${opt.outW}x${opt.outH}@$outFps ${friendlyCodec(vMime)} " +
        "${opt.videoBitrateKbps}kbps qualità=${quality.label} " +
        "(optical flow classico a blocchi, non AI)")
    AppState.addLog("Encoder video: ${encCap.describe()}")
    require(encCap.name != null && encCap.supports) {
        "Encoder ${friendlyCodec(vMime)} non supporta " +
            "${opt.outW}×${opt.outH}@$outFps su questo telefono: " +
            "abbassa la risoluzione di uscita"
    }
    val out = File(ctx.cacheDir, "fluid_${System.nanoTime()}.mp4")
    val executor = newMotionExecutor(6)
    val startedMs = System.currentTimeMillis()
    var pairs = 0; var intermediates = 0; var cuts = 0
    var motionMs = 0L; var warpMs = 0L
    try {
        var audio: PcmAudio? = null
        if (opt.includeAudio && info.hasAudio) {
            val full = decodeAudio(ctx, info.uri, info.name)
            audio = trimPcm(full, opt.trimStartMs, opt.trimEndMs)
        }
        val extractor = MediaExtractor()
        extractor.setDataSource(ctx, info.uri, null)
        var vTrack = -1; var vFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("video/")) { vTrack = i; vFormat = f; break }
        }
        require(vTrack >= 0 && vFormat != null) { "Nessuna traccia video" }
        val transfer = if (vFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER))
            vFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
        require(transfer != 6 && transfer != 7) {
            "Fluidifica: sorgente HDR (PQ/HLG) non supportata, " +
                "per non degradarla a SDR in silenzio usa la " +
                "conversione normale"
        }
        extractor.selectTrack(vTrack)
        if (opt.trimStartMs > 0)
            extractor.seekTo(opt.trimStartMs * 1000,
                MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val encFormat = MediaFormat.createVideoFormat(
            vMime, opt.outW, opt.outH)
        encFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        encFormat.setInteger(MediaFormat.KEY_BIT_RATE,
            opt.videoBitrateKbps * 1000)
        encFormat.setInteger(MediaFormat.KEY_FRAME_RATE, outFps)
        encFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        if (Build.VERSION.SDK_INT >= 29)
            encFormat.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        // Colore sorgente preservato (BT.709 SDR Sony incluso).
        for (k in listOf(MediaFormat.KEY_COLOR_STANDARD,
            MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER)) {
            if (vFormat.containsKey(k))
                runCatching { encFormat.setInteger(k, vFormat.getInteger(k)) }
        }
        if (vMime == MediaFormat.MIMETYPE_VIDEO_AVC) {
            encFormat.setInteger(MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            encFormat.setInteger(MediaFormat.KEY_LEVEL,
                if (opt.outW.toLong() * opt.outH * outFps >
                    3840L * 2160 * 30)
                    MediaCodecInfo.CodecProfileLevel.AVCLevel52
                else MediaCodecInfo.CodecProfileLevel.AVCLevel51)
        } else {
            encFormat.setInteger(MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
        }
        val vEnc = MediaCodec.createEncoderByType(vMime)
        vEnc.configure(encFormat, null, null,
            MediaCodec.CONFIGURE_FLAG_ENCODE)
        vEnc.start()

        val decFormat = MediaFormat(vFormat)
        decFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val vDec = MediaCodec.createDecoderByType(
            vFormat.getString(MediaFormat.KEY_MIME)!!)
        vDec.configure(decFormat, null, null, 0)
        vDec.start()

        val aEnc = if (audio != null) AudioEncoderTrack(
            MediaFormat.MIMETYPE_AUDIO_AAC, audio.sampleRate,
            audio.channels, opt.audioBitrateKbps * 1000) else null
        val muxer = MediaMuxer(out.absolutePath,
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxStarted = false
        val vWriter = MuxTrackWriter("video-fluidifica")
        var vEncFormat: MediaFormat? = null
        val vPending = ArrayList<PendingSample>()
        val bufInfo = MediaCodec.BufferInfo()

        fun tryStartMuxer() {
            if (muxStarted || vEncFormat == null) return
            if (aEnc != null && aEnc.format == null) return
            vWriter.attach(muxer, vEncFormat!!)
            if (aEnc != null) aEnc.attachMuxer(muxer)
            muxer.start(); muxStarted = true
            vWriter.writePending(muxer, vPending)
            if (aEnc != null) flushPending(muxer, aEnc)
        }
        fun drainEncoder() {
            while (true) {
                val idx = vEnc.dequeueOutputBuffer(bufInfo, 0)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        vEncFormat = vEnc.outputFormat; tryStartMuxer()
                    }
                    idx >= 0 -> {
                        if (bufInfo.size > 0 && bufInfo.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buf = vEnc.getOutputBuffer(idx)!!
                            buf.position(bufInfo.offset)
                            buf.limit(bufInfo.offset + bufInfo.size)
                            if (muxStarted) vWriter.write(muxer, buf, bufInfo)
                            else {
                                val arr = ByteArray(bufInfo.size)
                                buf.get(arr)
                                vPending.add(PendingSample(0, arr,
                                    bufInfo.presentationTimeUs, bufInfo.flags))
                            }
                        }
                        vEnc.releaseOutputBuffer(idx, false)
                    }
                    else -> return
                }
            }
        }
        val audioPcm = audio?.let { pcmToBytes16(it) }
        var audioFrame = 0
        fun feedAudio(upToSec: Double) {
            if (audio == null || aEnc == null || audioPcm == null) return
            val target = min(audio.frames,
                (upToSec * audio.sampleRate).toInt())
            val bpf = audio.channels * 2
            while (audioFrame < target) {
                val n = min(audio.sampleRate / 2, target - audioFrame)
                aEnc.feed(audioPcm, audioFrame * bpf, n * bpf,
                    audioFrame * 1_000_000L / audio.sampleRate)
                audioFrame += n
            }
            if (muxStarted) aEnc.drain(muxer)
            else { aEnc.drain(null); tryStartMuxer() }
        }

        /** Codifica un fotogramma (originale alpha=0 o intermedio). */
        fun encodeFrame(prev: YuvFrame, curr: YuvFrame,
                        flow: FlowField?, alpha: Float, ptsUs: Long) {
            var idx = -1
            var guard = 0
            while (idx < 0) {
                if (cancelled()) throw InterruptedException("Annullato")
                idx = vEnc.dequeueInputBuffer(10_000)
                drainEncoder()
                if (++guard > 3000) throw IllegalStateException(
                    "Encoder video bloccato in fluidifica")
            }
            val image = vEnc.getInputImage(idx)
                ?: throw IllegalStateException(
                    "Encoder senza Image di ingresso YUV flessibile")
            val t0 = System.currentTimeMillis()
            val planes = image.planes
            warpBlendPlane(prev.y, curr.y, prev.w, prev.h,
                planes[0].buffer, opt.outW, opt.outH,
                planes[0].rowStride, planes[0].pixelStride,
                flow, alpha, 1f, executor)
            val cw = (opt.outW + 1) / 2; val ch = (opt.outH + 1) / 2
            warpBlendPlane(prev.u, curr.u, prev.cw, prev.ch,
                planes[1].buffer, cw, ch,
                planes[1].rowStride, planes[1].pixelStride,
                flow, alpha, 0.5f, executor)
            warpBlendPlane(prev.v, curr.v, prev.cw, prev.ch,
                planes[2].buffer, cw, ch,
                planes[2].rowStride, planes[2].pixelStride,
                flow, alpha, 0.5f, executor)
            warpMs += System.currentTimeMillis() - t0
            vEnc.queueInputBuffer(idx, 0, 0, max(0L, ptsUs), 0)
            drainEncoder()
        }

        val totalUs = max(1L, (min(
            if (opt.trimEndMs > 0) opt.trimEndMs else info.durationMs,
            info.durationMs) - opt.trimStartMs) * 1000)
        val grayW = if (quality == InterpolateQuality.QUALITY) 640 else 384
        var prev: YuvFrame? = null
        var prevGray: GrayImage? = null
        var inputDone = false; var outputDone = false
        var guard = 0L
        var lastLogMs = System.currentTimeMillis()
        try {
            while (!outputDone && guard++ < 4_000_000) {
                if (cancelled()) throw InterruptedException("Annullato")
                if (!inputDone) {
                    val idx = vDec.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = vDec.getInputBuffer(idx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val pts = extractor.sampleTime
                        if (size < 0 || (opt.trimEndMs > 0 &&
                                pts > opt.trimEndMs * 1000)) {
                            vDec.queueInputBuffer(idx, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            vDec.queueInputBuffer(idx, 0, size, pts, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = vDec.dequeueOutputBuffer(bufInfo, 10_000)
                if (outIdx >= 0) {
                    val eos = bufInfo.flags and
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (bufInfo.size > 0) {
                        val ptsUs = bufInfo.presentationTimeUs -
                            opt.trimStartMs * 1000
                        val image = vDec.getOutputImage(outIdx)
                        if (image != null && ptsUs >= -50_000) {
                            val w = image.width; val h = image.height
                            val frame = YuvFrame(w, h,
                                copyPlane(image, 0, w, h),
                                copyPlane(image, 1, (w + 1) / 2, (h + 1) / 2),
                                copyPlane(image, 2, (w + 1) / 2, (h + 1) / 2),
                                max(0L, ptsUs))
                            val p = prev
                            if (p == null) {
                                prev = frame
                                prevGray = downscaleGray(
                                    frame.y, frame.w, frame.h, grayW)
                            } else if (frame.ptsUs > p.ptsUs) {
                                // Originale precedente, poi intermedi.
                                encodeFrame(p, p, null, 0f, p.ptsUs)
                                feedAudio(p.ptsUs / 1e6)
                                val mids = intermediateTimestamps(
                                    p.ptsUs, frame.ptsUs, outFps)
                                if (mids.isNotEmpty()) {
                                    val gray = downscaleGray(frame.y,
                                        frame.w, frame.h, grayW)
                                    val t0 = System.currentTimeMillis()
                                    val flow = estimateFlow(
                                        prevGray!!, gray, quality, executor)
                                    motionMs +=
                                        System.currentTimeMillis() - t0
                                    if (flow.sceneCut) cuts++
                                    for ((t, alpha) in mids) {
                                        encodeFrame(p, frame, flow, alpha, t)
                                        intermediates++
                                    }
                                    prevGray = gray
                                } else {
                                    prevGray = downscaleGray(frame.y,
                                        frame.w, frame.h, grayW)
                                }
                                pairs++
                                prev = frame
                                onProgress((frame.ptsUs.toFloat() / totalUs)
                                    .coerceIn(0f, 1f))
                                val now = System.currentTimeMillis()
                                if (now - lastLogMs > 10_000) {
                                    lastLogMs = now
                                    val elapsed =
                                        (now - startedMs) / 1000.0
                                    AppState.addLog("Fluidifica: $pairs " +
                                        "coppie, $intermediates intermedi, " +
                                        "$cuts tagli scena, " +
                                        "%.1f coppie/s, moto %dms/coppia, warp %dms/frame"
                                            .format(pairs / max(0.1, elapsed),
                                                motionMs / max(1, pairs),
                                                warpMs / max(1,
                                                    pairs + intermediates)))
                                }
                            }
                        }
                    }
                    vDec.releaseOutputBuffer(outIdx, false)
                    if (eos) outputDone = true
                }
                drainEncoder()
            }
            prev?.let { encodeFrame(it, it, null, 0f, it.ptsUs) }
            vEnc.signalEndOfInputStream()
            var vDone = false; var guard2 = 0
            while (!vDone && guard2++ < 2000) {
                val idx = vEnc.dequeueOutputBuffer(bufInfo, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        vEncFormat = vEnc.outputFormat; tryStartMuxer()
                    }
                    idx >= 0 -> {
                        if (bufInfo.size > 0 && bufInfo.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buf = vEnc.getOutputBuffer(idx)!!
                            buf.position(bufInfo.offset)
                            buf.limit(bufInfo.offset + bufInfo.size)
                            if (muxStarted) vWriter.write(muxer, buf, bufInfo)
                            else {
                                val arr = ByteArray(bufInfo.size)
                                buf.get(arr)
                                vPending.add(PendingSample(0, arr,
                                    bufInfo.presentationTimeUs, bufInfo.flags))
                            }
                        }
                        vEnc.releaseOutputBuffer(idx, false)
                        if (bufInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                            vDone = true
                    }
                }
            }
            feedAudio(Double.MAX_VALUE / 2)
            aEnc?.finish()
            tryStartMuxer()
            if (!muxStarted) throw IllegalStateException(
                "Encoder video senza formato di uscita in fluidifica")
            if (aEnc != null) { flushPending(muxer, aEnc); aEnc.drain(muxer) }
            AppState.addLog("Muxer fluidifica: " + vWriter.summary() +
                (aEnc?.let { " · " + it.writer.summary() } ?: ""))
        } finally {
            runCatching { vDec.stop() }; runCatching { vDec.release() }
            runCatching { vEnc.stop() }; runCatching { vEnc.release() }
            aEnc?.release()
            runCatching { muxer.stop() }; runCatching { muxer.release() }
            extractor.release()
        }
        val fs = mp4Faststart(out)
        val elapsedSec = (System.currentTimeMillis() - startedMs) / 1000.0
        AppState.addLog("Fluidifica completata: ${opt.outW}x${opt.outH}" +
            "@$outFps, $pairs coppie sorgente, $intermediates fotogrammi " +
            "intermedi sintetizzati, $cuts tagli scena senza morph, " +
            "tempo %.1fs (%.2f coppie/s, moto %dms/coppia, warp %dms/frame), "
                .format(elapsedSec, pairs / max(0.1, elapsedSec),
                    motionMs / max(1, pairs),
                    warpMs / max(1, pairs + intermediates)) +
            "faststart=${if (fs) "ok" else "non applicato"} -> " +
            "${out.name} (${fmtSize(out.length())})")
        onProgress(1f)
        return out
    } catch (e: Exception) {
        runCatching { out.delete() }
        throw e
    } finally {
        executor.shutdownNow()
    }
}
