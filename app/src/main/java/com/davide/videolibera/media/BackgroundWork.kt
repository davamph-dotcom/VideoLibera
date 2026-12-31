package com.davide.videolibera.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Lavori lunghi in background (richiesta Davide): analisi semantica,
 * export editor/karaoke, conversione, download e pacchetti modello
 * continuano uscendo dall'app.
 *
 * Architettura senza riscrivere i motori:
 * - scope di processo (SupervisorJob), non rememberCoroutineScope:
 *   distruggere Activity/composizione non cancella il lavoro;
 * - foreground service [WorkService]: tipo mediaProcessing su
 *   Android 15+ (API 35, dove esiste), dataSync su Android 14 e
 *   precedenti (dichiarati entrambi nel manifest, scelto a runtime);
 * - notifica persistente per job con fase, % reale dai callback dei
 *   motori, ETA dalla velocità osservata e azione Annulla reale
 *   (flag letto dai motori + cancellazione della coroutine);
 * - wake lock parziale finché c'è almeno un job;
 * - esito (completato/errore/annullato) in notifica + log tecnico;
 *   il tap riapre la scheda giusta (proposta editor / risultato),
 *   con azione "Apri file" quando c'è un file;
 * - registro persistito: se il processo muore (force-stop, kill OEM,
 *   limite FGS) alla riapertura il job risulta interrotto in log e
 *   notifica, mai finto completato né ripreso in silenzio (i motori
 *   non sono riprendibili a metà).
 */

enum class BgKind(val tab: String, val label: String) {
    ANALYSIS("editor", "Analisi editor"),
    EDITOR_EXPORT("editor", "Export editor"),
    MODEL_DOWNLOAD("editor", "Download motore AI"),
    CONVERT("convert", "Conversione"),
    STORIES("stories", "Dividi per Storie/Stato"),
    KARAOKE("karaoke", "Export karaoke"),
    KARAOKE_IA("karaoke", "Karaoke IA da canzone completa"),
    DOWNLOAD("download", "Download"),
    IMPORT("editor", "Importazione"),
}

/** Esito per la notifica di completamento. */
data class BgResult(
    val text: String,
    val file: File? = null,
    val mime: String? = null,
)

/** Istantanea per UI (banner lavori) e servizio. */
data class BgSnapshot(
    val id: String,
    val kind: BgKind,
    val tab: String,
    val title: String,
    val phase: String,
    val progress: Float, // -1 = indeterminato
    val etaMs: Long,     // -1 = non ancora stimabile
    val cancelling: Boolean,
)

internal class BgJob(
    val id: String,
    val kind: BgKind,
    val title: String,
    val notifId: Int,
    val tab: String,
) {
    @Volatile var phase: String = "Avvio…"
    @Volatile var progress: Float = -1f
    @Volatile var etaMs: Long = -1L
    @Volatile var cancelRequested: Boolean = false
    @Volatile var coroutine: Job? = null
    val startedElapsedMs: Long = SystemClock.elapsedRealtime()
    var lastNotifKey: String = ""

    fun snapshot() = BgSnapshot(id, kind, tab, title, phase, progress,
        etaMs, cancelRequested)
}

/** Maniglia passata al blocco di lavoro: progresso reale + annulla. */
class BgHandle internal constructor(internal val job: BgJob) {
    val cancelled: Boolean get() = job.cancelRequested

    fun phase(text: String) = BackgroundWork.update(job, null, text)

    /** [p] 0..1 reale dai motori, -1 indeterminato. */
    fun progress(p: Float, phase: String? = null) =
        BackgroundWork.update(job, p, phase)
}

object BackgroundWork {
    const val EXTRA_OPEN_TAB = "com.davide.videolibera.OPEN_TAB"
    const val EXTRA_JOB_ID = "com.davide.videolibera.JOB_ID"

    private const val CHANNEL_WORK = "lavori_background"
    private const val CHANNEL_DONE = "lavori_esiti"
    private const val PREFS = "background_jobs"
    private const val KEY_RUNNING = "running"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = LinkedHashMap<String, BgJob>()
    private var appCtx: Context? = null
    private var initialized = false
    private var nextNotifId = 100

    /** Job in corso: sopravvive a UI/Activity, la UI si riaggancia. */
    val jobs = MutableStateFlow<List<BgSnapshot>>(emptyList())

