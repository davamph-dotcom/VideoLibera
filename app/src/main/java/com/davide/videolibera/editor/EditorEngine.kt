package com.davide.videolibera.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.FaceDetector
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import com.davide.videolibera.AppState
import com.davide.videolibera.media.AudioEncoderTrack
import com.davide.videolibera.media.MuxTrackWriter
import com.davide.videolibera.media.PcmAudio
import com.davide.videolibera.media.PendingSample
import com.davide.videolibera.media.convertAudio
import com.davide.videolibera.media.decodeAudio
import com.davide.videolibera.media.encoderCapability
import com.davide.videolibera.media.flushPending
import com.davide.videolibera.media.fmtSize
import com.davide.videolibera.media.mp4Faststart
import com.davide.videolibera.media.pcmToBytes16
import com.davide.videolibera.media.recommendedVideoKbps
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ---------- Miniature / fotogrammi ----------

fun clipThumbnail(ctx: Context, clip: EditorClip,
                  atMs: Long = clip.trimStartMs): Bitmap? {
    return runCatching {
        when (clip.kind) {
            ClipKind.PHOTO -> decodePhoto(ctx, Uri.parse(clip.uri), 480)
            ClipKind.VIDEO -> {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, Uri.parse(clip.uri))
                    frameAt(r, atMs, 480, 270)
                } finally { r.release() }
            }
            ClipKind.AUDIO -> null
        }
    }.getOrNull()
}

private fun frameAt(r: MediaMetadataRetriever, atMs: Long,
                    w: Int, h: Int): Bitmap? {
    val us = atMs * 1000
    val bmp = if (Build.VERSION.SDK_INT >= 27)
        r.getScaledFrameAtTime(us,
            MediaMetadataRetriever.OPTION_CLOSEST, w, h)
    else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
    return bmp
}

fun decodePhoto(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide)
        sample *= 2
    val opt = BitmapFactory.Options().apply { inSampleSize = sample }
    return ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opt)
    }
}

// ---------- Analisi salienza locale ----------

private fun luminanceGrid(bmp: Bitmap, n: Int = 24): FloatArray {
    val small = Bitmap.createScaledBitmap(bmp, n, n, true)
    val px = IntArray(n * n)
    small.getPixels(px, 0, n, 0, 0, n, n)
    if (small !== bmp) small.recycle()
    return FloatArray(px.size) { i ->
        val c = px[i]
        (0.299f * Color.red(c) + 0.587f * Color.green(c) +
            0.114f * Color.blue(c)) / 255f
    }
}

private fun faceCount(bmp: Bitmap): Int {
    return runCatching {
        val w = 320
        val h = max(2, (bmp.height * w / max(1, bmp.width)) and 1.inv())
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        val rgb565 = scaled.copy(Bitmap.Config.RGB_565, false)
        val faces = arrayOfNulls<FaceDetector.Face>(4)
        val n = FaceDetector(w, h, 4).findFaces(rgb565, faces)
        if (scaled !== bmp) scaled.recycle()
        rgb565.recycle()
        n
    }.getOrDefault(0)
}

/**
 * Analisi per segmenti di ~2 s: cambio scena, movimento, nitidezza
 * (varianza locale), volti API Android, energia/silenzio audio.
 * Limiti dichiarati: campiona 1 fotogramma/s a bassa risoluzione;
 * audio decodificato solo se il totale resta ragionevole.
 */
