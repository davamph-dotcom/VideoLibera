package com.davide.videolibera.media

/**
 * Parsing link YouTube: puro Kotlin, nessun Android, testabile su JVM.
 * Accetta testo condiviso da altre app (titolo + link), watch, youtu.be,
 * shorts, live, embed, m./music./youtube-nocookie, parametri extra.
 */
object YouTubeUrl {
    private val ID_RE = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_RE = Regex(
        """https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val HOSTS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com",
        "music.youtube.com", "youtube-nocookie.com",
        "www.youtube-nocookie.com", "youtu.be", "www.youtu.be")

    /** Estrae l'ID video da un link o da testo condiviso, o null. */
    fun extractVideoId(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val candidates = URL_RE.findAll(text).map { it.value.trimEnd('.', ',', ')', ']', '"', '\'') }
            .toList().ifEmpty { listOf(text.trim()) }
        for (c in candidates) {
            idFromUrl(c)?.let { return it }
        }
        // Testo che è già solo un ID? No: troppo ambiguo, non accettarlo.
        return null
    }

    fun idFromUrl(url: String): String? {
        val noScheme = url.substringAfter("://", url)
        val host = noScheme.substringBefore('/').substringBefore('?')
            .substringBefore(':').lowercase()
        if (host !in HOSTS) return null
        val rest = noScheme.substringAfter('/', "")
        val path = rest.substringBefore('?').substringBefore('#')
        val query = rest.substringAfter('?', "").substringBefore('#')
        val segments = path.split('/').filter { it.isNotEmpty() }
        val id: String? = when {
            host.endsWith("youtu.be") -> segments.firstOrNull()
            segments.firstOrNull() == "watch" ->
                query.split('&').firstNotNullOfOrNull { p ->
                    if (p.startsWith("v=")) p.substring(2) else null
                }
            segments.firstOrNull() in setOf("shorts", "live", "embed", "v", "clip") ->
                segments.getOrNull(1)
            else -> null
        }
        val clean = id?.substringBefore('&')?.substringBefore('?')
            ?.substringBefore('#')?.trim()
        return clean?.takeIf { ID_RE.matches(it) }
    }

    fun canonicalUrl(videoId: String): String =
        "https://www.youtube.com/watch?v=$videoId"

    fun isYouTubeHost(url: String): Boolean {
        val host = url.substringAfter("://", url).substringBefore('/')
            .substringBefore('?').substringBefore(':').lowercase()
        return host in HOSTS
    }

    /**
     * HDR dichiarato dai dati reali del formato: itag VP9 Profile 2
     * 330-337, itag AV1 HDR 694-702, codec vp09.02/vp9.2, trasferimento
     * colore PQ/HLG, oppure qualityLabel che contiene HDR.
     * Se YouTube non restituisce formati HDR, nessuno viene inventato.
     */
    fun isHdr(itag: Int, codec: String?, quality: String?,
              colorTransfer: String? = null): Boolean {
        if (itag in 330..337 || itag in 694..702) return true
        val c = codec?.lowercase().orEmpty()
        if (c.startsWith("vp09.02") || c.startsWith("vp9.2")) return true
        if (hdrType(colorTransfer) != null) return true
        if (quality?.contains("HDR", ignoreCase = true) == true) return true
        return false
    }

    /** Tipo HDR dal trasferimento colore InnerTube: PQ, HLG o null. */
    fun hdrType(colorTransfer: String?): String? {
        val t = colorTransfer?.uppercase().orEmpty()
        return when {
            "SMPTEST2084" in t || t == "PQ" || "ST2084" in t -> "PQ"
            "ARIB_STD_B67" in t || t == "HLG" || "B67" in t -> "HLG"
            else -> null
        }
    }

    /**
     * Profondità colore dichiarata dal codec: VP9 Profile 2 = 10 bit;
     * AV1 av01.<profilo>.<livello>.<bitdepth>...; null se non dichiarata.
     */
    fun bitDepth(codec: String?): Int? {
        val c = codec?.lowercase().orEmpty()
        if (c.startsWith("vp09.02") || c.startsWith("vp9.2")) return 10
        if (c.startsWith("av01.")) {
            return c.split('.').getOrNull(3)?.toIntOrNull()
                ?.takeIf { it in setOf(8, 10, 12) }
        }
        return null
    }

    /** Codec dal mimeType InnerTube, es. video/webm; codecs="vp9.2". */
    fun codecFromMime(mimeType: String?): String? {
        val m = mimeType ?: return null
        val marker = "codecs="
        val i = m.lowercase().indexOf(marker)
        if (i < 0) return null
        return m.substring(i + marker.length).trim()
            .trim('"', '\'').substringBefore(',').trim()
            .ifBlank { null }
    }

    /** Etichetta codec leggibile dal codec string dell'extractor. */
    fun codecLabel(codec: String?): String {
        val c = codec?.lowercase().orEmpty()
        return when {
            c.startsWith("avc1") || c == "avc" -> "H.264 (AVC)"
            c.startsWith("vp09.02") || c.startsWith("vp9.2") -> "VP9 Profile 2"
            c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
            c.startsWith("vp8") || c.startsWith("vp08") -> "VP8"
            c.startsWith("av01") || c == "av1" ->
                if (bitDepth(codec) == 10) "AV1 10-bit" else "AV1"
            c.startsWith("hev1") || c.startsWith("hvc1") -> "HEVC"
            c.startsWith("mp4a") -> "AAC"
            c.startsWith("opus") -> "Opus"
            c.startsWith("vorbis") -> "Vorbis"
            c.isBlank() -> "codec sconosciuto"
            else -> codec!!
        }
    }

    /** Famiglia codec per il piano di merge: avc/vp9/vp8/av1/aac/opus/vorbis. */
    fun codecFamily(codec: String?): String {
        val c = codec?.lowercase().orEmpty()
        return when {
            c.startsWith("avc1") || c == "avc" -> "avc"
            c.startsWith("vp9") || c.startsWith("vp09") -> "vp9"
            c.startsWith("vp8") || c.startsWith("vp08") -> "vp8"
            c.startsWith("av01") || c == "av1" -> "av1"
            c.startsWith("mp4a") -> "aac"
            c.startsWith("opus") -> "opus"
            c.startsWith("vorbis") -> "vorbis"
            else -> c.substringBefore('.')
        }
    }

    /** URL per il log: schema+host+path, mai query (token firmati). */
    fun redact(url: String?): String {
        if (url.isNullOrBlank()) return "-"
        val noQuery = url.substringBefore('?').substringBefore('#')
        return if (noQuery.length > 90) noQuery.take(90) + "…" else noQuery
    }
}
