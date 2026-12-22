package com.davide.videolibera.server

import java.net.URLDecoder
import kotlin.math.roundToInt

/**
 * Logica pura del client VideoLibera Server (porta 8790): nessuna
 * dipendenza Android, così mapping parametri, classificazione URL e
 * parsing QR sono coperti da test unitari JVM.
 *
 * Protocollo (server sul notebook, in parallelo):
 * GET /health {ok,service:"VideoLiberaServer",version,ffmpeg,nvenc};
 * Bearer token; GET /capabilities;
 * POST /jobs/init {filename,size,sha256,params:{...}} -> {jobId,received};
 * PUT /jobs/{id}/chunk?offset=; POST /jobs/{id}/start;
 * GET /jobs/{id} {state,progress,phase,engine,resultName,resultSize,error};
 * GET /jobs/{id}/result (Range); POST /jobs/{id}/cancel; DELETE /jobs/{id}.
 */

const val VIDEO_SERVER_PORT = 8790
const val VIDEO_SERVER_SERVICE = "VideoLiberaServer"

/**
 * Normalizza l'URL server: aggiunge http:// se manca, niente slash
 * finale e, per HTTP senza porta esplicita, aggiunge la porta 8790
 * (un indirizzo salvato senza porta andrebbe sulla 80 e scadrebbe in
 * timeout: va riparato prima del test, come nelle altre app suite).
 */
fun normalizeServerUrl(raw: String): String {
    var url = raw.trim().trimEnd('/')
    if (url.isBlank()) return url
    if (!url.startsWith("http://", true) && !url.startsWith("https://", true))
        url = "http://$url"
    val scheme = url.substringBefore("://").lowercase()
    val rest = url.substringAfter("://")
    val authority = rest.substringBefore('/')
    val path = rest.substringAfter('/', "")
    val hostPort = authority.substringAfter('@')
    val hasPort = if (hostPort.startsWith("[")) {
        hostPort.substringAfter(']', "").startsWith(":")
    } else hostPort.contains(':')
    if (scheme == "http" && !hasPort && hostPort.isNotBlank()) {
        val fixed = authority + ":" + VIDEO_SERVER_PORT
        url = scheme + "://" + fixed + if (path.isBlank()) "" else "/$path"
    }
    return url
}

/** Host leggibile dell'URL (per consenso/log, mai il token). */
fun serverHostLabel(raw: String): String {
    val url = normalizeServerUrl(raw)
    return url.substringAfter("://", url).substringBefore('/')
        .substringAfter('@').ifBlank { url }
}

/** Sicurezza del collegamento verso il server, per l'avviso sotto il campo URL. */
enum class ServerUrlSafety { TAILSCALE, HTTPS, LAN, PUBLIC_HTTP }

/**
 * Classifica l'URL server (stesso criterio suite VoceLibera/CasaLibera):
 * Tailscale (IPv4 100.64.0.0/10 o *.ts.net) e HTTPS sono cifrati; HTTP su
 * LAN privata è accettabile solo a casa; HTTP verso IP/host pubblico
 * espone token e file. Null se vuoto/non valido.
 */
fun classifyServerUrl(raw: String): ServerUrlSafety? {
    var url = raw.trim()
    if (url.isBlank()) return null
    if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
    val scheme = url.substringBefore("://").lowercase()
    val authority = url.substringAfter("://").substringBefore('/').substringAfter('@')
    val host = (if (authority.startsWith("[")) {
        authority.substringBefore(']').removePrefix("[")
    } else {
        authority.substringBefore(':')
    }).lowercase().trimEnd('.')
    if (host.isBlank() || host.contains(' ')) return null
    if (scheme == "https") return ServerUrlSafety.HTTPS
    if (scheme != "http") return null
    if (host == "ts.net" || host.endsWith(".ts.net")) return ServerUrlSafety.TAILSCALE
    val octets = host.split('.').map { it.toIntOrNull() }
    if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
        val (a, b) = octets[0]!! to octets[1]!!
        return when {
            a == 100 && b in 64..127 -> ServerUrlSafety.TAILSCALE
            a == 10 || a == 127 || (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) -> ServerUrlSafety.LAN
            else -> ServerUrlSafety.PUBLIC_HTTP
        }
    }
    if (host == "localhost" || host.endsWith(".local") || !host.contains('.')) {
        return ServerUrlSafety.LAN
    }
    return ServerUrlSafety.PUBLIC_HTTP
}

