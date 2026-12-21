package com.davide.videolibera.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.view.Surface
import com.davide.videolibera.AppState
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Dividi per Storie/Stato (v2.1.4).
 *
 * Perché il re-encode è SEMPRE necessario (dichiarato in UI):
 * il taglio senza ricodifica (stream copy) può partire solo da un
 * keyframe, quindi i confini cadrebbero dove capita: parti più
 * lunghe del limite della piattaforma e audio tagliato a caso.
 * Qui ogni parte è ricodificata MP4 H.264 + AAC con confini
 * accurati: video al fotogramma, audio al campione PCM decodificato
 * (silenzio di riempimento se la traccia audio inizia dopo o finisce
 * prima del video, mai buchi né sovrapposizioni tra una parte e la
 * successiva: la parte N+1 inizia esattamente dove finisce la N).
 *
 * Margine di sicurezza: le parti piene durano limite-0,1 s. Il
 * padding dell'ultimo frame AAC (~21 ms) e la durata dell'ultimo
 * fotogramma video possono allungare il contenitore di qualche
 * decina di ms: senza margine una parte "da 60,0 s" risulterebbe
 * 60,02 s e Instagram/WhatsApp potrebbero rifiutarla o ritagliarla
 * loro (perdendo audio). Con il margine nessuna parte supera il
 * limite e nessun audio va perso.
 */

enum class StoriesFraming(val label: String) {
    ORIGINALE("Originale"),
    VERTICALE_CROP("9:16 ritaglia (crop)"),
    VERTICALE_LETTERBOX("9:16 bande nere (letterbox)"),
}

/** Una parte pianificata: confini in ms sulla timeline sorgente. */
data class StoryPartPlan(
    val index: Int,          // 1-based
    val total: Int,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = endMs - startMs
}

data class StoryPartResult(
    val plan: StoryPartPlan,
    val file: File,               // copia cache (condivisione FileProvider)
    val savedUri: Uri,            // copia in Download/VideoLibera/Storie
    val savedPath: String,
    val displayName: String,
    val actualDurationMs: Long,   // durata reale misurata sul file prodotto
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val hasAudio: Boolean,
)

/** Durata con decimi: "0:59,9". I confini Storie non sono interi. */
fun fmtDurTenths(ms: Long): String {
    val tenths = (ms + 50) / 100
    return "%d:%02d,%d".format(tenths / 600, (tenths / 10) % 60, tenths % 10)
}

private const val STORY_GUARD_MS = 100L
private const val STORY_TINY_TAIL_MS = 2000L

/**
 * Piano delle parti: passi da limite-0,1 s, confini contigui.
 * Coda finale minuscola (<2 s): ridistribuita, mai una parte-lampo
 * che le piattaforme rifiutano — se ci sta in una parte in meno
 * entro il limite pieno si usa quel numero di parti pari, altrimenti
 * si dividono a metà le ultime due. Le durate reali sono sempre
 * quelle mostrate in anteprima.
 */
fun planStoryParts(durationMs: Long, limitSec: Int): List<StoryPartPlan> {
    require(limitSec > 0) { "Limite parte non valido: $limitSec s" }
    require(durationMs > 0) { "Durata video sconosciuta o zero" }
    val limitMs = limitSec * 1000L
    val stepMs = limitMs - STORY_GUARD_MS
    val bounds = mutableListOf<Long>()
    if (durationMs <= stepMs) {
        bounds += durationMs
    } else {
        val n = ceil(durationMs.toDouble() / stepMs).toInt()
        val lastMs = durationMs - (n - 1) * stepMs
        when {
            lastMs >= STORY_TINY_TAIL_MS -> {
                for (i in 1 until n) bounds += i * stepMs
                bounds += durationMs
            }
            n > 1 && durationMs / (n - 1) <= limitMs -> {
                // Es. 180,0 s con limite 60: 3 parti da 60,0 invece
                // di 59,9+59,9+59,9+0,3. Qui il margine salta: la
                // durata contenitore può sforare di ~20 ms, dichiarato
                // in anteprima dalle durate mostrate.
                for (i in 1 until n - 1)
                    bounds += (durationMs * i + (n - 2) / 2) / (n - 1)
                bounds += durationMs
            }
            else -> {
                for (i in 1 until n - 1) bounds += i * stepMs
                val restStart = (n - 2) * stepMs
                bounds += restStart + (durationMs - restStart) / 2
                bounds += durationMs
            }
        }
    }
    val plans = ArrayList<StoryPartPlan>(bounds.size)
    var start = 0L
    for ((i, end) in bounds.withIndex()) {
        plans += StoryPartPlan(i + 1, bounds.size, start, end)
        start = end
    }
    return plans
}