fun analyzeProject(ctx: Context, project: EditorProject,
                   request: MontageRequest,
                   onProgress: (Float, String) -> Unit,
                   cancelled: () -> Boolean): List<SegmentScore> {
    val out = mutableListOf<SegmentScore>()
    val totalSegments = project.clips.sumOf { clip ->
        if (clip.kind == ClipKind.PHOTO) 1
        else max(1, ((clip.trimEndMs - clip.trimStartMs + 1999) / 2000).toInt())
    }.coerceAtLeast(1)
    var doneSegments = 0
    fun report(label: String) = onProgress(
        (doneSegments.toFloat() / totalSegments).coerceIn(0f, 1f), label)
    project.clips.forEachIndexed { ci, clip ->
        if (cancelled()) throw InterruptedException("Annullato")
        report("Segnali: clip ${ci + 1}/${project.clips.size} · ${clip.name}")
        if (clip.kind == ClipKind.PHOTO) {
            out += SegmentScore(ci, clip.trimStartMs, clip.trimEndMs,
                0.55, listOf("foto"))
            doneSegments++
            report("Segnali: foto ${ci + 1}/${project.clips.size} analizzata")
            return@forEachIndexed
        }
        // Energia audio per secondo (se presente e non enorme).
        var rmsPerSec: FloatArray? = null
        report("Segnali: decodifico audio di ${clip.name} per energia/silenzi")
        if (clip.sourceDurationMs <= 20 * 60_000L) {
            rmsPerSec = runCatching {
                val pcm = decodeAudio(ctx, Uri.parse(clip.uri), clip.name)
                val secs = max(1, (pcm.durationSec).toInt())
                FloatArray(secs) { s ->
                    val from = s * pcm.sampleRate
                    val to = min(pcm.frames, from + pcm.sampleRate)
                    var acc = 0.0; var n = 0
                    var f = from
                    while (f < to) {
                        val v = pcm.data[f * pcm.channels]
                        acc += v * v; n++; f += 8
                    }
                    if (n == 0) 0f else sqrt(acc / n).toFloat()
                }
            }.getOrNull()
        }
        val retriever = if (clip.kind == ClipKind.VIDEO)
            MediaMetadataRetriever() else null
        try {
            retriever?.setDataSource(ctx, Uri.parse(clip.uri))
            var prevGrid: FloatArray? = null
            var secStart = clip.trimStartMs
            while (secStart < clip.trimEndMs) {
                if (cancelled()) throw InterruptedException("Annullato")
                val secEnd = min(clip.trimEndMs, secStart + 2000)
                var motion = 0.0; var scene = 0.0; var sharp = 0.0
                var faces = 0
                if (retriever != null) {
                    val bmp = frameAt(retriever,
                        (secStart + secEnd) / 2, 320, 180)
                    if (bmp != null) {
                        val grid = luminanceGrid(bmp)
                        val mean = grid.average()
                        sharp = grid.map { (it - mean) * (it - mean) }
                            .average()
                        prevGrid?.let { prev ->
                            var diff = 0.0
                            for (i in grid.indices)
                                diff += abs(grid[i] - prev[i])
                            diff /= grid.size
                            motion = diff
                            if (diff > 0.16) scene = 1.0
                        }
                        prevGrid = grid
                        faces = faceCount(bmp)
                        bmp.recycle()
                    }
                }
                val secIdx = (secStart / 1000).toInt()
                val rms = rmsPerSec?.getOrNull(secIdx) ?: -1f
                val silent = rms in 0f..0.012f
                val reasons = mutableListOf<String>()
                var score = 0.25
                if (scene > 0) { score += 0.22; reasons += "cambio scena" }
                val motionScore = (motion * 4).coerceIn(0.0, 0.30)
                score += if (request.calm) 0.30 - motionScore
                    else motionScore * if (request.motion) 1.6 else 1.0
                if (motion > 0.045) reasons += "movimento"
                if (request.calm && motion <= 0.02)
                    reasons += "scena tranquilla"
                score += (sharp * 2.2).coerceIn(0.0, 0.18)
                if (sharp > 0.035) reasons += "immagine nitida"
                if (faces > 0) {
                    score += if (request.faces) 0.34 else 0.18
                    reasons += if (faces == 1) "volto" else "$faces volti"
                }
                if (rms > 0.08f) { score += 0.16; reasons += "audio presente" }
                else if (rms > 0.03f) score += 0.07
                if (silent) { score -= 0.30; reasons += "silenzio" }
                out += SegmentScore(ci, secStart, secEnd,
                    score.coerceIn(0.0, 1.5),
                    reasons.ifEmpty { listOf("segmento regolare") },
                    silent)
                doneSegments++
                report("Segnali: segmento $doneSegments/$totalSegments · " +
                    "${clip.name} ${secStart / 1000}-${secEnd / 1000} s")
                secStart = secEnd
            }
        } finally { retriever?.release() }
    }
    onProgress(1f, "Analisi completata: ${out.size} segmenti")
    AppState.addLog("Montaggio automatico: ${out.size} segmenti analizzati " +
        "(scene/movimento/nitidezza/volti/energia, locale)")
    return out
}

// ---------- Export timeline ----------