/** Etichetta breve della rotta, per consenso e stato. */
fun routeLabel(safety: ServerUrlSafety?): String = when (safety) {
    ServerUrlSafety.TAILSCALE -> "Tailscale (cifrato)"
    ServerUrlSafety.HTTPS -> "HTTPS (cifrato)"
    ServerUrlSafety.LAN -> "rete di casa LAN (HTTP in chiaro, solo a casa)"
    ServerUrlSafety.PUBLIC_HTTP -> "HTTP pubblico (in chiaro: sconsigliato)"
    null -> "rotta non riconosciuta"
}

/**
 * Payload QR di configurazione: videolibera://server?v=1&url=..&token=..
 * (stesso schema VoceLibera) oppure JSON {"url":"...","token":"..."}.
 * Null se non riconosciuto: in quel caso restano URL/token manuali dal
 * TXT del server sul Desktop.
 */
fun parseServerQr(text: String?): Pair<String, String>? {
    val t = text?.trim().orEmpty()
    if (t.isBlank()) return null
    if (t.startsWith("videolibera://server")) {
        val query = t.substringAfter('?', "")
        val params = HashMap<String, String>()
        for (pair in query.split('&')) {
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isNotBlank()) params[k] =
                runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
        }
        val url = params["url"]?.takeIf { it.isNotBlank() } ?: return null
        val token = params["token"]?.takeIf { it.length >= 16 } ?: return null
        return normalizeServerUrl(url) to token
    }
    if (t.startsWith("{")) {
        fun field(name: String): String? =
            Regex("\"$name\"\\s*:\\s*\"([^\"]+)\"").find(t)?.groupValues?.get(1)
        val url = field("url")?.takeIf { it.isNotBlank() } ?: return null
        val token = field("token")?.takeIf { it.length >= 16 } ?: return null
        return normalizeServerUrl(url) to token
    }
    return null
}

/** Parametri job server: null = non applicabile/lascia decidere al server. */
data class ServerConvertParams(
    val container: String,
    val videoCodec: String?,
    val audioCodec: String?,
    val width: Int?,
    val height: Int?,
    val fps: Int?,
    val videoBitrateKbps: Int?,
    val audioBitrateKbps: Int?,
    val trimStartMs: Long,
    val trimEndMs: Long?,
    val rotate: Int,
    /** Rettangolo crop ffmpeg "w:h:x:y" centrato, null = nessun crop. */
    val crop: String?,
    val presetName: String?,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "container" to container,
        "videoCodec" to videoCodec,
        "audioCodec" to audioCodec,
        "width" to width,
        "height" to height,
        "fps" to fps,
        "videoBitrateKbps" to videoBitrateKbps,
        "audioBitrateKbps" to audioBitrateKbps,
        "trimStartMs" to trimStartMs,
        "trimEndMs" to trimEndMs,
        "rotate" to rotate,
        "crop" to crop,
        "presetName" to presetName,
    )

    /** Riepilogo leggibile per consenso/log. */
    fun summary(): String = buildString {
        append(container.uppercase())
        videoCodec?.let { append(" $it") }
        audioCodec?.let { append("/$it") }
        if (width != null && height != null) append(" ${width}×$height")
        fps?.let { append(" $it fps") }
        videoBitrateKbps?.let { append(" · video $it kbps") }
        audioBitrateKbps?.let { append(" · audio $it kbps") }
        if (trimStartMs > 0 || trimEndMs != null)
            append(" · taglio ${trimStartMs}ms→${trimEndMs?.toString() ?: "fine"}")
        if (rotate != 0) append(" · rotazione $rotate°")
        crop?.let { append(" · crop $it") }
        presetName?.let { append(" · preset $it") }
    }
}

private fun even(v: Int): Int = (v / 2 * 2).coerceAtLeast(2)

/**
 * Rettangolo di crop centrato che porta la sorgente (dimensioni di
 * visualizzazione, rotazione già applicata) al rapporto del target:
 * è il "Riempi ritagliando" locale tradotto per ffmpeg. Null se i
 * rapporti coincidono già o mancano le dimensioni.
 */
