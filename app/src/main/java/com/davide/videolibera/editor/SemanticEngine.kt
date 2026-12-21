package com.davide.videolibera.editor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.davide.videolibera.AppState
import com.davide.videolibera.media.decodeAudio
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Analisi semantica AI locale VideoLibera v2.1 (codice originale).
 *
 * Modelli veri, scaricabili a scelta per peso, licenze chiare, SHA-256
 * pinnati verificati scaricando i file il 2026-12-19:
 * - YAMNet (Google, Apache-2.0) export ONNX bragigmbh: 521 classi
 *   AudioSet da waveform 16 kHz. Validato: parlato 0,93 su nota vocale,
 *   musica 0,93 sulla base Teorema, applausi ~0. Il canto da solo è
 *   debole (0,03-0,15): il punteggio canto combina Singing/Vocal music
 *   con co-presenza voce+musica, dichiarato in app.
 * - CLIP ViT-B/32 (OpenAI, MIT) export Xenova quantizzato: visione+
 *   testo, concetti in inglese mappati da prompt italiano.
 *   Validato: screenshot riconosciuto come top-1.
 * - ASR sherpa-onnx (Apache-2.0): Whisper base/small (MIT),
 *   Parakeet TDT 0.6B v3 (CC BY 4.0 NVIDIA), riuso catalogo
 *   TrascriviLibera con gli stessi SHA.
 * Niente viene dichiarato attivo finché il pacchetto non è scaricato
 * e verificato sul telefono.
 */

data class SemFile(val name: String, val url: String,
                   val bytes: Long, val sha256: String)

data class SemPack(
    val id: String, val title: String, val purpose: String,
    val license: String, val dir: String, val files: List<SemFile>,
) { val totalBytes: Long get() = files.sumOf { it.bytes } }

object SemanticCatalog {
    private const val HF = "https://huggingface.co"
    private const val GH =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download"
    private val vad = SemFile("silero_vad.onnx",
        "$GH/asr-models/silero_vad.onnx", 643_854L,
        "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6")

    val audio = SemPack("audio", "Audio · YAMNet",
        "Riconosce canto, parlato, musica, applausi e altri suoni",
        "Apache-2.0 (Google)", "yamnet", listOf(
            SemFile("yamnet.onnx",
                "$HF/bragigmbh/yamnet-onnx/resolve/main/yamnet_wave15600.onnx",
                16_061_896L,
                "eeb6971b50009526c918a324b8816c83b266856830c375cb3181efbce0f727a3"),
            SemFile("yamnet_class_map.csv",
                "$HF/bragigmbh/yamnet-onnx/resolve/main/yamnet_class_map.csv",
                14_096L,
                "cdf24d193e196d9e95912a2667051ae203e92a2ba09449218ccb40ef787c6df2"),
        ))

    val vision = SemPack("vision", "Visione · CLIP ViT-B/32",
        "Riconosce persona, microfono, palco, pubblico, strumenti",
        "MIT (OpenAI)", "clip-vit-b32", listOf(
            SemFile("vision_model.onnx",
                "$HF/Xenova/clip-vit-base-patch32/resolve/main/onnx/vision_model_quantized.onnx",
                89_117_001L,
                "583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299"),
            SemFile("text_model.onnx",
                "$HF/Xenova/clip-vit-base-patch32/resolve/main/onnx/text_model_quantized.onnx",
                64_504_507L,
                "73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a"),
            SemFile("vocab.json",
                "$HF/Xenova/clip-vit-base-patch32/resolve/main/vocab.json",
                862_328L,
                "5047b556ce86ccaf6aa22b3ffccfc52d391ea4accdab9c2f2407da5b742d4363"),
            SemFile("merges.txt",
                "$HF/Xenova/clip-vit-base-patch32/resolve/main/merges.txt",
                524_619L,
                "9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a"),
        ))

