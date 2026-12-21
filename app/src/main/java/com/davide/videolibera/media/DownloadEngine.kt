package com.davide.videolibera.media

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Motore download HTTP puro JVM (OkHttp): progresso, velocità, ETA,
 * annulla, ripresa con Range, richieste a blocchi sequenziali per i
 * file grandi (i server googlevideo a volte limitano la connessione
 * singola intera), retry con ripresa, verifica dimensione finale.
 * Testabile fuori dal telefono contro un server locale.
 */
class DownloadCancelled : Exception("Download annullato")

object DownloadEngine {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val CHUNK = 8L * 1024 * 1024

    /**
     * Scarica [url] in [dest] (file parziale conservato per la ripresa).
     * [expectedSize] <= 0 se sconosciuta. Ritorna la dimensione finale.
     * onProgress(done, totalOrMinus1, bytesPerSec, etaSecOrMinus1)
     */
    fun download(
        url: String,
        dest: File,
        expectedSize: Long,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long, Long, Long) -> Unit,
        log: (String) -> Unit = {},
    ): Long {
        dest.parentFile?.mkdirs()
        var attempt = 0
        var lastError: Exception? = null
        while (attempt < 4) {
            attempt++
            try {
                return downloadOnce(url, dest, expectedSize, isCancelled,
                    onProgress, log)
            } catch (e: DownloadCancelled) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val done = if (dest.exists()) dest.length() else 0L
                log("Download interrotto (tentativo $attempt/4) a " +
                    "$done byte: ${e.javaClass.simpleName}: ${e.message}")
                if (attempt >= 4) break
                // Pausa breve poi ripresa da dove era arrivato.
                var waited = 0L
                while (waited < 1500L * attempt) {
                    if (isCancelled()) throw DownloadCancelled()
                    Thread.sleep(150); waited += 150
                }
            }
        }
        throw IOException("Download fallito dopo 4 tentativi: " +
            "${lastError?.javaClass?.simpleName}: ${lastError?.message}",
            lastError)
    }

    private fun downloadOnce(
        url: String, dest: File, expectedSize: Long,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long, Long, Long) -> Unit,
        log: (String) -> Unit,
    ): Long {
        var done = if (dest.exists()) dest.length() else 0L
        if (expectedSize > 0 && done == expectedSize) {
            onProgress(done, expectedSize, 0, 0)
            log("File già completo (${done} byte), nessuna richiesta")
            return done
        }
        if (expectedSize > 0 && done > expectedSize) {
            log("Parziale più grande del previsto ($done > $expectedSize): ricomincio")
            dest.delete(); done = 0
        }
        var total = expectedSize
        var speedEma = 0.0
        var lastReportAt = System.currentTimeMillis()
        var lastReportBytes = done
        fun report(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastReportAt < 250) return
            val dt = (now - lastReportAt) / 1000.0
            if (dt > 0.05) {
                val inst = (done - lastReportBytes) / dt
                speedEma = if (speedEma == 0.0) inst
                           else speedEma * 0.7 + inst * 0.3
                lastReportAt = now; lastReportBytes = done
            }
            val eta = if (total > 0 && speedEma > 0)
                ((total - done) / speedEma).toLong() else -1L
            onProgress(done, total, speedEma.toLong(), eta)
        }
        report(force = true)

        var rangeSupported = true
        while (total <= 0 || done < total) {
            if (isCancelled()) throw DownloadCancelled()
            val req = Request.Builder().url(url)
                .header("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            if (rangeSupported && (done > 0 || total > CHUNK)) {
                val end = if (total > 0) minOf(done + CHUNK, total) - 1
                          else done + CHUNK - 1
                req.header("Range", "bytes=$done-$end")
            }
            client.newCall(req.build()).execute().use { resp ->
                when {
                    resp.code == 416 && total > 0 && done >= total -> {
                        report(force = true); return done
                    }
                    resp.code == 403 || resp.code == 401 -> throw IOException(
                        "HTTP ${resp.code}: link scaduto o rifiutato dal " +
                        "server. Ri-analizza il video per link freschi.")
                    resp.code == 429 -> throw IOException(
                        "HTTP 429: troppe richieste, YouTube sta limitando. " +
                        "Aspetta qualche minuto e riprova.")
                    !resp.isSuccessful -> throw IOException(
                        "HTTP ${resp.code} ${resp.message}")
                }
                val body = resp.body ?: throw IOException("Risposta vuota")
                val append: Boolean
                if (resp.code == 206) {
                    append = done > 0
                    // Content-Range: bytes start-end/total
                    val cr = resp.header("Content-Range")
                    val t = cr?.substringAfter('/')?.toLongOrNull()
                    if (t != null && t > 0) total = t
                } else {
                    // 200: server ignora Range (o prima richiesta intera).
                    if (done > 0) {
                        log("Server senza Range: ricomincio da zero")
                        done = 0
                    }
                    append = false
                    rangeSupported = false
                    if (body.contentLength() > 0) total = body.contentLength()
                }
                FileOutputStream(dest, append).use { out ->
                    val buf = ByteArray(256 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            if (isCancelled()) throw DownloadCancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            report()
                        }
                    }
                }
            }
            if (!rangeSupported) break // una sola risposta intera
            if (total <= 0) break // dimensione ignota: fine stream = fine
        }
        report(force = true)
        if (done <= 0) throw IOException("Download vuoto (0 byte)")
        if (expectedSize > 0 && done != expectedSize) throw IOException(
            "Dimensione non verificata: scaricati $done byte, " +
            "attesi $expectedSize")
        if (total > 0 && done != total) throw IOException(
            "Dimensione non verificata: scaricati $done byte su $total")
        return done
    }
}
