package com.davide.videolibera.server

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davide.videolibera.AppState
import com.davide.videolibera.media.fmtSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Client VideoLibera Server (notebook, porta 8790): health con identità
 * servizio, capabilities, upload a chunk con ripresa da offset (re-init
 * con stesso SHA-256), avvio job, polling stato/progresso/motore,
 * download risultato con Range e ripresa, annulla/cancella job.
 * Token Bearer salvato solo cifrato AES-GCM/KeyStore; mai nei log.
 * Il consenso esplicito prima dell'upload è chiesto dalla UI.
 */

/** Cifratura token sul dispositivo: AES-256-GCM, chiave in Android KeyStore. */
object ServerCrypto {
    private const val ALIAS = "videolibera_server_token"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String? = runCatching {
        val (ivB64, dataB64) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE, key(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
        )
        String(cipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()
}

/** Configurazione Server casa: URL in chiaro, token solo cifrato. */
object ServerPrefs {
    private const val PREFS = "videolibera_server"
    private const val KEY_URL = "url"
    private const val KEY_TOKEN_ENC = "token_enc"

    fun url(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_URL, "").orEmpty()

    fun token(ctx: Context): String {
        val enc = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TOKEN_ENC, "").orEmpty()
        return if (enc.isBlank()) "" else ServerCrypto.decrypt(enc).orEmpty()
    }

    fun configured(ctx: Context): Boolean =
        url(ctx).isNotBlank() && token(ctx).isNotBlank()

    fun save(ctx: Context, url: String, token: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_URL, normalizeServerUrl(url))
            .putString(KEY_TOKEN_ENC,
                if (token.isBlank()) "" else ServerCrypto.encrypt(token.trim()))
            .apply()
        AppState.addLog("Server casa configurato: " +
            serverHostLabel(url) + " (token salvato cifrato)")
    }
}

class VideoServerException(
    message: String,
    val code: Int = -1,
    /** Server irraggiungibile (spento/rete): la UI propone il fallback locale. */
    val unreachable: Boolean = false,
) : Exception(message)


/**
 * Stringa nullable da JSON server. ATTENZIONE: org.json su Android
 * restituisce la stringa "null" per un valore JSON null con optString:
 * senza questo controllo un job in esecuzione (error=null) veniva
 * dichiarato fallito con errore "null" al primo polling.
 */
internal fun cleanNullableServerString(raw: String?, isJsonNull: Boolean): String? =
    if (isJsonNull) null else raw?.trim()?.takeIf { it.isNotBlank() && it != "null" }

internal fun JSONObject.optNullableString(name: String): String? =
    cleanNullableServerString(
        if (has(name)) optString(name) else null,
        !has(name) || isNull(name),
    )

data class ServerHealth(
    val version: String,
    val ffmpeg: Boolean?,
    val nvenc: Boolean?,
) {
    fun summary(): String = "$VIDEO_SERVER_SERVICE v$version · motore " +
        engineLabel(null, nvenc) +
        (if (ffmpeg == false) " · ⚠ ffmpeg assente sul server" else "")
}

data class ServerCapabilities(
    val version: String,
    val ffmpeg: Boolean?,
    val nvenc: Boolean?,
    val detail: String,
    /** Karaoke IA da canzone completa disponibile sul server. */
    val karaokeIaAvailable: Boolean = false,
    /** Cosa manca sul server per il karaoke IA (messaggi chiari). */
    val karaokeIaMissing: List<String> = emptyList(),
    val karaokeIaEngine: String? = null,
)

data class ServerJobFile(val name: String, val size: Long)

data class ServerJobStatus(
    val state: String,
    val progress: Float,
    val phase: String,
    val engine: String?,
    val resultName: String?,
    val resultSize: Long,
    val error: String?,
    /** File risultato multipli (job karaoke-ia), vuota per conversioni. */
    val files: List<ServerJobFile> = emptyList(),
) {
    val done: Boolean get() = state.lowercase() in
        listOf("done", "completed", "complete", "success", "finished") ||
        (resultName != null && state.lowercase() !in
            listOf("running", "queued", "uploading", "processing", "pending"))
    val failed: Boolean get() = state.lowercase() in
        listOf("error", "failed", "failure") ||
        (error != null && !done && state.lowercase() !in
            listOf("running", "queued", "uploading", "processing", "pending"))
    val cancelledState: Boolean get() =
        state.lowercase() in listOf("cancelled", "canceled")
}