fun centeredCrop(srcW: Int, srcH: Int, targetW: Int, targetH: Int): String? {
    if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return null
    val srcRatio = srcW.toDouble() / srcH
    val dstRatio = targetW.toDouble() / targetH
    if (kotlin.math.abs(srcRatio - dstRatio) < 0.01) return null
    var cropW = srcW
    var cropH = srcH
    if (srcRatio > dstRatio) cropW = (srcH * dstRatio).roundToInt()
    else cropH = (srcW / dstRatio).roundToInt()
    cropW = even(cropW.coerceIn(2, srcW))
    cropH = even(cropH.coerceIn(2, srcH))
    // Offset pari ma 0 ammesso (even() per le dimensioni forza >=2).
    val x = ((srcW - cropW) / 2).coerceAtLeast(0) / 2 * 2
    val y = ((srcH - cropH) / 2).coerceAtLeast(0) / 2 * 2
    return "$cropW:$cropH:$x:$y"
}

/**
 * Perché un formato/opzione Converti non può andare sul server in
 * questa passata; null = supportato. Dichiarato in UI, mai fallback
 * silenzioso.
 */
fun serverBlockReason(format: String, interpolate: Boolean): String? = when {
    interpolate ->
        "Fluidifica 30→60 fps resta sul telefono in questa passata: " +
            "scegli Telefono oppure disattiva Fluidifica."
    format == "FLAC" || format == "WAV" ->
        "$format (lossless) resta sul telefono in questa passata: " +
            "sul server vanno MP4/MP4 HEVC/WebM e MP3/M4A/OGG."
    format !in listOf("MP4", "MP4 HEVC", "WebM", "MP3", "M4A", "OGG") ->
        "Formato $format non inviabile al server in questa passata."
    else -> null
}

/**
 * Mapping parametri Converti esistenti -> params server. [targetW]/[targetH]
 * sono le dimensioni già calcolate in locale (mai upscale silenzioso),
 * [fps] già risolto (0/originale già tradotto dal chiamante).
 * Null se il formato non è supportato sul server (vedi [serverBlockReason]).
 */
fun mapConvertParams(
    format: String,
    targetW: Int, targetH: Int, fps: Int,
    videoKbps: Int, audioKbps: Int,
    trimStartMs: Long, trimEndMs: Long,
    rotation: Int, fillCrop: Boolean,
    srcDisplayW: Int, srcDisplayH: Int,
    presetName: String?, hasAudio: Boolean,
): ServerConvertParams? {
    if (serverBlockReason(format, interpolate = false) != null) return null
    val trimEnd = trimEndMs.takeIf { it > trimStartMs }
    return when (format) {
        "MP4", "MP4 HEVC", "WebM" -> ServerConvertParams(
            container = if (format == "WebM") "webm" else "mp4",
            videoCodec = when (format) {
                "WebM" -> "vp9"; "MP4 HEVC" -> "hevc"; else -> "h264"
            },
            audioCodec = if (!hasAudio) null
                else if (format == "WebM") "opus" else "aac",
            width = even(targetW), height = even(targetH),
            fps = fps.coerceIn(1, 120),
            videoBitrateKbps = videoKbps.coerceAtLeast(100),
            audioBitrateKbps = if (hasAudio) audioKbps.coerceAtLeast(32) else null,
            trimStartMs = trimStartMs.coerceAtLeast(0),
            trimEndMs = trimEnd,
            rotate = ((rotation % 360) + 360) % 360,
            crop = if (fillCrop)
                centeredCrop(srcDisplayW, srcDisplayH, targetW, targetH) else null,
            presetName = presetName,
        )
        else -> ServerConvertParams( // MP3 / M4A / OGG: sola traccia audio
            container = when (format) { "MP3" -> "mp3"; "M4A" -> "m4a"; else -> "ogg" },
            videoCodec = null,
            audioCodec = when (format) { "MP3" -> "mp3"; "M4A" -> "aac"; else -> "opus" },
            width = null, height = null, fps = null,
            videoBitrateKbps = null,
            audioBitrateKbps = audioKbps.coerceAtLeast(32),
            trimStartMs = trimStartMs.coerceAtLeast(0),
            trimEndMs = trimEnd,
            rotate = 0, crop = null,
            presetName = presetName,
        )
    }
}

