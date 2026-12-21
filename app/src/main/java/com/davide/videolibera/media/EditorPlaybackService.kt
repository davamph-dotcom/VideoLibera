package com.davide.videolibera.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import com.davide.videolibera.AppState
import com.davide.videolibera.MainActivity

/**
 * Lettore fuori app per l'anteprima Editor (richiesta Davide):
 * MediaSession di framework + foreground service mediaPlayback,
 * notifica con play/pausa/seek/stop, schermata di blocco, cuffie e
 * Bluetooth (tasti media), audio focus con pausa su chiamata/altra
 * app e ducking sulle interruzioni brevi.
 *
 * Il player vero resta nell'Editor (MediaPlayer su TextureView):
 * fuori app la superficie video sparisce e continua l'audio della
 * timeline; rientrando, il video si riaggancia alla stessa posizione.
 * Questo hub è il ponte stato/comandi tra UI e servizio.
 */
object EditorPlaybackHub {
    @Volatile var title: String = "VideoLibera Editor"
    @Volatile var subtitle: String = "Anteprima timeline"
    @Volatile var positionMs: Long = 0
    @Volatile var durationMs: Long = 0
    @Volatile var speed: Float = 1f
    @Volatile var playing: Boolean = false
    @Volatile var active: Boolean = false
    @Volatile var serviceRunning: Boolean = false

    @Volatile var onPlay: (() -> Unit)? = null
    @Volatile var onPause: (() -> Unit)? = null
    @Volatile var onStop: (() -> Unit)? = null
    @Volatile var onSeek: ((Long) -> Unit)? = null
    @Volatile var onDuck: ((Float) -> Unit)? = null
    @Volatile var onStateChanged: (() -> Unit)? = null
    @Volatile var onUserPaused: (() -> Unit)? = null

    fun update(ctx: Context, title: String, subtitle: String,
               positionMs: Long, durationMs: Long, speed: Float,
               playing: Boolean) {
        val structural = !active || this.title != title ||
            this.durationMs != durationMs || this.playing != playing
        this.title = title; this.subtitle = subtitle
        this.positionMs = positionMs; this.durationMs = durationMs
        this.speed = speed; this.playing = playing
        active = durationMs > 0
        // La notifica nasce al primo Play, non aprendo l'Editor;
        // in pausa resta finché il servizio è vivo (timeout 5 min).
        if (active && (playing || serviceRunning)) {
            runCatching {
                ContextCompat.startForegroundService(ctx,
                    Intent(ctx, EditorPlaybackService::class.java)
                        .setAction(EditorPlaybackService.ACTION_START))
            }.onFailure {
                AppState.addLog("MediaSession editor: servizio non " +
                    "avviato: ${it.message}")
            }
        }
        if (structural) onStateChanged?.invoke()
    }

    /** Pausa esplicita dell'utente: annulla anche una ripresa
     *  automatica da audio focus già programmata. */
    fun userPaused() {
        playing = false
        onUserPaused?.invoke()
        onStateChanged?.invoke()
    }

    fun stopService(ctx: Context) {
        active = false; playing = false
        runCatching {
            ctx.startService(Intent(ctx, EditorPlaybackService::class.java)
                .setAction(EditorPlaybackService.ACTION_STOP))
        }
    }
}

class EditorPlaybackService : Service() {
    companion object {
        const val ACTION_START = "com.davide.videolibera.EDITOR_PLAYBACK_START"
        const val ACTION_TOGGLE = "com.davide.videolibera.EDITOR_PLAYBACK_TOGGLE"
        const val ACTION_STOP = "com.davide.videolibera.EDITOR_PLAYBACK_STOP"
        const val ACTION_REW = "com.davide.videolibera.EDITOR_PLAYBACK_REW"
        const val ACTION_FF = "com.davide.videolibera.EDITOR_PLAYBACK_FF"
        private const val CHANNEL = "riproduzione_editor"
        private const val NOTIF_ID = 43
        private const val PAUSED_TIMEOUT_MS = 5 * 60 * 1000L
    }

    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pausedSince = 0L
    private var resumeOnFocusGain = false
    private var focusRequest: AudioFocusRequest? = null
    private var lastNotifKey = ""

