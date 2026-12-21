package com.davide.videolibera.editor

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToLong

/**
 * Nucleo editor VideoLibera v2 (codice originale).
 *
 * Onestà AI: analisi locale del segnale (scene/movimento/volti/energia)
 * più, se scaricati, modelli semantici veri (YAMNet audio, CLIP visione,
 * ASR sherpa-onnx) in SemanticEngine.kt. Il prompt è un parser italiano
 * a regole, non un LLM: capisce le richieste elencate in app e dichiara
 * quelle che non capisce.
 */

enum class ClipKind { VIDEO, PHOTO, AUDIO }

data class EditorClip(
    val id: String = UUID.randomUUID().toString(),
    val uri: String,
    val name: String,
    val kind: ClipKind,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0,
    val trimEndMs: Long = sourceDurationMs,
    val volume: Float = 1f,
    val speed: Float = 1f,
    val text: String = "",
    val reason: String = "",
) {
    val durationMs: Long get() =
        ((trimEndMs - trimStartMs).coerceAtLeast(100) / speed).roundToLong()
    fun sourceTimeAt(localMs: Long): Long =
        (trimStartMs + localMs * speed).roundToLong()
            .coerceIn(trimStartMs, trimEndMs)
}

enum class EditorAspect(val label: String, val w: Int, val h: Int) {
    ORIZZONTALE("16:9 orizzontale", 16, 9),
    VERTICALE("9:16 verticale", 9, 16),
    QUADRATO("1:1 quadrato", 1, 1),
}

data class EditorProject(
    val name: String = "Progetto editor",
    val clips: List<EditorClip> = emptyList(),
    val aspect: EditorAspect = EditorAspect.ORIZZONTALE,
    val subtitles: Boolean = false,
) {
    val durationMs: Long get() = clips.sumOf { it.durationMs }
    fun clipAt(timeMs: Long): Pair<Int, Long>? {
        var acc = 0L
        clips.forEachIndexed { i, c ->
            if (timeMs < acc + c.durationMs) return i to (timeMs - acc)
            acc += c.durationMs
        }
        return if (clips.isEmpty()) null
        else clips.lastIndex to clips.last().durationMs
    }
    fun startOf(index: Int): Long =
        clips.take(index).sumOf { it.durationMs }

    fun toJson(): String {
        val arr = JSONArray()
        clips.forEach { c ->
            arr.put(JSONObject()
                .put("id", c.id).put("uri", c.uri).put("name", c.name)
                .put("kind", c.kind.name)
                .put("sourceDurationMs", c.sourceDurationMs)
                .put("trimStartMs", c.trimStartMs)
                .put("trimEndMs", c.trimEndMs)
                .put("volume", c.volume.toDouble())
                .put("speed", c.speed.toDouble())
                .put("text", c.text).put("reason", c.reason))
        }
        return JSONObject().put("name", name).put("aspect", aspect.name)
            .put("subtitles", subtitles).put("clips", arr).toString()
    }

    companion object {
        fun fromJson(s: String): EditorProject {
            val o = JSONObject(s)
            val arr = o.optJSONArray("clips") ?: JSONArray()
            val clips = (0 until arr.length()).map { i ->
                val c = arr.getJSONObject(i)
                EditorClip(
                    id = c.optString("id", UUID.randomUUID().toString()),
                    uri = c.getString("uri"),
                    name = c.optString("name", "clip"),
                    kind = runCatching {
                        ClipKind.valueOf(c.optString("kind", "VIDEO"))
                    }.getOrDefault(ClipKind.VIDEO),
                    sourceDurationMs = c.optLong("sourceDurationMs", 3000),
                    trimStartMs = c.optLong("trimStartMs", 0),
                    trimEndMs = c.optLong("trimEndMs",
                        c.optLong("sourceDurationMs", 3000)),
                    volume = c.optDouble("volume", 1.0).toFloat(),
                    speed = c.optDouble("speed", 1.0).toFloat(),
                    text = c.optString("text", ""),
                    reason = c.optString("reason", ""),
                )
            }
            return EditorProject(
                name = o.optString("name", "Progetto editor"),
                clips = clips,
                aspect = runCatching {
                    EditorAspect.valueOf(o.optString("aspect",
                        EditorAspect.ORIZZONTALE.name))
                }.getOrDefault(EditorAspect.ORIZZONTALE),
                subtitles = o.optBoolean("subtitles", false),
            )
        }
    }
}

// ---------- Prompt italiano (parser a regole, dichiarato) ----------