data class EditorExportOptions(
    val width: Int, val height: Int, val fps: Int,
    val videoKbps: Int, val audioKbps: Int = 192,
)

fun editorExportSize(aspect: EditorAspect, quality: String): Pair<Int, Int> {
    val longSide = when (quality) {
        "720p" -> 1280; "1440p" -> 2560; "2160p" -> 3840; else -> 1920
    }
    return when (aspect) {
        EditorAspect.ORIZZONTALE -> longSide to longSide * 9 / 16
        EditorAspect.VERTICALE -> longSide * 9 / 16 to longSide
        EditorAspect.QUADRATO -> longSide * 9 / 16 to longSide * 9 / 16
    }
}

/** Mix audio timeline 44.1 kHz stereo; velocità con ricampionamento
 *  (l'altezza cambia, dichiarato in UI). */
private fun mixTimelineAudio(ctx: Context, project: EditorProject,
                             cancelled: () -> Boolean): PcmAudio {
    val sr = 44100
    val totalFrames = (project.durationMs * sr / 1000).toInt()
        .coerceAtLeast(sr / 10)
    require(totalFrames <= sr * 60 * 20) {
        "Timeline oltre 20 minuti: export editor non supportato in questa versione" }
    val data = FloatArray(totalFrames * 2)
    var cursorMs = 0L
    for (clip in project.clips) {
        if (cancelled()) throw InterruptedException("Annullato")
        val startFrame = (cursorMs * sr / 1000).toInt()
        cursorMs += clip.durationMs
        if (clip.kind == ClipKind.PHOTO || clip.volume <= 0f) continue
        val pcm = runCatching {
            convertAudio(decodeAudio(ctx, Uri.parse(clip.uri), clip.name),
                sr, 2)
        }.getOrNull() ?: continue
        val srcStart = (clip.trimStartMs * sr / 1000).toInt()
        val outFrames = (clip.durationMs * sr / 1000).toInt()
        for (f in 0 until outFrames) {
            val srcF = srcStart + (f * clip.speed).toInt()
            if (srcF >= pcm.frames) break
            val dst = startFrame + f
            if (dst >= totalFrames) break
            data[dst * 2] += pcm.data[srcF * 2] * clip.volume
            data[dst * 2 + 1] += pcm.data[srcF * 2 + 1] * clip.volume
        }
    }
    var peak = 0f
    for (v in data) peak = max(peak, abs(v))
    if (peak > 0.99f) {
        val k = 0.99f / peak
        for (i in data.indices) data[i] *= k
        AppState.addLog("Export editor: audio normalizzato a -0,1 dB " +
            "(picco %.2f)".format(peak))
    }
    return PcmAudio("editor", sr, 2, data)
}

private fun drawEditorFrame(canvas: Canvas, w: Int, h: Int,
                            bmp: Bitmap?, clip: EditorClip,
                            subtitles: Boolean) {
    canvas.drawColor(Color.BLACK)
    if (bmp != null) {
        // Riempi il formato ritagliando il lato in eccesso (crop centro).
        val scale = max(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val dw = bmp.width * scale; val dh = bmp.height * scale
        val dst = RectF((w - dw) / 2, (h - dh) / 2,
            (w + dw) / 2, (h + dh) / 2)
        canvas.drawBitmap(bmp, null, dst,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    } else {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(38, 44, 64)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER
        p.textSize = h * 0.055f; p.isFakeBoldText = true
        canvas.drawText(clip.name.take(48), w / 2f, h / 2f, p)
    }
    if (clip.text.isNotBlank()) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = h * if (subtitles) 0.045f else 0.06f
            isFakeBoldText = true
        }
        val y = if (subtitles) h * 0.92f else h * 0.12f
        val tw = p.measureText(clip.text)
        p.color = Color.argb(165, 0, 0, 0)
        canvas.drawRoundRect(RectF(w / 2f - tw / 2 - 24, y - p.textSize * 1.25f,
            w / 2f + tw / 2 + 24, y + p.textSize * 0.45f), 18f, 18f, p)
        p.color = Color.WHITE
        canvas.drawText(clip.text, w / 2f, y, p)
    }
}

/**
 * Export MP4 H.264/AAC della timeline. Fotogrammi estratti clip per clip
 * (OPTION_CLOSEST): preciso al fotogramma disponibile, più lento di una
 * pipeline decoder continua su video lunghi — dichiarato in UI/log.
 * PTS video sintetici esatti (lezione export karaoke 59 minuti).
 */