    private val focusListener =
        AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    resumeOnFocusGain = false
                    if (EditorPlaybackHub.playing)
                        EditorPlaybackHub.onPause?.invoke()
                    AppState.addLog("AudioFocus editor: perso, pausa")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    resumeOnFocusGain = EditorPlaybackHub.playing
                    if (EditorPlaybackHub.playing)
                        EditorPlaybackHub.onPause?.invoke()
                    AppState.addLog("AudioFocus editor: interruzione " +
                        "temporanea (chiamata/altra app), pausa")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    EditorPlaybackHub.onDuck?.invoke(0.2f)
                    AppState.addLog("AudioFocus editor: ducking 20%")
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    EditorPlaybackHub.onDuck?.invoke(1f)
                    if (resumeOnFocusGain && !EditorPlaybackHub.playing) {
                        resumeOnFocusGain = false
                        EditorPlaybackHub.onPlay?.invoke()
                        AppState.addLog("AudioFocus editor: " +
                            "riacquistato, riprendo")
                    }
                }
            }
            handler.post { refresh() }
        }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (EditorPlaybackHub.playing) {
                EditorPlaybackHub.onPause?.invoke()
                AppState.addLog("Audio editor: cuffie scollegate, pausa")
                handler.post { refresh() }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!EditorPlaybackHub.active) { shutdown(); return }
            if (!EditorPlaybackHub.playing) {
                if (pausedSince == 0L)
                    pausedSince = System.currentTimeMillis()
                else if (System.currentTimeMillis() - pausedSince >
                    PAUSED_TIMEOUT_MS) {
                    AppState.addLog("MediaSession editor: pausa >5 min, " +
                        "chiudo servizio")
                    EditorPlaybackHub.active = false
                    shutdown(); return
                }
            } else pausedSince = 0L
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        EditorPlaybackHub.serviceRunning = true
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL,
                "Riproduzione VideoLibera",
                NotificationManager.IMPORTANCE_LOW).apply {
                description = "Controlli anteprima Editor come " +
                    "lettore musicale"
                setShowBadge(false)
            })
        val s = MediaSession(this, "VideoLibera Editor")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                requestFocus(); EditorPlaybackHub.onPlay?.invoke()
                handler.post { refresh() }
            }
            override fun onPause() {
                EditorPlaybackHub.onPause?.invoke()
                handler.post { refresh() }
            }
            override fun onStop() {
                EditorPlaybackHub.onStop?.invoke(); shutdown()
            }
            override fun onSeekTo(pos: Long) {
                EditorPlaybackHub.onSeek?.invoke(pos)
                handler.post { refresh() }
            }
            override fun onFastForward() {
                EditorPlaybackHub.onSeek?.invoke(
                    EditorPlaybackHub.positionMs + 10_000)
                handler.post { refresh() }
            }
            override fun onRewind() {
                EditorPlaybackHub.onSeek?.invoke(
                    EditorPlaybackHub.positionMs - 10_000)
                handler.post { refresh() }
            }
        }, handler)
        s.setSessionActivity(openIntent())
        s.isActive = true
        session = s
        EditorPlaybackHub.onStateChanged = { handler.post { refresh() } }
        EditorPlaybackHub.onUserPaused = { resumeOnFocusGain = false }
        registerReceiver(noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        AppState.addLog("MediaSession editor: servizio creato")
    }

    override fun onStartCommand(intent: Intent?, flags: Int,
                                startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Stop da notifica: azzera anche l'anteprima in app.
                if (EditorPlaybackHub.active)
                    EditorPlaybackHub.onStop?.invoke()
                EditorPlaybackHub.active = false
                EditorPlaybackHub.playing = false
                shutdown(); return START_NOT_STICKY
            }
            ACTION_TOGGLE -> if (EditorPlaybackHub.playing)
                EditorPlaybackHub.onPause?.invoke()
            else {
                requestFocus(); EditorPlaybackHub.onPlay?.invoke()
            }
            ACTION_REW -> EditorPlaybackHub.onSeek?.invoke(
                EditorPlaybackHub.positionMs - 10_000)
            ACTION_FF -> EditorPlaybackHub.onSeek?.invoke(
                EditorPlaybackHub.positionMs + 10_000)
            else -> if (EditorPlaybackHub.playing) requestFocus()
        }
        if (!EditorPlaybackHub.active) { shutdown(); return START_NOT_STICKY }
        startForegroundWith(buildNotification())
        handler.removeCallbacks(ticker); handler.post(ticker)
        refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        runCatching { unregisterReceiver(noisyReceiver) }
        abandonFocus()
        EditorPlaybackHub.onDuck?.invoke(1f)
        session?.isActive = false
        session?.release(); session = null
        EditorPlaybackHub.onStateChanged = null
        EditorPlaybackHub.onUserPaused = null
        EditorPlaybackHub.serviceRunning = false
        super.onDestroy()
    }

    private fun shutdown() {
        handler.removeCallbacks(ticker)
        abandonFocus()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun requestFocus() {
        val am = getSystemService(AudioManager::class.java)
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setOnAudioFocusChangeListener(focusListener, handler)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = req
        val r = am.requestAudioFocus(req)
        AppState.addLog("AudioFocus editor: richiesta -> $r")
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        runCatching { getSystemService(AudioManager::class.java)
            .abandonAudioFocusRequest(req) }
        focusRequest = null
    }

    private fun startForegroundWith(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else startForeground(NOTIF_ID, n)
    }

    private fun openIntent(): PendingIntent =
        PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

    private fun actionIntent(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code,
            Intent(this, EditorPlaybackService::class.java)
                .setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)

    private fun buildNotification(): Notification {
        val playing = EditorPlaybackHub.playing
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(EditorPlaybackHub.title)
            .setContentText(EditorPlaybackHub.subtitle)
            .setContentIntent(openIntent())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_rew, "-10s",
                actionIntent(ACTION_REW, 1)).build())
            .addAction(Notification.Action.Builder(
                if (playing) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play,
                if (playing) "Pausa" else "Play",
                actionIntent(ACTION_TOGGLE, 2)).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_ff, "+10s",
                actionIntent(ACTION_FF, 3)).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel, "Stop",
                actionIntent(ACTION_STOP, 4)).build())
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun refresh() {
        if (!EditorPlaybackHub.active) { shutdown(); return }
        val pos = EditorPlaybackHub.positionMs
            .coerceIn(0, maxOf(0, EditorPlaybackHub.durationMs))
        session?.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE,
                EditorPlaybackHub.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST,
                EditorPlaybackHub.subtitle)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "VideoLibera")
            .putLong(MediaMetadata.METADATA_KEY_DURATION,
                EditorPlaybackHub.durationMs)
            .build())
        session?.setPlaybackState(PlaybackState.Builder()
            .setState(
                if (EditorPlaybackHub.playing)
                    PlaybackState.STATE_PLAYING
                else PlaybackState.STATE_PAUSED,
                pos,
                if (EditorPlaybackHub.playing)
                    EditorPlaybackHub.speed else 0f)
            .setActions(PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_REWIND)
            .build())
        val key = "${EditorPlaybackHub.title}|" +
            "${EditorPlaybackHub.playing}|${pos / 1000}"
        if (key != lastNotifKey) {
            lastNotifKey = key
            startForegroundWith(buildNotification())
        }
    }
}