    @Synchronized
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        if (initialized) return
        initialized = true
        ensureChannels(ctx)
        // Residui persistiti = processo morto con job attivo: i motori
        // non riprendono a metà, quindi dichiara interrotto (log +
        // notifica) invece di fingere o riavviare in silenzio.
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val leftovers = prefs.getStringSet(KEY_RUNNING, emptySet())
            .orEmpty().toList()
        if (leftovers.isNotEmpty() && running.isEmpty()) {
            prefs.edit().remove(KEY_RUNNING).commit()
            for (entry in leftovers) {
                val parts = entry.split("\t")
                val kind = runCatching { BgKind.valueOf(parts[1]) }
                    .getOrDefault(BgKind.CONVERT)
                val title = parts.getOrElse(2) { kind.label }
                AppState.addLog("Lavoro background interrotto " +
                    "(processo chiuso/riavviato): $title — non ripreso " +
                    "automaticamente, va rilanciato")
                postOutcome(ctx, kind.tab, title,
                    "Interrotto: l'app è stata chiusa dal sistema o " +
                        "forzata durante il lavoro. Rilancialo dalla " +
                        "scheda ${kind.label}.",
                    null, null, error = true)
            }
        }
    }

    fun isRunning(kind: BgKind): Boolean =
        synchronized(this) { running.values.any { it.kind == kind } }

    /**
     * Avvia [block] nello scope di processo sotto foreground service.
     * Il blocco restituisce l'esito per la notifica; eccezioni =
     * notifica di errore + log; annulla (da notifica o UI) = flag
     * [BgHandle.cancelled] per i motori + cancellazione coroutine,
     * e il servizio resta finché il blocco non si è davvero fermato.
     */
    fun run(ctx: Context, kind: BgKind, title: String,
            tab: String = kind.tab,
            block: suspend (BgHandle) -> BgResult?): Job {
        init(ctx)
        val app = ctx.applicationContext
        val job = synchronized(this) {
            BgJob(UUID.randomUUID().toString(), kind, title,
                nextNotifId++, tab).also { running[it.id] = it }
        }
        persist(app)
        publish()
        AppState.addLog("Lavoro background avviato: $title " +
            "(${kind.label}); continua anche uscendo dall'app")
        startService(app)
        val handle = BgHandle(job)
        val coroutine = scope.launch {
            try {
                val result = block(handle)
                if (job.cancelRequested) throw CancellationException(
                    "Annullato dall'utente")
                finish(app, job, result ?: BgResult("Completato"))
            } catch (e: CancellationException) {
                finishCancelled(app, job)
            } catch (e: DownloadCancelled) {
                finishCancelled(app, job)
            } catch (e: InterruptedException) {
                if (job.cancelRequested) finishCancelled(app, job)
                else finishError(app, job, e)
            } catch (e: Exception) {
                if (job.cancelRequested) finishCancelled(app, job)
                else finishError(app, job, e)
            } finally {
                synchronized(this@BackgroundWork) { running.remove(job.id) }
                persist(app)
                publish()
                if (synchronized(this@BackgroundWork) { running.isEmpty() })
                    stopService(app)
            }
        }
        job.coroutine = coroutine
        return coroutine
    }

    /** Annulla reale: flag per i motori + cancellazione coroutine. */
    fun cancel(id: String) {
        val job = synchronized(this) { running[id] } ?: return
        requestCancel(job)
    }

    fun cancelKind(kind: BgKind) {
        val targets = synchronized(this) {
            running.values.filter { it.kind == kind } }
        targets.forEach { requestCancel(it) }
    }

    internal fun cancelAll(reason: String) {
        val targets = synchronized(this) { running.values.toList() }
        if (targets.isNotEmpty())
            AppState.addLog("Annullo ${targets.size} lavori " +
                "background: $reason")
        targets.forEach { requestCancel(it) }
    }

    private fun requestCancel(job: BgJob) {
        if (job.cancelRequested) return
        job.cancelRequested = true
        job.phase = "Annullamento in corso…"
        AppState.addLog("Annullamento richiesto: ${job.title} " +
            "(i motori si fermano al prossimo controllo)")
        publish()
        job.coroutine?.cancel()
    }

    internal fun update(job: BgJob, p: Float?, phase: String?) {
        if (phase != null && !job.cancelRequested) job.phase = phase
        if (p != null) {
            job.progress = if (p < 0f) -1f else p.coerceIn(0f, 1f)
            val prog = job.progress
            if (prog > 0.02f && prog < 0.995f) {
                val elapsed = SystemClock.elapsedRealtime() -
                    job.startedElapsedMs
                val raw = (elapsed * (1f - prog) / prog).toLong()
                job.etaMs = if (job.etaMs < 0) raw
                    else (job.etaMs * 0.65 + raw * 0.35).toLong()
            } else if (prog >= 0.995f) job.etaMs = 0
        }
        publish()
    }

    internal fun runningJobs(): List<BgJob> =
        synchronized(this) { running.values.toList() }

    private fun publish() {
        jobs.value = runningJobs().map { it.snapshot() }
    }

    private fun finish(ctx: Context, job: BgJob, result: BgResult) {
        val secs = (SystemClock.elapsedRealtime() -
            job.startedElapsedMs) / 1000
        AppState.addLog("Lavoro background completato: ${job.title} " +
            "in ${secs}s — ${result.text}")
        postOutcome(ctx, job.tab, job.title, result.text,
            result.file, result.mime, error = false)
    }

    private fun finishCancelled(ctx: Context, job: BgJob) {
        AppState.addLog("Lavoro background annullato: ${job.title}")
        postOutcome(ctx, job.tab, job.title,
            "Annullato. Nessun file parziale è stato salvato come " +
                "risultato (un download può riprendere dal parziale).",
            null, null, error = false)
    }

    private fun finishError(ctx: Context, job: BgJob, e: Exception) {
        AppState.addLog("Lavoro background fallito: ${job.title} — " +
            "${e.javaClass.simpleName}: ${e.message}")
        postOutcome(ctx, job.tab, job.title,
            "Non riuscito: ${e.message ?: e.javaClass.simpleName}. " +
                "Dettagli nel log tecnico (Info).",
            null, null, error = true)
    }

    // ---------- servizio / notifiche ----------

    private fun startService(ctx: Context) {
        runCatching {
            ContextCompat.startForegroundService(ctx,
                Intent(ctx, WorkService::class.java)
                    .setAction(WorkService.ACTION_START))
        }.onFailure {
            // Es. avvio FGS da background non consentito: il job gira
            // comunque nello scope di processo, ma senza garanzia
            // anti-kill finché l'app non torna in primo piano.
            AppState.addLog("Foreground service lavori non avviato " +
                "(${it.javaClass.simpleName}: ${it.message}): il " +
                "lavoro continua nel processo ma il sistema potrebbe " +
                "chiuderlo in background")
        }
    }

    private fun stopService(ctx: Context) {
        runCatching {
            ctx.startService(Intent(ctx, WorkService::class.java)
                .setAction(WorkService.ACTION_STOP))
        }
    }

    internal fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
            ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL_WORK,
            "Lavori in background",
            NotificationManager.IMPORTANCE_LOW).apply {
            description = "Analisi, conversioni ed export che " +
                "continuano anche fuori dall'app"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE,
            "Esiti lavori",
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Completamento, errori e annullamenti dei " +
                "lavori in background"
        })
    }

    internal fun openAppIntent(ctx: Context, tab: String,
                               jobId: String): PendingIntent =
        PendingIntent.getActivity(ctx, jobId.hashCode(),
            Intent(ctx, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                data = Uri.parse("videolibera://job/$jobId")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TAB, tab)
                putExtra(EXTRA_JOB_ID, jobId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

    internal fun progressNotification(ctx: Context, job: BgJob): Notification {
        val pct = if (job.progress >= 0f)
            (job.progress * 100).roundToInt() else -1
        val eta = when {
            job.cancelRequested -> "annullamento in corso"
            job.etaMs > 0 -> "mancano circa ${fmtEta(job.etaMs)}"
            pct >= 0 -> "calcolo tempo rimanente…"
            else -> "in corso"
        }
        val text = buildString {
            append(job.phase)
            if (pct >= 0) append(" · $pct%")
            append(" · $eta")
        }
        val cancelIntent = PendingIntent.getService(ctx, job.notifId,
            Intent(ctx, WorkService::class.java).apply {
                action = WorkService.ACTION_CANCEL
                data = Uri.parse("videolibera://cancel/${job.id}")
                putExtra(EXTRA_JOB_ID, job.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(ctx, CHANNEL_WORK)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(job.title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent(ctx, job.tab, job.id))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Annulla", cancelIntent).build())
        if (Build.VERSION.SDK_INT >= 31)
            builder.setForegroundServiceBehavior(
                Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    private fun postOutcome(ctx: Context, tab: String, title: String,
                            text: String, file: File?, mime: String?,
                            error: Boolean) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
            ?: return
        val id = 5000 + (title + text).hashCode().mod(4000)
        val builder = Notification.Builder(ctx, CHANNEL_DONE)
            .setSmallIcon(if (error)
                android.R.drawable.stat_notify_error
                else android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent(ctx, tab, "outcome-$id"))
            .setAutoCancel(true)
            .setCategory(if (error) Notification.CATEGORY_ERROR
                else Notification.CATEGORY_STATUS)
        if (file != null && file.exists() && !mime.isNullOrBlank()) {
            runCatching {
                val uri = FileProvider.getUriForFile(ctx,
                    "${ctx.packageName}.fileprovider", file)
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                builder.addAction(Notification.Action.Builder(
                    android.R.drawable.ic_menu_view, "Apri file",
                    PendingIntent.getActivity(ctx, id + 1, view,
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE)).build())
            }.onFailure {
                AppState.addLog("Azione Apri file non creata: " +
                    it.message)
            }
        }
        runCatching { nm.notify(id, builder.build()) }
            .onFailure {
                AppState.addLog("Notifica esito non mostrata " +
                    "(permesso negato?): ${it.message}")
            }
    }

    internal fun fmtEta(ms: Long): String {
        val sec = (ms + 999) / 1000
        return when {
            sec < 60 -> "$sec s"
            sec < 3600 -> "${sec / 60} min ${sec % 60} s"
            else -> "${sec / 3600} h ${(sec % 3600) / 60} min"
        }
    }

    private fun persist(ctx: Context) {
        val entries = runningJobs().map {
            "${it.id}\t${it.kind.name}\t${it.title.replace("\t", " ")}"
        }.toSet()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_RUNNING, entries).commit()
    }
}

/**
 * Foreground service dei lavori: tiene vivo il processo (e un wake
 * lock parziale) finché c'è almeno un job, renderizza le notifiche
 * di progresso con un ticker (ETA aggiornata anche se i motori
 * tacciono per un po') e riceve l'Annulla dalle notifiche.
 */
class WorkService : Service() {
    companion object {
        const val ACTION_START = "com.davide.videolibera.WORK_START"
        const val ACTION_CANCEL = "com.davide.videolibera.WORK_CANCEL"
        const val ACTION_STOP = "com.davide.videolibera.WORK_STOP"
        private const val TRANSIENT_ID = 44
        private const val WAKE_TIMEOUT_MS = 6 * 60 * 60 * 1000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundId = -1
    private val postedIds = mutableSetOf<Int>()

    private val ticker = object : Runnable {
        override fun run() {
            if (BackgroundWork.runningJobs().isEmpty()) {
                shutdown(); return
            }
            acquireWakeLock()
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppState.init(applicationContext)
        BackgroundWork.init(this)
        BackgroundWork.ensureChannels(this)
        acquireWakeLock()
        AppState.addLog("Foreground service lavori creato " +
            "(tipo ${fgsTypeLabel()}, wake lock parziale)")
    }

    override fun onStartCommand(intent: Intent?, flags: Int,
                                startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> intent.getStringExtra(
                BackgroundWork.EXTRA_JOB_ID)?.let {
                BackgroundWork.cancel(it)
            }
            ACTION_STOP -> {
                if (BackgroundWork.runningJobs().isEmpty()) {
                    shutdown(); return START_NOT_STICKY
                }
            }
            null -> {
                // Riavvio sticky dopo morte processo: i residui sono
                // già stati dichiarati interrotti in init(); niente
                // da riprendere, chiudi senza fingere un lavoro.
                if (BackgroundWork.runningJobs().isEmpty()) {
                    stopSelf(); return START_NOT_STICKY
                }
            }
        }
        if (BackgroundWork.runningJobs().isEmpty()) {
            // Avviato con startForegroundService ma il job è già
            // finito: obbligo startForeground entro pochi secondi,
            // poi chiudi subito rimuovendo la notifica transitoria.
            runCatching {
                startForegroundTyped(TRANSIENT_ID,
                    Notification.Builder(this, "lavori_background")
                        .setSmallIcon(
                            android.R.drawable.stat_sys_download_done)
                        .setContentTitle("VideoLibera")
                        .setContentText("Lavoro concluso")
                        .build())
            }
            shutdown()
            return START_NOT_STICKY
        }
        refresh()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    /**
     * Android 15+: dataSync/mediaProcessing hanno un tetto di circa
     * 6 ore in 24h; al timeout il sistema chiama qui e il servizio
     * deve fermarsi. Annulla i job in modo pulito e avvisa.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppState.addLog("Limite foreground service raggiunto " +
            "(tipo $fgsType): annullo i lavori e chiudo il servizio")
        BackgroundWork.cancelAll("limite di sistema del foreground " +
            "service (circa 6 ore)")
        shutdown()
        super.onTimeout(startId, fgsType)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        val nm = getSystemService(NotificationManager::class.java)
        postedIds.forEach { id ->
            if (id != foregroundId) runCatching { nm?.cancel(id) }
        }
        postedIds.clear()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        AppState.addLog("Foreground service lavori chiuso")
        super.onDestroy()
    }

    private fun shutdown() {
        handler.removeCallbacks(ticker)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        foregroundId = -1
        stopSelf()
    }

    private fun refresh() {
        val jobs = BackgroundWork.runningJobs()
        if (jobs.isEmpty()) return
        val nm = getSystemService(NotificationManager::class.java)
            ?: return
        val first = jobs.first()
        // La notifica del primo job è quella foreground; gli altri
        // job hanno notifiche persistenti proprie con Annulla.
        val key = notifKey(first)
        if (foregroundId != first.notifId || key != first.lastNotifKey) {
            first.lastNotifKey = key
            val oldForeground = foregroundId
            runCatching {
                startForegroundTyped(first.notifId,
                    BackgroundWork.progressNotification(this, first))
                foregroundId = first.notifId
                postedIds += first.notifId
                if (oldForeground > 0 && oldForeground != first.notifId &&
                    jobs.none { it.notifId == oldForeground }) {
                    nm.cancel(oldForeground)
                    postedIds -= oldForeground
                }
            }.onFailure {
                AppState.addLog("startForeground lavori fallito: " +
                    "${it.javaClass.simpleName}: ${it.message}")
            }
        }
        for (job in jobs.drop(1)) {
            val k = notifKey(job)
            if (k != job.lastNotifKey || job.notifId !in postedIds) {
                job.lastNotifKey = k
                runCatching {
                    nm.notify(job.notifId,
                        BackgroundWork.progressNotification(this, job))
                    postedIds += job.notifId
                }
            }
        }
        // Notifiche di job finiti mentre altri continuano.
        val alive = jobs.map { it.notifId }.toSet()
        postedIds.filter { it !in alive && it != foregroundId }
            .forEach { nm.cancel(it); postedIds -= it }
    }

    private fun notifKey(job: BgJob): String {
        val pct = if (job.progress >= 0f)
            (job.progress * 100).roundToInt() else -1
        return "${job.phase}|$pct|${job.etaMs / 5000}|" +
            job.cancelRequested
    }

    private fun fgsType(): Int = when {
        // mediaProcessing esiste da Android 15 (API 35): è il tipo
        // giusto per transcodifica/analisi media lunga.
        Build.VERSION.SDK_INT >= 35 ->
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        // Android 14 e precedenti: dataSync (stesso tetto ~6h su 15,
        // ma su 14 nessun timeout forzato).
        else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }

    private fun fgsTypeLabel(): String =
        if (Build.VERSION.SDK_INT >= 35) "mediaProcessing"
        else "dataSync"

    private fun startForegroundTyped(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(id, n, fgsType())
        else
            @Suppress("DEPRECATION") startForeground(id, n)
    }

    private fun acquireWakeLock() {
        runCatching {
            val wl = wakeLock ?: getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "VideoLibera:lavori-background")?.apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
            if (wl != null && !wl.isHeld) wl.acquire(WAKE_TIMEOUT_MS)
        }.onFailure {
            AppState.addLog("Wake lock lavori non acquisito: " +
                it.message)
        }
    }
}
