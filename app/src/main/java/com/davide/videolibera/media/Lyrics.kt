package com.davide.videolibera.media

import com.davide.videolibera.AppState
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Riga di testo sincronizzata (LRC per riga). */
data class LyricLine(val startMs: Long, val text: String)

/** Risultato LRCLIB. */
data class LrcResult(
    val id: Long, val trackName: String, val artistName: String,
    val albumName: String, val durationSec: Double,
    val syncedLyrics: String?, val plainLyrics: String?,
) {
    val hasSync get() = !syncedLyrics.isNullOrBlank()
}

/**
 * Parser LRC: [mm:ss.xx] testo, timestamp multipli per riga, tag
 * [offset:+/-ms], [ti:], [ar:] ignorati in uscita ma offset applicato.
 * Righe senza timestamp scartate (o tenute se [keepUntimed]).
 */
fun parseLrc(text: String): List<LyricLine> {
    val timeRe = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val offsetRe = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    val offset = offsetRe.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val out = ArrayList<LyricLine>()
    for (raw in text.lineSequence()) {
        val stamps = timeRe.findAll(raw).toList()
        if (stamps.isEmpty()) continue
        val lyric = raw.replace(timeRe, "").trim()
        for (m in stamps) {
            val min = m.groupValues[1].toLong()
            val sec = m.groupValues[2].toLong()
            val fracStr = m.groupValues[3]
            val frac = when (fracStr.length) {
                0 -> 0L; 1 -> fracStr.toLong() * 100
                2 -> fracStr.toLong() * 10; else -> fracStr.take(3).toLong()
            }
            val ms = (min * 60 + sec) * 1000 + frac + offset
            out.add(LyricLine(ms.coerceAtLeast(0), lyric))
        }
    }
    return out.sortedBy { it.startMs }
}

/** Testo semplice -> righe senza tempi (da sincronizzare con tap-sync). */
fun plainToLines(text: String): List<LyricLine> =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
        .map { LyricLine(-1L, it) }.toList()

/** Serializza in LRC con offset dichiarato. */
fun toLrc(lines: List<LyricLine>, title: String, artist: String,
          offsetMs: Long): String {
    val sb = StringBuilder()
    if (title.isNotBlank()) sb.append("[ti:$title]\n")
    if (artist.isNotBlank()) sb.append("[ar:$artist]\n")
    if (offsetMs != 0L) sb.append("[offset:${if (offsetMs > 0) "+" else ""}$offsetMs]\n")
    for (l in lines) {
        if (l.startMs < 0) { sb.append(l.text).append('\n'); continue }
        val ms = l.startMs
        sb.append("[%02d:%02d.%02d]".format(ms / 60000, (ms / 1000) % 60,
            (ms % 1000) / 10))
        sb.append(l.text).append('\n')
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