data class MontageRequest(
    val targetDurationMs: Long? = null,
    val highlights: Boolean = true,
    val removeSilence: Boolean = false,
    val fastPace: Boolean = false,
    val slowPace: Boolean = false,
    val aspect: EditorAspect? = null,
    val subtitles: Boolean = false,
    val faces: Boolean = false,
    val motion: Boolean = false,
    val calm: Boolean = false,
    val onlySinging: Boolean = false,
    val removeSpeech: Boolean = false,
    val onlySpeech: Boolean = false,
    val keepApplause: Boolean = false,
    val removeApplause: Boolean = false,
    val phrase: String = "",
    val visualConcepts: List<String> = emptyList(),
    val understood: List<String> = emptyList(),
    val ignored: List<String> = emptyList(),
)

fun parseMontagePrompt(raw: String): MontageRequest {
    val p = " " + raw.lowercase()
        .replace('à', 'a').replace('è', 'e').replace('é', 'e')
        .replace('ì', 'i').replace('ò', 'o').replace('ù', 'u') + " "
    val understood = mutableListOf<String>()
    var target: Long? = null
    Regex("""(\d+)\s*(secondi|secondo|sec|s)\b""").find(p)?.let {
        target = it.groupValues[1].toLong() * 1000
        understood += "durata circa ${it.groupValues[1]} secondi"
    }
    if (target == null) Regex("""(\d+)\s*(minuti|minuto|min)\b""")
        .find(p)?.let {
            target = it.groupValues[1].toLong() * 60_000
            understood += "durata circa ${it.groupValues[1]} minuti"
        }
    if (target == null && ("un minuto" in p || "1 minuto" in p)) {
        target = 60_000; understood += "durata circa 1 minuto"
    }
    if (target == null && ("mezzo minuto" in p || "30 secondi" in p)) {
        target = 30_000; understood += "durata circa 30 secondi"
    }
    if (target == null && ("short" in p || "reel" in p || "tiktok" in p)) {
        target = 60_000; understood += "formato breve circa 60 secondi"
    }
    fun has(vararg words: String) = words.any { it in p }
    val highlights = has("salient", "miglior", "momenti", "highlight",
        "importanti", "belli")
    if (highlights) understood += "punti salienti"
    val silence = has("silenzi", "pause", "vuoti", "morti")
    if (silence) understood += "togli silenzi e pause"
    val fast = has("veloce", "ritmo alto", "dinamico", "serrato",
        "tagli rapidi")
    if (fast) understood += "ritmo veloce"
    val slow = has("lento", "rilassato", "respiro", "calmo")
    if (slow) understood += "ritmo lento"
    val aspect = when {
        has("verticale", "9:16", "reel", "tiktok", "short", "storie") ->
            EditorAspect.VERTICALE
        has("orizzontale", "16:9", "youtube", "tv") ->
            EditorAspect.ORIZZONTALE
        has("quadrato", "1:1") -> EditorAspect.QUADRATO
        else -> null
    }
    aspect?.let { understood += it.label }
    val subtitles = has("sottotitol", "testo", "didascal", "caption")
    if (subtitles) understood += "traccia testo/sottotitoli da rifinire"
    val faces = has("volti", "volto", "persone", "facce", "viso")
    if (faces) understood += "preferisci i volti"
    val motion = has("movimento", "azione", "sport", "dinamic")
    if (motion) understood += "preferisci movimento/azione"
    val calm = has("tranquill", "panoramic", "paesagg", "stabile")
    if (calm) understood += "preferisci scene tranquille"
    // --- Semantica (richiede pacchetti scaricati, dichiarato in UI) ---
    val onlySinging = has("solo canto", "solo le parti cantate",
        "parti cantate", "quando canta", "solo cantato")
    if (onlySinging) understood += "solo parti cantate (AI audio)"
    val removeSpeech = has("togli il parlato", "senza parlato",
        "elimina il parlato", "niente parlato", "taglia il parlato")
    if (removeSpeech) understood += "togli il parlato (AI audio)"
    val onlySpeech = has("solo parlato", "solo le parti parlate",
        "quando parla", "solo discorso")
    if (onlySpeech) understood += "solo parlato (AI audio)"
    val keepApplause = has("applausi") &&
        !has("togli gli applausi", "senza applausi", "niente applausi")
    if (keepApplause) understood += "mantieni gli applausi (AI audio)"
    val removeApplause = has("togli gli applausi", "senza applausi",
        "niente applausi", "elimina gli applausi")
    if (removeApplause) understood += "togli gli applausi (AI audio)"
    var phrase = ""
    Regex("""(?:quando dice|frase|parole?)\s*[:«"']?\s*([^»"'.]+)""")
        .find(raw.lowercase())?.let {
            phrase = it.groupValues[1].trim().trim('«', '»', '"', '\'')
            if (phrase.isNotBlank())
                understood += "quando dice \"$phrase\" (trascrizione AI)"
        }
    val conceptMap = listOf(
        "microfono" to "microfono", "palco" to "palco",
        "pubblico" to "pubblico", "chitarra" to "chitarra",
        "pianoforte" to "pianoforte", "piano" to "pianoforte",
        "ballo" to "ballo", "ballano" to "ballo",
        "paesaggio" to "paesaggio", "primo piano" to "volto in primo piano",
        "persona che canta" to "persona che canta",
    )
    val visualConcepts = conceptMap.filter { it.first in p }
        .map { it.second }.distinct()
    if (visualConcepts.isNotEmpty())
        understood += "visione: ${visualConcepts.joinToString(", ")} (AI visione)"
    if (understood.isEmpty())
        understood += "punti salienti (interpretazione predefinita)"
    return MontageRequest(target, highlights || understood.size == 1,
        silence, fast, slow, aspect, subtitles, faces, motion, calm,
        onlySinging, removeSpeech, onlySpeech, keepApplause,
        removeApplause, phrase, visualConcepts, understood)
}