    val asrRapido = SemPack("asr-rapido", "Trascrizione · Whisper base",
        "Parole e sottotitoli reali, multilingue italiano incluso",
        "MIT (OpenAI) + sherpa-onnx Apache-2.0", "whisper-base", listOf(
            SemFile("base-encoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx",
                29_120_534L,
                "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
            SemFile("base-decoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx",
                130_672_026L,
                "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
            SemFile("base-tokens.txt",
                "$HF/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt",
                816_730L,
                "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
            vad,
        ))

    val asrPreciso = SemPack("asr-preciso", "Trascrizione · Whisper small",
        "Italiano più preciso, anche misto italiano+inglese",
        "MIT (OpenAI) + sherpa-onnx Apache-2.0", "whisper-small", listOf(
            SemFile("small-encoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-encoder.int8.onnx",
                112_442_483L,
                "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9"),
            SemFile("small-decoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-decoder.int8.onnx",
                262_226_114L,
                "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee"),
            SemFile("small-tokens.txt",
                "$HF/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-tokens.txt",
                816_730L,
                "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
            vad,
        ))

    val asrQualita = SemPack("asr-qualita",
        "Trascrizione · Parakeet TDT 0.6B v3",
        "Massima precisione italiano, 25 lingue europee",
        "CC BY 4.0 (NVIDIA) + sherpa-onnx Apache-2.0", "parakeet-v3",
        listOf(
            SemFile("encoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/encoder.int8.onnx",
                653_312_901L,
                "269c3819b33395c9a85b68afa6378d76cb52ccb2f38cb9e657285c23e0a1ebe8"),
            SemFile("decoder.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/decoder.int8.onnx",
                11_845_274L,
                "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
            SemFile("joiner.int8.onnx",
                "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/joiner.int8.onnx",
                6_355_277L,
                "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
            SemFile("tokens.txt",
                "$HF/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/tokens.txt",
                93_939L,
                "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
            vad,
        ))

    val packs = listOf(audio, vision, asrRapido, asrPreciso, asrQualita)
    val asrPacks = listOf(asrRapido, asrPreciso, asrQualita)
    fun byId(id: String): SemPack = packs.firstOrNull { it.id == id } ?: audio
}

class SemanticStore(context: Context) {
    private val root = File(context.filesDir, "semantic-models")
        .apply { mkdirs() }
    fun dir(pack: SemPack): File = File(root, pack.dir).apply { mkdirs() }
    fun file(pack: SemPack, f: SemFile): File = File(dir(pack), f.name)
    fun path(pack: SemPack, name: String): String =
        File(dir(pack), name).absolutePath
    fun isReady(pack: SemPack): Boolean = pack.files.all {
        val f = file(pack, it); f.exists() && f.length() == it.bytes
    }
    fun delete(pack: SemPack) { dir(pack).deleteRecursively() }

    /** Download con ripresa Range e verifica SHA-256. Null = ok. */
    fun download(pack: SemPack,
                 onProgress: (Float, String) -> Unit,
                 cancelled: () -> Boolean = { false }): String? {
        var doneBefore = 0L
        for (mf in pack.files) {
            if (cancelled()) throw InterruptedException("Annullato")
            val dest = file(pack, mf)
            if (dest.exists() && dest.length() == mf.bytes) {
                doneBefore += mf.bytes
                onProgress(doneBefore.toFloat() / pack.totalBytes,
                    "${mf.name} già presente")
                continue
            }
            val err = downloadFile(pack, mf, cancelled) { got ->
                onProgress((doneBefore + got).toFloat() / pack.totalBytes,
                    "Scarico ${mf.name}")
            }
            if (err != null) return err
            doneBefore += mf.bytes
        }
        onProgress(1f, "${pack.title} pronto")
        return null
    }

    private fun downloadFile(pack: SemPack, mf: SemFile,
                             cancelled: () -> Boolean,
                             onBytes: (Long) -> Unit): String? {
        val part = File(dir(pack), mf.name + ".part")
        repeat(3) { attempt ->
            try {
                var existing = if (part.exists()) part.length() else 0L
                if (existing > mf.bytes) { part.delete(); existing = 0 }
                val conn = URL(mf.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                if (existing in 1 until mf.bytes)
                    conn.setRequestProperty("Range", "bytes=$existing-")
                conn.connect()
                val code = conn.responseCode
                if (code != 200 && code != 206)
                    return "Download ${mf.name}: HTTP $code"
                val append = code == 206 && existing > 0
                var got = if (append) existing else 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            // Annulla reale anche a metà file: il
                            // .part resta e il download riprende.
                            if (cancelled())
                                throw InterruptedException("Annullato")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); got += n; onBytes(got)
                        }
                    }
                }
                if (part.length() != mf.bytes) {
                    if (attempt < 2) return@repeat
                    return "Download ${mf.name} incompleto, riprova: " +
                        "riprende da dove si è fermato."
                }
                if (!sha256(part).equals(mf.sha256, true)) {
                    part.delete()
                    return "Verifica SHA-256 fallita per ${mf.name}: " +
                        "file scartato."
                }
                val dest = file(pack, mf)
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest))
                    return "Impossibile salvare ${mf.name}"
                return null
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= 2)
                    return "Download ${mf.name}: " +
                        "${e.message ?: e.javaClass.simpleName}"
            }
        }
        return "Download ${mf.name} fallito"
    }

    companion object {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

// ---------- Concetti visivi CLIP (prompt EN, etichette IT) ----------

val VISUAL_CONCEPTS: List<Pair<String, String>> = listOf(
    "persona che canta" to
        "a person singing into a microphone",
    "microfono" to "a close-up of a microphone",
    "palco" to "a concert stage with lights",
    "pubblico" to "a crowd of people watching a concert",
    "persona" to "a person",
    "volto in primo piano" to "a close-up of a person's face",
    "chitarra" to "a person playing guitar",
    "pianoforte" to "a person playing piano",
    "ballo" to "people dancing",
    "paesaggio" to "a landscape",
    "interno" to "an indoor room",
    "schermo" to "a smartphone screen",
)

// ---------- Tokenizer BPE CLIP (originale, vocab/merges MIT) ----------

class ClipTokenizer(vocabFile: File, mergesFile: File) {
    private val vocab: Map<String, Int>
    private val ranks: Map<Pair<String, String>, Int>
    private val byteEncoder: Map<Int, Char>

    init {
        val obj = JSONObject(vocabFile.readText())
        val map = HashMap<String, Int>()
        obj.keys().forEach { k -> map[k] = obj.getInt(k) }
        vocab = map
        val r = HashMap<Pair<String, String>, Int>()
        mergesFile.readLines().drop(1).filter { it.isNotBlank() }
            .forEachIndexed { i, line ->
                val p = line.trim().split(" ")
                if (p.size == 2) r[p[0] to p[1]] = i
            }
        ranks = r
        val bs = ((33..126) + (161..172) + (174..255)).toMutableList()
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0..255) if (b !in bs) { bs += b; cs += 256 + n; n++ }
        byteEncoder = bs.zip(cs.map { it.toChar() }).toMap()
    }

    private fun bpe(token: String): List<String> {
        var word = token.dropLast(1).map { it.toString() } +
            (token.last() + "</w>")
        if (word.size == 1) return word
        while (true) {
            var best: Pair<String, String>? = null
            var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) {
                val rank = ranks[word[i] to word[i + 1]] ?: continue
                if (rank < bestRank) {
                    bestRank = rank; best = word[i] to word[i + 1]
                }
            }
            val big = best ?: break
            val new = mutableListOf<String>()
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 &&
                    (word[i] to word[i + 1]) == big) {
                    new += word[i] + word[i + 1]; i += 2
                } else { new += word[i]; i++ }
            }
            word = new
            if (word.size == 1) break
        }
        return word
    }

    fun encode(text: String): LongArray {
        val ids = mutableListOf(vocab["<|startoftext|>"] ?: 49406)
        val pattern = Regex(
            "<\\|startoftext\\|>|<\\|endoftext\\|>|'s|'t|'re|'ve|'m|'ll|'d" +
                "|[\\p{L}\\p{N}]+|[^\\s\\p{L}\\p{N}]+")
        for (m in pattern.findAll(text.lowercase())) {
            val enc = m.value.toByteArray(Charsets.UTF_8)
                .joinToString("") { byteEncoder[it.toInt() and 0xFF]
                    .toString() }
            for (piece in bpe(enc)) vocab[piece]?.let { ids += it }
        }
        ids += vocab["<|endoftext|>"] ?: 49407
        return ids.take(77).map { it.toLong() }.toLongArray()
    }
}