/**
 * Perché l'export Editor non può andare sul server in questa passata;
 * null = clip singola inviabile. Timeline multi-clip, foto/audio,
 * velocità/volume/testo/sottotitoli restano rendering locale dichiarato:
 * il server riceve una clip sola con taglio, non finge la timeline.
 */
fun editorServerBlockReason(
    clipCount: Int, kind: String, speed: Float, volume: Float,
    hasText: Boolean, subtitles: Boolean,
): String? = when {
    clipCount == 0 -> "Timeline vuota."
    clipCount > 1 ->
        "Timeline con $clipCount clip: in questa passata il server " +
            "esporta solo una clip singola (con il suo taglio). " +
            "La timeline complessa resta sul telefono."
    kind != "VIDEO" ->
        "Clip $kind: sul server va solo una clip video singola; " +
            "foto e audio restano sul telefono."
    speed != 1f ->
        "Velocità clip ${speed}×: sul server in questa passata va " +
            "solo velocità 1×; altrimenti export sul telefono."
    volume != 1f ->
        "Volume clip modificato: sul server in questa passata va " +
            "solo volume originale; altrimenti export sul telefono."
    hasText ->
        "Testo sulla clip: resta sul telefono (il server non lo disegna)."
    subtitles ->
        "Sottotitoli attivi: restano sul telefono (il server non li disegna)."
    else -> null
}

/**
 * Mapping export Editor (clip singola) -> params server: MP4 H.264/AAC,
 * dimensioni = sorgente contenuta nel box export scelto (rapporto
 * sorgente preservato, niente distorsione né letterbox disegnato:
 * dichiarato in UI), taglio della clip, fps/bitrate dell'export.
 */
fun mapEditorParams(
    boxW: Int, boxH: Int, srcW: Int, srcH: Int,
    fps: Int, videoKbps: Int, audioKbps: Int,
    trimStartMs: Long, trimEndMs: Long, sourceDurationMs: Long,
): ServerConvertParams {
    var w = boxW; var h = boxH
    if (srcW > 0 && srcH > 0) {
        val k = minOf(boxW.toDouble() / srcW, boxH.toDouble() / srcH, 1.0)
        w = (srcW * k).roundToInt(); h = (srcH * k).roundToInt()
    }
    return ServerConvertParams(
        container = "mp4", videoCodec = "h264", audioCodec = "aac",
        width = even(w), height = even(h),
        fps = fps.coerceIn(1, 120),
        videoBitrateKbps = videoKbps.coerceAtLeast(100),
        audioBitrateKbps = audioKbps.coerceAtLeast(32),
        trimStartMs = trimStartMs.coerceAtLeast(0),
        trimEndMs = trimEndMs.takeIf { it in (trimStartMs + 1) until sourceDurationMs },
        rotate = 0, crop = null,
        presetName = "Editor clip singola",
    )
}

/** Progresso server: accetta 0..1 oppure 0..100, -1 se assente. */
fun normalizeServerProgress(raw: Double): Float = when {
    raw < 0 -> -1f
    raw <= 1.0 -> raw.toFloat().coerceIn(0f, 1f)
    else -> (raw / 100.0).toFloat().coerceIn(0f, 1f)
}

/** Motore dichiarato: stringa del job se c'è, altrimenti da /health. */
fun engineLabel(engine: String?, nvenc: Boolean?): String {
    val e = engine?.trim().orEmpty()
    if (e.isNotBlank()) return when {
        e.contains("nvenc", true) -> "NVENC (GPU del notebook)"
        e.contains("cpu", true) || e.contains("x264", true) ||
            e.contains("x265", true) -> "CPU del notebook ($e)"
        else -> e
    }
    return when (nvenc) {
        true -> "NVENC (GPU del notebook)"
        false -> "CPU del notebook (NVENC non disponibile)"
        null -> "motore non dichiarato dal server"
    }
}

/** MIME dal container, per salvare il risultato scaricato. */
fun mimeForContainer(container: String): String = when (container.lowercase()) {
    "mp4", "m4a" -> if (container.equals("m4a", true)) "audio/mp4" else "video/mp4"
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    "mp3" -> "audio/mpeg"
    "ogg" -> "audio/ogg"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    else -> "application/octet-stream"
}