// ---------- Analisi salienza e proposta ----------

data class SegmentScore(
    val clipIndex: Int,
    val startMs: Long,
    val endMs: Long,
    val score: Double,
    val reasons: List<String>,
    val silent: Boolean = false,
    // Semantica AI (vuoti/zero se pacchetti non scaricati)
    val labels: List<String> = emptyList(),
    val transcript: String = "",
    val singing: Double = 0.0,
    val speech: Double = 0.0,
    val music: Double = 0.0,
    val applause: Double = 0.0,
    val visual: Map<String, Double> = emptyMap(),
)

data class MontageProposal(
    val project: EditorProject,
    val request: MontageRequest,
    val notes: List<String>,
)

/**
 * Costruisce una proposta NON distruttiva: nuove clip ritagliate dagli
 * originali, in ordine cronologico, con motivazione per segmento.
 * L'utente la applica (annullabile) o la scarta.
 */
fun buildProposal(project: EditorProject, request: MontageRequest,
                  segments: List<SegmentScore>): MontageProposal {
    val notes = mutableListOf<String>()
    val target = request.targetDurationMs
        ?: (project.durationMs / 3).coerceIn(10_000, 90_000)
    val segLen = when {
        request.fastPace -> 2_500L
        request.slowPace -> 6_000L
        else -> 4_000L
    }
    var pool = segments.filter { it.endMs > it.startMs }
    if (request.removeSilence) {
        val before = pool.size
        pool = pool.filter { !it.silent }
        notes += "Segmenti silenziosi esclusi: ${before - pool.size}"
    }
    // Filtri semantici: agiscono solo se i punteggi AI esistono.
    val hasSemantic = pool.any {
        it.singing > 0 || it.speech > 0 || it.music > 0 ||
            it.applause > 0 || it.transcript.isNotBlank() ||
            it.visual.isNotEmpty()
    }
    fun norm(t: String) = t.lowercase()
        .replace('à', 'a').replace('è', 'e').replace('é', 'e')
        .replace('ì', 'i').replace('ò', 'o').replace('ù', 'u')
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()
    if (request.onlySinging || request.removeSpeech ||
        request.onlySpeech || request.keepApplause ||
        request.removeApplause || request.phrase.isNotBlank() ||
        request.visualConcepts.isNotEmpty()) {
        if (!hasSemantic) {
            notes += "Richiesta semantica ma nessun pacchetto AI " +
                "scaricato/attivo: scarica Audio/Visione/Trascrizione " +
                "nella sezione Motori AI. Proposta col solo segnale."
        } else {
            val before = pool.size
            pool = pool.filter { seg ->
                var keep = true
                if (request.onlySinging && seg.singing < 0.15) keep = false
                if (request.removeSpeech && seg.speech >= 0.35 &&
                    seg.singing < 0.15) keep = false
                if (request.onlySpeech && seg.speech < 0.30) keep = false
                if (request.keepApplause && seg.applause < 0.10 &&
                    seg.singing < 0.15) keep = false
                if (request.removeApplause && seg.applause >= 0.20)
                    keep = false
                if (request.phrase.isNotBlank() &&
                    norm(request.phrase) !in norm(seg.transcript))
                    keep = false
                if (request.visualConcepts.isNotEmpty() &&
                    request.visualConcepts.none {
                        (seg.visual[it] ?: 0.0) >= 0.20 }) keep = false
                keep
            }
            notes += "Filtro semantico: $before -> ${pool.size} segmenti"
            // Punteggio: premia ciò che il prompt chiede.
            pool = pool.map { seg ->
                var bonus = 0.0
                if (request.onlySinging) bonus += seg.singing
                if (request.onlySpeech) bonus += seg.speech * 0.6
                if (request.keepApplause) bonus += seg.applause
                request.visualConcepts.forEach {
                    bonus += (seg.visual[it] ?: 0.0)
                }
                if (request.phrase.isNotBlank() &&
                    seg.transcript.isNotBlank()) bonus += 0.5
                seg.copy(score = seg.score + bonus)
            }
        }
    }
    if (pool.isEmpty()) {
        notes += "Nessun segmento soddisfa la richiesta: proposta " +
            "vuota, la timeline resta com'è. Prova a scaricare i " +
            "pacchetti AI o ad allargare il prompt."
        return MontageProposal(project, request, notes)
    }
    // Selezione golosa per punteggio, senza sovrapposizioni nella
    // stessa clip, fino alla durata target.
    val chosen = mutableListOf<SegmentScore>()
    var total = 0L
    for (s in pool.sortedByDescending { it.score }) {
        if (total >= target) break
        val overlap = chosen.any { it.clipIndex == s.clipIndex &&
            s.startMs < it.endMs && it.startMs < s.endMs }
        if (overlap) continue
        val len = minOf(s.endMs - s.startMs, segLen,
            (target - total).coerceAtLeast(1_000))
        if (len < 800) continue
        chosen += s.copy(endMs = s.startMs + len)
        total += len
    }
    chosen.sortWith(compareBy({ it.clipIndex }, { it.startMs }))
    val clips = chosen.map { s ->
        val src = project.clips[s.clipIndex]
        src.copy(
            id = UUID.randomUUID().toString(),
            trimStartMs = s.startMs, trimEndMs = s.endMs,
            text = when {
                request.subtitles && s.transcript.isNotBlank() ->
                    s.transcript.take(90)
                request.subtitles && src.text.isBlank() ->
                    "Testo da rifinire"
                else -> src.text
            },
            reason = s.reasons.joinToString(", ")
                .ifBlank { "segmento saliente" } +
                " · punteggio ${"%.2f".format(s.score)}",
        )
    }
    notes += "Proposta: ${clips.size} segmenti, " +
        "${total / 1000} s su target ${target / 1000} s, " +
        "ordine cronologico originale."
    if (request.subtitles) notes += if (clips.any {
            it.text.isNotBlank() && it.text != "Testo da rifinire" })
        "Sottotitoli reali dalla trascrizione AI, modificabili clip " +
            "per clip."
    else "Sottotitoli: traccia testo da rifinire; scarica un " +
        "pacchetto Trascrizione per sottotitoli reali."
    return MontageProposal(
        project.copy(clips = clips,
            aspect = request.aspect ?: project.aspect,
            subtitles = request.subtitles || project.subtitles),
        request, notes)
}