fun exportEditor(ctx: Context, project: EditorProject,
                 opt: EditorExportOptions,
                 onProgress: (Float) -> Unit,
                 cancelled: () -> Boolean): File {
    require(project.clips.isNotEmpty()) { "Timeline vuota" }
    val cap = encoderCapability(MediaFormat.MIMETYPE_VIDEO_AVC,
        opt.width, opt.height, opt.fps)
    AppState.addLog("Export editor: ${project.clips.size} clip, " +
        "${project.durationMs}ms, ${opt.width}x${opt.height}@${opt.fps} " +
        "${opt.videoKbps}kbps, encoder ${cap.describe()}")
    require(cap.name != null && cap.supports) {
        "Encoder H.264 non supporta ${opt.width}×${opt.height}@${opt.fps}: " +
        "abbassa qualità o fps" }
    val audio = mixTimelineAudio(ctx, project, cancelled)
    val out = File(ctx.cacheDir, "editor_${System.nanoTime()}.mp4")
    val vFormat = MediaFormat.createVideoFormat(
        MediaFormat.MIMETYPE_VIDEO_AVC, opt.width, opt.height)
    vFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    vFormat.setInteger(MediaFormat.KEY_BIT_RATE, opt.videoKbps * 1000)
    vFormat.setInteger(MediaFormat.KEY_FRAME_RATE, opt.fps)
    vFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    if (Build.VERSION.SDK_INT >= 29)
        vFormat.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
    vFormat.setInteger(MediaFormat.KEY_PROFILE,
        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
    vFormat.setInteger(MediaFormat.KEY_LEVEL, when {
        opt.width.toLong() * opt.height * opt.fps > 3840L * 2160 * 30 ->
            MediaCodecInfo.CodecProfileLevel.AVCLevel52
        opt.width.toLong() * opt.height > 1920L * 1080 ->
            MediaCodecInfo.CodecProfileLevel.AVCLevel51
        else -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
    })
    val vEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    vEnc.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val surface = vEnc.createInputSurface()
    vEnc.start()
    val aEnc = AudioEncoderTrack(MediaFormat.MIMETYPE_AUDIO_AAC,
        audio.sampleRate, audio.channels, opt.audioKbps * 1000)
    val muxer = MediaMuxer(out.absolutePath,
        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxStarted = false
    val vWriter = MuxTrackWriter("video-editor", syntheticFps = opt.fps)
    var vEncFormat: MediaFormat? = null
    val vPending = ArrayList<PendingSample>()
    val info = MediaCodec.BufferInfo()
    fun tryStart() {
        if (muxStarted || vEncFormat == null || aEnc.format == null) return
        vWriter.attach(muxer, vEncFormat!!)
        aEnc.attachMuxer(muxer)
        muxer.start(); muxStarted = true
        vWriter.writePending(muxer, vPending)
        flushPending(muxer, aEnc)
    }
    fun drainVideo() {
        while (true) {
            val idx = vEnc.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    vEncFormat = vEnc.outputFormat; tryStart()
                }
                idx >= 0 -> {
                    if (info.size > 0 && info.flags and
                        MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = vEnc.getOutputBuffer(idx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        if (muxStarted) vWriter.write(muxer, buf, info)
                        else {
                            val arr = ByteArray(info.size); buf.get(arr)
                            vPending.add(PendingSample(0, arr,
                                info.presentationTimeUs, info.flags))
                        }
                    }
                    vEnc.releaseOutputBuffer(idx, false)
                }
                else -> return
            }
        }
    }
    // Sorgenti fotogrammi per clip.
    val retrievers = HashMap<String, MediaMetadataRetriever>()
    val photos = HashMap<String, Bitmap?>()
    fun frameFor(clip: EditorClip, localMs: Long): Bitmap? {
        return when (clip.kind) {
            ClipKind.PHOTO -> photos.getOrPut(clip.id) {
                decodePhoto(ctx, Uri.parse(clip.uri), 1280)
            }
            ClipKind.VIDEO -> {
                val r = retrievers.getOrPut(clip.id) {
                    MediaMetadataRetriever().apply {
                        setDataSource(ctx, Uri.parse(clip.uri))
                    }
                }
                frameAt(r, clip.sourceTimeAt(localMs),
                    min(1280, opt.width), min(720, opt.height))
            }
            ClipKind.AUDIO -> null
        }
    }
    try {
        val pcm = pcmToBytes16(audio)
        val bpf = audio.channels * 2
        var audioFrame = 0
        val totalFrames = max(1,
            (project.durationMs * opt.fps / 1000).toInt())
        var lastBitmap: Bitmap? = null
        var lastKey = ""
        for (f in 0 until totalFrames) {
            if (cancelled()) throw InterruptedException("Annullato")
            val tMs = f * 1000L / opt.fps
            val (ci, localMs) = project.clipAt(tMs)
                ?: throw IllegalStateException("Timeline vuota")
            val clip = project.clips[ci]
            // Cache breve: stesso fotogramma per fps alti su foto/testo.
            val key = "${clip.id}:${clip.sourceTimeAt(localMs) / 40}"
            if (key != lastKey) {
                val bmp = frameFor(clip, localMs)
                if (bmp != null) {
                    if (lastBitmap != null && lastBitmap !== bmp &&
                        clip.kind == ClipKind.VIDEO) lastBitmap?.recycle()
                    lastBitmap = bmp
                } else if (clip.kind == ClipKind.AUDIO) lastBitmap = null
                lastKey = key
            }
            val canvas = surface.lockCanvas(null)
            try {
                drawEditorFrame(canvas, opt.width, opt.height,
                    lastBitmap, clip, project.subtitles)
            } finally { surface.unlockCanvasAndPost(canvas) }
            val target = min(audio.frames,
                ((tMs + 1000 / opt.fps) * audio.sampleRate / 1000).toInt())
            while (audioFrame < target) {
                val n = min(audio.sampleRate / 2, target - audioFrame)
                aEnc.feed(pcm, audioFrame * bpf, n * bpf,
                    audioFrame * 1_000_000L / audio.sampleRate)
                audioFrame += n
            }
            drainVideo()
            if (f % 10 == 0) onProgress(f.toFloat() / totalFrames)
        }
        while (audioFrame < audio.frames) {
            val n = min(audio.sampleRate / 2, audio.frames - audioFrame)
            aEnc.feed(pcm, audioFrame * bpf, n * bpf,
                audioFrame * 1_000_000L / audio.sampleRate)
            audioFrame += n
        }
        aEnc.finish()
        vEnc.signalEndOfInputStream()
        var guard = 0; var vDone = false
        while (!vDone && guard++ < 2000) {
            val idx = vEnc.dequeueOutputBuffer(info, 10_000)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    vEncFormat = vEnc.outputFormat; tryStart()
                }
                idx >= 0 -> {
                    if (info.size > 0 && info.flags and
                        MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = vEnc.getOutputBuffer(idx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        if (muxStarted) vWriter.write(muxer, buf, info)
                        else {
                            val arr = ByteArray(info.size); buf.get(arr)
                            vPending.add(PendingSample(0, arr,
                                info.presentationTimeUs, info.flags))
                        }
                    }
                    vEnc.releaseOutputBuffer(idx, false)
                    if (info.flags and
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        vDone = true
                }
            }
        }
        tryStart()
        if (!muxStarted) throw IllegalStateException(
            "Encoder senza formato di uscita: export non supportato")
        flushPending(muxer, aEnc); aEnc.drain(muxer)
        AppState.addLog("Muxer editor fine: " + vWriter.summary() +
            " · " + aEnc.writer.summary())
        onProgress(1f)
    } finally {
        retrievers.values.forEach { runCatching { it.release() } }
        photos.values.forEach { it?.recycle() }
        aEnc.release()
        runCatching { vEnc.stop() }; runCatching { vEnc.release() }
        runCatching { muxer.stop() }; runCatching { muxer.release() }
        surface.release()
    }
    AppState.addLog("Faststart MP4 editor: " +
        if (mp4Faststart(out)) "ok" else "non applicato, file valido")
    AppState.addLog("Editor esportato: ${opt.width}×${opt.height} " +
        "${opt.fps}fps ${fmtSize(out.length())}")
    return out
}

fun defaultEditorKbps(w: Int, h: Int, fps: Int): Int =
    recommendedVideoKbps(w, h, fps, false)
