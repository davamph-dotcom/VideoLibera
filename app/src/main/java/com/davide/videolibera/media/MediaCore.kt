package com.davide.videolibera.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Surface
import com.davide.videolibera.AppState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------- Metadati sorgente ----------

data class MediaInfo(
    val uri: Uri, val name: String, val mime: String,
    val durationMs: Long, val sizeBytes: Long,
    val width: Int, val height: Int, val rotation: Int, val fps: Float,
    val videoCodec: String?, val audioCodec: String?,
    val sampleRate: Int, val channels: Int, val bitrate: Int,
    val videoMime: String? = null, val audioMime: String? = null,
) {
    val hasVideo get() = videoCodec != null
    val hasAudio get() = audioCodec != null
    val displayW get() = if (rotation % 180 == 90) height else width
    val displayH get() = if (rotation % 180 == 90) width else height
    fun summary(): String {
        val parts = mutableListOf<String>()
        if (hasVideo) parts += "${displayW}×${displayH}" +
            (if (fps > 0) " · ${fps.roundToInt()} fps" else "") + " · $videoCodec"
        if (hasAudio) parts += "$audioCodec · $sampleRate Hz · " +
            if (channels == 1) "mono" else "stereo"
        parts += fmtDur(durationMs)
        if (sizeBytes > 0) parts += fmtSize(sizeBytes)
        if (bitrate > 0) parts += "${bitrate / 1000} kbps"
        return parts.joinToString(" · ")
    }
}

fun fmtDur(ms: Long): String {
    val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60)
}
fun fmtSize(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.1f MB".format(b / 1e6)
    b >= 1000 -> "%.0f KB".format(b / 1e3)
    else -> "$b B"
}

fun displayName(ctx: Context, uri: Uri): String {
    var name: String? = null
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
            null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) }
    }
    return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
}

fun probe(ctx: Context, uri: Uri): MediaInfo {
    val name = displayName(ctx, uri)
    val mime = ctx.contentResolver.getType(uri) ?: ""
    var size = 0L
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE),
            null, null, null)?.use { c -> if (c.moveToFirst()) size = c.getLong(0) }
    }
    val ex = MediaExtractor()
    try {
        ex.setDataSource(ctx, uri, null)
        var w = 0; var h = 0; var fps = 0f; var vc: String? = null
        var ac: String? = null; var sr = 0; var ch = 0; var dur = 0L; var br = 0
        var vm: String? = null; var am: String? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (f.containsKey(MediaFormat.KEY_DURATION))
                dur = max(dur, f.getLong(MediaFormat.KEY_DURATION) / 1000)
            if (f.containsKey(MediaFormat.KEY_BIT_RATE))
                br += f.getInteger(MediaFormat.KEY_BIT_RATE)
            when {
                m.startsWith("video/") && vc == null -> {
                    vm = m; vc = friendlyCodec(m)
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) w = f.getInteger(MediaFormat.KEY_WIDTH)
                    if (f.containsKey(MediaFormat.KEY_HEIGHT)) h = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE))
                        fps = runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                            .getOrElse { runCatching { f.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(0f) }
                }
                m.startsWith("audio/") && ac == null -> {
                    am = m; ac = friendlyCodec(m)
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        }
        var rot = 0
        runCatching {
            val r = MediaMetadataRetriever()
            r.setDataSource(ctx, uri)
            rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (dur == 0L) dur = r.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            r.release()
        }
        return MediaInfo(uri, name, mime, dur, size, w, h, rot, fps, vc, ac, sr, ch, br, vm, am)
    } finally { ex.release() }
}

// ---------- Codec reali del dispositivo (decoder ed encoder) ----------

/** Nome leggibile dal MIME: VP8/VP9/Opus/Vorbis dei WebM/MKV YouTube. */
fun friendlyCodec(mime: String): String = when (mime.lowercase()) {
    MediaFormat.MIMETYPE_VIDEO_VP8 -> "VP8"
    MediaFormat.MIMETYPE_VIDEO_VP9 -> "VP9"
    MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
    MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
    MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
    MediaFormat.MIMETYPE_AUDIO_OPUS -> "Opus"
    MediaFormat.MIMETYPE_AUDIO_VORBIS -> "Vorbis"
    MediaFormat.MIMETYPE_AUDIO_AAC -> "AAC"
    MediaFormat.MIMETYPE_AUDIO_MPEG -> "MP3"
    MediaFormat.MIMETYPE_AUDIO_FLAC -> "FLAC"
    else -> mime.substringAfter('/')
}

/**
 * Capacità reale di un codec di sistema, letta da MediaCodecList:
 * nome, hardware/software, risoluzione/fps massimi, profili.
 * supports=false significa combinazione da disabilitare/spiegare,
 * mai tentata alla cieca.
 */
data class CodecCapability(
    val mime: String, val name: String?, val hardware: Boolean,
    val maxW: Int, val maxH: Int, val maxFps: Int,
    val profiles: String, val supports: Boolean,
) {
    fun describe(): String {
        if (name == null) return "${friendlyCodec(mime)}: assente su questo telefono"
        val kind = if (hardware) "hardware" else "software"
        val res = if (maxW > 0) " max ${maxW}×${maxH}" +
            (if (maxFps > 0) "@$maxFps" else "") else ""
        val prof = if (profiles.isNotBlank()) " · $profiles" else ""
        return "${friendlyCodec(mime)} $name ($kind)$res$prof"
    }

    /** Riga inequivocabile per la UI: SÌ/NO prima dei dettagli tecnici. */
    fun describeYesNo(): String =
        if (name == null) "${friendlyCodec(mime)}: NO — assente su questo telefono"
        else "${friendlyCodec(mime)}: SÌ — ${describe().substringAfter(' ')}"
}

fun codecCapability(mime: String, encoder: Boolean,
                    w: Int = 0, h: Int = 0, fps: Int = 0): CodecCapability {
    val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder == encoder &&
            it.supportedTypes.any { t -> t.equals(mime, true) } }
    if (candidates.isEmpty())
        return CodecCapability(mime, null, false, 0, 0, 0, "", false)
    fun hw(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !info.name.startsWith("OMX.google") &&
            !info.name.startsWith("c2.android")
    fun capsOf(info: MediaCodecInfo): CodecCapability {
        var maxW = 0; var maxH = 0; var maxFps = 0; var profiles = ""
        var supports = true
        runCatching {
            val caps = info.getCapabilitiesForType(mime)
            profiles = caps.profileLevels.map { profileName(mime, it.profile) }
                .distinct().joinToString("/")
            val vc = caps.videoCapabilities
            if (vc != null) {
                maxW = vc.supportedWidths.upper
                maxH = vc.supportedHeights.upper
                maxFps = runCatching {
                    vc.getSupportedFrameRatesFor(
                        min(maxW, 3840), min(maxH, 2160)).upper.toInt()
                }.getOrDefault(0)
                if (w > 0 && h > 0) {
                    supports = runCatching {
                        if (fps > 0) vc.areSizeAndRateSupported(w, h, fps.toDouble())
                        else vc.isSizeSupported(w, h)
                    }.getOrDefault(false)
                }
            }
        }.onFailure { supports = false }
        return CodecCapability(mime, info.name, hw(info),
            maxW, maxH, maxFps, profiles, supports)
    }
    val all = candidates.map { capsOf(it) }
    // Preferisci: supporta la combinazione, poi hardware, poi risoluzione.
    return all.sortedWith(compareByDescending<CodecCapability> { it.supports }
        .thenByDescending { it.hardware }
        .thenByDescending { it.maxW.toLong() * it.maxH }).first()
}

private fun profileName(mime: String, profile: Int): String = when (mime) {
    MediaFormat.MIMETYPE_VIDEO_AVC -> when (profile) {
        MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> "Baseline"
        MediaCodecInfo.CodecProfileLevel.AVCProfileMain -> "Main"
        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> "High"
        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 -> "High10"
        else -> "p$profile"
    }
    MediaFormat.MIMETYPE_VIDEO_HEVC ->
        when (profile) {
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain -> "Main"
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 -> "Main10"
            else -> "p$profile"
        }
    MediaFormat.MIMETYPE_VIDEO_VP9 -> when (profile) {
        MediaCodecInfo.CodecProfileLevel.VP9Profile0 -> "Profilo 0"
        MediaCodecInfo.CodecProfileLevel.VP9Profile1 -> "Profilo 1"
        MediaCodecInfo.CodecProfileLevel.VP9Profile2 -> "Profilo 2"
        MediaCodecInfo.CodecProfileLevel.VP9Profile3 -> "Profilo 3"
        else -> "p$profile"
    }
    else -> "p$profile"
}

