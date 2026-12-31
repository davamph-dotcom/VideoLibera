package com.davide.videolibera.media

import com.davide.videolibera.AppState
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Parola con tempi reali (karaoke IA / LRC avanzato). */
data class LyricWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    /** Confidenza IA 0..1, -1 se sconosciuta. */
    val confidence: Float = -1f,
    /** Segmento di trascrizione di provenienza (raggruppamento). */
    val segment: Int = 0,
)

/**
 * Riga di testo sincronizzata. Compatibile con LRC per riga; quando
 * [words] è presente l'evidenziazione segue i tempi reali parola per
 * parola (karaoke IA), altrimenti resta la stima progressiva.
 */
data class LyricLine(
    val startMs: Long,
    val text: String,
    val endMs: Long = -1L,
    val words: List<LyricWord> = emptyList(),
    /** Confidenza media IA 0..1, -1 se sconosciuta. */
    val avgConfidence: Float = -1f,
    val dubbia: Boolean = false,
)

/** Risultato LRCLIB. */
data class LrcResult(
    val id: Long, val trackName: String, val artistName: String,
    val albumName: String, val durationSec: Double,
    val syncedLyrics: String?, val plainLyrics: String?,
) {
    val hasSync get() = !syncedLyrics.isNullOrBlank()
}

private fun lrcStampMs(min: String, sec: String, frac: String): Long {
    val f = when (frac.length) {
        0 -> 0L; 1 -> frac.toLong() * 100
        2 -> frac.toLong() * 10; else -> frac.take(3).toLong()
    }
    return (min.toLong() * 60 + sec.toLong()) * 1000 + f
}

/**
 * Parser LRC: [mm:ss.xx] testo, timestamp multipli per riga, tag
 * [offset:+/-ms] applicato, e LRC avanzato con tempi parola
 * <mm:ss.xx>parola (karaoke IA). Righe senza timestamp scartate.
 */
fun parseLrc(text: String): List<LyricLine> {
    val timeRe = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val wordRe = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    val offsetRe = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    val offset = offsetRe.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val out = ArrayList<LyricLine>()
    for (raw in text.lineSequence()) {
        val stamps = timeRe.findAll(raw).toList()
        if (stamps.isEmpty()) continue
        val body = raw.replace(timeRe, "").trim()
        // Tempi parola LRC avanzato: <mm:ss.xx>parola <mm:ss.xx>parola…
        val wordMatches = wordRe.findAll(body).toList()
        val words = ArrayList<LyricWord>()
        if (wordMatches.isNotEmpty()) {
            for ((i, wm) in wordMatches.withIndex()) {
                val start = (lrcStampMs(wm.groupValues[1], wm.groupValues[2],
                    wm.groupValues[3]) + offset).coerceAtLeast(0)
                val segEnd = wordMatches.getOrNull(i + 1)?.range?.first
                    ?: body.length
                val wText = body.substring(wm.range.last + 1, segEnd).trim()
                if (wText.isBlank()) continue
                val nextStart = wordMatches.getOrNull(i + 1)?.let {
                    (lrcStampMs(it.groupValues[1], it.groupValues[2],
                        it.groupValues[3]) + offset).coerceAtLeast(0)
                }
                words += LyricWord(wText, start,
                    maxOf(start + 50, nextStart ?: (start + 400)))
            }
        }
        val lyric = body.replace(wordRe, " ").replace(Regex("\\s+"), " ")
            .trim()
        for (m in stamps) {
            val ms = (lrcStampMs(m.groupValues[1], m.groupValues[2],
                m.groupValues[3]) + offset).coerceAtLeast(0)
            out.add(LyricLine(
                startMs = if (words.isNotEmpty()) words.first().startMs else ms,
                text = lyric,
                endMs = words.lastOrNull()?.endMs ?: -1L,
                words = words,
            ))
        }
    }
    return out.sortedBy { it.startMs }
}

/** Testo semplice -> righe senza tempi (da sincronizzare con tap-sync). */
fun plainToLines(text: String): List<LyricLine> =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
        .map { LyricLine(-1L, it) }.toList()

private fun lrcTime(ms: Long, open: Char, close: Char): String =
    "%c%02d:%02d.%02d%c".format(open, ms / 60000, (ms / 1000) % 60,
        (ms % 1000) / 10, close)

/**
 * Serializza in LRC con offset dichiarato. Se le righe hanno parole
 * con tempi, produce LRC avanzato <mm:ss.xx>parola (karaoke IA),
 * leggibile anche dai player LRC classici come testo per riga.
 */
fun toLrc(lines: List<LyricLine>, title: String, artist: String,
          offsetMs: Long): String {
    val sb = StringBuilder()
    if (title.isNotBlank()) sb.append("[ti:$title]\n")
    if (artist.isNotBlank()) sb.append("[ar:$artist]\n")
    if (lines.any { it.words.isNotEmpty() })
        sb.append("[by:VideoLibera karaoke IA - tempi parola]\n")
    if (offsetMs != 0L) sb.append("[offset:${if (offsetMs > 0) "+" else ""}$offsetMs]\n")
    for (l in lines) {
        if (l.startMs < 0) { sb.append(l.text).append('\n'); continue }
        sb.append(lrcTime(l.startMs, '[', ']'))
        if (l.words.isNotEmpty()) {
            sb.append(l.words.joinToString(" ") {
                lrcTime(it.startMs, '<', '>') + it.text
            })
        } else {
            sb.append(l.text)
        }
        sb.append('\n')
    }
    return sb.toString()
}

/**
 * Client LRCLIB (lrclib.net): gratuito, senza chiave, testi scaricati
 * su richiesta e mai incorporati nell'app. User-Agent identificativo
 * come richiesto dalla documentazione del servizio.
 */
object LrcLib {
    private const val UA = "VideoLibera/1.0 (suite Davide; uso personale)"

    fun search(track: String, artist: String): List<LrcResult> {
        val q = StringBuilder("https://lrclib.net/api/search?")
        q.append("track_name=").append(enc(track))
        if (artist.isNotBlank()) q.append("&artist_name=").append(enc(artist))
        val body = get(q.toString())
        val arr = JSONArray(body)
        val out = ArrayList<LrcResult>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(LrcResult(
                id = o.optLong("id"),
                trackName = o.optString("trackName"),
                artistName = o.optString("artistName"),
                albumName = o.optString("albumName"),
                durationSec = o.optDouble("duration", 0.0),
                syncedLyrics = o.optString("syncedLyrics")
                    .takeIf { it.isNotBlank() && it != "null" },
                plainLyrics = o.optString("plainLyrics")
                    .takeIf { it.isNotBlank() && it != "null" },
            ))
        }
        AppState.addLog("LRCLIB: ${out.size} risultati per \"$track\" / \"$artist\"")
        return out
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        try {
            val code = conn.responseCode
            if (code !in 200..299)
                throw IllegalStateException("LRCLIB ha risposto HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }
}