// ---------- Analisi semantica ----------

data class TranscriptSpan(val startMs: Long, val endMs: Long,
                          val text: String)

private fun mono16k(ctx: Context, clip: EditorClip): FloatArray? {
    if (clip.kind == ClipKind.PHOTO) return null
    val pcm = runCatching {
        decodeAudio(ctx, Uri.parse(clip.uri), clip.name)
    }.getOrNull() ?: return null
    val mono = pcm.monoMix()
    if (pcm.sampleRate == 16000) return mono
    val ratio = pcm.sampleRate / 16000.0
    val outLen = (mono.size / ratio).toInt()
    return FloatArray(outLen) { i ->
        val pos = i * ratio
        val idx = pos.toInt().coerceIn(0, mono.size - 1)
        val frac = (pos - idx).toFloat()
        val next = mono[min(idx + 1, mono.size - 1)]
        mono[idx] * (1 - frac) + next * frac
    }
}

private class YamNet(store: SemanticStore) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val labels: List<String>
    init {
        val pack = SemanticCatalog.audio
        labels = File(store.path(pack, "yamnet_class_map.csv"))
            .readLines().drop(1).mapNotNull { line ->
                val parts = line.split(",")
                if (parts.size >= 3) parts[2].trim('"') else null
            }
        session = env.createSession(store.path(pack, "yamnet.onnx"),
            OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
            })
    }
    /** Punteggi medi per finestra [startMs] -> mappa etichetta EN. */
    fun windows(samples: FloatArray,
                cancelled: () -> Boolean = { false },
                onWindow: (Int, Int) -> Unit = { _, _ -> }):
            List<Pair<Long, FloatArray>> {
        val out = mutableListOf<Pair<Long, FloatArray>>()
        val total = max(1, (samples.size - 15600) / 8000 + 1)
        var i = 0
        while (i + 15600 <= samples.size) {
            if (cancelled()) throw InterruptedException("Annullato")
            val input = samples.copyOfRange(i, i + 15600)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                longArrayOf(15600)).use { tensor ->
                session.run(mapOf("waveform" to tensor)).use { res ->
                    val scores = (res[2] as OnnxTensor).floatBuffer
                    val arr = FloatArray(521)
                    scores.get(arr)
                    out += (i * 1000L / 16000) to arr
                }
            }
            i += 8000
            if (out.size % 4 == 0 || out.size == total)
                onWindow(out.size, total)
        }
        return out
    }
    fun labelIndex(name: String): Int = labels.indexOf(name)
    fun close() = session.close()
}