fun decoderCapability(mime: String, w: Int = 0, h: Int = 0, fps: Int = 0) =
    codecCapability(mime, encoder = false, w, h, fps)
fun encoderCapability(mime: String, w: Int = 0, h: Int = 0, fps: Int = 0) =
    codecCapability(mime, encoder = true, w, h, fps)

fun hasEncoder(mime: String): Boolean =
    encoderCapability(mime).name != null

/**
 * Verifica decoder sorgente (VP8/VP9/Opus/Vorbis inclusi) prima di
 * partire: assente o limite superato = errore chiaro e log, mai
 * chiusura silenziosa. Nessun fallback libvpx integrato: il decoder
 * di sistema è la via validata; libvpx nativo (BSD) richiederebbe
 * build NDK e prove sul telefono, dichiarato in UI/README.
 */
fun validateInputDecoders(info: MediaInfo) {
    info.videoMime?.let { mime ->
        val fps = info.fps.roundToInt()
        val cap = decoderCapability(mime, info.width, info.height, fps)
        AppState.addLog("Decoder video: ${cap.describe()}")
        require(cap.name != null) {
            "Nessun decoder ${friendlyCodec(mime)} su questo telefono: " +
            "file ${info.name} non convertibile qui (nessun fallback " +
            "software integrato)" }
        require(cap.supports) {
            "Decoder ${cap.name} non supporta ${info.width}×${info.height}" +
            (if (fps > 0) "@$fps" else "") +
            " ${friendlyCodec(mime)} (max ${cap.maxW}×${cap.maxH}" +
            (if (cap.maxFps > 0) "@${cap.maxFps}" else "") +
            "): prova una sorgente a risoluzione/fps inferiori" }
    }
    info.audioMime?.let { mime ->
        val cap = decoderCapability(mime)
        AppState.addLog("Decoder audio: ${cap.describe()}")
        require(cap.name != null) {
            "Nessun decoder audio ${friendlyCodec(mime)} su questo " +
            "telefono: audio di ${info.name} non leggibile" }
    }
}

/** Bitrate video consigliato (kbps) per risoluzione/fps/codec. */
fun recommendedVideoKbps(w: Int, h: Int, fps: Int, hevcOrVp9: Boolean): Int {
    val px = w.toLong() * h * max(1, fps)
    // ~0,10 bit/pixel H.264 (4K60 ≈ 50 Mbps), ~metà HEVC/VP9.
    val bpp = if (hevcOrVp9) 0.055 else 0.10
    return (px * bpp / 1000).roundToInt().coerceIn(400, 80000)
}

/** Karaoke: grafica/testo comprimono molto meglio di una ripresa. */
fun recommendedKaraokeKbps(w: Int, h: Int, fps: Int): Int {
    val px = w.toLong() * h * max(1, fps)
    return (px * 0.035 / 1000).roundToInt().coerceIn(1500, 45000)
}

data class EngineStatus(val h264: Boolean, val vp9: Boolean, val aac: Boolean,
                        val opus: Boolean, val flacHw: Boolean,
                        val hevc: Boolean = false,
                        val vp8Dec: CodecCapability? = null,
                        val vp9Dec: CodecCapability? = null,
                        val opusDec: CodecCapability? = null,
                        val vorbisDec: CodecCapability? = null,
                        val h264Enc: CodecCapability? = null,
                        val hevcEnc: CodecCapability? = null,
                        val vp9Enc: CodecCapability? = null)
fun engineStatus() = EngineStatus(
    hasEncoder(MediaFormat.MIMETYPE_VIDEO_AVC),
    hasEncoder(MediaFormat.MIMETYPE_VIDEO_VP9),
    hasEncoder(MediaFormat.MIMETYPE_AUDIO_AAC),
    Build.VERSION.SDK_INT >= 29 && hasEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS),
    hasEncoder(MediaFormat.MIMETYPE_AUDIO_FLAC),
    hasEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC),
    decoderCapability(MediaFormat.MIMETYPE_VIDEO_VP8),
    decoderCapability(MediaFormat.MIMETYPE_VIDEO_VP9),
    decoderCapability(MediaFormat.MIMETYPE_AUDIO_OPUS),
    decoderCapability(MediaFormat.MIMETYPE_AUDIO_VORBIS),
    encoderCapability(MediaFormat.MIMETYPE_VIDEO_AVC),
    encoderCapability(MediaFormat.MIMETYPE_VIDEO_HEVC),
    encoderCapability(MediaFormat.MIMETYPE_VIDEO_VP9),
)

// ---------- Salvataggio in Download/VideoLibera ----------

/** File salvato in Download: URI condivisibile + percorso leggibile
 *  + nome reale (MediaStore può rinominare in caso di duplicato). */
data class SavedDownload(
    val uri: Uri, val path: String, val displayName: String,
)

/**
 * Salva in Download/[subfolder] (default VideoLibera; Storie usa
 * VideoLibera/Storie). Su API 29+ via MediaStore con IS_PENDING e
 * pulizia dell'entry se la scrittura fallisce; nome reale riletto
 * dopo l'inserimento, mai presunto.
 */