// ---------- Pacchetti modello opzionali (architettura onesta) ----------

data class AiModelPack(
    val id: String,
    val label: String,
    val purpose: String,
    val approxSizeMb: Int,
    val included: Boolean,
    val note: String,
)

/**
 * Registro dei motori: quello incluso è analisi del segnale locale.
 * I pacchetti pesanti sono dichiarati come architettura futura: finché
 * included=false non esiste download né funzione attiva da dichiarare.
 */
val AI_MODEL_PACKS = listOf(
    AiModelPack("signal", "Analisi locale inclusa",
        "Scene, movimento, nitidezza, volti (API Android), energia audio",
        0, true, "Attiva, offline, nessuna dimensione extra."),
    AiModelPack("audio", "Audio YAMNet",
        "Canto, parlato, musica, applausi (521 suoni AudioSet)",
        16, true, "Scaricabile, Apache-2.0 Google, SHA-256 verificato."),
    AiModelPack("vision", "Visione CLIP ViT-B/32",
        "Persona, microfono, palco, pubblico, strumenti",
        155, true, "Scaricabile, MIT OpenAI, SHA-256 verificato."),
    AiModelPack("asr", "Trascrizione Whisper/Parakeet",
        "Parole con timestamp, sottotitoli reali, ricerca frase",
        161, true,
        "Scaricabile a scelta: base 161 MB, small 376 MB, " +
        "Parakeet 672 MB. Licenze MIT/CC BY 4.0."),
    AiModelPack("llm", "Prompt libero LLM (futuro)",
        "Interpretare richieste complesse in linguaggio naturale",
        900, false,
        "Non incluso: il prompt è un parser italiano a regole " +
        "sopra etichette AI vere. Nessun LLM finto."),
)