/** Dimensioni di uscita: mai upscale, lato lungo max 1920 (originale)
 *  o canvas max 1080×1920 (verticale). Dimensioni pari per H.264. */
fun storiesOutputSize(info: MediaInfo, framing: StoriesFraming): Pair<Int, Int> {
    val dw = if (info.displayW > 0) info.displayW else 1280
    val dh = if (info.displayH > 0) info.displayH else 720
    fun even(v: Int) = (v / 2 * 2).coerceAtLeast(2)
    return when (framing) {
        StoriesFraming.ORIGINALE -> {
            val k = min(1f, 1920f / max(dw, dh))
            even((dw * k).roundToLong().toInt()) to
                even((dh * k).roundToLong().toInt())
        }
        StoriesFraming.VERTICALE_CROP -> {
            // Regione centrale 9:16 della sorgente, senza upscale.
            val cropW = min(dw.toFloat(), dh * 9f / 16f)
            val w = even(min(1080f, cropW).roundToLong().toInt())
            w to even((w * 16f / 9f).roundToLong().toInt())
        }
        StoriesFraming.VERTICALE_LETTERBOX -> {
            val w = even(min(1080f,
                max(dw.toFloat(), dh * 9f / 16f)).roundToLong().toInt())
            w to even((w * 16f / 9f).roundToLong().toInt())
        }
    }
}

fun storiesFps(info: MediaInfo): Int =
    info.fps.roundToIntCompat().coerceIn(1, 60).let { if (it <= 1) 30 else it }

private fun Float.roundToIntCompat(): Int = kotlin.math.round(this).toInt()

fun storiesVideoKbps(info: MediaInfo, framing: StoriesFraming): Int {
    val (w, h) = storiesOutputSize(info, framing)
    return recommendedVideoKbps(w, h, storiesFps(info), false)
        .coerceIn(800, 16000)
}

const val STORIES_AUDIO_KBPS = 192

/** Stima byte totali (cache + copia Download = doppio spazio). */
fun storiesEstimateBytes(info: MediaInfo, framing: StoriesFraming): Long {
    val kbps = storiesVideoKbps(info, framing) +
        if (info.hasAudio) STORIES_AUDIO_KBPS else 0
    return kbps * 1000L / 8 * max(1L, info.durationMs) / 1000
}

/**
 * Divide [info] secondo il piano e salva ogni parte in
 * Download/VideoLibera/Storie appena è pronta (se un errore o un
 * annulla interrompe a metà, le parti già fatte restano salvate e
 * vengono restituite via [onPartDone]; la parte in corso viene
 * cancellata, mai salvata a metà).
 *
 * @throws IllegalStateException con messaggio chiaro (parte N inclusa)
 * @throws InterruptedException se annullato
 */