fun saveToDownloadsDetailed(ctx: Context, src: File,
                            displayName: String, mime: String,
                            subfolder: String = "VideoLibera")
    : SavedDownload {
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + subfolder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore non disponibile")
        try {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("Scrittura non riuscita")
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { ctx.contentResolver.delete(uri, null, null) }
            throw e
        }
        val actualName = runCatching {
            ctx.contentResolver.query(uri,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: displayName
        return SavedDownload(uri,
            "Download/$subfolder/$actualName", actualName)
    }
    @Suppress("DEPRECATION")
    val dir = File(Environment.getExternalStoragePublicDirectory(
        Environment.DIRECTORY_DOWNLOADS), subfolder).apply { mkdirs() }
    var dst = File(dir, displayName)
    if (dst.exists()) {
        val stem = displayName.substringBeforeLast('.', displayName)
        val ext = displayName.substringAfterLast('.', "")
        var n = 2
        while (dst.exists()) {
            dst = File(dir,
                if (ext.isBlank()) "$stem ($n)" else "$stem ($n).$ext")
            n++
        }
    }
    src.copyTo(dst, overwrite = false)
    return SavedDownload(Uri.fromFile(dst), dst.absolutePath, dst.name)
}

fun saveToDownloads(ctx: Context, src: File, displayName: String,
                    mime: String): String =
    saveToDownloadsDetailed(ctx, src, displayName, mime).path

// ---------- Encoder audio (AAC / Opus) verso muxer ----------

/**
 * Scrittura muxer robusta e diagnosticabile.
 * Corregge le cause note di "writeSampleData returned an error":
 * PTS negativi (priming AAC/B-frame), PTS non monotoni (riordino
 * B-frame o campioni in attesa scaricati fuori ordine), flag EOS
 * passati al muxer, offset BufferInfo non normalizzato.
 * Ogni correzione è conteggiata/loggata; un errore residuo riporta
 * traccia, PTS grezzo/corretto, size, flags e formati.
 */
class MuxTrackWriter(val label: String, val syntheticFps: Int = 0) {
    var track = -1
    var formatDesc = "(formato non ancora noto)"
    private var lastPtsUs = -1L
    private var ptsBaseUs = 0L
    private var seenFirst = false
    var corrections = 0; private set
    var samples = 0; private set
    var firstRawPtsUs = Long.MIN_VALUE; private set
    var firstWrittenPtsUs = -1L; private set

    fun attach(muxer: MediaMuxer, format: MediaFormat) {
        formatDesc = describeFormat(format)
        track = muxer.addTrack(format)
        AppState.addLog("Muxer traccia $label #$track: $formatDesc")
    }

    fun write(muxer: MediaMuxer, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        require(track >= 0) { "Muxer $label: traccia non aggiunta" }
        require(info.offset >= 0 && info.offset + info.size <= buf.capacity()) {
            "Muxer $label: BufferInfo fuori buffer offset=${info.offset} " +
            "size=${info.size} capacity=${buf.capacity()} formato=$formatDesc" }
        if (!seenFirst) {
            seenFirst = true
            firstRawPtsUs = info.presentationTimeUs
            // Encoder Surface (MTK): primo PTS = timestamp di sistema
            // (es. ~59 min di uptime), non 0. Senza rebase la traccia
            // video parte nel futuro: durata enorme, frame fisso, muto.
            if (info.presentationTimeUs < 0 ||
                info.presentationTimeUs > 2_000_000L) {
                ptsBaseUs = -info.presentationTimeUs
                AppState.addLog("Muxer $label: primo PTS " +
                    "${info.presentationTimeUs}us normalizzato a 0")
            } else {
                AppState.addLog("Muxer $label: primo PTS " +
                    "${info.presentationTimeUs}us")
            }
        }
        // Karaoke: PTS sintetici esatti da fps (la Surface lockCanvas
        // non permette di impostare il timestamp del frame).
        var pts = if (syntheticFps > 0)
            samples * 1_000_000L / syntheticFps
        else info.presentationTimeUs + ptsBaseUs
        if (pts <= lastPtsUs) {
            val fixed = lastPtsUs + 1
            if (corrections < 5) AppState.addLog(
                "Muxer $label: PTS non monotono ${info.presentationTimeUs}us " +
                "(ultimo $lastPtsUs) corretto a ${fixed}us, size=${info.size} " +
                "flags=${info.flags}")
            corrections++
            pts = fixed
        }
        val slice = buf.duplicate()
        slice.position(info.offset); slice.limit(info.offset + info.size)
        val out = MediaCodec.BufferInfo()
        // Solo KEY_FRAME al muxer: EOS/CODEC_CONFIG lo fanno fallire.
        out.set(0, info.size, pts,
            info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
        try {
            muxer.writeSampleData(track, slice, out)
        } catch (e: Exception) {
            val msg = "Muxer $label writeSampleData fallita: traccia=$track " +
                "ptsGrezzo=${info.presentationTimeUs}us ptsScritto=${pts}us " +
                "ultimoPts=$lastPtsUs size=${info.size} offset=${info.offset} " +
                "flags=${info.flags} campione#$samples formato=$formatDesc " +
                "causa=${e.message}"
            AppState.addLog(msg)
            throw IllegalStateException(msg, e)
        }
        if (firstWrittenPtsUs < 0) firstWrittenPtsUs = pts
        lastPtsUs = pts; samples++
    }

    fun writePending(muxer: MediaMuxer, pending: MutableList<PendingSample>) {
        // Mai fuori ordine: i campioni in attesa vanno in PTS crescente.
        pending.sortBy { it.ptsUs }
        val bi = MediaCodec.BufferInfo()
        for (p in pending) {
            bi.set(0, p.data.size, p.ptsUs, p.flags)
            write(muxer, ByteBuffer.wrap(p.data), bi)
        }
        pending.clear()
    }

    fun summary(): String =
        "$label: $samples campioni, PTS grezzo primo " +
        "${firstRawPtsUs}us, scritto ${firstWrittenPtsUs}.." +
        "${lastPtsUs}us, $corrections correzioni PTS"
}

fun describeFormat(f: MediaFormat): String {
    val sb = StringBuilder(f.getString(MediaFormat.KEY_MIME) ?: "?")
    if (f.containsKey(MediaFormat.KEY_WIDTH))
        sb.append(" ${f.getInteger(MediaFormat.KEY_WIDTH)}x" +
            "${f.getInteger(MediaFormat.KEY_HEIGHT)}")
    if (f.containsKey(MediaFormat.KEY_FRAME_RATE))
        sb.append("@${f.getInteger(MediaFormat.KEY_FRAME_RATE)}")
    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE))
        sb.append(" ${f.getInteger(MediaFormat.KEY_SAMPLE_RATE)}Hz/" +
            "${f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)}ch")
    if (f.containsKey(MediaFormat.KEY_BIT_RATE))
        sb.append(" ${f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000}kbps")
    for (k in listOf("csd-0", "csd-1", "csd-2")) {
        val b = runCatching { f.getByteBuffer(k) }.getOrNull()
        if (b != null) sb.append(" $k=${b.remaining()}B")
    }
    return sb.toString()
}

/** Campione codificato in attesa che il muxer parta. */
class PendingSample(val track: Int, val data: ByteArray,
                    val ptsUs: Long, val flags: Int)

/** Incapsula un encoder audio PCM16 -> AAC/Opus con coda per il muxer. */
class AudioEncoderTrack(
    val mime: String, val sampleRate: Int, val channels: Int, bitrate: Int,
) {
    val codec: MediaCodec = MediaCodec.createEncoderByType(mime)
    var format: MediaFormat? = null; private set
    var muxTrack = -1
    val writer = MuxTrackWriter("audio")
    private var activeMuxer: MediaMuxer? = null
    private var fedFrames = 0L
    val pending = ArrayList<PendingSample>()
    private val info = MediaCodec.BufferInfo()
    var done = false; private set

    init {
        val f = MediaFormat.createAudioFormat(mime, sampleRate, channels)
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    /** Alimenta PCM16 interleaved; ptsUs del primo frame del blocco. */
    fun feed(pcm: ByteArray, offset: Int, length: Int, ptsUs: Long) {
        var pos = offset; var left = length; var pts = ptsUs
        while (left > 0) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx < 0) { drain(null); continue }
            val buf = codec.getInputBuffer(idx)!!
            val n = min(left, buf.capacity())
            buf.clear(); buf.put(pcm, pos, n)
            codec.queueInputBuffer(idx, 0, n, pts, 0)
            pos += n; left -= n
            // PTS avanzati dai frame reali: mai blocchi con lo stesso PTS.
            val frames = n / (channels * 2)
            fedFrames += frames
            pts += frames * 1_000_000L / sampleRate
            drain(activeMuxer)
        }
    }

    fun finish() {
        val idx = codec.dequeueInputBuffer(10_000)
        if (idx >= 0) codec.queueInputBuffer(idx, 0, 0,
            fedFrames * 1_000_000L / sampleRate,
            MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        var guard = 0
        while (!done && guard++ < 500) drain(activeMuxer)
    }

    /** Collega al muxer partito: scarica i pendenti in ordine PTS e
     *  da qui in poi scrive diretto (mai pendenti vecchi dopo nuovi). */
    fun attachMuxer(muxer: MediaMuxer) {
        writer.attach(muxer, format
            ?: throw IllegalStateException("Encoder audio senza formato"))
        muxTrack = writer.track
        activeMuxer = muxer
        // I pendenti li scarica il chiamante DOPO muxer.start().
    }

    /** Raccoglie output; se muxer attivo scrive, altrimenti accoda. */
    fun drain(muxer: MediaMuxer?) {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                idx >= 0 -> {
                    if (info.size > 0 && info.flags and
                        MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = codec.getOutputBuffer(idx)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        if (muxer != null && muxTrack >= 0) {
                            writer.write(muxer, buf, info)
                        } else {
                            val arr = ByteArray(info.size); buf.get(arr)
                            pending.add(PendingSample(1, arr, info.presentationTimeUs, info.flags))
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                }
                else -> return
            }
        }
    }

    fun release() { runCatching { codec.stop() }; runCatching { codec.release() } }
}

fun pcmToBytes16(a: PcmAudio, gain: Float = 1f): ByteArray {
    val out = ByteArray(a.data.size * 2)
    val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    for (v in a.data) {
        val s = (v * gain).coerceIn(-1f, 1f)
        bb.putShort((s * 32767f).roundToInt().toShort())
    }
    return out
}