/** File risultato del job karaoke-ia (allowlist client e server). */
val KARAOKE_IA_FILES = listOf("base.wav", "voce.wav", "progetto.json", "testo.lrc")

class VideoServerClient(baseUrlRaw: String, private val token: String) {

    val baseUrl: String = normalizeServerUrl(baseUrlRaw)
    val hostLabel: String = serverHostLabel(baseUrlRaw)

    private fun open(path: String, method: String,
                     connectTimeoutMs: Int = 10_000,
                     readTimeoutMs: Int = 120_000,
                     auth: Boolean = true): HttpURLConnection {
        val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        if (auth && token.isNotBlank())
            conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("X-VideoLibera-Client", "VideoLibera Android")
        conn.setRequestProperty("Connection", "keep-alive")
        return conn
    }

    private fun readJson(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        if (code !in 200..299) {
            val msg = json.optNullableString("error") ?: "HTTP $code"
            throw VideoServerException(
                when (code) {
                    401, 403 -> "Token mancante o errato per il Server casa: " +
                        "controlla il token nel TXT del server sul Desktop " +
                        "(porta $VIDEO_SERVER_PORT)."
                    else -> "Server casa: $msg"
                }, code)
        }
        return json
    }

    private fun postJson(path: String, body: JSONObject?,
                         readTimeoutMs: Int = 120_000): JSONObject {
        val conn = open(path, "POST", readTimeoutMs = readTimeoutMs)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        } else {
            conn.setFixedLengthStreamingMode(0)
            conn.doOutput = true
            conn.outputStream.use { }
        }
        return readJson(conn)
    }

    /**
     * Health con identità servizio: distingue irraggiungibile, servizio
     * sbagliato a quell'indirizzo e token errato (da /capabilities).
     */
    fun health(timeoutMs: Int = 10_000): ServerHealth {
        val json = try {
            readJson(open("/health", "GET",
                connectTimeoutMs = timeoutMs, readTimeoutMs = timeoutMs,
                auth = false))
        } catch (e: VideoServerException) {
            throw e
        } catch (e: Exception) {
            throw VideoServerException(
                "Server casa non raggiungibile a $hostLabel. Controlla che " +
                    "il notebook sia acceso e sveglio, il server avviato " +
                    "(porta $VIDEO_SERVER_PORT) e di essere sulla stessa " +
                    "rete o con Tailscale attivo. (${e.message})",
                unreachable = true)
        }
        val service = json.optString("service")
        if (!json.optBoolean("ok", false) || service != VIDEO_SERVER_SERVICE) {
            throw VideoServerException(
                "A $hostLabel risponde " +
                    (if (service.isBlank()) "un servizio senza identità"
                     else "\"$service\"") +
                    ", non $VIDEO_SERVER_SERVICE: controlla URL e porta " +
                    "($VIDEO_SERVER_PORT).")
        }
        return ServerHealth(
            version = json.optString("version", "?"),
            ffmpeg = if (json.has("ffmpeg")) json.optBoolean("ffmpeg") else null,
            nvenc = if (json.has("nvenc")) json.optBoolean("nvenc") else null,
        )
    }

    fun capabilities(): ServerCapabilities {
        val json = try {
            readJson(open("/capabilities", "GET"))
        } catch (e: VideoServerException) {
            throw e
        } catch (e: Exception) {
            throw VideoServerException(
                "Server casa non raggiungibile a $hostLabel (${e.message}).",
                unreachable = true)
        }
        val parts = mutableListOf<String>()
        json.optJSONArray("containers")?.let { arr ->
            val list = (0 until arr.length()).map { arr.optString(it) }
                .filter { it.isNotBlank() }
            if (list.isNotEmpty()) parts += "container: ${list.joinToString(", ")}"
        }
        json.optJSONArray("videoCodecs")?.let { arr ->
            val list = (0 until arr.length()).map { arr.optString(it) }
                .filter { it.isNotBlank() }
            if (list.isNotEmpty()) parts += "codec video: ${list.joinToString(", ")}"
        }
        if (json.has("maxUploadBytes") || json.has("maxUploadMb")) {
            val bytes = if (json.has("maxUploadBytes"))
                json.optLong("maxUploadBytes") else json.optLong("maxUploadMb") * 1024 * 1024
            if (bytes > 0) parts += "upload max ${fmtSize(bytes)}"
        }
        val karaoke = json.optJSONObject("karaokeIa")
        val missing = ArrayList<String>()
        karaoke?.optJSONArray("missing")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) missing += s
            }
        }
        return ServerCapabilities(
            version = json.optString("version", "?"),
            ffmpeg = if (json.has("ffmpeg")) json.optBoolean("ffmpeg") else null,
            nvenc = if (json.has("nvenc")) json.optBoolean("nvenc") else null,
            detail = parts.joinToString(" · "),
            karaokeIaAvailable = karaoke?.optBoolean("available", false) ?: false,
            karaokeIaMissing = missing,
            karaokeIaEngine = karaoke?.optNullableString("engine")
                ?.takeIf { it.isNotBlank() },
        )
    }

    /** Test connessione completo: identità servizio + token + motore. */
    fun testConnection(timeoutMs: Int = 10_000): Pair<ServerHealth, ServerCapabilities> {
        val health = health(timeoutMs)
        val caps = capabilities()
        if (health.ffmpeg == false || caps.ffmpeg == false) {
            throw VideoServerException(
                "Server raggiunto ($hostLabel) ma manca ffmpeg sul " +
                    "notebook: ripara l'installazione del server, " +
                    "altrimenti non può convertire.")
        }
        return health to caps
    }

    /** Init job (idempotente per SHA-256): restituisce jobId e byte già ricevuti. */
    fun initJob(filename: String, size: Long, sha256: String,
                params: ServerConvertParams): Pair<String, Long> {
        val paramsJson = JSONObject()
        for ((k, v) in params.toMap()) paramsJson.put(k, v ?: JSONObject.NULL)
        return initJobRaw(filename, size, sha256, paramsJson)
    }

    /** Init job con params liberi (es. kind karaoke-ia). */
    fun initJobRaw(filename: String, size: Long, sha256: String,
                   paramsJson: JSONObject): Pair<String, Long> {
        val json = postJson("/jobs/init", JSONObject()
            .put("filename", filename)
            .put("size", size)
            .put("sha256", sha256)
            .put("params", paramsJson))
        val jobId = json.optString("jobId").ifBlank { json.optString("id") }
        if (jobId.isBlank())
            throw VideoServerException("Server casa: init senza jobId nella risposta.")
        return jobId to json.optLong("received", 0L).coerceIn(0L, size)
    }

    /** Un chunk a offset esplicito; restituisce i byte ricevuti dal server. */
    fun uploadChunk(jobId: String, offset: Long, bytes: ByteArray, length: Int): Long {
        val conn = open("/jobs/$jobId/chunk?offset=$offset", "PUT",
            readTimeoutMs = 180_000)
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setFixedLengthStreamingMode(length)
        conn.outputStream.use { it.write(bytes, 0, length) }
        val json = readJson(conn)
        return if (json.has("received")) json.optLong("received")
            else offset + length
    }

    fun startJob(jobId: String) {
        postJson("/jobs/$jobId/start", null)
    }

    fun jobStatus(jobId: String): ServerJobStatus {
        val json = readJson(open("/jobs/$jobId", "GET",
            connectTimeoutMs = 10_000, readTimeoutMs = 30_000))
        val files = ArrayList<ServerJobFile>()
        json.optJSONArray("files")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name")
                if (name.isNotBlank())
                    files += ServerJobFile(name, o.optLong("size", -1L))
            }
        }
        return ServerJobStatus(
            state = json.optString("state", ""),
            progress = normalizeServerProgress(
                if (json.has("progress")) json.optDouble("progress", -1.0) else -1.0),
            phase = json.optString("phase", ""),
            engine = json.optNullableString("engine"),
            resultName = json.optNullableString("resultName"),
            resultSize = json.optLong("resultSize", -1L),
            error = json.optNullableString("error"),
            files = files,
        )
    }

    fun cancelJob(jobId: String) {
        runCatching { postJson("/jobs/$jobId/cancel", null, readTimeoutMs = 15_000) }
    }

    fun deleteJob(jobId: String) {
        runCatching { readJson(open("/jobs/$jobId", "DELETE",
            connectTimeoutMs = 10_000, readTimeoutMs = 15_000)) }
    }

    /**
     * Download risultato con Range: riprende dai byte già su disco se la
     * connessione cade; verifica la dimensione attesa se dichiarata.
     */
    fun downloadResult(jobId: String, dest: File, expectedSize: Long,
                       cancelled: () -> Boolean,
                       onProgress: (Float) -> Unit) =
        downloadPath("/jobs/$jobId/result", dest, expectedSize,
            cancelled, onProgress)

    /** Download di un file risultato nominato (job karaoke-ia). */
    fun downloadJobFile(jobId: String, name: String, dest: File,
                        expectedSize: Long, cancelled: () -> Boolean,
                        onProgress: (Float) -> Unit) {
        require(name in KARAOKE_IA_FILES) { "File risultato non previsto: $name" }
        downloadPath("/jobs/$jobId/files/$name", dest, expectedSize,
            cancelled, onProgress)
    }

    private fun downloadPath(path: String, dest: File, expectedSize: Long,
                             cancelled: () -> Boolean,
                             onProgress: (Float) -> Unit) {
        var failures = 0
        while (true) {
            if (cancelled()) throw InterruptedException("Annullato")
            val have = if (dest.exists()) dest.length() else 0L
            if (expectedSize > 0 && have >= expectedSize) break
            try {
                val conn = open(path, "GET",
                    readTimeoutMs = 180_000)
                if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                val code = conn.responseCode
                if (code !in 200..299) {
                    val text = conn.errorStream?.bufferedReader()
                        ?.use { it.readText() } ?: ""
                    val msg = runCatching { JSONObject(text).optNullableString("error") }
                        .getOrNull() ?: "HTTP $code"
                    throw VideoServerException("Download risultato: $msg", code)
                }
                // 200 invece di 206 con Range chiesto = server ripartito
                // da zero: tronca e riscrivi, mai appendere a metà.
                val append = have > 0 && code == 206
                var written = if (append) have else 0L
                RandomAccessFile(dest, "rw").use { raf ->
                    if (!append) raf.setLength(0)
                    raf.seek(written)
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (cancelled()) throw InterruptedException("Annullato")
                            val read = input.read(buffer)
                            if (read <= 0) break
                            raf.write(buffer, 0, read)
                            written += read
                            if (expectedSize > 0)
                                onProgress((written.toFloat() / expectedSize)
                                    .coerceIn(0f, 1f))
                        }
                    }
                }
                if (expectedSize <= 0 || dest.length() >= expectedSize) break
                failures++
                if (failures > 6) throw VideoServerException(
                    "Download risultato incompleto: ${fmtSize(dest.length())} " +
                        "su ${fmtSize(expectedSize)} dopo più riprese.")
            } catch (e: InterruptedException) {
                throw e
            } catch (e: VideoServerException) {
                throw e
            } catch (e: IOException) {
                failures++
                AppState.addLog("Download risultato interrotto " +
                    "(${e.message}): riprendo da ${fmtSize(dest.length())}")
                if (failures > 6) throw VideoServerException(
                    "Download risultato fallito dopo più riprese: ${e.message}",
                    unreachable = true)
                Thread.sleep(1_500L * failures)
            }
        }
        if (expectedSize > 0 && dest.length() != expectedSize) {
            AppState.addLog("Risultato server: dimensione ${dest.length()} " +
                "diversa dall'attesa $expectedSize")
        }
    }
}

