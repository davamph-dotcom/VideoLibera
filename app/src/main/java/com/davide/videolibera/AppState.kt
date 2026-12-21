package com.davide.videolibera

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Log tecnico copiabile e persistente, come nelle altre app della suite.
 * Ogni riga viene anche scritta su file (filesDir) così sopravvive a una
 * chiusura improvvisa; un UncaughtExceptionHandler salva stacktrace,
 * versione, dispositivo e ultime azioni, e alla riapertura l'app mostra
 * il banner "Si è chiusa per un errore" con Copia/Condividi log.
 */
object AppState {
    val log = MutableStateFlow<List<String>>(emptyList())
    /** Testo dell'ultimo crash non ancora visto/chiuso dall'utente. */
    val lastCrash = MutableStateFlow<String?>(null)
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ITALY)
    private var logFile: File? = null
    private var crashFile: File? = null
    private var versionLabel: String = "VideoLibera"
    private var initialized = false

    @Synchronized
    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        val app = ctx.applicationContext
        logFile = File(app.filesDir, "videolibera.log")
        crashFile = File(app.filesDir, "last_crash.txt")
        versionLabel = runCatching {
            val pi = app.packageManager.getPackageInfo(app.packageName, 0)
            "VideoLibera v${pi.versionName} (vc${pi.versionCode})"
        }.getOrDefault("VideoLibera")
        // Crash della sessione precedente: da mostrare in banner.
        runCatching {
            val f = crashFile!!
            if (f.exists() && f.length() > 0) lastCrash.value = f.readText()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val text = buildString {
                    appendLine("=== CRASH VideoLibera ===")
                    appendLine(header())
                    appendLine("Thread: ${thread.name}")
                    appendLine(sw.toString())
                    appendLine("--- Ultime azioni ---")
                    appendLine(log.value.takeLast(60).joinToString("\n"))
                }
                crashFile?.writeText(text)
                logFile?.appendText("\n$text\n")
            }
            previous?.uncaughtException(thread, e)
        }
        addLog("Avvio $versionLabel su ${Build.MANUFACTURER} ${Build.MODEL}, " +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        if (lastCrash.value != null)
            addLog("Rilevata chiusura per errore nella sessione precedente")
    }

    fun header(): String =
        "$versionLabel · ${Build.MANUFACTURER} ${Build.MODEL} · " +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ITALY).format(Date())

    @Synchronized
    fun addLog(msg: String) {
        val line = "${fmt.format(Date())} $msg"
        log.value = (log.value + line).takeLast(400)
        runCatching {
            val f = logFile ?: return
            f.appendText(line + "\n")
            // Tieni il file entro ~256 KB: conserva la coda.
            if (f.length() > 256 * 1024) {
                val tail = f.readLines().takeLast(800)
                f.writeText(tail.joinToString("\n") + "\n")
            }
        }
    }

    /** Log completo da copiare/condividere: intestazione + file + crash. */
    fun fullLogText(): String = buildString {
        appendLine(header())
        appendLine("--- Log ---")
        val persisted = runCatching { logFile?.readText()?.trim() }.getOrNull()
        appendLine(if (!persisted.isNullOrBlank()) persisted
                   else log.value.joinToString("\n").ifBlank { "—" })
        lastCrash.value?.let {
            appendLine()
            appendLine(it)
        }
    }

    fun clearLog() {
        log.value = emptyList()
        runCatching { logFile?.writeText("") }
    }

    /** L'utente ha visto/chiuso il banner crash. */
    fun dismissCrash() {
        lastCrash.value = null
        runCatching { crashFile?.delete() }
    }
}
