@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.davide.videolibera.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Redo
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.editor.AI_MODEL_PACKS
import com.davide.videolibera.editor.ClipKind
import com.davide.videolibera.editor.EditorAspect
import com.davide.videolibera.editor.EditorClip
import com.davide.videolibera.editor.EditorExportOptions
import com.davide.videolibera.editor.EditorProject
import com.davide.videolibera.editor.MontageProposal
import com.davide.videolibera.editor.analyzeProject
import com.davide.videolibera.editor.buildProposal
import com.davide.videolibera.editor.clipThumbnail
import com.davide.videolibera.editor.defaultEditorKbps
import com.davide.videolibera.editor.editorExportSize
import com.davide.videolibera.editor.exportEditor
import com.davide.videolibera.editor.SemanticCatalog
import com.davide.videolibera.editor.SemanticStore
import com.davide.videolibera.editor.enrichSemantic
import com.davide.videolibera.editor.parseMontagePrompt
import com.davide.videolibera.IncomingShare
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.BgKind
import com.davide.videolibera.media.BgResult
import com.davide.videolibera.media.EditorPlaybackHub
import com.davide.videolibera.media.copySharedToCache
import com.davide.videolibera.media.displayName
import com.davide.videolibera.media.fmtDur
import com.davide.videolibera.media.fmtSize
import com.davide.videolibera.server.ServerPrefs
import com.davide.videolibera.server.VideoServerClient
import com.davide.videolibera.server.classifyServerUrl
import com.davide.videolibera.server.editorServerBlockReason
import com.davide.videolibera.server.mapEditorParams
import com.davide.videolibera.server.routeLabel
import com.davide.videolibera.server.runOnServer
import com.davide.videolibera.server.serverHostLabel
import com.davide.videolibera.media.probe
import com.davide.videolibera.media.saveToDownloads
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Player anteprima Editor: MediaPlayer vero su TextureView.
 * Prima l'anteprima estraeva un fotogramma con MediaMetadataRetriever
 * ogni 250 ms: l'effetto Compose cancellava l'estrazione precedente
 * prima che finisse (OPTION_CLOSEST è lento), quindi l'immagine
 * partiva e restava congelata. Qui il video scorre dal decoder,
 * prepareAsync non blocca la UI, seek/trim/velocità/volume e cambio
 * clip sono gestiti senza ricreare il player a ogni recomposition.
 */
private class EditorPreviewPlayer(
    private val onBuffering: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onCompleted: (String) -> Unit,
) {
    private var player: MediaPlayer? = null
    private var textureView: TextureView? = null
    private var surface: Surface? = null
    private var generation = 0
    var clipId: String? = null
        private set
    var clipUri: String? = null
        private set
    var prepared = false
        private set
    private var pendingSeekMs = 0L
    // Specchio dell'unica intenzione valida (EditorState.playing):
    // i callback asincroni leggono questo valore aggiornato, così una
    // pausa premuta durante prepare/seek non viene mai scavalcata.
    var desiredPlaying = false
        private set
    private var videoW = 0
    private var videoH = 0
    private var appliedSpeed = -1f
    private var appliedVolume = -1f

    fun attach(view: TextureView) {
        if (textureView === view) return
        textureView = view
        view.surfaceTextureListener = object :
            TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(
                st: SurfaceTexture, w: Int, h: Int) {
                surface?.release()
                surface = Surface(st)
                runCatching { player?.setSurface(surface) }
                applyTransform()
            }
            override fun onSurfaceTextureSizeChanged(
                st: SurfaceTexture, w: Int, h: Int) = applyTransform()
            override fun onSurfaceTextureDestroyed(
                st: SurfaceTexture): Boolean {
                runCatching { player?.setSurface(null) }
                surface?.release(); surface = null
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        if (view.isAvailable) {
            surface?.release()
            surface = Surface(view.surfaceTexture)
            runCatching { player?.setSurface(surface) }
        }
        applyTransform()
    }

    private fun applyTransform() {
        val view = textureView ?: return
        if (view.width == 0 || view.height == 0 ||
            videoW == 0 || videoH == 0) return
        val viewAspect = view.width.toFloat() / view.height
        val videoAspect = videoW.toFloat() / videoH
        val matrix = Matrix()
        // Crop centrale: riempie il formato progetto senza deformare.
        if (videoAspect > viewAspect)
            matrix.setScale(videoAspect / viewAspect, 1f,
                view.width / 2f, view.height / 2f)
        else
            matrix.setScale(1f, viewAspect / videoAspect,
                view.width / 2f, view.height / 2f)
        view.setTransform(matrix)
    }

    fun load(ctx: android.content.Context, clip: EditorClip,
             sourceMs: Long, autoplay: Boolean) {
        releasePlayer()
        val gen = ++generation
        clipId = clip.id; clipUri = clip.uri
        prepared = false
        pendingSeekMs = sourceMs.coerceIn(clip.trimStartMs, clip.trimEndMs)
        desiredPlaying = autoplay
        appliedSpeed = -1f; appliedVolume = -1f
        onBuffering(true)
        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setDataSource(ctx, Uri.parse(clip.uri))
            if (clip.kind == ClipKind.VIDEO) mp.setSurface(surface)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (gen == generation) {
                    videoW = w; videoH = h; applyTransform()
                }
            }
            mp.setOnPreparedListener {
                if (gen != generation) return@setOnPreparedListener
                prepared = true
                videoW = mp.videoWidth; videoH = mp.videoHeight
                applyTransform()
                syncParams(clip)
                runCatching {
                    mp.seekTo(pendingSeekMs,
                        MediaPlayer.SEEK_CLOSEST)
                }
                onBuffering(false)
                runCatching { if (desiredPlaying) mp.start() else mp.pause() }
                AppState.addLog("Anteprima editor pronta: ${clip.name} " +
                    "a ${pendingSeekMs}ms, video ${videoW}x$videoH")
            }
            mp.setOnSeekCompleteListener {
                if (gen == generation) runCatching {
                    if (desiredPlaying) mp.start() else mp.pause()
                }
            }
            mp.setOnInfoListener { _, what, _ ->
                if (gen == generation) when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START ->
                        onBuffering(true)
                    MediaPlayer.MEDIA_INFO_BUFFERING_END ->
                        onBuffering(false)
                }
                true
            }
            mp.setOnCompletionListener {
                if (gen == generation) {
                    AppState.addLog("Anteprima editor: fine sorgente " +
                        clip.name)
                    onCompleted(clip.id)
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                if (gen == generation) {
                    val msg = "Anteprima non riproducibile " +
                        "(${clip.name}, errore $what/$extra)"
                    AppState.addLog(msg)
                    onBuffering(false); onError(msg)
                    prepared = false
                }
                true
            }
            mp.prepareAsync()
        }.onFailure {
            AppState.addLog("Anteprima editor caricamento fallito " +
                "${clip.name}: ${it.javaClass.simpleName}: ${it.message}")
            onBuffering(false)
            onError("Anteprima non caricabile: ${it.message}")
            releasePlayer()
        }
    }

    fun syncParams(clip: EditorClip, duck: Float = 1f) {
        val mp = player ?: return
        if (!prepared) return
        val volume = (clip.volume * duck).coerceIn(0f, 1.5f)
        if (abs(appliedVolume - volume) > 0.001f) {
            runCatching { mp.setVolume(volume, volume) }
            appliedVolume = volume
        }
        if (abs(appliedSpeed - clip.speed) > 0.001f) {
            val wasPlaying = runCatching { mp.isPlaying }
                .getOrDefault(false)
            runCatching {
                mp.playbackParams = mp.playbackParams
                    .setSpeed(clip.speed)
            }.onFailure {
                AppState.addLog("Anteprima editor velocità " +
                    "${clip.speed}x non applicata: ${it.message}")
            }
            appliedSpeed = clip.speed
            if (desiredPlaying && wasPlaying &&
                !runCatching { mp.isPlaying }.getOrDefault(false))
                runCatching { mp.start() }
        }
    }

    fun seekOrLoad(ctx: android.content.Context, clip: EditorClip,
                   sourceMs: Long, autoplay: Boolean) {
        if (clipId != clip.id || clipUri != clip.uri || player == null) {
            load(ctx, clip, sourceMs, autoplay); return
        }
        pendingSeekMs = sourceMs.coerceIn(clip.trimStartMs, clip.trimEndMs)
        desiredPlaying = autoplay
        if (prepared) {
            syncParams(clip)
            runCatching {
                player?.seekTo(pendingSeekMs, MediaPlayer.SEEK_CLOSEST)
                if (autoplay) player?.start() else player?.pause()
            }
        }
    }

    fun positionMs(): Long? {
        if (!prepared) return null
        return runCatching { player?.currentPosition?.toLong() }
            .getOrNull()
    }

    fun isPlaying(): Boolean = prepared &&
        runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun resume() {
        desiredPlaying = true
        if (prepared) runCatching { player?.start() }
    }

    fun pause() {
        desiredPlaying = false
        if (prepared) runCatching { player?.pause() }
    }

    fun kick(sourceMs: Long) {
        val mp = player ?: return
        if (!prepared || !desiredPlaying) return
        AppState.addLog("Anteprima editor: posizione ferma, riavvio " +
            "decoder a ${sourceMs}ms")
        runCatching {
            mp.pause()
            mp.seekTo(sourceMs, MediaPlayer.SEEK_CLOSEST)
            mp.start()
        }
    }

    private fun releasePlayer() {
        generation++
        runCatching { player?.setOnPreparedListener(null) }
        runCatching { player?.setOnCompletionListener(null) }
        runCatching { player?.setOnErrorListener(null) }
        runCatching { player?.release() }
        player = null; prepared = false
        clipId = null; clipUri = null
    }

    fun release() {
        releasePlayer()
        runCatching { textureView?.surfaceTextureListener = null }
        textureView = null
        surface?.release(); surface = null
        onBuffering(false)
    }
}

