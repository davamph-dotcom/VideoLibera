package com.davide.videolibera.media

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Logica pura karaoke IA: progetto parola-per-parola (JSON del Server
 * casa), raggruppamento frasi, timer pallini prima della frase e
 * correzioni editor. Niente Android qui: coperta da test JVM.
 */

/** Progetto karaoke sincronizzato restituito dal Server casa. */
data class KaraokeProject(
    val title: String,
    val artist: String,
    val durationMs: Long,
    val source: String,
    val model: String,
    val language: String,
    /** "trascrizione" oppure "testo-fornito-mappato". */
    val alignment: String,
    val engine: String,
    val lines: List<LyricLine>,
)

fun parseKaraokeProject(jsonText: String): KaraokeProject {
    val root = JSONObject(jsonText)
    val linesArr = root.optJSONArray("lines") ?: JSONArray()
    val lines = ArrayList<LyricLine>()
    for (i in 0 until linesArr.length()) {
        val lo = linesArr.optJSONObject(i) ?: continue
        val wordsArr = lo.optJSONArray("words") ?: JSONArray()
        val words = ArrayList<LyricWord>()
        for (j in 0 until wordsArr.length()) {
            val wo = wordsArr.optJSONObject(j) ?: continue
            val text = wo.optString("word").trim()
            if (text.isBlank()) continue
            val start = (wo.optDouble("start", 0.0) * 1000).roundToLong()
                .coerceAtLeast(0)
            val end = (wo.optDouble("end", 0.0) * 1000).roundToLong()
                .coerceAtLeast(start + 50)
            words += LyricWord(
                text = text, startMs = start, endMs = end,
                confidence = wo.optDouble("prob", -1.0).toFloat(),
            )
        }
        val text = lo.optString("text").trim()
            .ifBlank { words.joinToString(" ") { it.text } }
        if (text.isBlank() && words.isEmpty()) continue
        val start = (lo.optDouble("start", 0.0) * 1000).roundToLong()
            .coerceAtLeast(0)
        val end = (lo.optDouble("end", 0.0) * 1000).roundToLong()
        lines += LyricLine(
            startMs = if (words.isNotEmpty()) words.first().startMs else start,
            text = text,
            endMs = if (words.isNotEmpty()) words.last().endMs
                else end.coerceAtLeast(start),
            words = words,
            avgConfidence = lo.optDouble("avg_prob", -1.0).toFloat(),
            dubbia = lo.optBoolean("dubbia", false),
        )
    }
    return KaraokeProject(
        title = root.optString("title"),
        artist = root.optString("artist"),
        durationMs = (root.optDouble("duration", 0.0) * 1000).roundToLong(),
        source = root.optString("source"),
        model = root.optString("model"),
        language = root.optString("language"),
        alignment = root.optString("alignment", "trascrizione"),
        engine = root.optString("engine"),
        lines = lines.sortedBy { it.startMs },
    )
}

fun karaokeProjectToJson(p: KaraokeProject): String {
    val root = JSONObject()
        .put("title", p.title)
        .put("artist", p.artist)
        .put("duration", p.durationMs / 1000.0)
        .put("source", p.source)
        .put("model", p.model)
        .put("language", p.language)
        .put("alignment", p.alignment)
        .put("engine", p.engine)
    val linesArr = JSONArray()
    for (l in p.lines) {
        val lo = JSONObject()
            .put("start", l.startMs / 1000.0)
            .put("end", l.effectiveEndMs / 1000.0)
            .put("text", l.text)
            .put("avg_prob", l.avgConfidence.toDouble())
            .put("dubbia", l.dubbia)
        val wordsArr = JSONArray()
        for (w in l.words) {
            wordsArr.put(JSONObject()
                .put("word", w.text)
                .put("start", w.startMs / 1000.0)
                .put("end", w.endMs / 1000.0)
                .put("prob", w.confidence.toDouble()))
        }
        lo.put("words", wordsArr)
        linesArr.put(lo)
    }
    root.put("lines", linesArr)
    return root.toString(1)
}

/** Fine frase effettiva: ultima parola, o endMs, o stima +4 s. */
val LyricLine.effectiveEndMs: Long
    get() = when {
        words.isNotEmpty() -> words.last().endMs
        endMs > startMs -> endMs
        else -> startMs + 4000
    }

/** Confidenza media frase: dichiarata o calcolata dalle parole. */
val LyricLine.effectiveConfidence: Float
    get() = when {
        avgConfidence >= 0f -> avgConfidence
        words.any { it.confidence >= 0f } ->
            words.filter { it.confidence >= 0f }
                .map { it.confidence }.average().toFloat()
        else -> -1f
    }

val LyricLine.isDubbia: Boolean
    get() = dubbia || (effectiveConfidence in 0f..0.75f) ||
        words.any { it.confidence in 0f..0.2f }

// ---------- Raggruppamento frasi (stessi criteri del prototipo) ----------

private val NO_END_WORDS = setOf(
    "in", "una", "un", "uno", "il", "lo", "la", "i", "gli", "le", "di",
    "a", "da", "che", "e", "non", "al", "alla", "nel", "nella", "con",
    "per", "se", "mi", "ti", "si", "ci", "era", "sempre",
)

/**
 * Raggruppa parole con tempi in frasi karaoke leggibili: pause,
 * punteggiatura, cambio segmento, max ~9 parole / 46 caratteri.
 * Stessa logica provata nel prototipo e sul server.
 */