fun splitForStories(
    ctx: Context,
    info: MediaInfo,
    limitSec: Int,
    presetLabel: String,
    framing: StoriesFraming,
    onProgress: (Float, String) -> Unit,
    cancelled: () -> Boolean,
    onPartDone: (StoryPartResult) -> Unit,
): List<StoryPartResult> {
    require(info.hasVideo) {
        "Serve un video: ${info.name} non ha una traccia video" }
    require(info.durationMs > 0) {
        "Durata di ${info.name} non leggibile: divisione non possibile" }
    validateInputDecoders(info)
    val (outW, outH) = storiesOutputSize(info, framing)
    val fps = storiesFps(info)
    val videoKbps = storiesVideoKbps(info, framing)
    val encCap = encoderCapability(MediaFormat.MIMETYPE_VIDEO_AVC,
        outW, outH, fps)
    AppState.addLog("Storie/Stato: ${info.name} ${info.summary()} " +
        "rot=${info.rotation} preset=$presetLabel limite=${limitSec}s " +
        "inquadratura=${framing.label} uscita ${outW}x$outH@$fps " +
        "H.264 ${videoKbps}kbps" +
        (if (info.hasAudio) " + AAC ${STORIES_AUDIO_KBPS}kbps"
         else " senza traccia audio sorgente") +
        " (re-encode per confini accurati)")
    AppState.addLog("Encoder video Storie: ${encCap.describe()}")
    require(encCap.name != null) {
        "Encoder H.264 non presente su questo telefono: " +
            "divisione Storie non possibile" }
    require(encCap.supports) {
        "Encoder ${encCap.name} non supporta ${outW}×${outH}@$fps " +
            "(max ${encCap.maxW}×${encCap.maxH}" +
            (if (encCap.maxFps > 0) "@${encCap.maxFps}" else "") +
            "): prova l'inquadratura originale o un video più piccolo" }
    if (info.hasAudio) require(
        encoderCapability(MediaFormat.MIMETYPE_AUDIO_AAC).name != null) {
        "Encoder AAC non presente su questo telefono: non divido " +
            "perdendo l'audio in silenzio" }

    val plans = planStoryParts(info.durationMs, limitSec)
    AppState.addLog("Storie/Stato: piano ${plans.size} parti: " +
        plans.joinToString(", ") {
            "${it.index} ${fmtDurTenths(it.startMs)}–" +
                "${fmtDurTenths(it.endMs)} (${fmtDurTenths(it.durationMs)})"
        })

    // Spazio: file cache + copia in Download per ogni parte.
    val estimate = storiesEstimateBytes(info, framing)
    val free = runCatching {
        StatFs(ctx.cacheDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)
    AppState.addLog("Storie/Stato: stima ~${fmtSize(estimate)} " +
        "(×2 con la copia in Download), liberi ${fmtSize(free)}")
    require(free > estimate * 2 + 50_000_000L) {
        "Spazio insufficiente: servono circa " +
            "${fmtSize(estimate * 2)} liberi (parti in cache + copia " +
            "in Download/VideoLibera/Storie), disponibili " +
            fmtSize(free) }

    val base = info.name.substringBeforeLast('.')
        .replace(Regex("""[^\p{L}\p{N} _\-]"""), "_").trim()
        .take(70).ifBlank { "video" }
    val width = max(2, plans.size.toString().length)
    val sessionDir = File(ctx.cacheDir,
        "stories/${System.currentTimeMillis()}").apply { mkdirs() }
    val results = mutableListOf<StoryPartResult>()

    for (plan in plans) {
        if (cancelled()) throw InterruptedException(
            "Annullato dopo ${results.size}/${plans.size} parti")
        val phase = "Parte ${plan.index}/${plan.total} " +
            "(${fmtDurTenths(plan.startMs)}–${fmtDurTenths(plan.endMs)})"
        onProgress((plan.index - 1).toFloat() / plan.total, phase)
        val displayName = "$base - parte " +
            plan.index.toString().padStart(width, '0') +
            " di ${plan.total}.mp4"
        val partFile = File(sessionDir, displayName)
        try {
            encodeStoryPart(ctx, info, plan, framing, outW, outH, fps,
                videoKbps, partFile,
                onProgress = { p ->
                    onProgress((plan.index - 1 + p) / plan.total, phase)
                },
                cancelled = cancelled)
            // Verifica reale sul file prodotto, mai fidarsi del piano.
            val outInfo = probe(ctx, Uri.fromFile(partFile))
            require(outInfo.hasVideo && partFile.length() > 0) {
                "parte prodotta senza video" }
            require(!info.hasAudio || outInfo.hasAudio) {
                "parte prodotta senza audio (sorgente con audio): " +
                    "scartata per non perdere audio in silenzio" }
            if (outInfo.durationMs > limitSec * 1000L + 250L)
                AppState.addLog("Storie/Stato AVVISO parte " +
                    "${plan.index}: durata reale " +
                    "${fmtDurTenths(outInfo.durationMs)} sopra il " +
                    "limite ${limitSec}s (contenitore/encoder): " +
                    "la piattaforma potrebbe ritagliarla")
            val saved = saveToDownloadsDetailed(ctx, partFile,
                displayName, "video/mp4",
                subfolder = "VideoLibera/Storie")
            val result = StoryPartResult(
                plan = plan, file = partFile, savedUri = saved.uri,
                savedPath = saved.path, displayName = saved.displayName,
                actualDurationMs = outInfo.durationMs,
                width = outInfo.displayW, height = outInfo.displayH,
                sizeBytes = partFile.length(),
                hasAudio = outInfo.hasAudio)
            results += result
            onPartDone(result)
            AppState.addLog("Storie/Stato parte ${plan.index}/" +
                "${plan.total} salvata: ${saved.path} " +
                "durata reale ${fmtDurTenths(outInfo.durationMs)} " +
                "${outInfo.displayW}x${outInfo.displayH} " +
                fmtSize(partFile.length()) +
                if (outInfo.hasAudio) " con audio" else " senza audio")
            onProgress(plan.index.toFloat() / plan.total,
                "Parte ${plan.index}/${plan.total} salvata")
        } catch (e: InterruptedException) {
            partFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            if (cancelled()) throw InterruptedException(
                "Annullato durante la parte ${plan.index}")
            AppState.addLog("Storie/Stato parte ${plan.index}/" +
                "${plan.total} fallita: ${e.javaClass.simpleName}: " +
                e.message)
            throw IllegalStateException(
                "Parte ${plan.index}/${plan.total} non riuscita: " +
                    (e.message ?: e.javaClass.simpleName) +
                    if (results.isNotEmpty())
                        ". Le ${results.size} parti già fatte sono " +
                            "salvate in Download/VideoLibera/Storie"
                    else "", e)
        }
    }
    onProgress(1f, "Fatto: ${results.size} parti")
    return results
}

/**
 * Ricodifica una singola parte con confini accurati.
 * Video: seek al keyframe precedente, fotogrammi prima dell'inizio
 * scartati (quello a cavallo del confine mostrato da t=0), fotogrammi
 * con PTS >= fine esclusi (sono della parte successiva); input
 * alimentato con 2 s di lookahead perché con i B-frame i campioni
 * arrivano in ordine di decodifica, non di presentazione.
 * Audio: PCM del solo segmento, taglio al campione, riempimento di
 * silenzio dove la traccia non copre il segmento (sync preservata).
 */
private fun encodeStoryPart(
    ctx: Context, info: MediaInfo, plan: StoryPartPlan,
    framing: StoriesFraming, outW: Int, outH: Int, fps: Int,
    videoKbps: Int, out: File,
    onProgress: (Float) -> Unit, cancelled: () -> Boolean,
) {
    val startUs = plan.startMs * 1000
    val endUs = plan.endMs * 1000
    val durUs = max(1L, endUs - startUs)

    // --- audio del segmento (null = sorgente senza audio) ---
    val audioPcm: PcmAudio? = if (info.hasAudio) {
        val seg = decodeAudioSegment(ctx, info, plan.startMs,
            plan.endMs, cancelled)
        normalizeStoryAudio(seg)
    } else null
    if (cancelled()) throw InterruptedException("Annullato")

    // --- video ---
    val extractor = MediaExtractor()
    extractor.setDataSource(ctx, info.uri, null)
    var vTrack = -1
    var vFormat: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val f = extractor.getTrackFormat(i)
        val m = f.getString(MediaFormat.KEY_MIME) ?: ""
        if (m.startsWith("video/")) { vTrack = i; vFormat = f; break }
    }
    require(vTrack >= 0 && vFormat != null) {
        "Nessuna traccia video nel file" }
    val vf = vFormat!!
    if (Build.VERSION.SDK_INT >= 24 &&
        vf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
        val transfer = runCatching {
            vf.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
        }.getOrDefault(0)
        if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
            transfer == MediaFormat.COLOR_TRANSFER_HLG)
            AppState.addLog("Storie/Stato: sorgente HDR " +
                "(transfer=$transfer): l'uscita è SDR, la resa dei " +
                "colori dipende dal decoder del telefono")
    }
    extractor.selectTrack(vTrack)
    if (startUs > 0) extractor.seekTo(startUs,
        MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

    val encFormat = MediaFormat.createVideoFormat(
        MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH)
    encFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    encFormat.setInteger(MediaFormat.KEY_BIT_RATE, videoKbps * 1000)
    encFormat.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
    encFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    if (Build.VERSION.SDK_INT >= 29)
        encFormat.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
    encFormat.setInteger(MediaFormat.KEY_PROFILE,
        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
    encFormat.setInteger(MediaFormat.KEY_LEVEL, when {
        outW.toLong() * outH * fps > 1920L * 1080 * 30 ->
            MediaCodecInfo.CodecProfileLevel.AVCLevel51
        else -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
    })

    val vEnc = MediaCodec.createEncoderByType(
        MediaFormat.MIMETYPE_VIDEO_AVC)
    var gl: GlPipeline? = null
    var surfaceTexture: SurfaceTexture? = null
    var decSurface: Surface? = null
    var encSurface: Surface? = null
    var vDec: MediaCodec? = null
    var aEnc: AudioEncoderTrack? = null
    var muxer: MediaMuxer? = null
    var ok = false
    try {
        vEnc.configure(encFormat, null, null,
            MediaCodec.CONFIGURE_FLAG_ENCODE)
        val encSurf = vEnc.createInputSurface()
            .also { encSurface = it }
        vEnc.start()
        val glPipe = GlPipeline(encSurf).also { gl = it }
        val st = SurfaceTexture(glPipe.textureId())
            .also { surfaceTexture = it }
        decSurface = Surface(st)
        val dec = MediaCodec.createDecoderByType(
            vf.getString(MediaFormat.KEY_MIME)!!)
            .also { vDec = it }
        dec.configure(vf, decSurface, null, 0)
        dec.start()

        val audioEnc = audioPcm?.let {
            AudioEncoderTrack(MediaFormat.MIMETYPE_AUDIO_AAC,
                it.sampleRate, it.channels, STORIES_AUDIO_KBPS * 1000)
        }.also { aEnc = it }
        val mux = MediaMuxer(out.absolutePath,
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            .also { muxer = it }
        var muxStarted = false
        val vWriter = MuxTrackWriter("video-storie-${plan.index}")
        var vEncFormat: MediaFormat? = null
        val vPending = ArrayList<PendingSample>()
        val encInfo = MediaCodec.BufferInfo()
        val decInfo = MediaCodec.BufferInfo()
        val texMatrix = FloatArray(16)
        val srcAspect = if (info.displayH > 0)
            info.displayW.toFloat() / info.displayH else 16f / 9f
        val fillCrop = framing == StoriesFraming.VERTICALE_CROP

        fun tryStartMuxer() {
            if (muxStarted || vEncFormat == null) return
            if (audioEnc != null && audioEnc.format == null) return
            vWriter.attach(mux, vEncFormat!!)
            audioEnc?.attachMuxer(mux)
            mux.start(); muxStarted = true
            vWriter.writePending(mux, vPending)
            if (audioEnc != null) flushPending(mux, audioEnc)
        }

        fun drainVideoEncoder() {
            while (true) {
                val idx = vEnc.dequeueOutputBuffer(encInfo, 0)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        vEncFormat = vEnc.outputFormat; tryStartMuxer()
                    }
                    idx >= 0 -> {
                        if (encInfo.size > 0 && encInfo.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buf = vEnc.getOutputBuffer(idx)!!
                            buf.position(encInfo.offset)
                            buf.limit(encInfo.offset + encInfo.size)
                            if (muxStarted)
                                vWriter.write(mux, buf, encInfo)
                            else {
                                val arr = ByteArray(encInfo.size)
                                buf.get(arr)
                                vPending.add(PendingSample(0, arr,
                                    encInfo.presentationTimeUs,
                                    encInfo.flags))
                            }
                        }
                        vEnc.releaseOutputBuffer(idx, false)
                    }
                    else -> return
                }
            }
        }

        val audioBytes = audioPcm?.let { pcmToBytes16(it) }
        var audioFrame = 0
        fun feedAudio(upToSec: Double) {
            if (audioPcm == null || audioEnc == null ||
                audioBytes == null) return
            val target = min(audioPcm.frames,
                (upToSec * audioPcm.sampleRate).toInt())
            val bpf = audioPcm.channels * 2
            while (audioFrame < target) {
                val n = min(audioPcm.sampleRate / 2,
                    target - audioFrame)
                audioEnc.feed(audioBytes, audioFrame * bpf, n * bpf,
                    audioFrame * 1_000_000L / audioPcm.sampleRate)
                audioFrame += n
            }
            if (muxStarted) audioEnc.drain(mux)
            else { audioEnc.drain(null); tryStartMuxer() }
        }

        val frameDurUs = 1_000_000L / fps
        var nextPtsUs = 0L
        var inputDone = false
        var outputDone = false
        var rendered = 0
        var firstRenderedPtsUs = -1L
        var stall = 0
        var guard = 0
        while (!outputDone && guard++ < 4_000_000) {
            if (cancelled()) throw InterruptedException("Annullato")
            var progressed = false
            if (!inputDone) {
                val idx = dec.dequeueInputBuffer(10_000)
                if (idx >= 0) {
                    progressed = true
                    val buf = dec.getInputBuffer(idx)!!
                    val size = extractor.readSampleData(buf, 0)
                    val pts = extractor.sampleTime
                    // Lookahead B-frame: campioni con PTS oltre la
                    // fine possono servire a decodificare fotogrammi
                    // prima della fine; l'output oltre fine è scartato.
                    if (size < 0 || pts >= endUs + 2_000_000L) {
                        dec.queueInputBuffer(idx, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(idx, 0, size, pts, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = dec.dequeueOutputBuffer(decInfo, 10_000)
            if (outIdx >= 0) {
                progressed = true
                val relUs = decInfo.presentationTimeUs - startUs
                val isEos = decInfo.flags and
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val render = decInfo.size > 0 &&
                    relUs >= -frameDurUs && relUs < durUs &&
                    relUs >= nextPtsUs - frameDurUs / 2
                if (render) {
                    val outPts = max(0L, relUs)
                    if (rendered == 0 && outPts > frameDurUs) {
                        // Buco video a inizio parte (traccia che
                        // parte dopo): fotogramma nero a t=0, così
                        // audio e video restano sincronizzati.
                        glPipe.drawBlack(outW, outH)
                        glPipe.swap(0L)
                        AppState.addLog("Storie/Stato parte " +
                            "${plan.index}: primo fotogramma a " +
                            "${outPts / 1000}ms, nero iniziale inserito")
                    }
                    dec.releaseOutputBuffer(outIdx, true)
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                    glPipe.draw(texMatrix, outW, outH, srcAspect,
                        info.rotation % 360, fillCrop)
                    glPipe.swap(outPts * 1000)
                    if (firstRenderedPtsUs < 0)
                        firstRenderedPtsUs = outPts
                    rendered++
                    nextPtsUs = outPts + frameDurUs
                    feedAudio(outPts / 1e6)
                    drainVideoEncoder()
                    onProgress((outPts.toFloat() / durUs)
                        .coerceIn(0f, 1f))
                } else {
                    dec.releaseOutputBuffer(outIdx, false)
                }
                if (isEos) outputDone = true
            }
            drainVideoEncoder()
            if (progressed) stall = 0 else if (++stall > 600)
                throw IllegalStateException(
                    "Decoder video bloccato nella parte " +
                        "${plan.index} (formato non gestito dal " +
                        "telefono o file protetto/danneggiato)")
        }
        if (rendered == 0) {
            // Traccia video finita prima di questa parte ma audio
            // presente: nero + audio, mai perdere l'audio.
            AppState.addLog("Storie/Stato parte ${plan.index}: " +
                "nessun fotogramma video nel segmento, uso nero " +
                "per conservare l'audio")
            glPipe.drawBlack(outW, outH); glPipe.swap(0L)
            glPipe.drawBlack(outW, outH)
            glPipe.swap(max(0L, durUs - frameDurUs) * 1000)
            rendered = 2
        }
        AppState.addLog("Storie/Stato parte ${plan.index}: " +
            "$rendered fotogrammi, primo a " +
            "${firstRenderedPtsUs / 1000}ms")

        vEnc.signalEndOfInputStream()
        var vDone = false
        var guard2 = 0
        while (!vDone && guard2++ < 2000) {
            if (cancelled()) throw InterruptedException("Annullato")
            val idx = vEnc.dequeueOutputBuffer(encInfo, 10_000)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    vEncFormat = vEnc.outputFormat; tryStartMuxer()
                }
                idx >= 0 -> {
                    if (encInfo.size > 0 && encInfo.flags and
                        MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = vEnc.getOutputBuffer(idx)!!
                        buf.position(encInfo.offset)
                        buf.limit(encInfo.offset + encInfo.size)
                        if (muxStarted)
                            vWriter.write(mux, buf, encInfo)
                        else {
                            val arr = ByteArray(encInfo.size)
                            buf.get(arr)
                            vPending.add(PendingSample(0, arr,
                                encInfo.presentationTimeUs,
                                encInfo.flags))
                        }
                    }
                    vEnc.releaseOutputBuffer(idx, false)
                    if (encInfo.flags and
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        vDone = true
                }
            }
        }
        feedAudio(Double.MAX_VALUE / 2)
        audioEnc?.finish()
        tryStartMuxer()
        if (!muxStarted) throw IllegalStateException(
            "Encoder senza formato di uscita nella parte " +
                "${plan.index}: combinazione non supportata")
        if (audioEnc != null) {
            flushPending(mux, audioEnc); audioEnc.drain(mux)
        }
        AppState.addLog("Storie/Stato parte ${plan.index} muxer: " +
            vWriter.summary() +
            (audioEnc?.let { " · " + it.writer.summary() } ?: ""))
        ok = true
        onProgress(1f)
    } finally {
        runCatching { vDec?.stop() }; runCatching { vDec?.release() }
        runCatching { vEnc.stop() }; runCatching { vEnc.release() }
        aEnc?.release()
        runCatching { muxer?.stop() }; runCatching { muxer?.release() }
        gl?.release()
        runCatching { decSurface?.release() }
        runCatching { surfaceTexture?.release() }
        runCatching { encSurface?.release() }
        extractor.release()
        if (!ok) out.delete()
    }
    if (ok) {
        val fs = mp4Faststart(out)
        AppState.addLog("Storie/Stato parte ${plan.index} faststart " +
            "(moov davanti): " + if (fs) "ok"
            else "non applicato, file comunque valido")
    }
}

/** 44,1/48 kHz restano (accettati da Instagram/WhatsApp, niente
 *  resample pesante); mono -> stereo; altro -> 48 kHz stereo. */
private fun normalizeStoryAudio(seg: PcmAudio): PcmAudio = when {
    seg.channels == 2 &&
        (seg.sampleRate == 44100 || seg.sampleRate == 48000) -> seg
    seg.channels == 1 &&
        (seg.sampleRate == 44100 || seg.sampleRate == 48000) -> {
        val out = FloatArray(seg.frames * 2)
        for (f in 0 until seg.frames) {
            out[f * 2] = seg.data[f]; out[f * 2 + 1] = seg.data[f]
        }
        PcmAudio(seg.name, seg.sampleRate, 2, out)
    }
    else -> convertAudio(seg, 48000, 2)
}

/**
 * Decodifica SOLO il segmento [startMs, endMs) della traccia audio,
 * taglio al campione: buffer PCM di durata esatta del segmento,
 * campioni posizionati dal loro PTS (offset relativo all'inizio),
 * silenzio dove la traccia non copre. Niente decodifica dell'intero
 * file a ogni parte (RAM e tempo proporzionali alla parte).
 */
private fun decodeAudioSegment(
    ctx: Context, info: MediaInfo, startMs: Long, endMs: Long,
    cancelled: () -> Boolean,
): PcmAudio {
    val extractor = MediaExtractor()
    extractor.setDataSource(ctx, info.uri, null)
    var track = -1
    var format: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val f = extractor.getTrackFormat(i)
        val m = f.getString(MediaFormat.KEY_MIME) ?: ""
        if (m.startsWith("audio/")) { track = i; format = f; break }
    }
    require(track >= 0 && format != null) {
        "Traccia audio sparita durante la divisione" }
    val fmt = format!!
    val mime = fmt.getString(MediaFormat.KEY_MIME)!!
    val sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val srcCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        .coerceAtLeast(1)
    val outCh = min(2, srcCh)
    val trackDurUs = if (fmt.containsKey(MediaFormat.KEY_DURATION))
        fmt.getLong(MediaFormat.KEY_DURATION) else 0L
    val exactFrames = ((endMs - startMs) * sr / 1000).toInt()
        .coerceAtLeast(1)
    val data = FloatArray(exactFrames * outCh)
    extractor.selectTrack(track)
    if (startMs > 0) extractor.seekTo(startMs * 1000,
        MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

    val codec = try {
        MediaCodec.createDecoderByType(mime)
    } catch (e: Exception) {
        extractor.release()
        throw IllegalStateException(
            "Nessun decoder audio per $mime su questo telefono: " +
                "non divido perdendo l'audio (${e.message})")
    }
    var floatOut = false
    var decCh = srcCh
    var placedFrames = 0L
    var producedAny = false
    val bufInfo = MediaCodec.BufferInfo()
    try {
        codec.configure(fmt, null, null, 0)
        codec.start()
        var inputDone = false
        var outputDone = false
        var stall = 0
        var guard = 0
        while (!outputDone && guard++ < 2_000_000) {
            if (cancelled()) throw InterruptedException("Annullato")
            var progressed = false
            if (!inputDone) {
                val idx = codec.dequeueInputBuffer(10_000)
                if (idx >= 0) {
                    progressed = true
                    val buf = codec.getInputBuffer(idx)!!
                    val size = extractor.readSampleData(buf, 0)
                    val pts = extractor.sampleTime
                    if (size < 0 || pts >= endMs * 1000) {
                        codec.queueInputBuffer(idx, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(idx, 0, size, pts, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(bufInfo, 10_000)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    progressed = true
                    val of = codec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                        decCh = of.getInteger(
                            MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    floatOut = of.containsKey(
                        MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                        android.media.AudioFormat.ENCODING_PCM_FLOAT
                }
                outIdx >= 0 -> {
                    progressed = true
                    if (bufInfo.size > 0) {
                        producedAny = true
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(bufInfo.offset)
                        buf.limit(bufInfo.offset + bufInfo.size)
                        buf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val raw: FloatArray = if (floatOut) {
                            val fb = buf.asFloatBuffer()
                            FloatArray(fb.remaining()).also { fb.get(it) }
                        } else {
                            val sb = buf.asShortBuffer()
                            FloatArray(sb.remaining()) {
                                sb.get(it) / 32768f
                            }
                        }
                        val framesIn = raw.size / max(1, decCh)
                        // Offset del primo campione del buffer
                        // rispetto all'inizio parte, al campione.
                        val offset0 = ((bufInfo.presentationTimeUs -
                            startMs * 1000) * sr / 1_000_000.0)
                            .roundToLong()
                        for (f in 0 until framesIn) {
                            val dst = offset0 + f
                            if (dst < 0 || dst >= exactFrames) continue
                            val base = f * decCh
                            fun ch(c: Int): Float {
                                val v = raw[base + min(c, decCh - 1)]
                                return if (v.isFinite()) v else 0f
                            }
                            when {
                                outCh == 1 -> data[dst.toInt()] = ch(0)
                                decCh >= 6 -> {
                                    // 5.1 FL FR FC LFE BL BR: centro
                                    // in entrambi, LFE scartato.
                                    data[dst.toInt() * 2] =
                                        (ch(0) + 0.7f * ch(2) +
                                            0.5f * ch(4)) * 0.6f
                                    data[dst.toInt() * 2 + 1] =
                                        (ch(1) + 0.7f * ch(2) +
                                            0.5f * ch(5)) * 0.6f
                                }
                                decCh > 2 -> {
                                    var l = 0f; var r = 0f
                                    var nl = 0; var nr = 0
                                    for (c in 0 until decCh) {
                                        if (c % 2 == 0) { l += ch(c); nl++ }
                                        else { r += ch(c); nr++ }
                                    }
                                    data[dst.toInt() * 2] =
                                        l / max(1, nl)
                                    data[dst.toInt() * 2 + 1] =
                                        r / max(1, nr)
                                }
                                else -> {
                                    data[dst.toInt() * 2] = ch(0)
                                    data[dst.toInt() * 2 + 1] = ch(1)
                                }
                            }
                            placedFrames++
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (bufInfo.flags and
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        outputDone = true
                }
            }
            if (progressed) stall = 0 else if (++stall > 600)
                throw IllegalStateException(
                    "Decoder audio bloccato ($mime): parte non " +
                        "prodotta per non perdere audio in silenzio")
        }
    } finally {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        extractor.release()
    }
    val segmentOverlapsAudio = trackDurUs <= 0 ||
        startMs * 1000 < trackDurUs
    require(producedAny || !segmentOverlapsAudio) {
        "Audio $mime non decodificato in questo segmento: " +
            "divisione fermata per non perdere audio in silenzio" }
    AppState.addLog("Storie/Stato audio segmento " +
        "${fmtDurTenths(startMs)}–${fmtDurTenths(endMs)}: " +
        "$placedFrames/$exactFrames campioni posizionati " +
        "($sr Hz, $srcCh canali sorgente" +
        (if (placedFrames < exactFrames)
            ", resto silenzio di sync" else "") + ")")
    return PcmAudio(info.name, sr, outCh, data)
}

/**
 * Miniature di anteprima: un fotogramma per parte (a ~1 s dall'inizio
 * o a metà se la parte è corta), ridotto e ruotato come a schermo.
 * Consegnate una a una via [onThumb] (indice 0-based); errori di
 * singola miniatura = null, mai blocco dell'anteprima.
 */
fun storyThumbnails(
    ctx: Context, info: MediaInfo, plans: List<StoryPartPlan>,
    cancelled: () -> Boolean,
    onThumb: (Int, Bitmap?) -> Unit,
) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(ctx, info.uri)
        val rotation = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: info.rotation
        for ((i, plan) in plans.withIndex()) {
            if (cancelled()) return
            val atMs = plan.startMs +
                min(1000L, plan.durationMs / 2)
            val bmp = runCatching {
                val frame = retriever.getFrameAtTime(atMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return@runCatching null
                val rotated = if (rotation % 360 != 0) {
                    val m = Matrix().apply {
                        postRotate(rotation.toFloat())
                    }
                    Bitmap.createBitmap(frame, 0, 0, frame.width,
                        frame.height, m, true).also {
                        if (it !== frame) frame.recycle()
                    }
                } else frame
                val targetW = 192
                if (rotated.width <= targetW) rotated
                else {
                    val targetH = max(2,
                        rotated.height * targetW / rotated.width)
                    Bitmap.createScaledBitmap(rotated, targetW,
                        targetH, true).also {
                        if (it !== rotated) rotated.recycle()
                    }
                }
            }.onFailure {
                AppState.addLog("Miniatura Storie parte " +
                    "${plan.index} non riuscita: ${it.message}")
            }.getOrNull()
            onThumb(i, bmp)
        }
    } catch (e: Exception) {
        AppState.addLog("Miniature Storie non disponibili: " +
            "${e.javaClass.simpleName}: ${e.message}")
        plans.indices.forEach { onThumb(it, null) }
    } finally {
        runCatching { retriever.release() }
    }
}