data class ServerRunResult(
    val file: File,
    val resultName: String,
    val engineLabel: String,
)

private fun sha256Hex(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Esegue una conversione sul Server casa end-to-end. Il consenso è già
 * stato chiesto dalla UI; qui: preparazione file locale (copia in cache
 * se sorgente content://, per SHA-256 e ripresa chunk), health, init,
 * upload riprendibile, polling, download risultato, pulizia job.
 * Progresso complessivo: preparazione 0-3%, upload 3-45%, server
 * 45-90%, download 90-99%. Annulla = POST cancel + DELETE best-effort.
 */
suspend fun runOnServer(
    ctx: Context,
    sourceUri: Uri,
    filename: String,
    params: ServerConvertParams,
    cancelled: () -> Boolean,
    onProgress: (Float, String) -> Unit,
): ServerRunResult = withContext(Dispatchers.IO) {
    val url = ServerPrefs.url(ctx)
    val token = ServerPrefs.token(ctx)
    if (url.isBlank() || token.isBlank()) throw VideoServerException(
        "Server casa non configurato: ingranaggio → Server casa " +
            "(URL e token dal TXT sul Desktop, porta $VIDEO_SERVER_PORT).")
    val client = VideoServerClient(url, token)
    val safety = classifyServerUrl(url)
    AppState.addLog("Server casa: job \"$filename\" verso " +
        "${client.hostLabel} (${routeLabel(safety)}), ${params.summary()}")

    var tempSource: File? = null
    var jobId: String? = null
    try {
        // 1) Sorgente locale leggibile a offset (file diretto o copia cache).
        onProgress(0.01f, "Preparo il file da inviare…")
        val direct = if (sourceUri.scheme == "file")
            sourceUri.path?.let { File(it) }?.takeIf { it.exists() } else null
        val source: File = direct ?: run {
            val ext = filename.substringAfterLast('.', "")
                .takeIf { it.length in 1..8 }?.let { ".$it" } ?: ""
            val tmp = File(ctx.cacheDir, "server_src_${System.nanoTime()}$ext")
            tempSource = tmp
            val input = ctx.contentResolver.openInputStream(sourceUri)
                ?: throw VideoServerException(
                    "Sorgente non leggibile per l'invio al server: $filename")
            input.use { ins ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    while (true) {
                        if (cancelled()) throw InterruptedException("Annullato")
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        copied += read
                    }
                    AppState.addLog("Server casa: sorgente preparata " +
                        "in cache (${fmtSize(copied)})")
                }
            }
            tmp
        }
        val size = source.length()
        if (size <= 0) throw VideoServerException(
            "File sorgente vuoto o non leggibile: $filename")
        val sha = source.inputStream().use { sha256Hex(it) }
        if (cancelled()) throw InterruptedException("Annullato")

        // 2) Identità servizio + token prima di inviare byte.
        onProgress(0.03f, "Contatto il Server casa (${client.hostLabel})…")
        val (health, _) = client.testConnection()
        AppState.addLog("Server casa: ${health.summary()}")

        // 3) Init + upload a chunk con ripresa.
        var received: Long
        val init = client.initJob(filename, size, sha, params)
        jobId = init.first; received = init.second
        if (received > 0) AppState.addLog(
            "Server casa: ripresa upload da ${fmtSize(received)} su ${fmtSize(size)}")
        val chunkSize = 4 * 1024 * 1024
        val buffer = ByteArray(chunkSize)
        var failures = 0
        RandomAccessFile(source, "r").use { raf ->
            while (received < size) {
                if (cancelled()) throw InterruptedException("Annullato")
                val len = minOf(chunkSize.toLong(), size - received).toInt()
                raf.seek(received)
                raf.readFully(buffer, 0, len)
                try {
                    val ack = client.uploadChunk(jobId!!, received, buffer, len)
                    received = ack.coerceIn(received + len, size)
                        .let { if (ack in (received + 1)..size) ack else received + len }
                    failures = 0
                } catch (e: VideoServerException) {
                    throw e
                } catch (e: IOException) {
                    failures++
                    if (failures > 6) throw VideoServerException(
                        "Upload al Server casa fallito dopo più riprese " +
                            "(${fmtSize(received)} su ${fmtSize(size)}): " +
                            "${e.message}. Riprova: la ripresa riparte " +
                            "dai byte già ricevuti.", unreachable = true)
                    AppState.addLog("Upload interrotto (${e.message}): " +
                        "riprendo dai byte ricevuti dal server")
                    delay(1_500L * failures)
                    // Re-init idempotente: il server dichiara l'offset vero.
                    val again = runCatching {
                        client.initJob(filename, size, sha, params)
                    }.getOrNull()
                    if (again != null) {
                        jobId = again.first
                        received = again.second
                    }
                    continue
                }
                val p = 0.03f + 0.42f * (received.toFloat() / size)
                onProgress(p, "Invio al Server casa: ${fmtSize(received)} " +
                    "su ${fmtSize(size)}" +
                    if (safety == ServerUrlSafety.TAILSCALE)
                        " (via Tailscale: se la connessione è in relay " +
                            "l'upload può essere lento)" else "")
            }
        }
        if (cancelled()) throw InterruptedException("Annullato")

        // 4) Avvio + polling stato/progresso/motore.
        client.startJob(jobId!!)
        AppState.addLog("Server casa: job $jobId avviato")
        var status: ServerJobStatus
        var pollFailures = 0
        while (true) {
            if (cancelled()) throw InterruptedException("Annullato")
            status = try {
                client.jobStatus(jobId!!).also { pollFailures = 0 }
            } catch (e: VideoServerException) {
                throw e
            } catch (e: IOException) {
                pollFailures++
                if (pollFailures > 10) throw VideoServerException(
                    "Server casa non risponde più durante l'elaborazione " +
                        "(${e.message}): il job potrebbe continuare sul " +
                        "notebook, ma da qui non posso seguirlo.",
                    unreachable = true)
                onProgress(-1f, "Server casa non risponde, riprovo…")
                delay(2_000)
                continue
            }
            val engine = engineLabel(status.engine, health.nvenc)
            if (status.failed) throw VideoServerException(
                "Elaborazione sul Server casa fallita" +
                    (status.error?.let { ": $it" } ?: " (stato ${status.state})"))
            if (status.cancelledState)
                throw InterruptedException("Annullato sul server")
            if (status.done) break
            val sp = if (status.progress >= 0f) status.progress else 0f
            onProgress(0.45f + 0.45f * sp,
                "Server casa · $engine" +
                    (status.phase.takeIf { it.isNotBlank() }
                        ?.let { " · $it" } ?: " · elaborazione in corso") +
                    if (status.progress >= 0f)
                        " · ${(status.progress * 100).toInt()}%" else "")
            delay(1_500)
        }
        val engine = engineLabel(status.engine, health.nvenc)
        val resultName = status.resultName
            ?: (filename.substringBeforeLast('.') + "." + params.container)
        AppState.addLog("Server casa: job completato, motore $engine, " +
            "risultato $resultName" +
            if (status.resultSize > 0) " (${fmtSize(status.resultSize)})" else "")

        // 5) Download risultato con ripresa Range.
        val ext = resultName.substringAfterLast('.', params.container)
        val dest = File(ctx.cacheDir, "server_result_${System.nanoTime()}.$ext")
        client.downloadResult(jobId!!, dest, status.resultSize, cancelled) { p ->
            onProgress(0.90f + 0.09f * p,
                "Scarico il risultato dal Server casa…")
        }
        onProgress(0.99f, "Risultato scaricato dal Server casa ($engine)")
        ServerRunResult(dest, resultName, engine)
    } catch (e: CancellationException) {
        jobId?.let { id ->
            withContext(NonCancellable) {
                client.cancelJob(id); client.deleteJob(id)
            }
            AppState.addLog("Server casa: job $id annullato e cancellato")
        }
        throw e
    } catch (e: InterruptedException) {
        jobId?.let { id ->
            withContext(NonCancellable) {
                client.cancelJob(id); client.deleteJob(id)
            }
            AppState.addLog("Server casa: job $id annullato e cancellato")
        }
        throw e
    } finally {
        // Pulizia: job sul server (dopo download riuscito) e copia cache.
        jobId?.let { id ->
            withContext(NonCancellable) { client.deleteJob(id) }
        }
        tempSource?.let { runCatching { it.delete() } }
    }
}

data class KaraokeAiRunResult(
    /** File scaricati in cache per nome (base.wav, voce.wav, …). */
    val files: Map<String, File>,
    val engineLabel: String,
)

/**
 * Job karaoke-ia end-to-end sul Server casa: consenso già chiesto
 * dalla UI. Upload a chunk con ripresa, fasi dichiarate dal server
 * (separazione, trascrizione, sincronizzazione), download di
 * base/voce/progetto.json/testo.lrc. Nessun fallback silenzioso:
 * server irraggiungibile o karaoke IA non installato = errore chiaro.
 */
suspend fun runKaraokeAiOnServer(
    ctx: Context,
    sourceUri: Uri,
    filename: String,
    language: String,
    lyricsText: String,
    title: String,
    artist: String,
    allowModelDownload: Boolean,
    cancelled: () -> Boolean,
    onProgress: (Float, String) -> Unit,
): KaraokeAiRunResult = withContext(Dispatchers.IO) {
    val url = ServerPrefs.url(ctx)
    val token = ServerPrefs.token(ctx)
    if (url.isBlank() || token.isBlank()) throw VideoServerException(
        "Server casa non configurato: ingranaggio → Server casa " +
            "(URL e token dal TXT sul Desktop, porta $VIDEO_SERVER_PORT).")
    val client = VideoServerClient(url, token)
    val safety = classifyServerUrl(url)
    val params = JSONObject()
        .put("kind", "karaoke-ia")
        .put("language", language)
        .put("lyricsText", lyricsText)
        .put("allowModelDownload", allowModelDownload)
        .put("title", title)
        .put("artist", artist)
    AppState.addLog("Karaoke IA: job \"$filename\" verso ${client.hostLabel} " +
        "(${routeLabel(safety)}), lingua=$language, " +
        "testo fornito=${lyricsText.isNotBlank()}, " +
        "download modelli consentito=$allowModelDownload")

    var tempSource: File? = null
    var jobId: String? = null
    try {
        onProgress(0.01f, "Preparo la canzone da inviare…")
        val direct = if (sourceUri.scheme == "file")
            sourceUri.path?.let { File(it) }?.takeIf { it.exists() } else null
        val source: File = direct ?: run {
            val ext = filename.substringAfterLast('.', "")
                .takeIf { it.length in 1..8 }?.let { ".$it" } ?: ""
            val tmp = File(ctx.cacheDir, "karaokeia_src_${System.nanoTime()}$ext")
            tempSource = tmp
            val input = ctx.contentResolver.openInputStream(sourceUri)
                ?: throw VideoServerException(
                    "Canzone non leggibile per l'invio al server: $filename")
            input.use { ins ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) throw InterruptedException("Annullato")
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
            }
            tmp
        }
        val size = source.length()
        if (size <= 0) throw VideoServerException(
            "File canzone vuoto o non leggibile: $filename")
        val sha = source.inputStream().use { sha256Hex(it) }
        if (cancelled()) throw InterruptedException("Annullato")

        onProgress(0.03f, "Contatto il Server casa (${client.hostLabel})…")
        val (health, caps) = client.testConnection()
        AppState.addLog("Karaoke IA: ${health.summary()} · " +
            "karaokeIa disponibile=${caps.karaokeIaAvailable} " +
            "motore=${caps.karaokeIaEngine ?: "?"}")
        // Se mancano solo i modelli e Davide ha consentito il download
        // sul server, il job può partire: li scarica il server.
        val onlyModelsMissing = caps.karaokeIaMissing.isNotEmpty() &&
            caps.karaokeIaMissing.all {
                it.contains("modello", ignoreCase = true) ||
                    it.contains("model", ignoreCase = true)
            }
        if (!caps.karaokeIaAvailable &&
            !(allowModelDownload && onlyModelsMissing)) {
            val missing = caps.karaokeIaMissing.joinToString("; ")
                .ifBlank { "modulo karaoke IA non presente (server da aggiornare)" }
            throw VideoServerException(
                "Sul Server casa il karaoke IA non è pronto: $missing. " +
                    "Aggiorna il server con il pacchetto fornito e " +
                    "installa le dipendenze IA, poi riprova. " +
                    "Nessun ripiego silenzioso: la canzone non è stata inviata.")
        }

        var received: Long
        val init = client.initJobRaw(filename, size, sha, params)
        jobId = init.first; received = init.second
        val chunkSize = 4 * 1024 * 1024
        val buffer = ByteArray(chunkSize)
        var failures = 0
        RandomAccessFile(source, "r").use { raf ->
            while (received < size) {
                if (cancelled()) throw InterruptedException("Annullato")
                val len = minOf(chunkSize.toLong(), size - received).toInt()
                raf.seek(received)
                raf.readFully(buffer, 0, len)
                try {
                    val ack = client.uploadChunk(jobId!!, received, buffer, len)
                    received = if (ack in (received + 1)..size) ack
                        else received + len
                    failures = 0
                } catch (e: VideoServerException) {
                    throw e
                } catch (e: IOException) {
                    failures++
                    if (failures > 6) throw VideoServerException(
                        "Upload al Server casa fallito dopo più riprese " +
                            "(${fmtSize(received)} su ${fmtSize(size)}): " +
                            "${e.message}. Riprova: la ripresa riparte " +
                            "dai byte già ricevuti.", unreachable = true)
                    delay(1_500L * failures)
                    val again = runCatching {
                        client.initJobRaw(filename, size, sha, params)
                    }.getOrNull()
                    if (again != null) {
                        jobId = again.first
                        received = again.second
                    }
                    continue
                }
                onProgress(0.03f + 0.27f * (received.toFloat() / size),
                    "Invio canzone al Server casa: ${fmtSize(received)} " +
                        "su ${fmtSize(size)}")
            }
        }
        if (cancelled()) throw InterruptedException("Annullato")

        client.startJob(jobId!!)
        AppState.addLog("Karaoke IA: job $jobId avviato")
        var status: ServerJobStatus
        var pollFailures = 0
        while (true) {
            if (cancelled()) throw InterruptedException("Annullato")
            status = try {
                client.jobStatus(jobId!!).also { pollFailures = 0 }
            } catch (e: VideoServerException) {
                throw e
            } catch (e: IOException) {
                pollFailures++
                if (pollFailures > 10) throw VideoServerException(
                    "Server casa non risponde più durante il karaoke IA " +
                        "(${e.message}): il job potrebbe continuare sul " +
                        "notebook, ma da qui non posso seguirlo.",
                    unreachable = true)
                onProgress(-1f, "Server casa non risponde, riprovo…")
                delay(2_000)
                continue
            }
            if (status.failed) throw VideoServerException(
                "Karaoke IA sul Server casa fallito" +
                    (status.error?.let { ": $it" } ?: " (stato ${status.state})"))
            if (status.cancelledState)
                throw InterruptedException("Annullato sul server")
            if (status.done) break
            val sp = if (status.progress >= 0f) status.progress else 0f
            onProgress(0.30f + 0.55f * sp,
                "Server casa" +
                    (status.engine?.let { " · $it" } ?: "") +
                    (status.phase.takeIf { it.isNotBlank() }
                        ?.let { " · $it" } ?: " · elaborazione in corso") +
                    if (status.progress >= 0f)
                        " · ${(status.progress * 100).toInt()}%" else "")
            delay(1_500)
        }
        val engine = status.engine ?: caps.karaokeIaEngine ?: "Karaoke IA"
        val declared = status.files.associateBy { it.name }
        val missingFiles = KARAOKE_IA_FILES.filter { it !in declared }
        if (missingFiles.isNotEmpty()) throw VideoServerException(
            "Server casa: job finito ma mancano i file " +
                missingFiles.joinToString(", ") +
                ". Controlla il log del server sul notebook.")
        AppState.addLog("Karaoke IA: job completato, motore $engine")

        val outDir = File(ctx.cacheDir, "karaoke_ia_${System.nanoTime()}")
            .apply { mkdirs() }
        val downloaded = LinkedHashMap<String, File>()
        KARAOKE_IA_FILES.forEachIndexed { i, name ->
            val dest = File(outDir, name)
            client.downloadJobFile(jobId!!, name, dest,
                declared[name]?.size ?: -1L, cancelled) { p ->
                onProgress(0.85f + 0.14f * ((i + p) / KARAOKE_IA_FILES.size),
                    "Scarico $name dal Server casa…")
            }
            downloaded[name] = dest
        }
        onProgress(0.99f, "Karaoke IA pronto ($engine)")
        KaraokeAiRunResult(downloaded, engine)
    } catch (e: CancellationException) {
        jobId?.let { id ->
            withContext(NonCancellable) {
                client.cancelJob(id); client.deleteJob(id)
            }
            AppState.addLog("Karaoke IA: job $id annullato e cancellato")
        }
        throw e
    } catch (e: InterruptedException) {
        jobId?.let { id ->
            withContext(NonCancellable) {
                client.cancelJob(id); client.deleteJob(id)
            }
            AppState.addLog("Karaoke IA: job $id annullato e cancellato")
        }
        throw e
    } finally {
        jobId?.let { id ->
            withContext(NonCancellable) { client.deleteJob(id) }
        }
        tempSource?.let { runCatching { it.delete() } }
    }
}