/** Converte solo audio in M4A (AAC) o OGG (Opus). Ritorna il file temporaneo. */
fun encodeAudioFile(ctx: Context, audio: PcmAudio, opus: Boolean,
                    bitrateKbps: Int, onProgress: (Float) -> Unit,
                    cancelled: () -> Boolean): File {
    val mime = if (opus) MediaFormat.MIMETYPE_AUDIO_OPUS
               else MediaFormat.MIMETYPE_AUDIO_AAC
    require(hasEncoder(mime)) { "Encoder ${if (opus) "Opus" else "AAC"} non presente su questo telefono" }
    val ext = if (opus) "ogg" else "m4a"
    val out = File(ctx.cacheDir, "conv_${System.nanoTime()}.$ext")
    val muxer = MediaMuxer(out.absolutePath,
        if (opus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
        else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val enc = AudioEncoderTrack(mime, audio.sampleRate, audio.channels,
        bitrateKbps * 1000)
    try {
        val pcm = pcmToBytes16(audio)
        val bytesPerFrame = audio.channels * 2
        val chunkFrames = audio.sampleRate / 2
        var frame = 0
        var muxStarted = false
        while (frame < audio.frames) {
            if (cancelled()) throw InterruptedException("Annullato")
            val n = min(chunkFrames, audio.frames - frame)
            val pts = frame * 1_000_000L / audio.sampleRate
            enc.feed(pcm, frame * bytesPerFrame, n * bytesPerFrame, pts)
            if (!muxStarted && enc.format != null) {
                enc.attachMuxer(muxer)
                muxer.start(); muxStarted = true
                flushPending(muxer, enc)
            }
            if (muxStarted) enc.drain(muxer)
            frame += n
            onProgress(frame.toFloat() / max(1, audio.frames))
        }
        enc.finish()
        if (!muxStarted) {
            enc.attachMuxer(muxer)
            muxer.start(); muxStarted = true
        }
        flushPending(muxer, enc)
        enc.drain(muxer)
    } finally {
        enc.release()
        runCatching { muxer.stop() }; runCatching { muxer.release() }
    }
    return out
}

fun flushPending(muxer: MediaMuxer, enc: AudioEncoderTrack) {
    if (enc.pending.isNotEmpty()) enc.writer.writePending(muxer, enc.pending)
}

// ---------- Pipeline video GL (decodifica -> texture -> encoder) ----------

class GlPipeline(surface: Surface) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texId = 0
    private val vertexBuf: FloatBuffer
    private val texBuf: FloatBuffer

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES2_BIT
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
        EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0)
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        context = EGL14.eglCreateContext(display, configs[0],
            EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0],
            surface, surfAttribs, 0)
        EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)

        val vs = """
            attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;
            uniform mat4 uTexMatrix;
            void main(){ gl_Position=aPos;
              vTex=(uTexMatrix*vec4(aTex,0.0,1.0)).xy; }"""
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float; varying vec2 vTex;
            uniform samplerExternalOES uTex;
            void main(){ gl_FragColor=texture2D(uTex,vTex); }"""
        program = buildProgram(vs, fs)
        val tex = IntArray(1); GLES20.glGenTextures(1, tex, 0); texId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        vertexBuf = floatBuffer(floatArrayOf(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f))
        texBuf = floatBuffer(floatArrayOf(0f,0f, 1f,0f, 0f,1f, 1f,1f))
    }

    private fun floatBuffer(v: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(v); position(0) }

    private fun buildProgram(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val st = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, st, 0)
            check(st[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val st = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, st, 0)
        check(st[0] != 0) { "Programma GL: ${GLES20.glGetProgramInfoLog(p)}" }
        return p
    }

    fun textureId() = texId

    /** Disegna la texture corrente nella surface encoder con crop/rotazione. */
    fun draw(texMatrix: FloatArray, outW: Int, outH: Int,
             srcAspect: Float, rotationDeg: Int, fillCrop: Boolean) {
        GLES20.glViewport(0, 0, outW, outH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        // Viewport interno per mantenere l'aspect (letterbox) o riempire (crop
        // gestito restringendo le coordinate texture tramite matrice extra).
        val outAspect = outW.toFloat() / outH
        var vw = outW; var vh = outH; var vx = 0; var vy = 0
        if (!fillCrop) {
            if (srcAspect > outAspect) { vh = (outW / srcAspect).roundToInt(); vy = (outH - vh) / 2 }
            else { vw = (outH * srcAspect).roundToInt(); vx = (outW - vw) / 2 }
            GLES20.glViewport(vx, vy, vw, vh)
        }
        GLES20.glUseProgram(program)
        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val texLoc = GLES20.glGetAttribLocation(program, "aTex")
        val matLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
        val smpLoc = GLES20.glGetUniformLocation(program, "uTex")
        // Rotazione: ruota le coordinate texture attorno al centro.
        val m = texMatrix.copyOf()
        if (rotationDeg != 0) {
            val rot = FloatArray(16)
            android.opengl.Matrix.setIdentityM(rot, 0)
            android.opengl.Matrix.translateM(rot, 0, 0.5f, 0.5f, 0f)
            android.opengl.Matrix.rotateM(rot, 0, rotationDeg.toFloat(), 0f, 0f, 1f)
            android.opengl.Matrix.translateM(rot, 0, -0.5f, -0.5f, 0f)
            val tmp = FloatArray(16)
            android.opengl.Matrix.multiplyMM(tmp, 0, m, 0, rot, 0)
            tmp.copyInto(m)
        }
        if (fillCrop) {
            // Ritaglia il lato in eccesso restringendo UV attorno al centro.
            val scale = FloatArray(16); android.opengl.Matrix.setIdentityM(scale, 0)
            if (srcAspect > outAspect) {
                val k = outAspect / srcAspect
                android.opengl.Matrix.translateM(scale, 0, 0.5f, 0f, 0f)
                android.opengl.Matrix.scaleM(scale, 0, k, 1f, 1f)
                android.opengl.Matrix.translateM(scale, 0, -0.5f, 0f, 0f)
            } else {
                val k = srcAspect / outAspect
                android.opengl.Matrix.translateM(scale, 0, 0f, 0.5f, 0f)
                android.opengl.Matrix.scaleM(scale, 0, 1f, k, 1f)
                android.opengl.Matrix.translateM(scale, 0, 0f, -0.5f, 0f)
            }
            val tmp = FloatArray(16)
            android.opengl.Matrix.multiplyMM(tmp, 0, m, 0, scale, 0)
            tmp.copyInto(m)
        }
        GLES20.glUniformMatrix4fv(matLoc, 1, false, m, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(smpLoc, 0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)
    }

    /** Fotogramma nero pieno (buchi video a inizio parte Storie,
     *  o parte con solo audio): mantiene sync e durata. */
    fun drawBlack(outW: Int, outH: Int) {
        GLES20.glViewport(0, 0, outW, outH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    fun swap(ptsNs: Long) {
        android.opengl.EGLExt.eglPresentationTimeANDROID(display, eglSurface, ptsNs)
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    fun release() {
        runCatching {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }
}

// ---------- Transcodifica video ----------

data class VideoOptions(
    val outW: Int, val outH: Int, val fps: Int, val videoBitrateKbps: Int,
    val audioBitrateKbps: Int, val webm: Boolean, val rotationDeg: Int,
    val fillCrop: Boolean, val trimStartMs: Long, val trimEndMs: Long,
    val includeAudio: Boolean,
    val tvBox: Boolean = false, val hevc: Boolean = false,
    val interpolate: Boolean = false,
    val interpolateQuality: InterpolateQuality = InterpolateQuality.QUALITY,
)

/**
 * Transcodifica video (H.264 MP4 / VP9 WebM) + audio AAC/Opus.
 * L'audio viene decodificato a PCM (con taglio) e ricodificato;
 * il video passa da SurfaceTexture+GL verso la surface dell'encoder.
 */
fun transcodeVideo(ctx: Context, info: MediaInfo, opt: VideoOptions,
                   onProgress: (Float) -> Unit,
                   cancelled: () -> Boolean): File {
    validateInputDecoders(info)
    if (opt.interpolate) return interpolateVideo(ctx, info, opt,
        onProgress, cancelled)
    val vMime = when {
        opt.webm -> MediaFormat.MIMETYPE_VIDEO_VP9
        opt.hevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
        else -> MediaFormat.MIMETYPE_VIDEO_AVC
    }
    val encCap = encoderCapability(vMime, opt.outW, opt.outH, opt.fps)
    AppState.addLog("Conversione ${info.name}: sorgente ${info.summary()} " +
        "rot=${info.rotation} -> destinazione ${opt.outW}x${opt.outH}" +
        "@${opt.fps} ${friendlyCodec(vMime)} ${opt.videoBitrateKbps}kbps" +
        (if (opt.tvBox) " presetTVBox" else "") +
        " trim=${opt.trimStartMs}-${opt.trimEndMs}ms")
    AppState.addLog("Encoder video: ${encCap.describe()}")
    require(encCap.name != null) {
        "Encoder ${friendlyCodec(vMime)} non presente su questo telefono" }
    require(encCap.supports) {
        "Encoder ${encCap.name} non supporta ${opt.outW}×${opt.outH}" +
        "@${opt.fps} ${friendlyCodec(vMime)} (max ${encCap.maxW}×" +
        "${encCap.maxH}" + (if (encCap.maxFps > 0) "@${encCap.maxFps}"
        else "") + "): abbassa risoluzione o fps" }
    val ext = if (opt.webm) "webm" else "mp4"
    val out = File(ctx.cacheDir, "conv_${System.nanoTime()}.$ext")

    // Audio PCM (tagliato) se richiesto e presente.
    var audio: PcmAudio? = null
    if (opt.includeAudio && info.hasAudio) {
        val full = decodeAudio(ctx, info.uri, info.name)
        audio = trimPcm(full, opt.trimStartMs, opt.trimEndMs)
        // Preset TV Box: AAC-LC stereo 48 kHz, il più compatibile.
        if (opt.tvBox) audio = convertAudio(audio, 48000, 2)
    }

    val extractor = MediaExtractor()
    extractor.setDataSource(ctx, info.uri, null)
    var vTrack = -1; var vFormat: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val f = extractor.getTrackFormat(i)
        val m = f.getString(MediaFormat.KEY_MIME) ?: ""
        if (m.startsWith("video/")) { vTrack = i; vFormat = f; break }
    }
    require(vTrack >= 0 && vFormat != null) { "Nessuna traccia video nel file" }
    extractor.selectTrack(vTrack)
    if (opt.trimStartMs > 0)
        extractor.seekTo(opt.trimStartMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

    val encFormat = MediaFormat.createVideoFormat(vMime, opt.outW, opt.outH)
    encFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    encFormat.setInteger(MediaFormat.KEY_BIT_RATE, opt.videoBitrateKbps * 1000)
    encFormat.setInteger(MediaFormat.KEY_FRAME_RATE, opt.fps)
    encFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    // Niente B-frame: il loro riordino rende i PTS non monotoni e
    // MediaMuxer rifiuta writeSampleData (visto su encoder MTK).
    if (Build.VERSION.SDK_INT >= 29)
        encFormat.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
    // Profilo/livello espliciti: TV Box = H.264 High@4.1 (max 1080p30);
    // 1440p/4K salgono di livello solo se l'encoder li dichiara.
    if (vMime == MediaFormat.MIMETYPE_VIDEO_AVC) {
        encFormat.setInteger(MediaFormat.KEY_PROFILE,
            MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        val level = when {
            opt.tvBox -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
            opt.outW.toLong() * opt.outH * opt.fps > 3840L * 2160 * 30 ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel52
            opt.outW.toLong() * opt.outH > 1920L * 1080 ->
                MediaCodecInfo.CodecProfileLevel.AVCLevel51
            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
        }
        encFormat.setInteger(MediaFormat.KEY_LEVEL, level)
    } else if (vMime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
        encFormat.setInteger(MediaFormat.KEY_PROFILE,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
    }
    val vEnc = MediaCodec.createEncoderByType(vMime)
    vEnc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val encSurface = vEnc.createInputSurface()
    vEnc.start()

    val gl = GlPipeline(encSurface)
    val surfaceTexture = SurfaceTexture(gl.textureId())
    val decSurface = Surface(surfaceTexture)
    val vDec = MediaCodec.createDecoderByType(
        vFormat.getString(MediaFormat.KEY_MIME)!!)
    vDec.configure(vFormat, decSurface, null, 0)
    vDec.start()

    val aEnc = if (audio != null) AudioEncoderTrack(
        if (opt.webm) MediaFormat.MIMETYPE_AUDIO_OPUS
        else MediaFormat.MIMETYPE_AUDIO_AAC,
        audio.sampleRate, audio.channels, opt.audioBitrateKbps * 1000) else null

    val muxer = MediaMuxer(out.absolutePath,
        if (opt.webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxStarted = false
    val vWriter = MuxTrackWriter("video")
    var vEncFormat: MediaFormat? = null
    val vPending = ArrayList<PendingSample>()
    val bufInfo = MediaCodec.BufferInfo()
    val texMatrix = FloatArray(16)

    fun tryStartMuxer() {
        if (muxStarted) return
        if (vEncFormat == null) return
        if (aEnc != null && aEnc.format == null) return
        vWriter.attach(muxer, vEncFormat!!)
        if (aEnc != null) aEnc.attachMuxer(muxer)
        muxer.start(); muxStarted = true
        vWriter.writePending(muxer, vPending)
        if (aEnc != null) flushPending(muxer, aEnc)
    }

    fun drainVideoEncoder() {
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
                            val arr = ByteArray(bufInfo.size); buf.get(arr)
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

    // Audio alimentato a blocchi in parallelo al video.
    val audioPcm = audio?.let { pcmToBytes16(it) }
    var audioFrame = 0
    fun feedAudio(upToSec: Double) {
        if (audio == null || aEnc == null || audioPcm == null) return
        val target = min(audio.frames, (upToSec * audio.sampleRate).toInt())
        val bpf = audio.channels * 2
        while (audioFrame < target) {
            val n = min(audio.sampleRate / 2, target - audioFrame)
            aEnc.feed(audioPcm, audioFrame * bpf, n * bpf,
                audioFrame * 1_000_000L / audio.sampleRate)
            audioFrame += n
        }
        if (muxStarted) aEnc.drain(muxer) else { aEnc.drain(null); tryStartMuxer() }
    }

    var transcodeOk = false
    val srcAspect = if (info.displayH > 0)
        info.displayW.toFloat() / info.displayH else 16f / 9f
    val totalUs = max(1L, (min(if (opt.trimEndMs > 0) opt.trimEndMs else info.durationMs,
        info.durationMs) - opt.trimStartMs) * 1000)
    val frameDurUs = 1_000_000L / opt.fps
    var nextPtsUs = 0L
    var inputDone = false; var outputDone = false
    var guard = 0
    try {
        while (!outputDone && guard++ < 4_000_000) {
            if (cancelled()) throw InterruptedException("Annullato")
            if (!inputDone) {
                val idx = vDec.dequeueInputBuffer(10_000)
                if (idx >= 0) {
                    val buf = vDec.getInputBuffer(idx)!!
                    val size = extractor.readSampleData(buf, 0)
                    val pts = extractor.sampleTime
                    if (size < 0 || (opt.trimEndMs > 0 && pts > opt.trimEndMs * 1000)) {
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
                val ptsUs = bufInfo.presentationTimeUs - opt.trimStartMs * 1000
                val render = bufInfo.size > 0 && ptsUs >= -frameDurUs
                if (render) {
                    // FPS: salta frame troppo fitti, duplica se il gap è ampio.
                    if (ptsUs >= nextPtsUs - frameDurUs / 2) {
                        vDec.releaseOutputBuffer(outIdx, true)
                        surfaceTexture.updateTexImage()
                        surfaceTexture.getTransformMatrix(texMatrix)
                        var outPts = max(0L, ptsUs)
                        gl.draw(texMatrix, opt.outW, opt.outH, srcAspect,
                            (info.rotation + opt.rotationDeg) % 360, opt.fillCrop)
                        gl.swap(outPts * 1000)
                        nextPtsUs = outPts + frameDurUs
                        feedAudio(outPts / 1e6)
                        drainVideoEncoder()
                        onProgress((outPts.toFloat() / totalUs).coerceIn(0f, 1f))
                    } else {
                        vDec.releaseOutputBuffer(outIdx, false)
                    }
                } else {
                    vDec.releaseOutputBuffer(outIdx, false)
                }
                if (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                    outputDone = true
            }
            drainVideoEncoder()
        }
        // Fine stream encoder video.
        vEnc.signalEndOfInputStream()
        var guard2 = 0; var vDone = false
        while (!vDone && guard2++ < 1000) {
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
                            val arr = ByteArray(bufInfo.size); buf.get(arr)
                            vPending.add(PendingSample(0, arr,
                                bufInfo.presentationTimeUs, bufInfo.flags))
                        }
                    }
                    vEnc.releaseOutputBuffer(idx, false)
                    if (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        vDone = true
                }
            }
        }
        feedAudio(Double.MAX_VALUE / 2)
        aEnc?.finish()
        tryStartMuxer()
        if (!muxStarted) throw IllegalStateException(
            "Encoder video senza formato di uscita: combinazione non supportata")
        if (aEnc != null) { flushPending(muxer, aEnc); aEnc.drain(muxer) }
        AppState.addLog("Muxer fine: " + vWriter.summary() +
            (aEnc?.let { " · " + it.writer.summary() } ?: ""))
        transcodeOk = true
        onProgress(1f)
    } finally {
        runCatching { vDec.stop() }; runCatching { vDec.release() }
        runCatching { vEnc.stop() }; runCatching { vEnc.release() }
        aEnc?.release()
        runCatching { muxer.stop() }; runCatching { muxer.release() }
        gl.release(); decSurface.release(); surfaceTexture.release()
        encSurface.release(); extractor.release()
    }
    if (transcodeOk && !opt.webm) {
        val fs = mp4Faststart(out)
        AppState.addLog("Faststart MP4 (moov davanti): " +
            if (fs) "ok" else "non applicato, file comunque valido")
    }
    AppState.addLog("Video convertito: ${opt.outW}×${opt.outH} ${opt.fps}fps " +
        "${opt.videoBitrateKbps}kbps -> ${out.name} (${fmtSize(out.length())})")
    return out
}

fun trimPcm(a: PcmAudio, startMs: Long, endMs: Long): PcmAudio {
    val startF = (startMs * a.sampleRate / 1000).toInt().coerceIn(0, a.frames)
    val endF = if (endMs > 0) (endMs * a.sampleRate / 1000).toInt()
        .coerceIn(startF, a.frames) else a.frames
    if (startF == 0 && endF == a.frames) return a
    return a.copy(data = a.data.copyOfRange(
        startF * a.channels, endF * a.channels))
}

/** Mix base + voce guida con guadagni, normalizzazione anti-clipping dichiarata. */
fun mixPcm(base: PcmAudio, guide: PcmAudio?, guideGain: Float): PcmAudio {
    if (guide == null || guideGain <= 0f) return base
    val g = convertAudio(guide, base.sampleRate, base.channels)
    val data = base.data.copyOf()
    val n = min(data.size, g.data.size)
    var peak = 0f
    for (i in 0 until n) {
        data[i] += g.data[i] * guideGain
        peak = max(peak, abs(data[i]))
    }
    if (peak > 0.99f) {
        val k = 0.99f / peak
        for (i in data.indices) data[i] *= k
        AppState.addLog("Mix karaoke normalizzato a -0,1 dB (picco era " +
            "%.2f)".format(peak))
    }
    return base.copy(data = data)
}

/** Picchi per waveform anteprima/export. */
fun peaks(a: PcmAudio, buckets: Int): FloatArray {
    val mono = a.monoMix()
    val out = FloatArray(buckets)
    if (mono.isEmpty()) return out
    val per = max(1, mono.size / buckets)
    for (b in 0 until buckets) {
        var m = 0f
        val start = b * per
        val end = min(mono.size, start + per)
        var i = start
        while (i < end) { m = max(m, abs(mono[i])); i += max(1, per / 64) }
        out[b] = m
    }
    return out
}

// ---------- Export video karaoke (Canvas -> encoder) ----------

data class KaraokeStyle(
    val width: Int, val height: Int, val fps: Int = 30,
    val videoBitrateKbps: Int = 6000, val audioBitrateKbps: Int = 192,
    val bgTop: Int = Color.rgb(24, 18, 64), val bgBottom: Int = Color.rgb(8, 60, 90),
    val accent: Int = Color.rgb(255, 193, 7),
    val bgImage: Bitmap? = null, val showWaveform: Boolean = true,
    val title: String = "", val artist: String = "",
    /** Timer pallini prima di ogni frase (posizione/durata). */
    val timer: KaraokeTimerSettings = KaraokeTimerSettings(),
)

/** Disegna un frame karaoke. Usata da anteprima (Bitmap) ed export (Surface). */
fun drawKaraokeFrame(canvas: Canvas, w: Int, h: Int, timeMs: Long,
                     lines: List<LyricLine>, offsetMs: Long,
                     peaksArr: FloatArray, durationMs: Long,
                     style: KaraokeStyle) {
    val t = timeMs + offsetMs
    // Sfondo: immagine o gradiente animato lento.
    val img = style.bgImage
    if (img != null) {
        val scale = max(w.toFloat() / img.width, h.toFloat() / img.height)
        val dw = img.width * scale; val dh = img.height * scale
        canvas.drawBitmap(img, null,
            RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2),
            Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawColor(Color.argb(120, 0, 0, 0))
    } else {
        val phase = (timeMs % 20000) / 20000f
        val shift = (phase * w * 0.6f)
        val grad = LinearGradient(-shift, 0f, w - shift, h.toFloat(),
            intArrayOf(style.bgTop, style.bgBottom, style.bgTop),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.MIRROR)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(),
            Paint().apply { shader = grad })
    }
    val cx = w / 2f
    // Titolo/artista in alto.
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        textSize = h * 0.045f; isFakeBoldText = true
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }
    if (style.title.isNotBlank())
        canvas.drawText(style.title, cx, h * 0.10f, titlePaint)
    if (style.artist.isNotBlank()) {
        titlePaint.textSize = h * 0.032f; titlePaint.isFakeBoldText = false
        canvas.drawText(style.artist, cx, h * 0.155f, titlePaint)
    }
    // Riga corrente e successiva, con timer pallini prima di ogni
    // frase dopo una pausa sufficiente (non solo la prima).
    val idx = currentLineIndex(lines, t)
    val cur = lines.getOrNull(idx)
    val next = lines.getOrNull(idx + 1)
    val curActive = cur != null && t <= cur.effectiveEndMs + 600
    // La frase "in arrivo" è la prossima, o la prima se non è iniziata.
    val upcoming = if (curActive) next else (next ?: lines.firstOrNull())
    val prevEnd = if (curActive) cur!!.effectiveEndMs
        else (cur?.effectiveEndMs ?: 0L)
    val timerProgress = upcoming?.let {
        karaokeTimerProgress(t, it.startMs, prevEnd, style.timer)
    }
    if (lines.isNotEmpty()) {
        if (curActive) {
            drawLyricLineWords(canvas, cur!!, cx, h * 0.52f, w, h, t,
                style, dim = false)
        } else if (upcoming != null && upcoming.startMs - t > 3000) {
            // Pausa strumentale lunga: simbolo musicale, niente timer
            // finché l'attacco non si avvicina.
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(140, 255, 255, 255)
                textAlign = Paint.Align.CENTER; textSize = h * 0.07f
                setShadowLayer(8f, 0f, 2f, Color.BLACK)
            }
            canvas.drawText("♪ ♪ ♪", cx, h * 0.52f, p)
        }
        if (upcoming != null && upcoming !== cur) {
            val nextY = h * 0.66f
            val textW = drawLyricLineWords(canvas, upcoming, cx, nextY,
                w, h, t, style, dim = true,
                maxWidthFrac = if (timerProgress != null) 0.74f else 0.92f)
            if (timerProgress != null) {
                drawKaraokeTimer(canvas, cx, nextY, textW, w, h,
                    timerProgress, upcoming.startMs - t, style)
            }
        }
    } else if (lines.isEmpty()) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 255, 255, 255)
            textAlign = Paint.Align.CENTER; textSize = h * 0.04f
        }
        canvas.drawText("Nessun testo: cercalo o importalo", cx, h * 0.52f, p)
    }
    // Waveform + progresso in basso.
    if (style.showWaveform && peaksArr.isNotEmpty() && durationMs > 0) {
        val baseY = h * 0.90f; val maxBar = h * 0.07f
        val barW = w.toFloat() / peaksArr.size
        val played = (timeMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in peaksArr.indices) {
            val bh = max(2f, peaksArr[i] * maxBar)
            p.color = if (i.toFloat() / peaksArr.size <= played) style.accent
                      else Color.argb(110, 255, 255, 255)
            canvas.drawRect(i * barW, baseY - bh, (i + 1) * barW - 1f, baseY, p)
        }
    }
}

/**
 * Disegna una frase centrata e restituisce la larghezza del testo.
 * Con parole temporizzate l'evidenziazione segue i tempi reali parola
 * per parola (riempimento fluido dentro la parola); senza, resta la
 * stima progressiva sulla riga (LRC classico).
 */
private fun drawLyricLineWords(canvas: Canvas, line: LyricLine, cx: Float,
                               y: Float, w: Int, h: Int, tMs: Long,
                               style: KaraokeStyle, dim: Boolean,
                               maxWidthFrac: Float = 0.92f): Float {
    val text = line.text
    if (text.isBlank()) return 0f
    val maxW = w * maxWidthFrac
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT; isFakeBoldText = !dim
        textSize = h * if (dim) 0.042f else 0.058f
        setShadowLayer(8f, 0f, 2f, Color.BLACK)
    }
    while (p.measureText(text) > maxW && p.textSize > 12f) p.textSize *= 0.92f
    val totalW = p.measureText(text)
    val startX = cx - totalW / 2
    if (dim) {
        p.color = Color.argb(170, 255, 255, 255)
        canvas.drawText(text, startX, y, p)
        return totalW
    }
    if (line.words.isEmpty()) {
        // LRC per riga: evidenziazione stimata sull'intervallo frase.
        val end = line.effectiveEndMs
        val prog = if (end > line.startMs)
            ((tMs - line.startMs).toFloat() / (end - line.startMs))
                .coerceIn(0f, 1f) else 1f
        val splitX = startX + totalW * prog
        canvas.save()
        canvas.clipRect(0f, y - h * 0.09f, splitX, y + h * 0.04f)
        p.color = style.accent
        canvas.drawText(text, startX, y, p)
        canvas.restore()
        canvas.save()
        canvas.clipRect(splitX, y - h * 0.09f, w.toFloat(), y + h * 0.04f)
        p.color = Color.WHITE
        canvas.drawText(text, startX, y, p)
        canvas.restore()
        return totalW
    }
    // Parola per parola con tempi reali.
    val spaceW = p.measureText(" ")
    var x = startX
    for (word in line.words) {
        val ww = p.measureText(word.text)
        val fill = wordFillFraction(word, tMs)
        when {
            fill >= 1f -> {
                p.color = style.accent
                canvas.drawText(word.text, x, y, p)
            }
            fill <= 0f -> {
                p.color = Color.WHITE
                canvas.drawText(word.text, x, y, p)
            }
            else -> {
                p.color = Color.WHITE
                canvas.drawText(word.text, x, y, p)
                canvas.save()
                canvas.clipRect(x, y - h * 0.09f, x + ww * fill,
                    y + h * 0.04f)
                p.color = style.accent
                canvas.drawText(word.text, x, y, p)
                canvas.restore()
            }
        }
        x += ww + spaceW
    }
    return totalW
}

/**
 * Timer a 4 pallini con riempimento continuo e morbido (easing tipo
 * SuiteMotion Fluido) a sinistra, destra o entrambi i lati della
 * frase in arrivo; impulso finale all'attacco.
 */
private fun drawKaraokeTimer(canvas: Canvas, cx: Float, y: Float,
                             textW: Float, w: Int, h: Int,
                             progress: Float, remainMs: Long,
                             style: KaraokeStyle) {
    val rOut = max(6f, h * 0.016f)
    val spacing = rOut * 2.7f
    val groupW = spacing * 3
    val cy = y - rOut * 0.7f
    val sides = when (style.timer.position) {
        TimerPosition.SINISTRA -> listOf(true)
        TimerPosition.DESTRA -> listOf(false)
        TimerPosition.ENTRAMBI -> listOf(true, false)
        TimerPosition.NESSUNO -> emptyList()
    }
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    for (left in sides) {
        val firstX = if (left)
            max(rOut + 8f, cx - textW / 2 - groupW - spacing)
        else
            min(w - rOut - 8f - groupW, cx + textW / 2 + spacing)
        for (i in 0 until 4) {
            // A sinistra si riempie verso il testo, a destra speculare.
            val order = if (left) i else 3 - i
            val fill = timerDotFill(progress, order)
            val x = firstX + i * spacing
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(2f, h * 0.003f)
            p.color = Color.argb(140, 255, 255, 255)
            canvas.drawCircle(x, cy, rOut, p)
            if (fill > 0f) {
                val r = 2f + (rOut - 3f) * karaokeEase(fill)
                val alpha = (90 + 165 * fill).toInt().coerceIn(0, 255)
                p.style = Paint.Style.FILL
                p.color = Color.argb(alpha,
                    Color.red(style.accent), Color.green(style.accent),
                    Color.blue(style.accent))
                canvas.drawCircle(x, cy, r, p)
            }
        }
        if (remainMs <= 0) {
            // Impulso morbido all'attacco della frase.
            val pp = (1f + remainMs / 250f).coerceIn(0f, 1f)
            val r = rOut * 1.3f + h * 0.03f * karaokeEase(pp)
            val px = if (left) firstX + groupW else firstX
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(2f, h * 0.004f)
            p.color = Color.argb((200 * (1 - pp)).toInt().coerceIn(0, 255),
                Color.red(style.accent), Color.green(style.accent),
                Color.blue(style.accent))
            canvas.drawCircle(px, cy, r, p)
        }
    }
}

fun currentLineIndex(lines: List<LyricLine>, tMs: Long): Int {
    var idx = -1
    for (i in lines.indices) {
        if (lines[i].startMs <= tMs) idx = i else break
    }
    return idx
}

/** Export MP4 karaoke: frame Canvas sulla surface encoder + audio AAC. */
fun exportKaraoke(ctx: Context, audio: PcmAudio, lines: List<LyricLine>,
                  offsetMs: Long, style: KaraokeStyle,
                  onProgress: (Float) -> Unit,
                  cancelled: () -> Boolean): File {
    val encCap = encoderCapability(MediaFormat.MIMETYPE_VIDEO_AVC,
        style.width, style.height, style.fps)
    AppState.addLog("Encoder karaoke: ${encCap.describe()}")
    require(encCap.name != null) {
        "Encoder H.264 non presente su questo telefono" }
    require(encCap.supports) {
        "Encoder ${encCap.name} non supporta ${style.width}×" +
        "${style.height}@${style.fps} H.264 (max ${encCap.maxW}×" +
        "${encCap.maxH}" + (if (encCap.maxFps > 0) "@${encCap.maxFps}"
        else "") + "): abbassa qualità o fps" }
    val out = File(ctx.cacheDir, "karaoke_${System.nanoTime()}.mp4")
    val vFormat = MediaFormat.createVideoFormat(
        MediaFormat.MIMETYPE_VIDEO_AVC, style.width, style.height)
    vFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    vFormat.setInteger(MediaFormat.KEY_BIT_RATE, style.videoBitrateKbps * 1000)
    vFormat.setInteger(MediaFormat.KEY_FRAME_RATE, style.fps)
    vFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    if (Build.VERSION.SDK_INT >= 29)
        vFormat.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
    vFormat.setInteger(MediaFormat.KEY_PROFILE,
        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
    vFormat.setInteger(MediaFormat.KEY_LEVEL, when {
        style.width.toLong() * style.height * style.fps > 3840L * 2160 * 30 ->
            MediaCodecInfo.CodecProfileLevel.AVCLevel52
        style.width.toLong() * style.height > 1920L * 1080 ->
            MediaCodecInfo.CodecProfileLevel.AVCLevel51
        else -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
    })
    val vEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    vEnc.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val surface = vEnc.createInputSurface()
    vEnc.start()
    val aEnc = AudioEncoderTrack(MediaFormat.MIMETYPE_AUDIO_AAC,
        audio.sampleRate, audio.channels, style.audioBitrateKbps * 1000)
    val muxer = MediaMuxer(out.absolutePath,
        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxStarted = false
    val vWriter = MuxTrackWriter("video-karaoke", syntheticFps = style.fps)
    var vEncFormat: MediaFormat? = null
    val vPending = ArrayList<PendingSample>()
    val info = MediaCodec.BufferInfo()
    val peaksArr = peaks(audio, 160)
    val durationMs = (audio.durationSec * 1000).toLong()
    AppState.addLog("Export karaoke: audio ${audio.frames} frame " +
        "${audio.sampleRate}Hz/${audio.channels}ch durata " +
        "${durationMs}ms, ${style.width}x${style.height}@${style.fps}fps, " +
        "righe=${lines.size} offset=${offsetMs}ms")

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
                        buf.position(info.offset); buf.limit(info.offset + info.size)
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

    try {
        val pcm = pcmToBytes16(audio)
        val bpf = audio.channels * 2
        var audioFrame = 0
        val totalFrames = (durationMs * style.fps / 1000).toInt().coerceAtLeast(1)
        for (f in 0 until totalFrames) {
            if (cancelled()) throw InterruptedException("Annullato")
            val tMs = f * 1000L / style.fps
            val canvas = surface.lockCanvas(null)
            try {
                drawKaraokeFrame(canvas, style.width, style.height, tMs,
                    lines, offsetMs, peaksArr, durationMs, style)
            } finally { surface.unlockCanvasAndPost(canvas) }
            // Audio fino a questo istante.
            val target = min(audio.frames,
                ((tMs + 1000 / style.fps) * audio.sampleRate / 1000).toInt())
            while (audioFrame < target) {
                val n = min(audio.sampleRate / 2, target - audioFrame)
                aEnc.feed(pcm, audioFrame * bpf, n * bpf,
                    audioFrame * 1_000_000L / audio.sampleRate)
                audioFrame += n
            }
            drainVideo()
            if (muxStarted) aEnc.drain(muxer) else { aEnc.drain(null); tryStart() }
            if (f % 15 == 0) onProgress(f.toFloat() / totalFrames)
        }
        // Audio residuo + chiusura.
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
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        if (muxStarted) vWriter.write(muxer, buf, info)
                        else {
                            val arr = ByteArray(info.size); buf.get(arr)
                            vPending.add(PendingSample(0, arr,
                                info.presentationTimeUs, info.flags))
                        }
                    }
                    vEnc.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        vDone = true
                }
            }
        }
        tryStart()
        if (!muxStarted) throw IllegalStateException(
            "Encoder senza formato di uscita: export non supportato")
        flushPending(muxer, aEnc); aEnc.drain(muxer)
        AppState.addLog("Muxer fine: " + vWriter.summary() +
            " · " + aEnc.writer.summary())
        onProgress(1f)
    } finally {
        aEnc.release()
        runCatching { vEnc.stop() }; runCatching { vEnc.release() }
        runCatching { muxer.stop() }; runCatching { muxer.release() }
        surface.release()
    }
    AppState.addLog("Faststart MP4 karaoke: " +
        if (mp4Faststart(out)) "ok" else "non applicato, file valido")
    AppState.addLog("Karaoke esportato: ${style.width}×${style.height} " +
        "${style.fps}fps ${fmtSize(out.length())}")
    return out
}

// ---------- Rilevamento silenzio/intro karaoke (non distruttivo) ----------

enum class IntroKind { NESSUNO, SILENZIO, INTRO_BASSA }
data class IntroAnalysis(
    val startMs: Long,          // inizio proposto (primo suono - 150 ms)
    val endMs: Long,            // fine proposta (ultimo suono + 500 ms), 0 = intera
    val kind: IntroKind,
    val noiseDb: Double,
    val introPeakDb: Double,
)

/**
 * Analisi energia a finestre 50 ms con soglia adattiva sul rumore di fondo
 * (percentile 10). Distingue silenzio quasi zero (<-55 dBFS RMS) da intro
 * musicale bassa: in quel caso propone di tagliare solo il silenzio prima
 * dell'intro, mai l'intro stessa senza conferma esplicita dell'utente.
 */
fun analyzeIntro(a: PcmAudio): IntroAnalysis {
    val win = max(1, a.sampleRate / 20) // 50 ms
    val frames = a.frames
    if (frames < win * 4) return IntroAnalysis(0, 0, IntroKind.NESSUNO, -120.0, -120.0)
    val nWin = frames / win
    val rmsDb = DoubleArray(nWin)
    for (w in 0 until nWin) {
        var sum = 0.0
        val base = w * win
        for (f in 0 until win) for (c in 0 until a.channels) {
            val v = a.data[(base + f) * a.channels + c].toDouble()
            sum += v * v
        }
        val rms = kotlin.math.sqrt(sum / (win * a.channels))
        rmsDb[w] = if (rms <= 1e-9) -120.0 else 20 * kotlin.math.log10(rms)
    }
    val sorted = rmsDb.sortedArray()
    val noiseDb = sorted[(nWin / 10).coerceIn(0, nWin - 1)]
    val activityThresh = max(-50.0, noiseDb + 12.0)
    fun sustained(from: Int, thresh: Double): Boolean {
        var count = 0
        for (i in from until minOf(nWin, from + 6)) if (rmsDb[i] > thresh) count++
        return count >= 3
    }
    var firstActivity = -1
    for (w in 0 until nWin) if (rmsDb[w] > activityThresh && sustained(w, activityThresh)) {
        firstActivity = w; break
    }
    if (firstActivity < 0) return IntroAnalysis(0, 0, IntroKind.NESSUNO, noiseDb, -120.0)
    // Primo suono anche basso (sopra il silenzio quasi zero): il taglio
    // proposto si ferma lì, l'intro bassa non viene rimossa.
    var firstSound = firstActivity
    for (w in 0 until firstActivity) if (rmsDb[w] > -55.0 && sustained(w, -55.0)) {
        firstSound = w; break
    }
    var lastActivity = nWin - 1
    for (w in nWin - 1 downTo 0) if (rmsDb[w] > activityThresh) { lastActivity = w; break }
    val introPeakDb = if (firstActivity > 0)
        rmsDb.slice(0 until firstActivity).max() else -120.0
    val silenceMs = firstSound * 50L
    val kind = when {
        silenceMs < 800 && firstSound == firstActivity -> IntroKind.NESSUNO
        firstSound < firstActivity - 20 -> IntroKind.INTRO_BASSA
        silenceMs < 800 -> IntroKind.NESSUNO
        introPeakDb < -55.0 -> IntroKind.SILENZIO
        else -> IntroKind.INTRO_BASSA
    }
    val startMs = if (kind == IntroKind.NESSUNO) 0L
        else max(0L, silenceMs - 150L)
    val tailSilenceMs = (nWin - 1 - lastActivity) * 50L
    val endMs = if (tailSilenceMs > 1500)
        minOf(frames * 1000L / a.sampleRate, (lastActivity + 1) * 50L + 500L) else 0L
    return IntroAnalysis(startMs, endMs, kind, noiseDb, introPeakDb)
}

/**
 * Trasposizione karaoke (Fase 2): pitch shift ±12 semitoni a durata
 * invariata sul mix base+voce guida, motore locale WSOLA [PitchTempo].
 * Durata invariata => offset testo invariato (dichiarato in UI).
 * Picco oltre -0,1 dB normalizzato e dichiarato nel log.
 */
fun pitchShiftPcm(a: PcmAudio, semitones: Int): PcmAudio {
    if (semitones == 0) return a
    val out = PitchTempo.processInterleaved(
        a.data, a.channels, a.sampleRate, semitones, 1.0)
    var peak = 0f
    for (v in out) peak = max(peak, abs(v))
    if (peak > 0.99f) {
        val k = 0.99f / peak
        for (i in out.indices) out[i] *= k
        AppState.addLog("Karaoke trasposto ${if (semitones > 0) "+" else ""}" +
            "$semitones st: picco normalizzato a -0,1 dB (era " +
            "%.2f)".format(peak))
    } else {
        AppState.addLog("Karaoke trasposto ${if (semitones > 0) "+" else ""}" +
            "$semitones st: durata e offset testo invariati, picco " +
            "%.2f".format(peak))
    }
    return a.copy(data = out)
}
