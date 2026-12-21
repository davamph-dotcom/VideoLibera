package com.davide.videolibera.share

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Condivisione dell'APK VideoLibera installato su questo telefono.
 *
 * - Copia base + eventuali split dalla directory di installazione in cache,
 *   con nome versione, dimensione e SHA-256 verificati.
 * - Se non ci sono split condivide direttamente l'APK; se ci sono split
 *   condivide tutti gli APK insieme e crea anche un pacchetto ZIP per
 *   Download/QR (gli split vanno installati insieme, mai il solo base).
 * - Server HTTP locale temporaneo con token casuale e scadenza, per il
 *   telefono senza app: stessa Wi-Fi oppure hotspot temporaneo.
 */
object ShareAppManager {
    data class Part(
        val displayName: String,
        val file: File,
        val size: Long,
        val sha256: String,
        val isBase: Boolean,
    )

    data class Prepared(
        val versionName: String,
        val versionCode: Long,
        val parts: List<Part>,
        /** APK singolo, oppure ZIP base+splits quando esistono split. */
        val packageFile: File,
        val packageMime: String,
        val packageSha256: String,
        val totalApkSize: Long,
    ) {
        val splitCount: Int get() = parts.count { !it.isBase }
        val hasSplits: Boolean get() = splitCount > 0
    }

    val serverUrl = MutableStateFlow<String?>(null)
    val serverStatus = MutableStateFlow<String?>(null)
    val downloadCount = MutableStateFlow(0)

    private var serverSocket: ServerSocket? = null
    private var serverToken: String = ""
    private var serverPrepared: Prepared? = null
    @Volatile private var serverExpiresAt: Long = 0L
    @Volatile private var serverGeneration: Int = 0