private fun fmtWorkMs(ms: Long): String {
    if (ms < 0) return "calcolo…"
    val sec = (ms + 999) / 1000
    return if (sec < 60) "$sec s"
    else "${sec / 60} min ${sec % 60} s"
}

private class EditorState {
    var project by mutableStateOf(EditorProject())
    var selected by mutableIntStateOf(-1)
    var playheadMs by mutableLongStateOf(0)
    // Unica fonte di verità play/pausa: selezione clip, scrub,
    // callback decoder e media session devono solo leggerla o
    // cambiarla tramite setPlaybackIntent(), mai avviare da soli.
    var playing by mutableStateOf(false)
    var zoom by mutableFloatStateOf(28f) // dp per secondo
    var prompt by mutableStateOf(
        "Ritaglia mantenendo i punti salienti, circa 60 secondi, " +
        "togli i silenzi")
    var proposal by mutableStateOf<MontageProposal?>(null)
    var busy by mutableStateOf<String?>(null)
    var busyKind by mutableStateOf<String?>(null)
    var progress by mutableFloatStateOf(-1f)
    var workStartedAtMs by mutableLongStateOf(0L)
    var workElapsedMs by mutableLongStateOf(0L)
    var workEtaMs by mutableLongStateOf(-1L)
    var scrubbing by mutableStateOf(false)
    var previewBuffering by mutableStateOf(false)
    var previewError by mutableStateOf<String?>(null)
    var previewCompletedClipId by mutableStateOf<String?>(null)
    var duckFactor by mutableFloatStateOf(1f)
    var quality by mutableStateOf("1080p")
    var fps by mutableIntStateOf(30)
    var result by mutableStateOf<String?>(null)
    @Volatile var cancelRequested = false
    var projectLoaded = false
    var handledIncomingStamp = 0L
    var asrPackId by mutableStateOf("asr-rapido")
    // Scelta Telefono/Server casa dell'export: in sessione, così
    // cambiando sezione e tornando resta quella scelta (v2.6.0).
    val processingState = mutableStateOf("Telefono")
    var semTick by mutableIntStateOf(0)
    val undoStack = ArrayDeque<EditorProject>()
    val redoStack = ArrayDeque<EditorProject>()
    var undoTick by mutableIntStateOf(0)
}

@Composable
private fun EditorCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
/**
 * Stato editor di processo: progetto, proposta di montaggio e
 * lavoro in corso sopravvivono a cambio scheda e distruzione UI;
 * l'analisi/export in background si riaggancia qui al rientro e
 * il tap sulla notifica di completamento ritrova la proposta.
 */
private object EditorSession {
    val state = EditorState()
}

/**
 * Stato Editor per la testa fissa v2.6.0, leggibile da ogni sezione
 * senza esporre lo stato privato: clip in timeline, lavoro in corso
 * o anteprima in riproduzione. Legge snapshot Compose, quindi la
 * testa si aggiorna da sola quando lo stato cambia.
 */
internal fun editorHeaderStatus(): String {
    val s = EditorSession.state
    val clips = s.project.clips.size
    return when {
        s.busy != null -> "Editor: ${s.busy}" +
            if (s.progress >= 0f)
                " · ${(s.progress * 100).toInt()}%" else ""
        clips == 0 -> "Editor: timeline vuota"
        s.playing -> "Editor: $clips clip · anteprima in riproduzione"
        else -> "Editor: $clips clip in timeline"
    }
}

