package com.davide.videolibera.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.davide.videolibera.AppState
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.HttpResponseException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import com.grack.nanojson.JsonObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Download YouTube tramite NewPipeExtractor (GPL-3.0, stessa licenza
 * dell'app; libreria di NewPipe, mantenuta attivamente). Nessun account,
 * nessun cookie, nessun bypass DRM/login/età/regione: se YouTube chiede
 * login o verifica, l'errore viene mostrato com'è.
 *
 * Limite onesto: le firme/client di YouTube cambiano; se un domani
 * l'analisi smette di funzionare serve aggiornare la libreria in una
 * nuova versione dell'app.
 *
 * HDR: NewPipeExtractor (anche v0.27.2, provato) scarta gli itag HDR VP9
 * Profile 2 330-337 e AV1 694-702 perché assenti dalla sua tabella
 * itag, anche quando il client VisionOS li restituisce con URL diretti
 * e colorInfo BT.2020/PQ o HLG. Perciò, dopo StreamInfo, leggiamo la
 * stessa risposta VisionOS grezza tramite l'helper pubblico della
 * libreria e integriamo i formati video che l'extractor ha scartato.
 * Nessun account, cookie o bypass: solo URL diretti già restituiti;
 * i formati con signatureCipher/cipher vengono ignorati e loggati.
 */

enum class YtKind { VIDEO_ONLY, MUXED, AUDIO }

data class YtFormat(
    val itag: Int,
    val kind: YtKind,
    val url: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val codec: String?,
    val bitrateBps: Int,
    val sizeBytes: Long,       // reale se dichiarata, stimata se sizeEstimated
    val sizeEstimated: Boolean,
    val hdr: Boolean,
    val audioTrackName: String?,
    val audioLocale: String?,
    val mimeType: String? = null,
    val qualityLabel: String? = null,
    val colorPrimaries: String? = null,
    val colorTransfer: String? = null,
    val colorMatrix: String? = null,
    val hdrType: String? = null,
    val bitDepth: Int? = null,
    val source: String = "NewPipeExtractor",
) {
    val codecLabel get() = YouTubeUrl.codecLabel(codec)
    val family get() = YouTubeUrl.codecFamily(codec)
    val hdrLabel get() = if (!hdr) "SDR" else buildString {
        append("HDR")
        hdrType?.let { append(" ").append(it) }
        bitDepth?.let { append(" ").append(it).append("-bit") }
    }
    val resLabel get() = when {
        kind == YtKind.AUDIO -> "Solo audio"
        height > 0 -> "${height}p" + if (fps > 30) "$fps" else ""
        else -> "Video"
    }
}

data class YtVideo(
    val videoId: String,
    val title: String,
    val uploader: String?,
    val durationSec: Long,
    val ageLimit: Int,
    val videoFormats: List<YtFormat>,  // solo-video + combinati, ordinati
    val audioFormats: List<YtFormat>,
) {
    val hasHdr get() = videoFormats.any { it.hdr }
}

class YtException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

object YouTube {
    @Volatile private var initialized = false

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(OkHttpDownloader(),
                Localization("it", "IT"), ContentCountry("IT"))
            initialized = true
            AppState.addLog("NewPipeExtractor inizializzato (GPL-3.0)")
        }
    }

    /** Analisi formati reali. Bloccante: chiamare da IO. */
    fun analyze(videoId: String): YtVideo {
        ensureInit()
        val url = YouTubeUrl.canonicalUrl(videoId)
        AppState.addLog("Analisi YouTube id=$videoId")
        val info = try {
            StreamInfo.getInfo(url)
        } catch (e: Exception) {
            throw mapError(e)
        }
        val dur = info.duration
        fun sizeOf(contentLength: Long, bitrateBps: Int): Pair<Long, Boolean> =
            when {
                contentLength > 0 -> contentLength to false
                bitrateBps > 0 && dur > 0 ->
                    (bitrateBps.toLong() * dur / 8) to true
                else -> 0L to true
            }
        fun videoFormat(s: VideoStream, kind: YtKind): YtFormat? {
            if (!s.isUrl || s.content.isNullOrBlank()) return null
            if (s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return null
            val (size, est) = sizeOf(
                s.itagItem?.contentLength ?: -1, s.bitrate)
            return YtFormat(
                itag = s.itag, kind = kind, url = s.content,
                width = s.width, height = s.height, fps = s.fps,
                codec = s.codec, bitrateBps = s.bitrate,
                sizeBytes = size, sizeEstimated = est,
                hdr = YouTubeUrl.isHdr(s.itag, s.codec, s.quality),
                audioTrackName = null, audioLocale = null,
                qualityLabel = s.quality,
                hdrType = if (YouTubeUrl.isHdr(s.itag, s.codec, s.quality))
                    null else null,
                bitDepth = YouTubeUrl.bitDepth(s.codec))
        }
        fun audioFormat(s: AudioStream): YtFormat? {
            if (!s.isUrl || s.content.isNullOrBlank()) return null
            if (s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return null
            val bps = when {
                s.bitrate > 1000 -> s.bitrate
                s.averageBitrate > 0 -> s.averageBitrate * 1000
                else -> s.bitrate
            }
            val (size, est) = sizeOf(s.itagItem?.contentLength ?: -1, bps)
            return YtFormat(
                itag = s.itag, kind = YtKind.AUDIO, url = s.content,
                width = 0, height = 0, fps = 0, codec = s.codec,
                bitrateBps = bps, sizeBytes = size, sizeEstimated = est,
                hdr = false, audioTrackName = s.audioTrackName,
                audioLocale = s.audioLocale?.displayLanguage)
        }
        val extractorVideos = (info.videoOnlyStreams.mapNotNull {
                videoFormat(it, YtKind.VIDEO_ONLY) } +
            info.videoStreams.mapNotNull { videoFormat(it, YtKind.MUXED) })
        // Formati grezzi VisionOS: recupera HDR scartati dalla tabella
        // itag di NewPipeExtractor e logga tutto senza URL firmati.
        val raw = rawVisionOsFormats(videoId, dur)
        val rawByItag = raw.associateBy { it.itag to it.kind }
        val merged = LinkedHashMap<Pair<Int, YtKind>, YtFormat>()
        // I grezzi hanno colorInfo/mime/qualityLabel completi: base.
        for (f in raw) merged[f.itag to f.kind] = f
        // Gli extractor-only (es. combinati) restano; se duplicati,
        // arricchisci con i metadati colore grezzi quando presenti.
        for (f in extractorVideos) {
            val key = f.itag to f.kind
            val r = rawByItag[key]
            merged[key] = if (r == null) f else f.copy(
                mimeType = r.mimeType ?: f.mimeType,
                qualityLabel = r.qualityLabel ?: f.qualityLabel,
                colorPrimaries = r.colorPrimaries,
                colorTransfer = r.colorTransfer,
                colorMatrix = r.colorMatrix,
                hdr = f.hdr || r.hdr,
                hdrType = r.hdrType ?: f.hdrType,
                bitDepth = r.bitDepth ?: f.bitDepth,
                source = if (f.hdr || r.hdr)
                    "VisionOS grezzo + NewPipeExtractor" else f.source)
        }
        val videos = merged.values
            .sortedWith(compareByDescending<YtFormat> { it.height }
                .thenByDescending { it.fps }
                .thenByDescending { it.hdr }
                .thenByDescending { it.bitrateBps })
        val audios = info.audioStreams.mapNotNull { audioFormat(it) }
            .distinctBy { it.itag to (it.audioTrackName ?: "") }
            .sortedByDescending { it.bitrateBps }
        if (videos.isEmpty() && audios.isEmpty()) throw YtException(
            "YouTube non ha restituito formati scaricabili per questo " +
            "video (potrebbe essere una diretta in corso, un contenuto " +
            "protetto o un formato non supportato).")
        AppState.addLog("Analisi ok: \"${info.name.take(60)}\" " +
            "durata=${dur}s età=${info.ageLimit} video=${videos.size} " +
            "(max ${videos.maxOfOrNull { it.height } ?: 0}p, " +
            "HDR=${videos.count { it.hdr }} " +
            videos.filter { it.hdr }.joinToString(",") {
                "itag${it.itag}:${it.resLabel}:${it.hdrLabel}" } +
            ") audio=${audios.size}")
        return YtVideo(videoId, info.name ?: "Video YouTube",
            info.uploaderName, dur, info.ageLimit, videos, audios)
    }

    /**
     * Legge la risposta VisionOS grezza (stesso client anonimo usato da
     * NewPipeExtractor) e ne estrae i formati video con URL diretto.
     * Serve perché la tabella itag della libreria non contiene gli
     * itag HDR: senza questo passaggio un video 4K60 HDR mostra solo
     * SDR anche se YouTube ha restituito VP9.2/AV1 HDR.
     * Logga ogni formato grezzo senza query firmate. Errori non fatali:
     * se il grezzo fallisce restano i formati dell'extractor.
     */
    private fun rawVisionOsFormats(videoId: String, durSec: Long):
            List<YtFormat> {
        val out = mutableListOf<YtFormat>()
        try {
            val resp = YoutubeStreamHelper.getVisionOsPlayerResponse(
                ContentCountry("IT"), Localization("it", "IT"), videoId,
                YoutubeParsingHelper.generateContentPlaybackNonce())
            val streaming = resp.getObject("streamingData")
                ?: run {
                    AppState.addLog("VisionOS grezzo: streamingData assente")
                    return emptyList()
                }
            val groups = listOf(
                "adaptiveFormats" to YtKind.VIDEO_ONLY,
                "formats" to YtKind.MUXED)
            var rawVideo = 0
            var rawHdr = 0
            var skippedCipher = 0
            for ((key, kind) in groups) {
                val arr = streaming.getArray(key) ?: continue
                for (item in arr) {
                    val f = item as? JsonObject ?: continue
                    val mime = f.getString("mimeType", "")
                    if (!mime.startsWith("video/")) continue
                    rawVideo++
                    val itag = f.getInt("itag", -1)
                    val codec = YouTubeUrl.codecFromMime(mime)
                    val quality = f.getString("qualityLabel",
                        f.getString("quality", ""))
                    val color = f.getObject("colorInfo")
                    val primaries = color?.getString("primaries")
                    val transfer = color?.getString(
                        "transferCharacteristics")
                    val matrix = color?.getString("matrixCoefficients")
                    val hdrType = YouTubeUrl.hdrType(transfer)
                    val hdr = YouTubeUrl.isHdr(itag, codec, quality,
                        transfer)
                    val bitDepth = YouTubeUrl.bitDepth(codec)
                        ?: if (hdr) 10 else null
                    val width = f.getInt("width", 0)
                    val height = f.getInt("height", 0)
                    val fps = f.getInt("fps", 0)
                    val bitrate = f.getInt("bitrate",
                        f.getInt("averageBitrate", 0))
                    val contentLength = f.getString("contentLength")
                        ?.toLongOrNull() ?: -1L
                    val hasUrl = !f.getString("url").isNullOrBlank()
                    val hasCipher = f.has("signatureCipher") ||
                        f.has("cipher")
                    AppState.addLog("Formato grezzo VisionOS itag=$itag " +
                        "${width}x$height fps=$fps q=$quality mime=$mime " +
                        "colore[primaries=$primaries transfer=$transfer " +
                        "matrix=$matrix] hdr=$hdr" +
                        (hdrType?.let { "/$it" } ?: "") +
                        (bitDepth?.let { "/${it}bit" } ?: "") +
                        " bitrate=$bitrate len=$contentLength " +
                        "url=$hasUrl cipher=$hasCipher kind=$kind")
                    if (hdr) rawHdr++
                    if (!hasUrl) {
                        if (hasCipher) skippedCipher++
                        continue
                    }
                    val size: Long
                    val estimated: Boolean
                    when {
                        contentLength > 0 -> {
                            size = contentLength; estimated = false
                        }
                        bitrate > 0 && durSec > 0 -> {
                            size = bitrate.toLong() * durSec / 8
                            estimated = true
                        }
                        else -> { size = 0L; estimated = true }
                    }
                    out += YtFormat(
                        itag = itag, kind = kind,
                        url = f.getString("url"),
                        width = width, height = height, fps = fps,
                        codec = codec, bitrateBps = bitrate,
                        sizeBytes = size, sizeEstimated = estimated,
                        hdr = hdr, audioTrackName = null,
                        audioLocale = null, mimeType = mime,
                        qualityLabel = quality.ifBlank { null },
                        colorPrimaries = primaries,
                        colorTransfer = transfer,
                        colorMatrix = matrix,
                        hdrType = hdrType, bitDepth = bitDepth,
                        source = "VisionOS grezzo")
                }
            }
            AppState.addLog("VisionOS grezzo: video=$rawVideo " +
                "HDR=$rawHdr utilizzabili=${out.size} " +
                "saltatiCipher=$skippedCipher")
        } catch (e: Exception) {
            AppState.addLog("VisionOS grezzo fallito " +
                "(${e.javaClass.simpleName}: ${e.message?.take(160)}): " +
                "uso solo i formati NewPipeExtractor")
        }
        return out.distinctBy { it.itag to it.kind }
    }

    private fun mapError(e: Exception): YtException {
        val msg = when (e) {
            is AgeRestrictedContentException ->
                "Video con limite di età: YouTube richiede login e " +
                "verifica dell'età. VideoLibera non usa account né " +
                "cookie, quindi non può scaricarlo."
            is PrivateContentException ->
                "Video privato: serve l'account proprietario. " +
                "VideoLibera non usa account né cookie."
            is PaidContentException, is YoutubeMusicPremiumContentException ->
                "Contenuto a pagamento/Premium: non scaricabile."
            is GeographicRestrictionException ->
                "Video non disponibile in questo paese (restrizione " +
                "geografica di YouTube)."
            is SignInConfirmNotBotException, is ReCaptchaException ->
                "YouTube chiede conferma anti-bot/login per questa rete. " +
                "VideoLibera non usa account né cookie: riprova più " +
                "tardi o con un'altra connessione."
            is ContentNotAvailableException ->
                "Video non disponibile: ${e.message ?: "rimosso o non accessibile"}"
            is HttpResponseException ->
                "YouTube ha risposto con un errore HTTP" +
                (e.message?.let { " (${it.take(80)})" } ?: "") +
                ". Riprova tra qualche minuto."
            else -> "Analisi fallita: ${e.javaClass.simpleName}" +
                (e.message?.let { ": ${it.take(200)}" } ?: "") +
                ". Se succede con tutti i video, YouTube potrebbe aver " +
                "cambiato le sue firme: servirà un aggiornamento dell'app."
        }
        AppState.addLog("Analisi YouTube fallita: " +
            "${e.javaClass.simpleName}: ${e.message?.take(200)}")
        return YtException(msg, e)
    }

    /** Audio migliore compatibile col contenitore del video scelto. */
    fun bestAudioFor(video: YtFormat, audios: List<YtFormat>): YtFormat? {
        val wanted = when (video.family) {
            "avc", "av1" -> "aac"
            "vp9", "vp8" -> "opus"
            else -> null
        }
        val pool = if (wanted != null)
            audios.filter { it.family == wanted }.ifEmpty { audios }
            else audios
        // Preferisci la traccia originale/italiana a parità di bitrate.
        return pool.maxWithOrNull(
            compareBy<YtFormat> {
                val n = (it.audioTrackName ?: "").lowercase()
                when {
                    "original" in n || "originale" in n -> 2
                    it.audioLocale?.contains("ital", true) == true -> 1
                    else -> 0
                }
            }.thenBy { it.bitrateBps })
    }

    data class MergePlan(val container: String?, val extension: String,
                         val mime: String, val note: String)

    /**
     * Contenitore reale dell'unione senza ricodifica (MediaMuxer):
     * AVC/AV1+AAC -> MP4 (AV1 solo API 34+), VP9/VP8+Opus/Vorbis -> WebM.
     * Combinazioni incompatibili: container=null, file separati dichiarati.
     * Niente MKV: MediaMuxer non lo scrive e non fingiamo l'estensione.
     */
    fun mergePlan(video: YtFormat?, audio: YtFormat?): MergePlan {
        if (video == null && audio != null) return when (audio.family) {
            "aac" -> MergePlan(null, "m4a", "audio/mp4", "Solo audio AAC")
            "opus", "vorbis" -> MergePlan(null, "webm", "audio/webm",
                "Solo audio ${audio.codecLabel} in contenitore WebM")
            else -> MergePlan(null, "m4a", "audio/mp4", "Solo audio")
        }
        if (video != null && audio == null) return when (video.family) {
            "vp9", "vp8" -> MergePlan(null, "webm", "video/webm",
                "Solo video ${video.codecLabel}, senza audio")
            else -> MergePlan(null, "mp4", "video/mp4",
                "Solo video ${video.codecLabel}, senza audio")
        }
        if (video!!.kind == YtKind.MUXED) return MergePlan(null, "mp4",
            "video/mp4", "Formato già combinato video+audio")
        return when {
            video.family == "avc" && audio!!.family == "aac" ->
                MergePlan("mp4", "mp4", "video/mp4",
                    "Unione senza ricodifica in MP4 (H.264+AAC)")
            video.family == "av1" && audio!!.family == "aac" ->
                if (Build.VERSION.SDK_INT >= 34)
                    MergePlan("mp4", "mp4", "video/mp4",
                        "Unione senza ricodifica in MP4 (AV1" +
                        (if (video.hdr) " ${video.hdrLabel}" else "") +
                        "+AAC), metadati colore conservati")
                else MergePlan(null, "mp4", "video/mp4",
                    "AV1+AAC: questo Android (API ${Build.VERSION.SDK_INT}) " +
                    "non unisce AV1 in MP4 (serve API 34+): video e audio " +
                    "salvati separati, oppure scegli H.264/VP9")
            (video.family == "vp9" || video.family == "vp8") &&
                (audio!!.family == "opus" || audio.family == "vorbis") ->
                MergePlan("webm", "webm", "video/webm",
                    "Unione senza ricodifica in WebM " +
                    "(${video.codecLabel}" +
                    (if (video.hdr) " ${video.hdrLabel}" else "") +
                    "+${audio.codecLabel}), metadati colore conservati")
            else -> MergePlan(null, "mp4", "video/mp4",
                "${video.codecLabel}+${audio!!.codecLabel} non stanno " +
                "nello stesso contenitore senza ricodifica: video e " +
                "audio salvati separati (puoi unirli col Convertitore)")
        }
    }

    /**
     * Unione senza ricodifica: copia campioni MediaExtractor->MediaMuxer
     * intercalati per PTS, con MuxTrackWriter (PTS monotoni, log).
     */
    fun merge(videoFile: File, audioFile: File, outFile: File,
              container: String, isCancelled: () -> Boolean,
              onProgress: (Float) -> Unit) {
        val vEx = MediaExtractor(); val aEx = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            vEx.setDataSource(videoFile.absolutePath)
            aEx.setDataSource(audioFile.absolutePath)
            val vTrack = (0 until vEx.trackCount).firstOrNull {
                vEx.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true }
                ?: throw YtException("Traccia video non trovata nel file scaricato")
            val aTrack = (0 until aEx.trackCount).firstOrNull {
                aEx.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true }
                ?: throw YtException("Traccia audio non trovata nel file scaricato")
            val vFmt = vEx.getTrackFormat(vTrack)
            val aFmt = aEx.getTrackFormat(aTrack)
            // Metadati colore/HDR: il formato sorgente viene passato
            // intero al muxer (nessuna ricodifica): standard/transfer/
            // range e HDR static info restano quelli del flusso
            // originale. Loggati per verificare PQ/HLG e BT.2020.
            val colorKeys = listOf(MediaFormat.KEY_COLOR_STANDARD,
                MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE,
                MediaFormat.KEY_PROFILE, MediaFormat.KEY_LEVEL)
                .filter { vFmt.containsKey(it) }
                .joinToString { "$it=${vFmt.getInteger(it)}" }
            val hdrStatic = if (Build.VERSION.SDK_INT >= 24 &&
                vFmt.containsKey(MediaFormat.KEY_HDR_STATIC_INFO))
                " hdrStaticInfo=${vFmt.getByteBuffer(
                    MediaFormat.KEY_HDR_STATIC_INFO)?.remaining()}byte"
                else ""
            AppState.addLog("Merge $container: video=${describeFormat(vFmt)} " +
                "audio=${describeFormat(aFmt)}" +
                if (colorKeys.isNotEmpty()) " colore[$colorKeys]$hdrStatic"
                else " (nessun metadato colore/HDR nel formato sorgente)")
            vEx.selectTrack(vTrack); aEx.selectTrack(aTrack)
            val format = if (container == "webm")
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            muxer = MediaMuxer(outFile.absolutePath, format)
            val vWriter = MuxTrackWriter("yt-video")
            val aWriter = MuxTrackWriter("yt-audio")
            vWriter.attach(muxer, vFmt)
            aWriter.attach(muxer, aFmt)
            muxer.start()
            val durationUs = maxOf(
                if (vFmt.containsKey(MediaFormat.KEY_DURATION))
                    vFmt.getLong(MediaFormat.KEY_DURATION) else 0L,
                if (aFmt.containsKey(MediaFormat.KEY_DURATION))
                    aFmt.getLong(MediaFormat.KEY_DURATION) else 0L)
            val buffer = ByteBuffer.allocate(16 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vDone = false; var aDone = false
            fun copyOne(ex: MediaExtractor, writer: MuxTrackWriter): Boolean {
                buffer.clear()
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) return false
                info.set(0, size, ex.sampleTime,
                    if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                writer.write(muxer!!, buffer, info)
                if (durationUs > 0) onProgress(
                    (ex.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                ex.advance()
                return true
            }
            while (!vDone || !aDone) {
                if (isCancelled()) throw DownloadCancelled()
                val vPts = if (vDone) Long.MAX_VALUE else vEx.sampleTime
                val aPts = if (aDone) Long.MAX_VALUE else aEx.sampleTime
                if (vPts <= aPts) { if (!copyOne(vEx, vWriter)) vDone = true }
                else { if (!copyOne(aEx, aWriter)) aDone = true }
            }
            muxer.stop()
            AppState.addLog("Merge completato: ${vWriter.summary()}; " +
                "${aWriter.summary()}; file=${outFile.length()} byte")
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { vEx.release() }
            runCatching { aEx.release() }
        }
    }

    /** Nome file sicuro dal titolo. */
    fun safeFileName(title: String, suffix: String, ext: String): String {
        val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ").trim().take(80).trim()
            .ifBlank { "Video YouTube" }
        return "$clean$suffix.$ext"
    }

    private class OkHttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val rb = okhttp3.Request.Builder().url(request.url())
            for ((k, values) in request.headers())
                for (v in values) rb.addHeader(k, v)
            val data = request.dataToSend()
            if (data != null) {
                val ct = request.headers().entries
                    .firstOrNull { it.key.equals("Content-Type", true) }
                    ?.value?.firstOrNull()?.toMediaTypeOrNull()
                rb.method(request.httpMethod(), data.toRequestBody(ct))
            } else {
                rb.method(request.httpMethod(), null)
            }
            DownloadEngine.client.newCall(rb.build()).execute().use { r ->
                val headers = HashMap<String, List<String>>()
                for (name in r.headers.names()) headers[name] = r.headers(name)
                val body = r.body?.string() ?: ""
                return Response(r.code, r.message, headers, body,
                    r.request.url.toString())
            }
        }
    }
}