    fun prepare(ctx: Context): Prepared {
        // Se il QR è attivo non ricreare la cache: il server sta servendo
        // proprio quel file (rientrare in Aspetto non deve interromperlo).
        serverPrepared?.takeIf { serverUrl.value != null && it.packageFile.isFile }?.let { return it }
        val pm = ctx.packageManager
        val appInfo = pm.getApplicationInfo(ctx.packageName, 0)
        val pkgInfo = pm.getPackageInfo(ctx.packageName, 0)
        val versionName = pkgInfo.versionName ?: "sconosciuta"
        val versionCode = if (Build.VERSION.SDK_INT >= 28) pkgInfo.longVersionCode
            else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
        val safeVersion = versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(ctx.cacheDir, "share-app/v$safeVersion").apply {
            deleteRecursively(); mkdirs()
        }
        val sources = buildList {
            add(File(appInfo.sourceDir) to true)
            appInfo.splitSourceDirs?.forEach { add(File(it) to false) }
        }.distinctBy { it.first.absolutePath }
        require(sources.isNotEmpty() && sources.first().first.isFile) {
            "APK installato non trovato"
        }
        val parts = sources.mapIndexed { index, (source, isBase) ->
            require(source.isFile && source.length() > 0) { "File APK mancante: ${source.name}" }
            val name = when {
                isBase && sources.size == 1 -> "VideoLibera-v$safeVersion.apk"
                isBase -> "VideoLibera-v$safeVersion-base.apk"
                else -> "VideoLibera-v$safeVersion-split-${index}-" +
                    source.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .removeSuffix(".apk") + ".apk"
            }
            val dest = File(dir, name)
            source.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
            }
            require(dest.length() == source.length()) {
                "Copia incompleta di ${source.name}: ${dest.length()} su ${source.length()} byte"
            }
            Part(name, dest, dest.length(), sha256(dest), isBase)
        }
        val packageFile: File
        val packageMime: String
        if (parts.size == 1) {
            packageFile = parts.first().file
            packageMime = "application/vnd.android.package-archive"
        } else {
            packageFile = File(dir, "VideoLibera-v$safeVersion-base-e-split.zip")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(packageFile))).use { zip ->
                parts.forEach { part ->
                    zip.putNextEntry(ZipEntry(part.displayName))
                    FileInputStream(part.file).use { it.copyTo(zip, 256 * 1024) }
                    zip.closeEntry()
                }
                val readme = buildString {
                    appendLine("VideoLibera v$versionName (versionCode $versionCode)")
                    appendLine()
                    appendLine("Questo pacchetto contiene APK base + split: vanno installati INSIEME.")
                    appendLine("Non installare il solo file base: potrebbe mancare una parte dell'app.")
                    appendLine("Usa un installer che supporta split/APKS, oppure installa con adb:")
                    appendLine("adb install-multiple " + parts.joinToString(" ") { it.displayName })
                    appendLine()
                    appendLine("Requisiti: Android 8.0+ e processore arm64 (motori AI nativi; la maggior parte dei telefoni recenti).")
                    appendLine("I modelli AI scaricabili per l'analisi semantica (YAMNet/CLIP/Whisper/Parakeet) NON sono inclusi in questo APK: si scaricano in app solo se servono. Convertitore, editor, karaoke e Storie/Stato funzionano senza.")
                    appendLine("Sul telefono: consenti l'installazione da questa origine")
                    appendLine("(Impostazioni > App > Accesso speciale > Installa app sconosciute),")
                    appendLine("poi apri il pacchetto e conferma. Play Protect puo' chiedere conferma.")
                }
                zip.putNextEntry(ZipEntry("LEGGIMI-installazione.txt"))
                zip.write(readme.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                val sums = parts.joinToString("\n") { "${it.sha256}  ${it.displayName}" } + "\n"
                zip.putNextEntry(ZipEntry("SHA256SUMS.txt"))
                zip.write(sums.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            packageMime = "application/zip"
        }
        val prepared = Prepared(
            versionName = versionName,
            versionCode = versionCode,
            parts = parts,
            packageFile = packageFile,
            packageMime = packageMime,
            packageSha256 = sha256(packageFile),
            totalApkSize = parts.sumOf { it.size },
        )
        AppState.addLog("CondividiApp: " + "Preparato VideoLibera v$versionName vc$versionCode: base+${prepared.splitCount} split, " +
                "${formatSize(prepared.totalApkSize)}, pacchetto ${packageFile.name} " +
                "${formatSize(packageFile.length())}, SHA-256 ${prepared.packageSha256}",
        )
        return prepared
    }

    fun shareChooserIntent(ctx: Context, prepared: Prepared): Intent {
        val authority = "${ctx.packageName}.fileprovider"
        val uris = prepared.parts.map { FileProvider.getUriForFile(ctx, authority, it.file) }
        val text = buildString {
            append("VideoLibera v${prepared.versionName} (APK")
            if (prepared.hasSplits) append(" base + ${prepared.splitCount} split: installali insieme")
            append(") · ${formatSize(prepared.totalApkSize)}")
            append("\nSHA-256 pacchetto: ${prepared.packageSha256}")
            append("\nRequisiti: Android 8.0+ arm64. Modelli AI scaricabili non inclusi: si scaricano in app solo se servono per l'analisi semantica.")
            append("\nSul telefono ricevente consenti l'installazione da questa origine, poi apri l'APK.")
        }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                clipData = ClipData.newUri(ctx.contentResolver, prepared.parts.first().displayName, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/vnd.android.package-archive"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                clipData = ClipData.newUri(ctx.contentResolver, prepared.parts.first().displayName, uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
        }.apply {
            putExtra(Intent.EXTRA_SUBJECT, "VideoLibera v${prepared.versionName}")
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Condividi VideoLibera").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Salva in Download/VideoLibera. Su Android 9- serve WRITE_EXTERNAL_STORAGE. */
    fun saveToDownloads(ctx: Context, prepared: Prepared): String {
        val file = prepared.packageFile
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, prepared.packageMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VideoLibera")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Impossibile creare il file in Download")
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { output ->
                    FileInputStream(file).use { it.copyTo(output, 256 * 1024) }
                } ?: error("Impossibile scrivere in Download")
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                ctx.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { ctx.contentResolver.delete(uri, null, null) }
                throw e
            }
            AppState.addLog("CondividiApp: " + "Salvato in Download/VideoLibera/${file.name}")
            return "Download/VideoLibera/${file.name}"
        }
        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "VideoLibera",
        ).apply { mkdirs() }
        val dest = File(dir, file.name)
        FileInputStream(file).use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output, 256 * 1024) }
        }
        require(dest.length() == file.length()) { "Salvataggio incompleto in Download" }
        AppState.addLog("CondividiApp: " + "Salvato in Download/VideoLibera/${file.name}")
        return "Download/VideoLibera/${file.name}"
    }

    fun startQrServer(ctx: Context, prepared: Prepared, minutes: Int = 10): String {
        stopQrServer("riavvio")
        val ip = localIp()
            ?: error("Nessun indirizzo Wi-Fi locale: collegati alla stessa Wi-Fi o crea l'hotspot temporaneo")
        val tokenBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serverToken = tokenBytes.joinToString("") { "%02x".format(Locale.US, it) }
        serverPrepared = prepared
        downloadCount.value = 0
        val socket = ServerSocket(0)
        serverSocket = socket
        val generation = ++serverGeneration
        serverExpiresAt = System.currentTimeMillis() + minutes * 60_000L
        val url = "http://$ip:${socket.localPort}/?t=$serverToken"
        serverUrl.value = url
        serverStatus.value = "QR attivo per $minutes minuti su $ip · in attesa del telefono"
        AppState.addLog("CondividiApp: " + "Server QR temporaneo avviato su $ip:${socket.localPort}, scadenza $minutes min")
        thread(isDaemon = true, name = "share-app-qr") {
            while (generation == serverGeneration && !socket.isClosed) {
                if (System.currentTimeMillis() > serverExpiresAt) {
                    stopQrServer("scadenza")
                    serverStatus.value = "QR scaduto: premi Mostra QR per generarne uno nuovo"
                    break
                }
                val client = runCatching {
                    socket.soTimeout = 2_000
                    socket.accept()
                }.getOrNull() ?: continue
                thread(isDaemon = true, name = "share-app-client") { handleClient(client, generation) }
            }
        }
        return url
    }

    fun stopQrServer(reason: String = "utente") {
        val wasActive = serverSocket != null
        serverGeneration++
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverToken = ""
        serverPrepared = null
        serverUrl.value = null
        if (wasActive) {
            serverStatus.value = "QR fermato"
            AppState.addLog("CondividiApp: " + "Server QR fermato ($reason), download completati: ${downloadCount.value}")
        }
    }

    private fun handleClient(client: Socket, generation: Int) {
        client.use { socket ->
            runCatching {
                socket.soTimeout = 30_000
                val input = BufferedInputStream(socket.getInputStream())
                val requestLine = readLine(input) ?: return
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                        line.substring(idx + 1).trim()
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2 || parts[0] != "GET") {
                    respondText(socket, 405, "Metodo non consentito"); return
                }
                val rawPath = parts[1]
                val path = rawPath.substringBefore('?')
                val params = rawPath.substringAfter('?', "")
                    .split('&').filter { it.contains('=') }
                    .associate {
                        URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                            URLDecoder.decode(it.substringAfter('='), "UTF-8")
                    }
                val prepared = serverPrepared
                if (generation != serverGeneration || prepared == null ||
                    System.currentTimeMillis() > serverExpiresAt ||
                    !constantTimeEquals(params["t"].orEmpty(), serverToken)
                ) {
                    respondText(socket, 403, "Collegamento scaduto o non valido. Genera un nuovo QR.")
                    return
                }
                when {
                    path == "/" || path == "/index.html" -> {
                        val html = installPage(prepared, serverToken)
                        respondBytes(socket, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                        serverStatus.value = "Telefono collegato: pagina di installazione aperta"
                    }
                    path == "/download" -> {
                        val completed = sendFile(socket, prepared.packageFile, prepared.packageMime, headers["range"])
                        if (completed) {
                            downloadCount.value += 1
                            serverStatus.value = "Download completato (${downloadCount.value}) · " +
                                "ora apri il file sul telefono ricevente"
                            AppState.addLog("CondividiApp: " + "Download QR completato: ${prepared.packageFile.name}")
                        } else {
                            serverStatus.value = "Download interrotto: riprova dal telefono ricevente"
                        }
                    }
                    else -> respondText(socket, 404, "Non trovato")
                }
            }.onFailure {
                AppState.addLog("CondividiApp: " + "Errore server QR: ${it.javaClass.simpleName}: ${it.message}")
            }
        }
    }

    private fun installPage(prepared: Prepared, token: String): String {
        val file = prepared.packageFile
        val splitNote = if (prepared.hasSplits)
            "<p><strong>Attenzione:</strong> pacchetto base + ${prepared.splitCount} split in ZIP. " +
                "Gli split vanno installati insieme con un installer split/APKS: leggi " +
                "LEGGIMI-installazione.txt dentro lo ZIP. Non installare il solo base.</p>"
        else ""
        return """
            <!doctype html><html lang="it"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Installa VideoLibera</title>
            <style>body{font-family:sans-serif;margin:24px;line-height:1.5;color:#17202a}
            a.btn{display:block;padding:18px;background:#315ce8;color:#fff;text-align:center;
            border-radius:14px;font-size:20px;text-decoration:none;font-weight:700}
            code{word-break:break-all;background:#eef2f7;padding:8px;display:block;border-radius:8px}</style>
            </head><body>
            <h1>VideoLibera v${escape(prepared.versionName)}</h1>
            <p>Scarica l'app direttamente dall'altro telefono, senza cloud. Requisiti: Android 8.0+ e processore arm64. I modelli AI scaricabili per l'analisi semantica non sono inclusi in questo APK: si scaricano in app solo se servono; convertitore, editor e karaoke funzionano senza.</p>
            $splitNote
            <p><a class="btn" href="/download?t=$token" download>⬇ Scarica ${escape(file.name)} (${formatSize(file.length())})</a></p>
            <h2>Installazione</h2>
            <ol>
              <li>Apri il file scaricato dai Download o dalla notifica.</li>
              <li>Se Android lo chiede, consenti l'installazione da questa origine
              (browser o Gestore file): Impostazioni → App → Accesso speciale →
              Installa app sconosciute.</li>
              <li>Conferma l'installazione. Play Protect puo' chiedere una conferma
              perche' l'app non arriva dal Play Store.</li>
            </ol>
            <p>Dimensione APK totale: ${formatSize(prepared.totalApkSize)} ·
            base + ${prepared.splitCount} split</p>
            <p>SHA-256 del pacchetto scaricato:</p><code>${prepared.packageSha256}</code>
            <p>Collegamento temporaneo: resta valido pochi minuti e solo sulla rete locale.</p>
            </body></html>
        """.trimIndent()
    }

    private fun sendFile(socket: Socket, file: File, mime: String, rangeHeader: String?): Boolean {
        val length = file.length()
        var start = 0L
        var end = length - 1
        var partial = false
        if (!rangeHeader.isNullOrBlank()) {
            val match = Regex("bytes=(\\d*)-(\\d*)").matchEntire(rangeHeader.trim())
            if (match != null) {
                val s = match.groupValues[1].toLongOrNull()
                val e = match.groupValues[2].toLongOrNull()
                if (s != null && s in 0 until length) {
                    start = s; end = (e ?: (length - 1)).coerceIn(start, length - 1); partial = true
                } else if (s == null && e != null && e > 0) {
                    // Range suffisso bytes=-N: ultimi N byte.
                    start = maxOf(0L, length - e); end = length - 1; partial = true
                }
            }
        }
        val count = end - start + 1
        val output = BufferedOutputStream(socket.getOutputStream(), 256 * 1024)
        val head = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: $mime\r\n")
            append("Content-Length: $count\r\n")
            append("Content-Disposition: attachment; filename=\"${file.name}\"\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (partial) append("Content-Range: bytes $start-$end/$length\r\n")
            append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
        }
        output.write(head.toByteArray(Charsets.US_ASCII))
        var written = 0L
        FileInputStream(file).use { input ->
            var skipped = 0L
            while (skipped < start) {
                val n = input.skip(start - skipped)
                if (n <= 0) break
                skipped += n
            }
            val buffer = ByteArray(256 * 1024)
            var remaining = count
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) break
                output.write(buffer, 0, read)
                written += read; remaining -= read
            }
        }
        output.flush()
        return written == count && end == length - 1
    }

    private fun respondText(socket: Socket, code: Int, text: String) =
        respondBytes(socket, code, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))

    private fun respondBytes(socket: Socket, code: Int, mime: String, bytes: ByteArray) {
        val reason = when (code) {
            200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
            else -> "Error"
        }
        val output = BufferedOutputStream(socket.getOutputStream())
        output.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
        )
        output.write(bytes); output.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = mutableListOf<Byte>()
        while (bytes.size < 8192) {
            val b = input.read()
            if (b < 0) return if (bytes.isEmpty()) null else bytes.toByteArray().toString(Charsets.US_ASCII).trimEnd('\r')
            if (b == '\n'.code) return bytes.toByteArray().toString(Charsets.US_ASCII).trimEnd('\r')
            bytes.add(b.toByte())
        }
        return bytes.toByteArray().toString(Charsets.US_ASCII)
    }


    fun formatSize(size: Long): String = when {
        size >= 1_000_000_000 -> "%.1f GB".format(Locale.ITALY, size / 1e9)
        size >= 1_000_000 -> "%.1f MB".format(Locale.ITALY, size / 1e6)
        size >= 1_000 -> "%.1f KB".format(Locale.ITALY, size / 1e3)
        else -> "$size B"
    }

    /**
     * Indirizzo IPv4 locale per il QR: hotspot di sistema attivo
     * (interfaccia ap/swlan) prima, poi Wi-Fi di casa. Esclude loopback
     * e Tailscale 100.64.0.0/10: il ricevente è sulla stessa rete locale.
     */
    fun localIp(): String? = runCatching {
        val candidates = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { iface ->
                iface.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .map { iface.name.lowercase(Locale.US) to it.hostAddress.orEmpty() }
            }
            .filter { (_, ip) ->
                val p = ip.split('.').mapNotNull { it.toIntOrNull() }
                ip.isNotBlank() && !ip.startsWith("127.") &&
                    !(p.size == 4 && p[0] == 100 && p[1] in 64..127)
            }
        candidates.firstOrNull { (name, ip) ->
            (name.contains("ap") || name.contains("swlan") || name == "wlan1") && ip.startsWith("192.168.")
        }?.second
            ?: candidates.firstOrNull { (name, ip) -> name.startsWith("wlan") && !ip.startsWith("192.168.49.") }?.second
            ?: candidates.firstOrNull { (_, ip) -> ip.startsWith("192.168.") && !ip.startsWith("192.168.49.") }?.second
            ?: candidates.firstOrNull { (_, ip) -> ip.startsWith("10.") || ip.startsWith("172.") }?.second
            ?: candidates.firstOrNull()?.second
    }.getOrNull()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun escape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")
}