@Composable
fun EditorScreen(incoming: IncomingShare? = null,
                 onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val state = EditorSession.state
    val projectFile = remember {
        File(ctx.filesDir, "editor_project.json") }
    var loaded by remember { mutableStateOf(state.projectLoaded) }

    fun autosave() {
        runCatching { projectFile.writeText(state.project.toJson()) }
    }
    fun commit(next: EditorProject, select: Int = state.selected) {
        state.undoStack.addLast(state.project)
        if (state.undoStack.size > 60) state.undoStack.removeFirst()
        state.redoStack.clear()
        state.project = next
        state.selected = select.coerceIn(-1, next.clips.lastIndex)
        state.playheadMs = state.playheadMs
            .coerceIn(0, max(0, next.durationMs))
        state.undoTick++
        autosave()
    }
    LaunchedEffect(Unit) {
        if (state.projectLoaded) { loaded = true; return@LaunchedEffect }
        withContext(Dispatchers.IO) {
            if (projectFile.exists()) runCatching {
                state.project = EditorProject.fromJson(
                    projectFile.readText())
                if (state.project.clips.isNotEmpty()) state.selected = 0
                AppState.addLog("Editor: progetto ripristinato, " +
                    "${state.project.clips.size} clip")
            }.onFailure {
                AppState.addLog("Editor: autosave illeggibile: ${it.message}")
            }
        }
        state.projectLoaded = true
        loaded = true
    }

    LaunchedEffect(incoming?.stamp, loaded) {
        val inc = incoming ?: return@LaunchedEffect
        if (!loaded || inc.stamp == state.handledIncomingStamp)
            return@LaunchedEffect
        state.handledIncomingStamp = inc.stamp
        BackgroundWork.run(ctx, BgKind.IMPORT,
            "Importazione clip nell'Editor") { handle ->
        state.busyKind = "import"; state.busy = "Importo ${inc.uris.size} file condivisi…"
        try {
        val added = withContext(Dispatchers.IO) {
            inc.uris.withIndex().mapNotNull { (index, uri) ->
                handle.progress(index.toFloat() / inc.uris.size,
                    "Importo file ${index + 1}/${inc.uris.size}…")
                runCatching {
                    val local = copySharedToCache(ctx, uri, "editor")
                    val mime = local.mime.ifBlank {
                        ctx.contentResolver.getType(local.uri) ?: "" }
                    when {
                        mime.startsWith("image/") -> EditorClip(
                            uri = local.uri.toString(), name = local.originalName,
                            kind = ClipKind.PHOTO, sourceDurationMs = 3000,
                            trimEndMs = 3000)
                        mime.startsWith("audio/") -> {
                            val info = probe(ctx, local.uri)
                            require(info.hasAudio) { "Nessuna traccia audio" }
                            EditorClip(uri = local.uri.toString(),
                                name = local.originalName, kind = ClipKind.AUDIO,
                                sourceDurationMs = info.durationMs,
                                trimEndMs = info.durationMs)
                        }
                        else -> {
                            val info = probe(ctx, local.uri)
                            require(info.hasVideo) { "Nessuna traccia video" }
                            EditorClip(uri = local.uri.toString(),
                                name = local.originalName, kind = ClipKind.VIDEO,
                                sourceDurationMs = info.durationMs,
                                trimEndMs = info.durationMs)
                        }
                    }
                }.onFailure {
                    AppState.addLog("Editor import condiviso fallito: " +
                        "${it.javaClass.simpleName}: ${it.message}")
                }.getOrNull()
            }
        }
        if (added.isEmpty()) {
            onMessage("File condiviso non importabile: dettagli nel log tecnico")
            throw IllegalStateException(
                "File condiviso non importabile: dettagli nel log")
        }
        withContext(Dispatchers.Main) {
            commit(state.project.copy(clips = state.project.clips + added),
                state.project.clips.size)
        }
        onMessage("${added.size} clip condivise aggiunte alla timeline")
        BgResult("${added.size} clip aggiunte alla timeline Editor")
        } finally {
            state.busy = null; state.busyKind = null
        }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        BackgroundWork.run(ctx, BgKind.IMPORT,
            "Importazione clip nell'Editor") { handle ->
            state.busyKind = "import"; state.busy = "Importo ${uris.size} file…"
            try {
            val added = withContext(Dispatchers.IO) {
                uris.withIndex().mapNotNull { (index, uri) ->
                    handle.progress(index.toFloat() / uris.size,
                        "Importo file ${index + 1}/${uris.size}…")
                    runCatching {
                        ctx.contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val mime = ctx.contentResolver.getType(uri) ?: ""
                    val name = displayName(ctx, uri)
                    runCatching {
                        when {
                            mime.startsWith("image/") -> EditorClip(
                                uri = uri.toString(), name = name,
                                kind = ClipKind.PHOTO,
                                sourceDurationMs = 3000,
                                trimEndMs = 3000)
                            mime.startsWith("audio/") -> {
                                val info = probe(ctx, uri)
                                EditorClip(uri = uri.toString(), name = name,
                                    kind = ClipKind.AUDIO,
                                    sourceDurationMs = info.durationMs,
                                    trimEndMs = info.durationMs)
                            }
                            else -> {
                                val info = probe(ctx, uri)
                                require(info.hasVideo) {
                                    "Nessuna traccia video" }
                                EditorClip(uri = uri.toString(), name = name,
                                    kind = ClipKind.VIDEO,
                                    sourceDurationMs = info.durationMs,
                                    trimEndMs = info.durationMs)
                            }
                        }
                    }.onFailure {
                        AppState.addLog("Editor import fallito $name: " +
                            "${it.message}")
                    }.getOrNull()
                }
            }
            if (added.isEmpty()) {
                onMessage("Nessun file importabile")
                throw IllegalStateException("Nessun file importabile")
            }
            withContext(Dispatchers.Main) {
                commit(state.project.copy(
                    clips = state.project.clips + added),
                    state.project.clips.size)
            }
            onMessage("${added.size} clip aggiunte alla timeline")
            BgResult("${added.size} clip aggiunte alla timeline Editor")
            } finally {
                state.busy = null; state.busyKind = null
            }
        }
    }

    // Anteprima continua: MediaPlayer su TextureView per video/audio,
    // timer per foto. La testina segue la posizione reale del decoder.
    val previewPlayer = remember {
        EditorPreviewPlayer(
            onBuffering = { state.previewBuffering = it },
            onError = {
                state.previewError = it
                state.playing = false
            },
            onCompleted = { state.previewCompletedClipId = it },
        )
    }
    DisposableEffect(Unit) {
        onDispose { previewPlayer.release() }
    }
    // Lettore fuori app: media session/notifica/lock screen/cuffie.
    // In background continua l'audio della timeline (la superficie
    // video si stacca e si riaggancia al rientro); niente pausa
    // automatica su ON_PAUSE.
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { granted ->
        AppState.addLog("Permesso notifiche lettore editor: " +
            if (granted) "concesso" else
            "negato (controlli lock screen possono restare nascosti)")
        if (!granted) onMessage("Notifiche negate: il lettore fuori " +
            "app potrebbe non mostrare i controlli")
    }
    fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    fun updatePlaybackHub() {
        val proj = state.project
        val at = proj.clipAt(state.playheadMs)
        val clip = at?.let { proj.clips[it.first] }
        EditorPlaybackHub.update(ctx,
            title = clip?.name ?: "VideoLibera Editor",
            subtitle = if (at != null)
                "VideoLibera Editor · clip ${at.first + 1}/" +
                    "${proj.clips.size}"
            else "Anteprima timeline",
            positionMs = state.playheadMs,
            durationMs = proj.durationMs,
            speed = clip?.speed ?: 1f,
            playing = state.playing)
    }
    fun setPlaybackIntent(play: Boolean, source: String) {
        if (play) {
            if (state.project.clips.isEmpty()) return
            if (state.playheadMs >= state.project.durationMs)
                state.playheadMs = 0
            state.playing = true
            val at = state.project.clipAt(state.playheadMs)
            val clip = at?.let { state.project.clips[it.first] }
            if (clip != null && clip.kind != ClipKind.PHOTO &&
                previewPlayer.clipId == clip.id)
                previewPlayer.resume()
            // Se la clip è diversa/foto, carica il loop di anteprima:
            // mai riavviare il decoder della clip precedente.
        } else {
            // Pausa utente sempre vincente: stato UI, decoder (anche
            // se prepare/seek sono ancora in volo) e media session
            // vengono allineati subito, senza aspettare gli effetti.
            state.playing = false
            previewPlayer.pause()
            EditorPlaybackHub.userPaused()
        }
        updatePlaybackHub()
        AppState.addLog("Anteprima editor: " +
            if (play) "play ($source)" else "pausa ($source)")
    }
    DisposableEffect(Unit) {
        EditorPlaybackHub.onPlay = {
            setPlaybackIntent(true, "lettore esterno")
        }
        EditorPlaybackHub.onPause = {
            setPlaybackIntent(false, "lettore esterno")
        }
        EditorPlaybackHub.onStop = {
            setPlaybackIntent(false, "stop lettore esterno")
            state.playheadMs = 0
            updatePlaybackHub()
        }
        EditorPlaybackHub.onSeek = { pos ->
            val proj = state.project
            state.playheadMs = pos.coerceIn(0, max(0, proj.durationMs))
            if (!state.playing) previewPlayer.pause()
            proj.clipAt(state.playheadMs)?.let { a ->
                state.selected = a.first
                val c = proj.clips[a.first]
                if (c.kind != ClipKind.PHOTO)
                    previewPlayer.seekOrLoad(ctx, c,
                        c.sourceTimeAt(a.second),
                        autoplay = state.playing)
            }
            AppState.addLog("Anteprima editor: seek esterno a " +
                "${state.playheadMs}ms")
        }
        EditorPlaybackHub.onDuck = { state.duckFactor = it }
        onDispose {
            EditorPlaybackHub.onPlay = null
            EditorPlaybackHub.onPause = null
            EditorPlaybackHub.onStop = null
            EditorPlaybackHub.onSeek = null
            EditorPlaybackHub.onDuck = null
            EditorPlaybackHub.stopService(ctx)
        }
    }
    // Stato verso media session/notifica (posizione aggiornata dal
    // ticker del servizio; qui titolo/durata/play-pausa).
    LaunchedEffect(state.playing, state.playheadMs, state.project) {
        updatePlaybackHub()
    }

    fun syncPausedPreview() {
        val proj = state.project
        val at = proj.clipAt(state.playheadMs) ?: return
        val clip = proj.clips[at.first]
        if (clip.kind == ClipKind.PHOTO) {
            previewPlayer.release()
            return
        }
        val target = clip.sourceTimeAt(at.second)
        val pos = previewPlayer.positionMs()
        if (previewPlayer.clipId == clip.id && previewPlayer.prepared &&
            pos != null && abs(pos - target) <= 250) {
            previewPlayer.syncParams(clip, state.duckFactor)
            previewPlayer.pause()
        } else {
            previewPlayer.seekOrLoad(ctx, clip, target, autoplay = false)
        }
    }

    LaunchedEffect(state.playing, state.playheadMs, state.project) {
        if (!state.playing && !state.scrubbing) syncPausedPreview()
    }

    LaunchedEffect(state.playing) {
        if (!state.playing) {
            previewPlayer.pause()
            return@LaunchedEffect
        }
        state.previewError = null
        if (state.playheadMs >= state.project.durationMs)
            state.playheadMs = 0
        var lastTick = SystemClock.elapsedRealtime()
        var lastPos = -1L
        var stallTicks = 0
        while (state.playing &&
            state.playheadMs < state.project.durationMs) {
            val proj = state.project
            val at = proj.clipAt(state.playheadMs)
            if (at == null) break
            val clip = proj.clips[at.first]
            if (state.selected != at.first) state.selected = at.first
            val now = SystemClock.elapsedRealtime()
            val elapsed = (now - lastTick).coerceIn(0, 250)
            lastTick = now
            if (state.scrubbing) {
                delay(50); continue
            }
            if (clip.kind == ClipKind.PHOTO) {
                previewPlayer.release()
                state.playheadMs = (state.playheadMs + elapsed)
                    .coerceAtMost(proj.durationMs)
                delay(50); continue
            }
            if (previewPlayer.clipId != clip.id ||
                previewPlayer.clipUri != clip.uri) {
                state.previewCompletedClipId = null
                previewPlayer.load(ctx, clip,
                    clip.sourceTimeAt(at.second), autoplay = true)
                lastPos = -1L; stallTicks = 0
                delay(50); continue
            }
            if (!previewPlayer.prepared) {
                // Buffering/preparazione: la testina non corre avanti
                // da sola, aspetta il decoder.
                delay(50); continue
            }
            previewPlayer.syncParams(clip, state.duckFactor)
            val pos = previewPlayer.positionMs()
            if (pos == null) { delay(50); continue }
            val sourceEnded = pos >= clip.trimEndMs - 30 ||
                state.previewCompletedClipId == clip.id
            if (sourceEnded) {
                state.previewCompletedClipId = null
                val nextStart = proj.startOf(at.first) + clip.durationMs
                if (at.first >= proj.clips.lastIndex ||
                    nextStart >= proj.durationMs) {
                    state.playheadMs = proj.durationMs
                    break
                }
                state.playheadMs = nextStart
                lastPos = -1L; stallTicks = 0
                delay(30); continue
            }
            if (pos < clip.trimStartMs - 500 ||
                pos > clip.trimEndMs + 500) {
                previewPlayer.seekOrLoad(ctx, clip,
                    clip.sourceTimeAt(at.second), autoplay = true)
                delay(50); continue
            }
            if (state.playing && !previewPlayer.isPlaying())
                previewPlayer.resume()
            // Rilevamento stallo decoder: posizione identica a lungo
            // mentre dovrebbe suonare -> riavvio seek+start una volta.
            if (pos == lastPos) {
                if (++stallTicks == 60) {
                    previewPlayer.kick(pos)
                    stallTicks = 0
                }
            } else stallTicks = 0
            lastPos = pos
            val local = ((pos - clip.trimStartMs) / clip.speed)
                .toLong().coerceIn(0, clip.durationMs)
            state.playheadMs = proj.startOf(at.first) + local
            delay(50)
        }
        if (state.playheadMs >= state.project.durationMs)
            state.playing = false
        previewPlayer.pause()
    }

    val project = state.project
    val selectedClip = project.clips.getOrNull(state.selected)

    @Composable
    fun Preview() {
        val at = project.clipAt(state.playheadMs)
        val clip = at?.let { project.clips[it.first] }
        var photoFrame by remember(clip?.id) {
            mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(clip?.id) {
            photoFrame = if (clip?.kind == ClipKind.PHOTO)
                withContext(Dispatchers.IO) {
                    clipThumbnail(ctx, clip) }
            else null
        }
        var wasPlayingBeforeScrub by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth()
                .aspectRatio(project.aspect.w.toFloat() / project.aspect.h)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black),
                contentAlignment = Alignment.Center) {
                when {
                    clip?.kind == ClipKind.VIDEO -> AndroidView(
                        factory = { context ->
                            TextureView(context).also {
                                previewPlayer.attach(it) }
                        },
                        update = { previewPlayer.attach(it) },
                        modifier = Modifier.fillMaxSize())
                    clip?.kind == ClipKind.PHOTO && photoFrame != null ->
                        Image(photoFrame!!.asImageBitmap(),
                            contentDescription = "Anteprima foto",
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop)
                    else -> HaloText(clip?.let {
                        if (it.kind == ClipKind.AUDIO)
                            "♪ ${it.name}" else it.name }
                        ?: "Importa clip per iniziare",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(16.dp))
                }
                if (state.previewBuffering &&
                    clip?.kind != ClipKind.PHOTO) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.align(Alignment.Center)
                            .background(Color(0x99000000),
                                RoundedCornerShape(12.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.85f),
                                RoundedCornerShape(12.dp))
                            .padding(12.dp)) {
                        androidx.compose.material3
                            .CircularProgressIndicator(color = Color.White)
                        Text("Preparo l'anteprima…", color = Color.White,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                state.previewError?.let { err ->
                    Text(err, color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.align(Alignment.TopCenter)
                            .padding(10.dp)
                            .background(Color(0xCC7A1F1F),
                                RoundedCornerShape(10.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.85f),
                                RoundedCornerShape(10.dp))
                            .padding(8.dp))
                }
                if (!clip?.text.isNullOrBlank()) Text(clip!!.text,
                    color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(
                        if (project.subtitles) Alignment.BottomCenter
                        else Alignment.TopCenter).padding(14.dp)
                        .background(Color(0x99000000),
                            RoundedCornerShape(10.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.85f),
                            RoundedCornerShape(10.dp)).padding(8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        RoundedCornerShape(28.dp))
                    .border(1.5.dp,
                        MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.55f),
                        RoundedCornerShape(28.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)) {
                ContrastIconButton(
                    if (state.playing) Icons.Filled.Pause
                    else Icons.Filled.PlayArrow,
                    if (state.playing) "Pausa" else "Riproduci",
                    onClick = {
                        if (project.clips.isNotEmpty()) {
                            // Se per qualsiasi desync il decoder sta
                            // suonando, il tap è una pausa, non un
                            // secondo play: la pausa vince sempre.
                            val shouldPlay = !state.playing &&
                                !previewPlayer.desiredPlaying &&
                                !previewPlayer.isPlaying()
                            if (shouldPlay)
                                requestNotifPermissionIfNeeded()
                            setPlaybackIntent(shouldPlay, "pulsante")
                        }
                    },
                    enabled = project.clips.isNotEmpty())
                HaloText("${fmtDur(state.playheadMs)} / " +
                    fmtDur(project.durationMs), maxLines = 1,
                    style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = state.playheadMs.toFloat(),
                    onValueChange = { v ->
                        if (!state.scrubbing) {
                            wasPlayingBeforeScrub = state.playing
                            state.scrubbing = true
                            previewPlayer.pause()
                        }
                        state.playheadMs = v.toLong()
                            .coerceIn(0, max(0, project.durationMs))
                        project.clipAt(state.playheadMs)?.let { a ->
                            state.selected = a.first
                            val c = project.clips[a.first]
                            if (c.kind != ClipKind.PHOTO)
                                previewPlayer.seekOrLoad(ctx, c,
                                    c.sourceTimeAt(a.second),
                                    autoplay = false)
                        }
                    },
                    onValueChangeFinished = {
                        state.scrubbing = false
                        // Riprende solo se l'intenzione attuale è
                        // ancora play: una pausa premuta durante lo
                        // scrub non deve essere annullata da
                        // wasPlayingBeforeScrub.
                        if (state.playing &&
                            state.playheadMs < project.durationMs) {
                            previewPlayer.resume()
                        } else {
                            if (wasPlayingBeforeScrub && !state.playing)
                                previewPlayer.pause()
                            syncPausedPreview()
                        }
                    },
                    valueRange = 0f..max(1f, project.durationMs.toFloat()),
                    colors = contrastSliderColors(),
                    modifier = Modifier.weight(1f))
            }
        }
    }

    @Composable
    fun Timeline() {
        EditorCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Timeline", fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                ContrastIconButton(Icons.Filled.Undo, "Annulla",
                    onClick = {
                        if (state.undoStack.isNotEmpty()) {
                            state.redoStack.addLast(state.project)
                            state.project = state.undoStack.removeLast()
                            state.undoTick++; autosave()
                        }
                    }, enabled = state.undoStack.isNotEmpty(),
                    size = 40.dp, iconSize = 20.dp)
                ContrastIconButton(Icons.Filled.Redo, "Ripeti",
                    onClick = {
                        if (state.redoStack.isNotEmpty()) {
                            state.undoStack.addLast(state.project)
                            state.project = state.redoStack.removeLast()
                            state.undoTick++; autosave()
                        }
                    }, enabled = state.redoStack.isNotEmpty(),
                    size = 40.dp, iconSize = 20.dp)
                Button(onClick = {
                    picker.launch(arrayOf("video/*", "image/*", "audio/*"))
                }) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Text("Importa", maxLines = 1)
                }
            }
            if (project.clips.isEmpty()) {
                Text("Aggiungi video, foto e audio. Il progetto si salva " +
                    "da solo e si ripristina alla riapertura.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                project.clips.forEachIndexed { i, clip ->
                    var thumb by remember(clip.id) {
                        mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(clip.id, clip.trimStartMs) {
                        thumb = withContext(Dispatchers.IO) {
                            clipThumbnail(ctx, clip) }
                    }
                    val w = (clip.durationMs / 1000f * state.zoom)
                        .coerceIn(64f, 420f).dp
                    Column(Modifier.width(w)
                        .clip(RoundedCornerShape(14.dp))
                        .border(if (i == state.selected) 3.dp else 1.dp,
                            if (i == state.selected)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            RoundedCornerShape(14.dp))
                        .clickable {
                            // Selezionare una parte ritagliata non è
                            // un comando di play: conserva l'intenzione
                            // corrente. In pausa cancella subito ogni
                            // autoplay pendente e mostra il fotogramma;
                            // in play continua dalla clip scelta.
                            val keepPlaying = state.playing
                            if (!keepPlaying) previewPlayer.pause()
                            state.selected = i
                            state.playheadMs = project.startOf(i)
                            if (clip.kind != ClipKind.PHOTO)
                                previewPlayer.seekOrLoad(ctx, clip,
                                    clip.trimStartMs,
                                    autoplay = keepPlaying)
                            updatePlaybackHub()
                        }.padding(4.dp)) {
                        Box(Modifier.fillMaxWidth().height(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.DarkGray),
                            contentAlignment = Alignment.Center) {
                            if (thumb != null) Image(thumb!!.asImageBitmap(),
                                null, Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop)
                            else Text(when (clip.kind) {
                                ClipKind.AUDIO -> "♪"
                                ClipKind.PHOTO -> "▦"
                                ClipKind.VIDEO -> "▶"
                            }, color = Color.White)
                        }
                        Text(clip.name, maxLines = 1,
                            style = MaterialTheme.typography.labelSmall)
                        Text(fmtDur(clip.durationMs), maxLines = 1,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Zoom", style = MaterialTheme.typography.labelLarge)
                Slider(state.zoom, { state.zoom = it },
                    valueRange = 8f..90f, colors = contrastSliderColors(),
                    modifier = Modifier.weight(1f))
            }
        }
    }

    @Composable
    fun ClipControls() {
        val clip = selectedClip ?: return
        val i = state.selected
        fun update(next: EditorClip): Unit {
            if (!state.playing) previewPlayer.pause()
            commit(project.copy(
                clips = project.clips.mapIndexed { j, c ->
                    if (j == i) next else c }), i)
        }
        EditorCard {
            Text("Clip: ${clip.name}", fontWeight = FontWeight.Bold,
                maxLines = 2)
            if (clip.reason.isNotBlank()) Text("Motivazione: ${clip.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    val at = project.clipAt(state.playheadMs)
                    if (at == null || at.first != i || at.second < 300 ||
                        clip.durationMs - at.second < 300) {
                        onMessage("Metti la testina dentro la clip, " +
                            "non troppo vicino ai bordi")
                    } else {
                        val cut = clip.sourceTimeAt(at.second)
                        val a = clip.copy(
                            id = UUID.randomUUID().toString(),
                            trimEndMs = cut)
                        val b = clip.copy(
                            id = UUID.randomUUID().toString(),
                            trimStartMs = cut)
                        commit(project.copy(clips =
                            project.clips.flatMapIndexed { j, c ->
                                if (j == i) listOf(a, b) else listOf(c)
                            }), i + 1)
                    }
                }) {
                    Icon(Icons.Filled.ContentCut, null, Modifier.size(18.dp))
                    Text("Dividi", maxLines = 1)
                }
                OutlinedButton(onClick = {
                    commit(project.copy(clips =
                        project.clips.toMutableList().apply {
                            add(i + 1, clip.copy(
                                id = UUID.randomUUID().toString()))
                        }), i + 1)
                }) { Text("Duplica", maxLines = 1) }
                OutlinedButton(onClick = {
                    if (i > 0) commit(project.copy(clips =
                        project.clips.toMutableList().apply {
                            add(i - 1, removeAt(i)) }), i - 1)
                }, enabled = i > 0) { Text("◀ Sposta", maxLines = 1) }
                OutlinedButton(onClick = {
                    if (i < project.clips.lastIndex) commit(project.copy(
                        clips = project.clips.toMutableList().apply {
                            add(i + 1, removeAt(i)) }), i + 1)
                }, enabled = i < project.clips.lastIndex) {
                    Text("Sposta ▶", maxLines = 1)
                }
                OutlinedButton(onClick = {
                    commit(project.copy(clips =
                        project.clips.filterIndexed { j, _ -> j != i }),
                        max(0, i - 1))
                }) {
                    Icon(Icons.Filled.Delete, null, Modifier.size(18.dp))
                    Text("Elimina", maxLines = 1)
                }
            }
            Text("Inizio taglio: ${fmtDur(clip.trimStartMs)} · " +
                "fine: ${fmtDur(clip.trimEndMs)}")
            Slider(clip.trimStartMs.toFloat(), { v ->
                val start = v.toLong().coerceIn(0, clip.trimEndMs - 300)
                update(clip.copy(trimStartMs = start))
                        }, valueRange = 0f..max(1f, clip.sourceDurationMs.toFloat()),
                colors = contrastSliderColors())
            Slider(clip.trimEndMs.toFloat(), { v ->
                val end = v.toLong().coerceIn(clip.trimStartMs + 300,
                    max(clip.trimStartMs + 300, clip.sourceDurationMs))
                update(clip.copy(trimEndMs = end,
                    sourceDurationMs = max(clip.sourceDurationMs, end)))
            }, valueRange = 0f..max(1f,
                max(clip.sourceDurationMs, clip.trimEndMs).toFloat()),
                colors = contrastSliderColors())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Volume ${(clip.volume * 100).roundToInt()}%",
                    Modifier.width(110.dp))
                Slider(clip.volume, { update(clip.copy(volume = it)) },
                    valueRange = 0f..1.5f, colors = contrastSliderColors(),
                    modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
                    FilterChip(selected = clip.speed == s,
                        onClick = { update(clip.copy(speed = s)) },
                        colors = contrastChipColors(),
                        border = contrastChipBorder(clip.speed == s),
                        label = { Text("${s}×", maxLines = 1) })
                }
            }
            Text("La velocità cambia anche l'altezza dell'audio.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            var text by remember(clip.id) { mutableStateOf(clip.text) }
            OutlinedTextField(text, { text = it },
                label = { Text("Testo sulla clip / sottotitolo") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedButton(onClick = { update(clip.copy(text = text)) }) {
                Text("Applica testo", maxLines = 1)
            }
        }
    }

    @Composable
    fun AutoMontage() {
        EditorCard {
            Text("Montaggio automatico da prompt",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium)
            Text("Analisi del segnale inclusa (scene, movimento, " +
                "volti, energia) più, se scaricati qui sotto, modelli " +
                "AI veri in locale: YAMNet capisce canto/parlato/" +
                "musica/applausi, CLIP riconosce persona/microfono/" +
                "palco, Whisper/Parakeet trascrive le parole. Il " +
                "prompt è interpretato da regole italiane sopra " +
                "queste etichette, non da un LLM.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(state.prompt, { state.prompt = it },
                label = { Text("Cosa vuoi ottenere?") },
                modifier = Modifier.fillMaxWidth(), minLines = 2)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    "Solo le parti cantate, togli il parlato, sottotitoli",
                    "Punti salienti in 60 secondi, verticale, sottotitoli",
                    "Quando canta con il microfono sul palco, 60 secondi",
                    "Mantieni gli applausi e il canto, togli i silenzi",
                ).forEach { ex ->
                    FilterChip(selected = false,
                        onClick = { state.prompt = ex },
                        label = { Text(ex, maxLines = 1) })
                }
            }
            val semStore = remember { SemanticStore(ctx) }
            val tick = state.semTick
            val audioReady = remember(tick) {
                semStore.isReady(SemanticCatalog.audio) }
            val visionReady = remember(tick) {
                semStore.isReady(SemanticCatalog.vision) }
            val asrReady = remember(tick, state.asrPackId) {
                val pack = SemanticCatalog.byId(state.asrPackId)
                pack in SemanticCatalog.asrPacks && semStore.isReady(pack)
            }
            if (project.clips.isNotEmpty() &&
                state.busyKind != "analysis") {
                val durSec = project.durationMs / 1000.0
                val segments = project.clips.sumOf {
                    max(1, ((it.trimEndMs - it.trimStartMs + 1999) /
                        2000).toInt()) }
                val estSec = 2 + durSec * (0.10 +
                    (if (audioReady) 0.06 else 0.0) +
                    (if (asrReady) 0.35 else 0.0)) +
                    (if (visionReady) segments * 0.35 else 0.0)
                Text("Stima iniziale indicativa: circa " +
                    "${fmtWorkMs((estSec * 600).toLong())}–" +
                    "${fmtWorkMs((estSec * 1500).toLong())} per " +
                    "${fmtDur(project.durationMs)} di timeline" +
                    (if (audioReady || visionReady || asrReady)
                        " con i motori AI scaricati" else
                        " con la sola analisi del segnale") +
                    ". Durante l'analisi il tempo rimanente si " +
                    "ricalcola dalla velocità reale del telefono.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = {
                if (project.clips.isEmpty()) {
                    onMessage("Importa prima almeno una clip")
                    return@Button
                }
                requestNotifPermissionIfNeeded()
                BackgroundWork.run(ctx, BgKind.ANALYSIS,
                    "Analisi editor e proposta di montaggio") { handle ->
                    state.cancelRequested = false
                    state.busyKind = "analysis"
                    state.busy = "Preparo l'analisi…"
                    state.progress = 0f
                    state.workStartedAtMs = SystemClock.elapsedRealtime()
                    state.workElapsedMs = 0
                    state.workEtaMs = -1
                    state.proposal = null
                    var lastUpdateMs = 0L
                    var lastProgress = -1f
                    fun updateProgress(p: Float, label: String) {
                        val now = SystemClock.elapsedRealtime()
                        // Throttle: niente flood di recomposition dai
                        // callback dei motori, ma aggiornamento fluido.
                        if (p < 1f && now - lastUpdateMs < 150 &&
                            abs(p - lastProgress) < 0.01f) return
                        lastUpdateMs = now; lastProgress = p
                        val elapsed = now - state.workStartedAtMs
                        state.workElapsedMs = elapsed
                        state.progress = p.coerceIn(0f, 1f)
                        state.busy = label
                        handle.progress(p.coerceIn(0f, 1f), label)
                        if (p > 0.02f) {
                            val eta = (elapsed * (1f - p) / p).toLong()
                            state.workEtaMs = if (state.workEtaMs < 0)
                                eta else (state.workEtaMs * 0.65 +
                                    eta * 0.35).toLong()
                        }
                    }
                    try {
                        val request = parseMontagePrompt(state.prompt)
                        val anySemantic = audioReady || visionReady ||
                            asrReady
                        val baseWeight = if (anySemantic) 0.30f else 0.96f
                        val semWeight = if (anySemantic) 0.66f else 0f
                        val baseSegments = withContext(Dispatchers.IO) {
                            analyzeProject(ctx, project, request,
                                { p, label ->
                                    updateProgress(p * baseWeight, label)
                                }, { state.cancelRequested ||
                                    handle.cancelled })
                        }
                        if (state.cancelRequested || handle.cancelled)
                            throw InterruptedException("Annullato")
                        val (segments, semNotes) =
                            withContext(Dispatchers.IO) {
                                enrichSemantic(ctx, project,
                                    baseSegments, state.asrPackId,
                                    { p, label ->
                                        updateProgress(
                                            baseWeight + p * semWeight,
                                            label)
                                    }, { state.cancelRequested ||
                                        handle.cancelled })
                            }
                        updateProgress(0.99f,
                            "Costruisco la proposta di montaggio…")
                        state.proposal = buildProposal(
                            project, request, segments).let {
                            it.copy(notes = semNotes + it.notes)
                        }
                        updateProgress(1f, "Analisi completata")
                        AppState.addLog("Proposta montaggio in " +
                            "${state.workElapsedMs}ms: " +
                            state.proposal!!.notes.joinToString(" · "))
                        onMessage("Analisi completata in " +
                            fmtWorkMs(state.workElapsedMs) +
                            ": proposta pronta qui sotto")
                        BgResult("Proposta di montaggio pronta " +
                            "nell'Editor: tocca per vederla e " +
                            "applicarla")
                    } catch (e: InterruptedException) {
                        onMessage("Analisi annullata")
                        AppState.addLog("Analisi editor annullata " +
                            "dall'utente dopo ${state.workElapsedMs}ms")
                        throw e
                    } catch (e: Exception) {
                        if (state.cancelRequested || handle.cancelled) {
                            onMessage("Analisi annullata")
                            throw InterruptedException("Annullato")
                        }
                        onMessage("Analisi non riuscita: ${e.message}")
                        AppState.addLog("Analisi editor fallita: " +
                            "${e.javaClass.simpleName}: ${e.message}")
                        throw e
                    } finally {
                        state.busy = null; state.busyKind = null
                        state.progress = -1f; state.workEtaMs = -1
                    }
                }
            }, enabled = state.busy == null) {
                Text("Analizza e proponi", maxLines = 1)
            }
            if (state.busyKind == "analysis") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme
                            .surfaceContainerHighest,
                            RoundedCornerShape(16.dp))
                        .padding(12.dp)) {
                    Text(state.busy ?: "Analisi in corso…",
                        fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(
                        progress = {
                            state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text("${(state.progress.coerceIn(0f, 1f) * 100)
                        .roundToInt()}% · trascorsi " +
                        "${fmtWorkMs(state.workElapsedMs)} · " +
                        "rimanenti circa ${fmtWorkMs(state.workEtaMs)}",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Puoi anche uscire dall'app: l'analisi " +
                        "continua in background con notifica di " +
                        "progresso e Annulla; a fine lavoro la " +
                        "notifica ti riporta qui sulla proposta. " +
                        "Annulla ferma i motori al segmento corrente.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                    OutlinedButton(onClick = {
                        state.cancelRequested = true
                        state.busy = "Annullo l'analisi…"
                        BackgroundWork.cancelKind(BgKind.ANALYSIS)
                    }) { Text("Annulla analisi", maxLines = 1) }
                }
            }
            state.proposal?.let { proposal ->
                Text("Ho capito: " +
                    proposal.request.understood.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall)
                proposal.notes.forEach {
                    Text("• $it", style = MaterialTheme.typography.bodySmall)
                }
                proposal.project.clips.take(12).forEach { c ->
                    Text("• ${c.name} ${fmtDur(c.trimStartMs)}–" +
                        "${fmtDur(c.trimEndMs)}: ${c.reason}",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (proposal.project.clips.size > 12)
                    Text("…e altre ${proposal.project.clips.size - 12} clip",
                        style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        commit(proposal.project, 0)
                        state.playheadMs = 0
                        state.proposal = null
                        onMessage("Proposta applicata: puoi annullarla " +
                            "con Annulla e rifinirla a mano")
                    }) { Text("Applica proposta", maxLines = 1) }
                    OutlinedButton(onClick = { state.proposal = null }) {
                        Text("Scarta", maxLines = 1)
                    }
                }
                Text("La proposta non modifica gli originali e resta " +
                    "modificabile clip per clip.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Motori AI semantici (scaricabili, offline dopo)",
                fontWeight = FontWeight.Bold)
            Text("Scegli per peso: Audio 16 MB basta per canto/" +
                "parlato/applausi; Visione 155 MB per persona/" +
                "microfono/palco; Trascrizione da 161 MB per parole " +
                "e sottotitoli reali. Download con verifica SHA-256.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            // semStore/tick dichiarati sopra per stima e pesi analisi.
            SemanticCatalog.packs.forEach { pack ->
                val ready = remember(tick, pack.id) {
                    semStore.isReady(pack)
                }
                val isAsr = pack in SemanticCatalog.asrPacks
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${pack.title} · " +
                            "${pack.totalBytes / 1_000_000} MB" +
                            if (ready) " · pronto" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (ready) FontWeight.Bold
                                else FontWeight.Normal)
                        Text("${pack.purpose}. Licenza ${pack.license}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant)
                    }
                    if (isAsr) FilterChip(
                        selected = state.asrPackId == pack.id,
                        onClick = { state.asrPackId = pack.id },
                        label = { Text("Usa", maxLines = 1) })
                    if (ready) OutlinedButton(onClick = {
                        semStore.delete(pack); state.semTick++
                    }) { Text("Elimina", maxLines = 1) }
                    else Button(onClick = {
                        requestNotifPermissionIfNeeded()
                        BackgroundWork.run(ctx, BgKind.MODEL_DOWNLOAD,
                            "Download motore AI: ${pack.title}") { handle ->
                            state.cancelRequested = false
                            state.busyKind = "download"
                            state.busy = "Scarico ${pack.title}…"
                            state.progress = 0f
                            try {
                                val err = withContext(Dispatchers.IO) {
                                    semStore.download(pack,
                                        { p, label ->
                                            state.progress = p
                                            state.busy = label
                                            handle.progress(p, label)
                                        },
                                        { state.cancelRequested ||
                                            handle.cancelled })
                                }
                                if (err != null)
                                    throw IllegalStateException(err)
                                onMessage("${pack.title} pronto")
                                AppState.addLog("Pacchetto semantico " +
                                    "${pack.id}: pronto")
                                BgResult("${pack.title} scaricato e " +
                                    "verificato (SHA-256): pronto " +
                                    "offline nell'Editor")
                            } catch (e: Exception) {
                                if (state.cancelRequested ||
                                    handle.cancelled) {
                                    onMessage("Download annullato: " +
                                        "riprende da dove si è fermato")
                                    throw InterruptedException("Annullato")
                                }
                                onMessage(e.message
                                    ?: "Download non riuscito")
                                AppState.addLog("Pacchetto semantico " +
                                    "${pack.id}: ${e.message}")
                                throw e
                            } finally {
                                state.busy = null; state.busyKind = null
                                state.progress = -1f
                                state.semTick++
                            }
                        }
                    }, enabled = state.busy == null) {
                        Text("Scarica", maxLines = 1)
                    }
                }
            }
            AI_MODEL_PACKS.filter { !it.included }.forEach { pack ->
                Text("• ${pack.label}: ${pack.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    fun ExportCard() {
        // Elaborazione export: Telefono (timeline completa) o Server
        // casa (solo clip video singola con taglio, dichiarato).
        var processing by state.processingState
        var showServerConsent by remember { mutableStateOf(false) }
        var serverDownMsg by remember { mutableStateOf<String?>(null) }
        var checkingServer by remember { mutableStateOf(false) }
        var clipSizeBytes by remember { mutableStateOf(-1L) }
        val scope = rememberCoroutineScope()
        val singleClip = project.clips.singleOrNull()
        val serverBlock = editorServerBlockReason(
            clipCount = project.clips.size,
            kind = singleClip?.kind?.name ?: "",
            speed = singleClip?.speed ?: 1f,
            volume = singleClip?.volume ?: 1f,
            hasText = !singleClip?.text.isNullOrBlank(),
            subtitles = project.subtitles)
        LaunchedEffect(singleClip?.uri) {
            clipSizeBytes = -1L
            val uri = singleClip?.uri ?: return@LaunchedEffect
            clipSizeBytes = withContext(Dispatchers.IO) {
                runCatching {
                    val u = Uri.parse(uri)
                    if (u.scheme == "file") u.path?.let { File(it).length() }
                        ?: -1L
                    else ctx.contentResolver.query(u,
                        arrayOf(android.provider.OpenableColumns.SIZE),
                        null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0)
                        else -1L
                    } ?: -1L
                }.getOrDefault(-1L)
            }
        }
        fun startExport(localFallback: Boolean) {
            if (project.clips.isEmpty()) {
                onMessage("Timeline vuota")
                return
            }
            requestNotifPermissionIfNeeded()
            val projectSnap = project
            val (wSnap, hSnap) = editorExportSize(project.aspect,
                state.quality)
            val fpsSnap = state.fps
            val onServer = processing == "Server casa" && !localFallback
            if (localFallback) AppState.addLog(
                "Server casa non raggiungibile: export Editor sul " +
                    "telefono scelto dall'utente (fallback dichiarato)")
            BackgroundWork.run(ctx, BgKind.EDITOR_EXPORT,
                if (onServer) "Export editor sul Server casa"
                else "Export editor ${wSnap}x$hSnap") { handle ->
                state.cancelRequested = false
                state.busyKind = "export"
                state.busy = if (onServer)
                    "Export sul Server casa in corso…"
                    else "Export editor in corso…"
                state.progress = 0f
                state.result = null
                try {
                    val (file, savedLabel) = withContext(Dispatchers.IO) {
                        if (onServer) {
                            val clip = projectSnap.clips.single()
                            val info = runCatching {
                                probe(ctx, Uri.parse(clip.uri))
                            }.getOrNull()
                            val params = mapEditorParams(
                                boxW = wSnap, boxH = hSnap,
                                srcW = info?.displayW ?: 0,
                                srcH = info?.displayH ?: 0,
                                fps = fpsSnap,
                                videoKbps = defaultEditorKbps(
                                    wSnap, hSnap, fpsSnap),
                                audioKbps = 192,
                                trimStartMs = clip.trimStartMs,
                                trimEndMs = clip.trimEndMs,
                                sourceDurationMs = clip.sourceDurationMs)
                            val run = runOnServer(ctx,
                                Uri.parse(clip.uri), clip.name, params,
                                cancelled = { state.cancelRequested ||
                                    handle.cancelled }) { p, phase ->
                                state.progress = p
                                handle.progress(p, phase)
                            }
                            handle.progress(0.99f,
                                "Salvataggio in Download…")
                            val saved = saveToDownloads(ctx, run.file,
                                run.resultName, "video/mp4")
                            run.file to
                                "$saved · Server casa, motore " +
                                run.engineLabel
                        } else {
                            val rendered = exportEditor(ctx, projectSnap,
                                EditorExportOptions(wSnap, hSnap, fpsSnap,
                                    defaultEditorKbps(wSnap, hSnap,
                                        fpsSnap)),
                                { p ->
                                    state.progress = p
                                    handle.progress(p,
                                        "Rendering timeline…")
                                },
                                { state.cancelRequested ||
                                    handle.cancelled })
                            handle.progress(0.99f,
                                "Salvataggio in Download…")
                            val saved = saveToDownloads(ctx, rendered,
                                "VideoLibera-editor-" +
                                    "${System.currentTimeMillis()}.mp4",
                                "video/mp4")
                            rendered to saved
                        }
                    }
                    state.result = savedLabel
                    onMessage("Video esportato: $savedLabel")
                    BgResult("Salvato in $savedLabel", file, "video/mp4")
                } catch (e: Exception) {
                    if (state.cancelRequested || handle.cancelled) {
                        onMessage("Export annullato")
                        throw InterruptedException("Annullato")
                    }
                    onMessage("Export non riuscito: ${e.message}")
                    AppState.addLog("Export editor fallito: " +
                        "${e.javaClass.simpleName}: ${e.message}")
                    throw e
                } finally {
                    state.busy = null; state.busyKind = null
                    state.progress = -1f
                }
            }
        }
        fun requestExport() {
            if (project.clips.isEmpty()) {
                onMessage("Timeline vuota")
                return
            }
            if (processing != "Server casa") {
                startExport(localFallback = false); return
            }
            if (serverBlock != null) {
                onMessage(serverBlock)
                return
            }
            if (!ServerPrefs.configured(ctx)) {
                onMessage("Server casa non configurato: ingranaggio " +
                    "in alto → card Server casa (URL/token dal TXT " +
                    "sul Desktop o QR)")
                return
            }
            checkingServer = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        VideoServerClient(ServerPrefs.url(ctx),
                            ServerPrefs.token(ctx)).testConnection(4_000)
                    }
                }
                checkingServer = false
                result.onSuccess { (health, _) ->
                    AppState.addLog("Server casa pronto: " +
                        health.summary())
                    showServerConsent = true
                }.onFailure {
                    AppState.addLog("Server casa non pronto: " +
                        it.message)
                    serverDownMsg = it.message
                        ?: "Server non raggiungibile"
                }
            }
        }
        EditorCard {
            Text("Formato ed export", fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                EditorAspect.entries.forEach { a ->
                    FilterChip(selected = project.aspect == a,
                        onClick = { commit(project.copy(aspect = a)) },
                        colors = contrastChipColors(),
                        border = contrastChipBorder(project.aspect == a),
                        label = { Text(a.label, maxLines = 1) })
                }
                listOf("720p", "1080p", "1440p", "2160p").forEach { q ->
                    FilterChip(selected = state.quality == q,
                        onClick = { state.quality = q },
                        colors = contrastChipColors(),
                        border = contrastChipBorder(state.quality == q),
                        label = { Text(q, maxLines = 1) })
                }
                listOf(24, 30, 60).forEach { f ->
                    FilterChip(selected = state.fps == f,
                        onClick = { state.fps = f },
                        colors = contrastChipColors(),
                        border = contrastChipBorder(state.fps == f),
                        label = { Text("$f fps", maxLines = 1) })
                }
            }
            val (w, h) = editorExportSize(project.aspect, state.quality)
            Text("Export MP4 H.264/AAC ${w}×${h} a ${state.fps} fps. " +
                "Su video lunghi può richiedere tempo: puoi uscire " +
                "dall'app, continua in background con notifica di " +
                "progresso e Annulla.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Elaborazione", fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Telefono", "Server casa").forEach { choice ->
                    FilterChip(selected = processing == choice,
                        onClick = { processing = choice },
                        colors = contrastChipColors(),
                        border = contrastChipBorder(processing == choice),
                        label = { Text(choice, maxLines = 1) })
                }
            }
            if (processing == "Server casa") {
                if (serverBlock != null) Text("⚠ $serverBlock",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                else Text("Clip singola inviata al notebook con il " +
                    "suo taglio, fps e bitrate qui sopra; rapporto " +
                    "sorgente preservato dentro il box ${w}×${h} " +
                    "(niente letterbox disegnato, niente upscale). " +
                    "Motore NVENC/CPU dichiarato durante il lavoro, " +
                    "risultato in Download/VideoLibera, consenso " +
                    "esplicito prima dell'invio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!ServerPrefs.configured(ctx)) Text(
                    "Server casa non ancora configurato: ingranaggio " +
                        "in alto → card Server casa.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            if (state.busy != null && state.busyKind != "analysis") {
                Text(state.busy!!)
                if (state.progress >= 0)
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    state.cancelRequested = true
                    BackgroundWork.cancelKind(
                        if (state.busyKind == "download")
                            BgKind.MODEL_DOWNLOAD
                        else BgKind.EDITOR_EXPORT)
                }) {
                    Text("Annulla lavoro", maxLines = 1)
                }
            }
            Button(onClick = { requestExport() },
                enabled = state.busy == null && !checkingServer) {
                Text(if (checkingServer) "Provo il server…"
                    else if (processing == "Server casa")
                        "Esporta sul Server casa"
                    else "Esporta MP4", maxLines = 1)
            }
            state.result?.let { Text("Salvato in $it") }
            if (project.clips.isNotEmpty()) TextButton(onClick = {
                commit(EditorProject())
                state.proposal = null
                onMessage("Nuovo progetto: il precedente è annullabile")
            }) { Text("Nuovo progetto") }
        }
        if (showServerConsent) {
            val clip = singleClip
            val url = ServerPrefs.url(ctx)
            AlertDialog(
                onDismissRequest = { showServerConsent = false },
                title = { Text("Inviare la clip al Server casa?") },
                text = {
                    Column(verticalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                        Text("Destinazione: ${serverHostLabel(url)} " +
                            "(${routeLabel(classifyServerUrl(url))})")
                        Text("• ${clip?.name ?: "clip"} — " +
                            if (clipSizeBytes > 0)
                                fmtSize(clipSizeBytes)
                            else "dimensione non nota")
                        Text("Viene inviata la clip sorgente intera " +
                            "con il suo taglio; l'elaborazione avviene " +
                            "sul notebook (motore NVENC/CPU dichiarato " +
                            "durante il lavoro) e il risultato torna " +
                            "in Download/VideoLibera. Puoi annullare " +
                            "dalla notifica.")
                        ConnectionSafetyText(url)
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        showServerConsent = false
                        startExport(localFallback = false)
                    }) { Text("Invia al server") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showServerConsent = false }) {
                        Text("Annulla") }
                })
        }
        serverDownMsg?.let { msg ->
            AlertDialog(
                onDismissRequest = { serverDownMsg = null },
                title = { Text("Server casa non raggiungibile") },
                text = { Text(msg + "\n\nVuoi esportare sul " +
                    "telefono invece? Nessun file è stato inviato.") },
                confirmButton = {
                    Button(onClick = {
                        serverDownMsg = null
                        startExport(localFallback = true)
                    }) { Text("Esporta sul telefono") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            serverDownMsg = null
                            requestExport()
                        }) { Text("Riprova server") }
                        TextButton(onClick = {
                            serverDownMsg = null }) {
                            Text("Annulla") }
                    }
                })
        }
    }

    if (!loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Carico il progetto editor…")
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        Column(Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1.15f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Preview()
                        Timeline()
                    }
                    Column(Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Schema B dichiarato (UI ibrida v2.7.0):
                        // anteprima e timeline (contenuto dominante,
                        // colonna sinistra) sempre visibili; blocchi
                        // secondari collassabili chiusi di default.
                        CollapsibleSection(
                            videoEditorCollapsibleTitles()[0]) {
                            ClipControls() }
                        CollapsibleSection(
                            videoEditorCollapsibleTitles()[1]) {
                            AutoMontage() }
                        CollapsibleSection(
                            videoEditorCollapsibleTitles()[2]) {
                            ExportCard() }
                    }
                }
            } else {
                // Schema B dichiarato (UI ibrida v2.7.0): anteprima
                // e timeline sempre visibili in testa (contenuto
                // dominante); controlli clip, montaggio automatico
                // ed export sotto, collassabili chiusi di default
                // con titolo visibile e "Mostra". Nessuna funzione
                // rimossa; stato progetto/lavori in EditorSession,
                // collassare non ferma niente.
                Preview()
                Timeline()
                CollapsibleSection(videoEditorCollapsibleTitles()[0]) {
                    ClipControls() }
                CollapsibleSection(videoEditorCollapsibleTitles()[1]) {
                    AutoMontage() }
                CollapsibleSection(videoEditorCollapsibleTitles()[2]) {
                    ExportCard() }
            }
            Spacer(Modifier.height(112.dp))
        }
    }
}