private class ClipVision(store: SemanticStore) {
    private val env = OrtEnvironment.getEnvironment()
    private val vision: OrtSession
    private val conceptEmbeds: List<Pair<String, FloatArray>>
    init {
        val pack = SemanticCatalog.vision
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
        }
        vision = env.createSession(
            store.path(pack, "vision_model.onnx"), opts)
        val text = env.createSession(
            store.path(pack, "text_model.onnx"), opts)
        val tok = ClipTokenizer(File(store.path(pack, "vocab.json")),
            File(store.path(pack, "merges.txt")))
        conceptEmbeds = VISUAL_CONCEPTS.map { (itLabel, enPrompt) ->
            val ids = tok.encode(enPrompt)
            val emb = OnnxTensor.createTensor(env,
                LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
                .use { tensor ->
                    text.run(mapOf("input_ids" to tensor)).use { res ->
                        val buf = (res[0] as OnnxTensor).floatBuffer
                        FloatArray(512).also { buf.get(it) }
                    }
                }
            itLabel to normalize(emb)
        }
        text.close()
    }
    private fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
            .coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }
    fun concepts(bmp: Bitmap): Map<String, Double> {
        val side = 224
        val scale = side.toFloat() / min(bmp.width, bmp.height)
        val scaled = Bitmap.createScaledBitmap(bmp,
            max(side, (bmp.width * scale).toInt()),
            max(side, (bmp.height * scale).toInt()), true)
        val cropped = Bitmap.createBitmap(scaled,
            (scaled.width - side) / 2, (scaled.height - side) / 2,
            side, side)
        val px = IntArray(side * side)
        cropped.getPixels(px, 0, side, 0, 0, side, side)
        if (scaled !== bmp) scaled.recycle()
        cropped.recycle()
        val mean = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        val std = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
        val input = FloatArray(3 * side * side)
        for (i in px.indices) {
            val c = px[i]
            input[i] = (Color.red(c) / 255f - mean[0]) / std[0]
            input[side * side + i] =
                (Color.green(c) / 255f - mean[1]) / std[1]
            input[2 * side * side + i] =
                (Color.blue(c) / 255f - mean[2]) / std[2]
        }
        val emb = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
            longArrayOf(1, 3, side.toLong(), side.toLong())).use { t ->
            vision.run(mapOf("pixel_values" to t)).use { res ->
                val buf = (res[0] as OnnxTensor).floatBuffer
                FloatArray(512).also { buf.get(it) }
            }
        }
        val n = normalize(emb)
        return conceptEmbeds.associate { (label, ce) ->
            var dot = 0.0
            for (i in n.indices) dot += n[i] * ce[i]
            label to dot
        }
    }
    fun close() = vision.close()
}