fun groupWordsIntoLines(wordsIn: List<LyricWord>): List<LyricLine> {
    val words = wordsIn.filter { it.text.isNotBlank() }
        .sortedBy { it.startMs }
    if (words.isEmpty()) return emptyList()
    val groups = ArrayList<List<LyricWord>>()
    var cur = ArrayList<LyricWord>()
    fun flush() {
        if (cur.isNotEmpty()) { groups += cur; cur = ArrayList() }
    }
    for (w in words) {
        if (cur.isNotEmpty()) {
            val gap = w.startMs - cur.last().endMs
            val chars = cur.sumOf { it.text.length + 1 }
            val prev = cur.last().text.lowercase()
                .trim(',', '.', ';', ':', '!', '?')
            val newSeg = w.segment != cur.last().segment
            val hard = gap > 750 || (newSeg && cur.size >= 4 && gap > 150)
            val lastChar = cur.last().text.lastOrNull()
            val punct = (lastChar in listOf('.', '?', '!') && cur.size >= 3) ||
                (lastChar == ',' && cur.size >= 5)
            val full = cur.size >= 9 || chars + w.text.length > 46
            if (hard || punct || (full && prev !in NO_END_WORDS)) flush()
            else if (full && cur.size >= 11) flush()
        }
        cur += w
    }
    flush()
    return groups.map { g ->
        val probs = g.map { it.confidence }.filter { it >= 0f }
        val avg = if (probs.isEmpty()) -1f else probs.average().toFloat()
        LyricLine(
            startMs = g.first().startMs,
            text = g.joinToString(" ") { it.text }
                .replace(Regex("\\s+([,.;:!?'])"), "$1"),
            endMs = g.last().endMs,
            words = g,
            avgConfidence = avg,
            dubbia = (avg in 0f..0.75f) ||
                probs.any { it < 0.2f },
        )
    }
}

// ---------- Timer pallini prima della frase ----------

enum class TimerPosition(val label: String) {
    SINISTRA("Sinistra"), DESTRA("Destra"),
    ENTRAMBI("Entrambi"), NESSUNO("Nessuno"),
}

/** Impostazioni timer: windowMs 0 = automatica (max 3 s). */
data class KaraokeTimerSettings(
    val position: TimerPosition = TimerPosition.SINISTRA,
    val windowMs: Long = 0L,
) {
    val label: String
        get() = position.label + " · " +
            if (windowMs <= 0) "Auto" else "${windowMs / 1000} s"
}

/**
 * Progresso timer 0..1 per la frase che inizia a [nextStartMs], o null
 * se non va mostrato: posizione Nessuno, pausa prima della frase
 * < 1,2 s (frasi vicine: niente distrazione), oppure troppo presto.
 * Resta visibile fino a 250 ms dopo l'attacco per l'impulso finale.
 */
fun karaokeTimerProgress(
    nowMs: Long,
    nextStartMs: Long,
    prevEndMs: Long,
    settings: KaraokeTimerSettings,
): Float? {
    if (settings.position == TimerPosition.NESSUNO) return null
    val gap = nextStartMs - prevEndMs
    if (gap < 1200) return null
    val window = if (settings.windowMs > 0) settings.windowMs
        else min(3000L, max(1200L, gap))
    val remain = nextStartMs - nowMs
    if (remain > window || remain < -250) return null
    return (1f - remain.toFloat() / window).coerceIn(0f, 1f)
}

/** Riempimento continuo del pallino i (0..3) dato il progresso. */
fun timerDotFill(progress: Float, index: Int): Float =
    (progress * 4f - index).coerceIn(0f, 1f)

/** Easing morbido tipo SuiteMotion Fluido (ease-out cubic). */
fun karaokeEase(p: Float): Float =
    1f - (1f - p.coerceIn(0f, 1f)).pow(3)

/** Frazione di riempimento di una parola al tempo [nowMs]. */
fun wordFillFraction(word: LyricWord, nowMs: Long): Float = when {
    nowMs >= word.endMs -> 1f
    nowMs <= word.startMs -> 0f
    else -> (nowMs - word.startMs).toFloat() /
        max(50L, word.endMs - word.startMs)
}

// ---------- Correzioni editor ----------

/** Sposta frase e parole di [deltaMs] (mai prima di 0). */
fun nudgeLine(line: LyricLine, deltaMs: Long): LyricLine {
    val d = max(deltaMs, -line.startMs)
    return line.copy(
        startMs = line.startMs + d,
        endMs = if (line.endMs >= 0) line.endMs + d else line.endMs,
        words = line.words.map {
            it.copy(startMs = it.startMs + d, endMs = it.endMs + d)
        },
    )
}

/**
 * Sostituisce il testo della frase: se il numero di parole non cambia
 * i tempi restano; altrimenti vengono ridistribuiti sull'intervallo
 * della frase in proporzione alla lunghezza delle parole.
 */
fun replaceLineText(line: LyricLine, newText: String): LyricLine {
    val clean = newText.trim().replace(Regex("\\s+"), " ")
    if (clean.isBlank()) return line
    val tokens = clean.split(" ")
    val words = when {
        line.words.size == tokens.size ->
            line.words.mapIndexed { i, w -> w.copy(text = tokens[i]) }
        line.words.isNotEmpty() || line.endMs > line.startMs -> {
            val start = line.startMs
            val end = max(line.effectiveEndMs, start + tokens.size * 120L)
            val weights = tokens.map { it.length + 1 }
            val total = weights.sum().toFloat()
            var cursor = start.toFloat()
            tokens.mapIndexed { i, tok ->
                val span = (end - start) * weights[i] / total
                val wStart = cursor.roundToLong()
                cursor += span
                LyricWord(tok, wStart,
                    max(wStart + 50, cursor.roundToLong()), -1f)
            }
        }
        else -> emptyList()
    }
    return line.copy(
        text = clean,
        words = words,
        endMs = words.lastOrNull()?.endMs ?: line.endMs,
        dubbia = false,
    )
}