private fun transcribeClip(store: SemanticStore, pack: SemPack,
                           samples: FloatArray,
                           cancelled: () -> Boolean,
                           onProgress: (Float) -> Unit = {}):
        List<TranscriptSpan> {
    val threads = Runtime.getRuntime().availableProcessors()
        .coerceIn(2, 6)
    val modelConfig = if (pack.id == "asr-qualita") OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
            encoder = store.path(pack, "encoder.int8.onnx"),
            decoder = store.path(pack, "decoder.int8.onnx"),
            joiner = store.path(pack, "joiner.int8.onnx")),
        tokens = store.path(pack, "tokens.txt"),
        numThreads = threads, provider = "cpu",
        modelType = "nemo_transducer",
    ) else OfflineModelConfig(
        whisper = OfflineWhisperModelConfig(
            encoder = store.path(pack,
                if (pack.id == "asr-preciso") "small-encoder.int8.onnx"
                else "base-encoder.int8.onnx"),
            decoder = store.path(pack,
                if (pack.id == "asr-preciso") "small-decoder.int8.onnx"
                else "base-decoder.int8.onnx"),
            language = "", task = "transcribe"),
        tokens = store.path(pack,
            if (pack.id == "asr-preciso") "small-tokens.txt"
            else "base-tokens.txt"),
        numThreads = threads, provider = "cpu",
    )
    val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
        modelConfig = modelConfig, decodingMethod = "greedy_search"))
    val vad = Vad(config = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = store.path(pack, "silero_vad.onnx"),
            threshold = 0.5f, minSilenceDuration = 0.5f,
            minSpeechDuration = 0.25f, windowSize = 512,
            maxSpeechDuration = 20f),
        sampleRate = 16000, numThreads = 1, provider = "cpu"))
    val out = mutableListOf<TranscriptSpan>()
    fun drain() {
        while (!vad.empty()) {
            val seg = vad.front(); vad.pop()
            onProgress((seg.start.toFloat() /
                max(1, samples.size)).coerceIn(0f, 0.99f))
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(seg.samples, 16000)
                recognizer.decode(stream)
                val text = recognizer.getResult(stream).text.trim()
                if (text.isNotBlank()) out += TranscriptSpan(
                    seg.start * 1000L / 16000,
                    (seg.start + seg.samples.size) * 1000L / 16000, text)
            } finally { stream.release() }
            onProgress(((seg.start + seg.samples.size).toFloat() /
                max(1, samples.size)).coerceIn(0f, 1f))
        }
    }
    try {
        var i = 0
        while (i < samples.size) {
            if (cancelled()) throw InterruptedException("Annullato")
            val end = min(samples.size, i + 512)
            vad.acceptWaveform(samples.copyOfRange(i, end))
            drain()
            i = end
            if (i % 16000 < 512)
                onProgress((i.toFloat() / max(1, samples.size)) * 0.25f)
        }
        vad.flush(); drain()
    } finally {
        vad.release(); recognizer.release()
    }
    return out
}

/**
 * Arricchisce i segmenti di salienza con etichette semantiche reali
 * dei pacchetti scaricati. Restituisce segmenti aggiornati + note.
 */
fun enrichSemantic(ctx: Context, project: EditorProject,
                   base: List<SegmentScore>, asrPackId: String,
                   onProgress: (Float, String) -> Unit,
                   cancelled: () -> Boolean): Pair<List<SegmentScore>, List<String>> {
    val store = SemanticStore(ctx)
    val notes = mutableListOf<String>()
    val useAudio = store.isReady(SemanticCatalog.audio)
    val useVision = store.isReady(SemanticCatalog.vision)
    val asrPack = SemanticCatalog.byId(asrPackId)
    val useAsr = asrPack in SemanticCatalog.asrPacks &&
        store.isReady(asrPack)
    if (!useAudio && !useVision && !useAsr) {
        notes += "Nessun pacchetto semantico scaricato: analisi del " +
            "segnale soltanto. Scarica Audio/Visione/Trascrizione " +
            "per capire canto, parlato e contenuto."
        return base to notes
    }
    val yamnet = if (useAudio) runCatching { YamNet(store) }
        .onFailure { notes += "YAMNet non avviato: ${it.message}" }
        .getOrNull() else null
    val clipVision = if (useVision) runCatching { ClipVision(store) }
        .onFailure { notes += "CLIP non avviato: ${it.message}" }
        .getOrNull() else null
    if (useAudio && yamnet != null)
        notes += "Audio YAMNet attivo (Apache-2.0)"
    if (useVision && clipVision != null)
        notes += "Visione CLIP attiva (MIT)"
    if (useAsr) notes += "Trascrizione ${asrPack.title} attiva"

    // Unità di lavoro stimate per progresso/ETA reali: caricamento
    // modelli, decodifica, finestre YAMNet, secondi ASR, segmenti CLIP.
    val segmentCounts = project.clips.indices.map { ci ->
        base.count { it.clipIndex == ci }.coerceAtLeast(1) }
    fun clipUnits(ci: Int): Double {
        val clip = project.clips[ci]
        val durSec = max(1.0, (clip.trimEndMs - clip.trimStartMs) / 1000.0)
        var u = 0.0
        if (yamnet != null || useAsr) u += 2.0
        if (yamnet != null && clip.kind != ClipKind.PHOTO) u += durSec * 2.0
        if (useAsr && clip.kind != ClipKind.PHOTO) u += durSec * 3.0
        if (clipVision != null && clip.kind != ClipKind.AUDIO)
            u += segmentCounts[ci] * 3.0
        return max(1.0, u)
    }
    val loadUnits = (if (yamnet != null) 3.0 else 0.0) +
        (if (clipVision != null) 6.0 else 0.0) + if (useAsr) 3.0 else 0.0
    val totalUnits = max(1.0, loadUnits +
        project.clips.indices.sumOf { clipUnits(it) })
    var completedUnits = 0.0
    fun report(label: String, extra: Double = 0.0) = onProgress(
        ((completedUnits + extra) / totalUnits).toFloat()
            .coerceIn(0f, 0.995f), label)
    report("AI semantica: modelli pronti, preparo i segmenti")
    completedUnits += loadUnits
    val idxSpeech = yamnet?.labelIndex("Speech") ?: -1
    val idxSinging = yamnet?.labelIndex("Singing") ?: -1
    val idxVocal = yamnet?.labelIndex("Vocal music") ?: -1
    val idxMusic = yamnet?.labelIndex("Music") ?: -1
    val idxApplause = yamnet?.labelIndex("Applause") ?: -1
    val idxCheer = yamnet?.labelIndex("Cheering") ?: -1
    val idxSilence = yamnet?.labelIndex("Silence") ?: -1

    val enriched = base.toMutableList()
    try {
        project.clips.forEachIndexed { ci, clip ->
            if (cancelled()) throw InterruptedException("Annullato")
            val clipStartUnits = completedUnits
            val thisClipUnits = clipUnits(ci)
            report("AI semantica: clip ${ci + 1}/${project.clips.size} · " +
                clip.name)
            val samples = if (yamnet != null || useAsr) {
                report("AI semantica: decodifico audio ${clip.name}")
                mono16k(ctx, clip).also { completedUnits += 2.0 }
            } else null
            if (cancelled()) throw InterruptedException("Annullato")
            val yamnetUnits = if (yamnet != null && samples != null)
                max(1.0, (clip.trimEndMs - clip.trimStartMs) / 500.0)
                else 0.0
            val windows = if (yamnet != null && samples != null)
                yamnet.windows(samples, cancelled) { done, total ->
                    report("AI audio YAMNet: finestra $done/$total · " +
                        clip.name, yamnetUnits * done / total)
                } else emptyList()
            completedUnits += yamnetUnits
            val asrUnits = if (useAsr && samples != null)
                max(1.0, (clip.trimEndMs - clip.trimStartMs) / 1000.0 * 3.0)
                else 0.0
            val transcript = if (useAsr && samples != null)
                runCatching {
                    transcribeClip(store, asrPack, samples, cancelled) { f ->
                        report("AI trascrizione ${asrPack.title}: " +
                            "${(f * 100).toInt()}% · ${clip.name}",
                            asrUnits * f)
                    }
                }.onFailure {
                    if (it is InterruptedException) throw it
                    notes += "Trascrizione ${clip.name} fallita: " +
                        "${it.message}"
                }.getOrDefault(emptyList()) else emptyList()
            completedUnits += asrUnits
            if (transcript.isNotEmpty())
                notes += "Trascrizione ${clip.name}: " +
                    "${transcript.size} frasi con timestamp"
            val retriever = if (clipVision != null &&
                clip.kind == ClipKind.VIDEO)
                MediaMetadataRetriever() else null
            try {
                retriever?.setDataSource(ctx, Uri.parse(clip.uri))
                val segIndices = enriched.indices.filter {
                    enriched[it].clipIndex == ci }
                segIndices.forEachIndexed { segPos, si ->
                    if (cancelled())
                        throw InterruptedException("Annullato")
                    val seg = enriched[si]
                    var speech = 0.0; var singing = 0.0; var vocal = 0.0
                    var music = 0.0; var applause = 0.0; var silence = 0.0
                    var nWin = 0
                    for ((wStart, scores) in windows) {
                        if (wStart + 975 < seg.startMs ||
                            wStart >= seg.endMs) continue
                        nWin++
                        fun s(idx: Int) =
                            if (idx >= 0) scores[idx].toDouble() else 0.0
                        speech = max(speech, s(idxSpeech))
                        singing = max(singing, s(idxSinging))
                        vocal = max(vocal, s(idxVocal))
                        music = max(music, s(idxMusic))
                        applause = max(applause,
                            max(s(idxApplause), s(idxCheer)))
                        silence = max(silence, s(idxSilence))
                    }
                    // Canto: YAMNet Singing è debole da solo; la
                    // co-presenza voce+musica è il segnale affidabile
                    // (validato su base/voce/parlato reali).
                    val singingScore = max(max(singing, vocal),
                        sqrt(speech * music))
                    val speechScore = speech * (1.0 - music * 0.75)
                    val labels = mutableListOf<String>()
                    if (nWin > 0) {
                        if (singingScore >= 0.18)
                            labels += "canto ${pct(singingScore)}"
                        if (speechScore >= 0.35)
                            labels += "parlato ${pct(speechScore)}"
                        if (music >= 0.35)
                            labels += "musica ${pct(music)}"
                        if (applause >= 0.15)
                            labels += "applausi ${pct(applause)}"
                        if (silence >= 0.5)
                            labels += "silenzio ${pct(silence)}"
                    }
                    var visual: Map<String, Double> = emptyMap()
                    if (clipVision != null) {
                        val bmp = when (clip.kind) {
                            ClipKind.PHOTO -> decodePhoto(ctx,
                                Uri.parse(clip.uri), 480)
                            ClipKind.VIDEO -> retriever?.let { r ->
                                val us = (seg.startMs + seg.endMs) / 2 *
                                    1000
                                if (Build.VERSION.SDK_INT >= 27)
                                    r.getScaledFrameAtTime(us,
                                        MediaMetadataRetriever
                                            .OPTION_CLOSEST, 480, 480)
                                else r.getFrameAtTime(us,
                                    MediaMetadataRetriever.OPTION_CLOSEST)
                            }
                            ClipKind.AUDIO -> null
                        }
                        if (bmp != null) {
                            visual = runCatching { clipVision.concepts(bmp) }
                                .getOrDefault(emptyMap())
                            bmp.recycle()
                            visual.entries.sortedByDescending { it.value }
                                .take(2).filter { it.value >= 0.20 }
                                .forEach {
                                    labels += "${it.key} " +
                                        pct(it.value)
                                }
                        }
                    }
                    val segText = transcript.filter {
                        it.endMs > seg.startMs && it.startMs < seg.endMs
                    }.joinToString(" ") { it.text }
                    enriched[si] = seg.copy(
                        labels = labels,
                        transcript = segText,
                        singing = singingScore, speech = speechScore,
                        music = music, applause = applause,
                        visual = visual,
                        reasons = (seg.reasons + labels).distinct(),
                    )
                    if (clipVision != null && clip.kind != ClipKind.AUDIO)
                        report("AI visione CLIP: segmento " +
                            "${segPos + 1}/${segIndices.size} · " +
                            clip.name, 3.0 * (segPos + 1))
                }
            } finally { retriever?.release() }
            completedUnits = clipStartUnits + thisClipUnits
            report("AI semantica: clip ${ci + 1}/${project.clips.size} " +
                "completata")
        }
    } finally {
        yamnet?.close(); clipVision?.close()
    }
    onProgress(1f, "Analisi semantica completata")
    AppState.addLog("Analisi semantica: ${notes.joinToString(" · ")}")
    return enriched to notes
}

private fun pct(v: Double): String = "${(v * 100).toInt()}%"
