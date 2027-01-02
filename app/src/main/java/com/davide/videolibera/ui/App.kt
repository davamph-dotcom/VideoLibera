package com.davide.videolibera.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Smartphone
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.IncomingShare
import com.davide.videolibera.SuiteContract
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.BgKind
import com.davide.videolibera.media.BgResult
import com.davide.videolibera.media.IntroAnalysis
import com.davide.videolibera.media.IntroKind
import com.davide.videolibera.media.KaraokeStyle
import com.davide.videolibera.media.analyzeIntro
import com.davide.videolibera.media.LrcLib
import com.davide.videolibera.media.LrcResult
import com.davide.videolibera.media.LyricLine
import com.davide.videolibera.media.InterpolateQuality
import com.davide.videolibera.media.MediaInfo
import com.davide.videolibera.media.PcmAudio
import com.davide.videolibera.media.VideoOptions
import com.davide.videolibera.media.decoderCapability
import com.davide.videolibera.media.encoderCapability
import com.davide.videolibera.media.recommendedKaraokeKbps
import com.davide.videolibera.media.recommendedVideoKbps
import com.davide.videolibera.media.copySharedToCache
import com.davide.videolibera.media.currentLineIndex
import com.davide.videolibera.media.convertAudio
import com.davide.videolibera.media.decodeAudio
import com.davide.videolibera.media.displayName
import com.davide.videolibera.media.drawKaraokeFrame
import com.davide.videolibera.media.encodeAudioFile
import com.davide.videolibera.media.engineStatus
import com.davide.videolibera.media.exportKaraoke
import com.davide.videolibera.media.fmtDur
import com.davide.videolibera.media.fmtSize
import com.davide.videolibera.media.mixPcm
import com.davide.videolibera.media.pitchShiftPcm
import com.davide.videolibera.media.parseLrc
import com.davide.videolibera.media.peaks
import com.davide.videolibera.media.plainToLines
import com.davide.videolibera.media.probe
import com.davide.videolibera.media.saveToDownloads
import com.davide.videolibera.media.toLrc
import com.davide.videolibera.media.transcodeVideo
import com.davide.videolibera.media.trimPcm
import com.davide.videolibera.media.writeFlac
import com.davide.videolibera.media.writeMp3
import com.davide.videolibera.media.writeWav
import com.davide.videolibera.ui.theme.AppPalette
import com.davide.videolibera.ui.theme.BackgroundStyle
import com.davide.videolibera.ui.theme.ThemeMode
import com.davide.videolibera.ui.theme.VideoLiberaTheme
import com.davide.videolibera.ui.theme.isDarkTheme
import com.davide.videolibera.server.ServerPrefs
import com.davide.videolibera.server.VideoServerClient
import com.davide.videolibera.server.classifyServerUrl
import com.davide.videolibera.server.mapConvertParams
import com.davide.videolibera.server.mimeForContainer
import com.davide.videolibera.server.routeLabel
import com.davide.videolibera.server.runOnServer
import com.davide.videolibera.server.serverBlockReason
import com.davide.videolibera.server.serverHostLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("videolibera", Context.MODE_PRIVATE)
    var background: BackgroundStyle
        get() = runCatching { BackgroundStyle.valueOf(
            sp.getString("bg", BackgroundStyle.CERCHI.name)!!) }
            .getOrDefault(BackgroundStyle.CERCHI)
        set(v) = sp.edit().putString("bg", v.name).apply()
    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(
            sp.getString("theme", ThemeMode.SISTEMA.name)!!) }
            .getOrDefault(ThemeMode.SISTEMA)
        set(v) = sp.edit().putString("theme", v.name).apply()
    var palette: AppPalette
        get() = runCatching { AppPalette.valueOf(
            sp.getString("palette", AppPalette.DYNAMIC.name)!!) }
            .getOrDefault(AppPalette.DYNAMIC)
        set(v) = sp.edit().putString("palette", v.name).apply()
    var animated: Boolean
        get() = sp.getBoolean("animated", true)
        set(v) = sp.edit().putBoolean("animated", v).apply()
    var glass: Float
        get() = sp.getFloat("glass", 0.85f)
        set(v) = sp.edit().putFloat("glass", v).apply()
    var quickPanelHintSeen: Boolean
        get() = sp.getBoolean(QuickPanelLogic.HINT_KEY, false)
        set(v) = sp.edit().putBoolean(QuickPanelLogic.HINT_KEY, v).apply()
}

/**
 * Sezioni v2.6.0 (piano UI suite, una app alla volta): menu
 * "Cosa vuoi fare?" con una sezione alla volta. Converti è la prima
 * schermata (azione principale), poi Editor, Karaoke e Scarica;
 * Storie (sezione esistente) resta conservata in coda. Nessuna
 * funzione rimossa nel riordino: stato e campi vivono in UiSession /
 * EditorSession, cambiando sezione non si perde niente e i lavori
 * in corso non si fermano.
 */
enum class Tab(val label: String) {
    CONVERTI("Converti"), EDITOR("Editor"), KARAOKE("Karaoke"),
    SCARICA("Scarica"), STORIE("Storie")
}

/** Sezione principale: prima schermata e destinazione di Indietro. */
internal fun videoPrimaryTab(): Tab = Tab.CONVERTI

/** Descrizione breve della sezione aperta, sotto "Cosa vuoi fare?". */
internal fun videoSectionHint(tab: Tab): String = when (tab) {
    Tab.CONVERTI -> "Converti: file audio/video, preset TV Box e " +
        "YouTube, Fluidifica 30→60 fps, Telefono o Server casa."
    Tab.EDITOR -> "Editor: timeline, anteprima, montaggio con " +
        "analisi locale e export; progetto salvato in automatico."
    Tab.KARAOKE -> "Karaoke: video con testo sincronizzato dalla " +
        "base, oppure creato da canzone completa con l'IA sul " +
        "Server casa."
    Tab.SCARICA -> "Scarica: link YouTube, formati reali con " +
        "HDR/SDR dichiarati, nessun aggiramento di DRM o login."
    Tab.STORIE -> "Storie: divide un video lungo in parti numerate " +
        "per Instagram o WhatsApp."
}

/**
 * UI ibrida v2.7.0 (approvata Davide, quarta app dopo CasaLibera
 * 2.1.5, SuiteLibera 1.0.7 e VoceLibera 2.8.0). Schema A compatto:
 * header ridotto, stato in una sola riga scorribile, chip di sezione
 * piccoli in una riga scorribile, contenuto (video/editor) subito
 * sotto a piena altezza. Etichette sempre intere, mai spezzate o
 * troncate: se a carattere grande non ci stanno, la riga scorre.
 */
@Composable
internal fun ChipScrollRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** Etichetta chip compatta Schema A: intera, una riga, 12sp nominali. */
@Composable
internal fun CompactChipLabel(text: String) {
    val fontScale = LocalDensity.current.fontScale
    val nominalSp = 12f / fontScale.coerceIn(1f, 1.3f)
    Text(text, maxLines = 1, softWrap = false,
        fontSize = nominalSp.sp, lineHeight = (nominalSp * 1.25f).sp)
}

/**
 * Schema B collassabile, dichiarato solo dove il contenuto domina:
 * nell'Editor anteprima e timeline restano sempre visibili in testa,
 * i blocchi secondari sotto (controlli clip, montaggio automatico,
 * export) sono collassabili chiusi di default, con titolo visibile e
 * tutto raggiungibile con "Mostra". Mai su azioni principali,
 * anteprima o timeline.
 */
internal fun videoEditorCollapsibleTitles(): List<String> = listOf(
    "Controlli clip", "Montaggio automatico", "Export")

@Composable
internal fun CollapsibleSection(
    title: String,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable(title) {
        mutableStateOf(initiallyExpanded) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Nascondi" else "Mostra",
                    maxLines = 1, softWrap = false)
            }
        }
        if (expanded) content()
    }
}

class ConvertJob(val info: MediaInfo) {
    var format by mutableStateOf(if (info.hasVideo) "MP4" else "MP3")
    var resolution by mutableStateOf("Originale")
    var fps by mutableStateOf(0) // 0 = originale
    var videoKbps by mutableStateOf(6000)
    var audioKbps by mutableStateOf(192)
    var sampleRate by mutableStateOf(0) // 0 = originale
    var channels by mutableStateOf(0) // 0 = originale
    var rotation by mutableStateOf(0)
    var fillCrop by mutableStateOf(false)
    var trimStartSec by mutableStateOf("")
    var trimEndSec by mutableStateOf("")
    var progress by mutableStateOf(-1f) // -1 in attesa
    var result by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var outFile by mutableStateOf<File?>(null)
    var ytPreset by mutableStateOf(false)
    var tvPreset by mutableStateOf(false)
    var interpolate by mutableStateOf(false)
    var interpolateQuality by mutableStateOf(InterpolateQuality.QUALITY)
    /** Elaborazione: "Telefono" (locale) o "Server casa" (notebook). */
    var processing by mutableStateOf("Telefono")
    /** Motore dichiarato dal server (NVENC/CPU) dopo un job remoto. */
    var serverEngine by mutableStateOf<String?>(null)
}

/**
 * Stato di processo: coda convertitore, karaoke e download vivono
 * qui, non nella composizione. Uscire dall'app (o distruggerne la
 * UI) non perde coda/risultati e i lavori in background si
 * riagganciano allo stesso stato al rientro.
 */
object UiSession {
    val convertJobs = mutableStateListOf<ConvertJob>()
    val stories = StoriesState()
    val karaoke = KaraokeState()
    val download = DownloadState()
    var convertRunning by mutableStateOf(false)
    @Volatile var convertCancel = false
}

/** Richiesta permesso notifiche (Android 13+) all'avvio di un lavoro
 *  background: senza, il lavoro gira lo stesso ma progresso/esito
 *  in notifica possono restare nascosti dal sistema. */
@Composable
internal fun rememberNotifPermissionRequester(
    onMessage: (String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { granted ->
        AppState.addLog("Permesso notifiche lavori background: " +
            if (granted) "concesso" else
            "negato (progresso/esito in notifica nascosti, " +
                "il lavoro continua comunque)")
        if (!granted) onMessage("Notifiche negate: il lavoro " +
            "continua in background ma senza notifica di progresso")
    }
    return {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            runCatching {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoLiberaApp(incoming: IncomingShare?) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var background by remember { mutableStateOf(prefs.background) }
    var themeMode by remember { mutableStateOf(prefs.themeMode) }
    var palette by remember { mutableStateOf(prefs.palette) }
    var animated by remember { mutableStateOf(prefs.animated) }
    var glass by remember { mutableStateOf(prefs.glass) }
    var motionEnabled by remember {
        mutableStateOf(SuiteMotionPrefs.isEnabled(ctx)) }
    var motionStyle by remember {
        mutableStateOf(SuiteMotionPrefs.style(ctx)) }
    var showAppearance by remember { mutableStateOf(false) }
    var showQuickPanel by remember { mutableStateOf(false) }
    var quickHintSeen by remember {
        mutableStateOf(prefs.quickPanelHintSeen) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    fun dismissQuickHint() {
        quickHintSeen = true
        prefs.quickPanelHintSeen = true
    }
    var tab by remember { mutableStateOf(videoPrimaryTab()) }
    var confirmExit by remember { mutableStateOf(false) }
    val bgJobs by BackgroundWork.jobs.collectAsState()
    val jobRunning = bgJobs.isNotEmpty()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun message(m: String) { scope.launch { snackbar.showSnackbar(m) } }

    // Stato di processo (sopravvive a UI/Activity): ponti in
    // ingresso e lavori background si riagganciano qui.
    val jobs = UiSession.convertJobs
    val karaoke = UiSession.karaoke
    val download = UiSession.download
    var incomingError by remember { mutableStateOf<String?>(null) }
    var editorIncoming by remember { mutableStateOf<IncomingShare?>(null) }

    LaunchedEffect(incoming?.stamp) {
        val inc = incoming ?: return@LaunchedEffect
        incomingError = null
        if (inc.openTab != null) {
            tab = when (inc.openTab) {
                "convert" -> Tab.CONVERTI
                "stories" -> Tab.STORIE
                "editor" -> Tab.EDITOR
                "karaoke" -> Tab.KARAOKE
                else -> Tab.SCARICA
            }
            return@LaunchedEffect
        }
        AppState.addLog("Ingresso da ${inc.origin ?: "altra app"}: " +
            "${inc.uris.size} file, mode=${inc.mode ?: "-"}")
        if (inc.mode == "download" || inc.youtubeLink != null) {
            tab = Tab.SCARICA
            return@LaunchedEffect
        }
        if (inc.uris.isEmpty()) {
            incomingError = "Condivisione ricevuta senza file leggibile. " +
                "Riprova da WhatsApp con Condividi, oppure apri il file " +
                "dalla scheda Converti/Storie/Editor. Dettagli nel log."
            message(incomingError!!)
            return@LaunchedEffect
        }
        when (inc.mode) {
            "stories" -> {
                tab = Tab.STORIE
                BackgroundWork.run(ctx, BgKind.IMPORT,
                    "Importazione video per Storie/Stato",
                    tab = "stories") { handle ->
                handle.progress(-1f, "Importo il video…")
                if (inc.uris.size > 1)
                    AppState.addLog("Storie/Stato: condivisi " +
                        "${inc.uris.size} file, divido il primo " +
                        "(uno alla volta)")
                val imported = withContext(Dispatchers.IO) {
                    runCatching {
                        val local = copySharedToCache(ctx,
                            inc.uris.first(), "storie")
                        val probed = probe(ctx, local.uri)
                        require(probed.hasVideo) {
                            "Serve un video: ${local.originalName} " +
                                "non ha una traccia video" }
                        probed
                    }
                }
                imported.onSuccess { probed ->
                    UiSession.stories.loadInfo(probed)
                    message("Video pronto in Storie: ${probed.name}")
                }.onFailure {
                    AppState.addLog("Import Storie condiviso " +
                        "fallito: ${it.javaClass.simpleName}: " +
                        it.message)
                    UiSession.stories.error =
                        "Video non importato: ${it.message}"
                    incomingError = UiSession.stories.error
                    message(incomingError!!)
                }
                if (imported.isFailure) throw IllegalStateException(
                    UiSession.stories.error
                        ?: "Video non importato")
                BgResult("Video pronto nella scheda Storie: " +
                    (UiSession.stories.info?.name ?: ""))
                }
            }
            "editor" -> { tab = Tab.EDITOR; editorIncoming = inc }
            "karaoke" -> {
                tab = Tab.KARAOKE
                BackgroundWork.run(ctx, BgKind.IMPORT,
                    "Importazione karaoke condivisa",
                    tab = "karaoke") { handle ->
                handle.progress(-1f, "Importo base e guida…")
                val importResult = withContext(Dispatchers.IO) {
                    karaoke.importing = true
                    try {
                        val base = copySharedToCache(ctx, inc.uris.first(), "karaoke")
                        karaoke.loadBase(ctx, base.uri, inc.title, inc.artist)
                        message("File karaoke importato: ${base.originalName}")
                    } catch (e: Exception) {
                        AppState.addLog("Import karaoke condiviso fallito: " +
                            "${e.javaClass.simpleName}: ${e.message}")
                        karaoke.importError = "File non importato: ${e.message}"
                        incomingError = karaoke.importError
                        message(incomingError!!)
                    }
                    inc.guideUri?.let { g ->
                        try {
                            val guide = copySharedToCache(ctx, g, "karaoke-guida")
                            karaoke.loadGuide(ctx, guide.uri)
                        } catch (e: Exception) {
                            AppState.addLog("Import voce guida condivisa fallito: " +
                                "${e.javaClass.simpleName}: ${e.message}")
                            message("Voce guida non importata, base pronta: ${e.message}")
                        }
                    }
                    karaoke.importing = false
                    karaoke.importError
                }
                if (importResult != null)
                    throw IllegalStateException(importResult)
                BgResult("Base karaoke pronta: " +
                    (karaoke.baseInfo?.name ?: ""))
                }
            }
            else -> {
                tab = Tab.CONVERTI
                BackgroundWork.run(ctx, BgKind.IMPORT,
                    "Importazione file nel Convertitore",
                    tab = "convert") { handle ->
                var added = 0
                val failures = mutableListOf<String>()
                withContext(Dispatchers.IO) {
                    for ((index, uri) in inc.uris.withIndex()) {
                        handle.progress(
                            index.toFloat() / inc.uris.size,
                            "Importo file ${index + 1}/" +
                                "${inc.uris.size}…")
                        runCatching {
                            val local = copySharedToCache(ctx, uri, "converti")
                            val info = probe(ctx, local.uri)
                            require(info.hasVideo || info.hasAudio) {
                                "Nessuna traccia audio/video riconosciuta" }
                            info
                        }.onSuccess { info ->
                            withContext(Dispatchers.Main) {
                                jobs.add(0, ConvertJob(info)); added++
                            }
                        }.onFailure {
                            AppState.addLog("Import condiviso Converti fallito: " +
                                "${it.javaClass.simpleName}: ${it.message}")
                            failures += it.message ?: it.javaClass.simpleName
                        }
                    }
                }
                if (added > 0) message("$added file importati nel Convertitore")
                if (failures.isNotEmpty()) {
                    incomingError = "Import non riuscito: ${failures.first()}. " +
                        "Dettagli nel log tecnico."
                    message(incomingError!!)
                }
                if (added == 0) throw IllegalStateException(
                    failures.firstOrNull()
                        ?: "Nessun file importato")
                BgResult("$added file pronti nel Convertitore" +
                    if (failures.isNotEmpty())
                        " (${failures.size} non importati)" else "")
                }
            }
        }
    }

    BackHandler {
        when {
            // Indietro chiude solo il pannello rapido, sezione intatta.
            showQuickPanel -> showQuickPanel = false
            showAppearance -> showAppearance = false
            tab != videoPrimaryTab() -> tab = videoPrimaryTab()
            else -> confirmExit = true
        }
    }

    VideoLiberaTheme(background, themeMode, palette, glass) {
      CompositionLocalProvider(
        LocalSuiteMotionEnabled provides
            (motionEnabled && rememberSystemAnimationsEnabled()),
        LocalSuiteMotionStyle provides motionStyle,
      ) {
        SuiteMotionWarmUp()
        Box(Modifier.fillMaxSize()) {
            AppBackground(background, isDarkTheme(themeMode),
                animated && !jobRunning)
            if (showAppearance) {
                AppearanceScreen(
                    background, { background = it; prefs.background = it },
                    themeMode, { themeMode = it; prefs.themeMode = it },
                    palette, { palette = it; prefs.palette = it },
                    animated, { animated = it; prefs.animated = it },
                    glass, { glass = it; prefs.glass = it },
                    motionEnabled = motionEnabled,
                    onMotionEnabled = {
                        motionEnabled = it
                        SuiteMotionPrefs.setEnabled(ctx, it)
                    },
                    motionStyle = motionStyle,
                    onMotionStyle = {
                        motionStyle = it
                        SuiteMotionPrefs.setStyle(ctx, it)
                    },
                    onBack = { showAppearance = false },
                    onMessage = ::message,
                )
            } else {
                val insets = WindowInsets.systemBars.union(
                    WindowInsets.displayCutout).asPaddingValues()
                Column(Modifier.fillMaxSize().padding(
                    top = insets.calculateTopPadding(),
                    bottom = insets.calculateBottomPadding())) {
                    // UI ibrida v2.7.0, Schema A compatto (approvato
                    // Davide): header ridotto, stato in UNA riga
                    // scorribile, chip di sezione piccoli in riga
                    // orizzontale scorribile, contenuto video/editor
                    // subito sotto a piena altezza. Insets: top da
                    // status bar/cutout, bottom navbar nel padding
                    // esterno + fine scroll 112dp delle sezioni
                    // (ultimo elemento sopra navbar e ingranaggio).
                    Column(Modifier.fillMaxWidth().padding(
                        start = 12.dp, end = 12.dp, top = 6.dp,
                        bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme
                                        .primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.Movie,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme
                                        .onPrimaryContainer,
                                    modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                HaloText("VideoLibera",
                                    style = MaterialTheme.typography
                                        .titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1, softWrap = false)
                                HaloText(
                                    "Converti, monta, karaoke e scarica",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1, softWrap = false,
                                    modifier = Modifier.fillMaxWidth()
                                        .horizontalScroll(
                                            rememberScrollState()))
                            }
                        }
                        // Stato in una sola riga scorribile (Schema A),
                        // qualunque sezione sia aperta: coda Converti,
                        // Editor, Karaoke, Scarica, Storie e Server
                        // casa. Legge lo stato di processo
                        // (UiSession/EditorSession), resta vero anche
                        // cambiando sezione; testo intero, mai
                        // troncato: la riga scorre.
                        val serverConfigured = remember(showAppearance) {
                            ServerPrefs.configured(ctx)
                        }
                        Text(
                            buildString {
                                append(when {
                                    UiSession.convertRunning ->
                                        "Converti: conversione in corso"
                                    jobs.isEmpty() ->
                                        "Converti: nessun file in coda"
                                    else -> "Converti: ${jobs.size} " +
                                        "file in coda"
                                })
                                append(" · " + editorHeaderStatus())
                                append(" · Karaoke: " + when {
                                    karaoke.aiRunning ->
                                        "creazione IA in corso" +
                                            (karaoke.aiPhase?.let {
                                                " · $it" } ?: "")
                                    karaoke.exporting ->
                                        "export video in corso"
                                    karaoke.baseInfo != null ->
                                        "base pronta" +
                                            if (karaoke.lines.isNotEmpty())
                                                " · ${karaoke.lines.size} frasi"
                                            else " · testo da scegliere"
                                    else -> "nessuna base scelta"
                                })
                                append(" · Scarica: " + when {
                                    download.downloading ->
                                        "download in corso" +
                                            if (download.progress > 0f)
                                                " · ${(download.progress * 100).roundToInt()}%"
                                            else ""
                                    download.analyzing ->
                                        "analisi del link in corso"
                                    download.video != null ->
                                        "video analizzato, formati pronti"
                                    download.resultFile != null ->
                                        "ultimo download pronto"
                                    else -> "nessun link analizzato"
                                })
                                append(" · Storie: " + when {
                                    UiSession.stories.running ->
                                        "divisione in corso"
                                    UiSession.stories.results.isNotEmpty() ->
                                        "${UiSession.stories.results.size} parti pronte"
                                    UiSession.stories.info != null ->
                                        "video pronto da dividere"
                                    else -> "nessun video scelto"
                                })
                                append(" · Server casa: " +
                                    if (serverConfigured)
                                        "configurato, consenso a ogni invio"
                                    else "non configurato (ingranaggio)")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.fillMaxWidth()
                                .horizontalScroll(rememberScrollState()))
                        // Chip di sezione piccoli, una riga scorribile
                        // (Schema A): niente card "Cosa vuoi fare?" a
                        // tutta altezza, etichette intere.
                        ChipScrollRow {
                            Tab.entries.forEach { t ->
                                FilterChip(
                                    selected = tab == t,
                                    onClick = {
                                        if (tab != t) {
                                            tab = t
                                            AppState.addLog(
                                                "Sezione: ${t.label}")
                                        }
                                    },
                                    colors = contrastChipColors(),
                                    border = contrastChipBorder(tab == t),
                                    leadingIcon = {
                                        Icon(
                                            when (t) {
                                                Tab.CONVERTI ->
                                                    Icons.Filled.Movie
                                                Tab.EDITOR ->
                                                    Icons.Filled.ContentCut
                                                Tab.KARAOKE ->
                                                    Icons.Filled.LibraryMusic
                                                Tab.SCARICA ->
                                                    Icons.Filled.Download
                                                Tab.STORIE ->
                                                    Icons.Filled.Smartphone
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp))
                                    },
                                    label = { CompactChipLabel(t.label) })
                            }
                        }
                        Text(videoSectionHint(tab),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.fillMaxWidth()
                                .horizontalScroll(rememberScrollState()))
                    }
                    CrashBanner(onMessage = ::message)
                    // Lavori background in corso: visibili da ogni
                    // scheda, tap = vai alla scheda del lavoro.
                    bgJobs.forEach { bg ->
                        Row(Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .background(
                                MaterialTheme.colorScheme.secondaryContainer,
                                RoundedCornerShape(14.dp))
                            .clickable {
                                tab = when (bg.tab) {
                                    "convert" -> Tab.CONVERTI
                                    "stories" -> Tab.STORIE
                                    "editor" -> Tab.EDITOR
                                    "karaoke" -> Tab.KARAOKE
                                    else -> Tab.SCARICA
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                (if (bg.cancelling) "Annullo: "
                                 else "In background: ") + bg.title +
                                (if (bg.progress >= 0f)
                                    " · ${(bg.progress * 100).roundToInt()}%"
                                 else "") +
                                (if (bg.etaMs > 0)
                                    " · mancano circa " +
                                        BackgroundWork.fmtEta(bg.etaMs)
                                 else ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSecondaryContainer,
                                maxLines = 2)
                        }
                    }
                    incomingError?.let { err ->
                        MainSuiteCard {
                            Text("Condivisione non importata",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error)
                            Text(err, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { incomingError = null }) {
                                Text("Chiudi avviso", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    SuiteScreenTransition(tab.ordinal,
                        Modifier.weight(1f)) {

                        when (tab) {
                            Tab.SCARICA -> DownloadScreen(download,
                                incomingLink = incoming?.youtubeLink,
                                incomingAutoAnalyze =
                                    incoming?.youtubeAutoAnalyze == true,
                                incomingStamp = incoming?.stamp ?: 0L,
                                onMessage = ::message,
                                onConvert = { file, tvPreset ->
                                    scope.launch {
                                        val info = withContext(Dispatchers.IO) {
                                            runCatching {
                                                probe(ctx, Uri.fromFile(file))
                                            }.onFailure {
                                                AppState.addLog(
                                                    "Probe file scaricato " +
                                                    "fallito: ${it.message}")
                                            }.getOrNull()
                                        }
                                        if (info != null) {
                                            val job = ConvertJob(info)
                                            if (tvPreset) {
                                                job.format = "MP4"
                                                job.resolution = "1080p"
                                                job.fps = 30
                                                job.videoKbps = 8000
                                                job.audioKbps = 160
                                                job.tvPreset = true
                                            }
                                            jobs.add(0, job)
                                            tab = Tab.CONVERTI
                                            message(if (tvPreset)
                                                "Preset TV Box 1080p pronto nel Convertitore"
                                                else "File pronto nel Convertitore")
                                        } else message(
                                            "File scaricato non leggibile dal Convertitore")
                                    }
                                })
                            Tab.CONVERTI -> ConvertScreen(jobs,
                                onMessage = ::message,
                                onOpenServerConfig = {
                                    showAppearance = true })
                            Tab.STORIE -> StoriesScreen(
                                UiSession.stories,
                                onMessage = ::message)
                            Tab.EDITOR -> EditorScreen(
                                incoming = editorIncoming,
                                onMessage = ::message)
                            Tab.KARAOKE -> KaraokeScreen(karaoke,
                                onMessage = ::message)
                        }
                    }
                }
            }
            // Ingranaggio Aspetto flottante (v2.6.0): basso a destra,
            // sollevato sopra la navbar di sistema (insets + 24dp).
            // Il contenuto delle sezioni ha 112dp di fine scroll,
            // così l'ultimo elemento resta leggibile e toccabile
            // sopra di lui. Tocco = Aspetto, pressione lunga =
            // pannello rapido, come prima.
            if (!showAppearance) {
                val gearInsets = WindowInsets.systemBars.union(
                    WindowInsets.displayCutout).asPaddingValues()
                ContrastIconButton(Icons.Filled.Settings,
                    "Impostazioni aspetto",
                    onClick = { showAppearance = true },
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(
                            end = gearInsets.calculateEndPadding(
                                androidx.compose.ui.unit.LayoutDirection.Ltr) +
                                18.dp,
                            bottom = gearInsets.calculateBottomPadding() +
                                24.dp),
                    size = 64.dp, iconSize = 30.dp,
                    onLongClick = {
                        haptics.performHapticFeedback(
                            androidx.compose.ui.hapticfeedback
                                .HapticFeedbackType.LongPress)
                        dismissQuickHint()
                        showQuickPanel = true
                    },
                    longClickLabel = "Apri pannello rapido")
                // Suggerimento una tantum sopra l'ingranaggio:
                // chiudibile, ricordato, non ricompare.
                if (!showQuickPanel &&
                    QuickPanelLogic.shouldShowHint(quickHintSeen)) {
                    Row(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(
                                end = gearInsets.calculateEndPadding(
                                    androidx.compose.ui.unit
                                        .LayoutDirection.Ltr) + 18.dp,
                                bottom = gearInsets
                                    .calculateBottomPadding() + 96.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme
                                .surfaceContainerHigh.copy(alpha = 0.95f))
                            .padding(start = 12.dp, end = 4.dp,
                                top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Tieni premuto: pannello rapido",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, softWrap = false)
                        IconButton(
                            onClick = { dismissQuickHint() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Filled.Close,
                                contentDescription =
                                    "Chiudi suggerimento",
                                modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            // Pannello rapido sopra la sezione corrente: cambi
            // immediati, lavori in corso e sezione intatti.
            QuickPanelSheet(
                visible = showQuickPanel && !showAppearance,
                themeMode = themeMode,
                onThemeMode = { themeMode = it; prefs.themeMode = it },
                motionEnabled = motionEnabled,
                onMotionEnabled = {
                    motionEnabled = it
                    SuiteMotionPrefs.setEnabled(ctx, it)
                },
                motionStyle = motionStyle,
                onMotionStyle = {
                    motionStyle = it
                    SuiteMotionPrefs.setStyle(ctx, it)
                },
                background = background,
                onBackground = { background = it; prefs.background = it },
                onOpenAppearance = {
                    showQuickPanel = false
                    showAppearance = true
                },
                onDismiss = { showQuickPanel = false },
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)
                .padding(
                    start = 16.dp, end = 96.dp,
                    bottom = WindowInsets.systemBars.union(
                        WindowInsets.displayCutout).asPaddingValues()
                        .calculateBottomPadding() + 24.dp))
        }
        if (confirmExit) {
            AlertDialog(
                onDismissRequest = { confirmExit = false },
                title = { Text("Uscire da VideoLibera?") },
                text = { Text(if (jobRunning)
                    "Un lavoro è in corso: uscendo dall'app continua in background con notifica di progresso (fase, % e tempo rimanente) e pulsante Annulla. A fine lavoro una notifica ti riporta qui sul risultato."
                    else "Coda, karaoke e progetto editor restano in memoria finché il sistema non chiude il processo; il progetto editor è anche salvato su file.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmExit = false
                        (ctx as? android.app.Activity)?.finish()
                    }) { Text("Esci") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmExit = false }) {
                        Text("Resta") }
                })
        }
      }
    }
}

@Composable
internal fun MainSuiteCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().suiteExpand(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipRow(label: String, options: List<String>, selected: String,
                    disabled: Set<String> = emptySet(),
                    onSelect: (String) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { o ->
                FilterChip(selected = o == selected, onClick = { onSelect(o) },
                    enabled = o !in disabled,
                    colors = contrastChipColors(),
                    border = contrastChipBorder(o == selected),
                    label = { Text(o, maxLines = 1, softWrap = false) })
            }
        }
    }
}

// ---------------- Convertitore ----------------

@Composable
private fun ConvertScreen(jobs: MutableList<ConvertJob>,
                          onMessage: (String) -> Unit,
                          onOpenServerConfig: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // running/cancel di processo: la coda continua fuori app e la
    // schermata si riaggancia allo stesso stato al rientro.
    val running = UiSession.convertRunning
    val engines = remember { engineStatus() }
    val requestNotif = rememberNotifPermissionRequester(onMessage)

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch(Dispatchers.IO) {
            for (uri in uris) {
                runCatching {
                    ctx.contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { probe(ctx, uri) }
                    .onSuccess { info ->
                        withContext(Dispatchers.Main) { jobs.add(ConvertJob(info)) }
                    }
                    .onFailure {
                        AppState.addLog("Probe fallito: ${it.message}")
                        withContext(Dispatchers.Main) {
                            onMessage("File non leggibile: ${it.message}") }
                    }
            }
        }
    }

    // Server casa: consenso esplicito prima dell'upload e fallback
    // locale proposto (mai silenzioso) se il server è giù.
    var showServerConsent by remember { mutableStateOf(false) }
    var serverDownMsg by remember { mutableStateOf<String?>(null) }
    var checkingServer by remember { mutableStateOf(false) }

    fun startQueue(localFallback: Boolean) {
        requestNotif()
        UiSession.convertRunning = true
        UiSession.convertCancel = false
        val pending = jobs.filter { it.result == null }
        if (localFallback) AppState.addLog(
            "Server casa non raggiungibile: conversione sul telefono " +
                "scelta dall'utente (fallback dichiarato)")
        BackgroundWork.run(ctx, BgKind.CONVERT,
            "Conversione coda (${pending.size} file)") { handle ->
            var done = 0; var errors = 0
            var lastFile: File? = null
            var lastMime: String? = null
            var lastSaved: String? = null
            try {
                for ((index, job) in pending.withIndex()) {
                    if (handle.cancelled || UiSession.convertCancel)
                        throw InterruptedException("Annullato")
                    val onServer = job.processing == "Server casa" &&
                        !localFallback
                    handle.progress(index.toFloat() / pending.size,
                        (if (onServer) "Server casa: "
                         else "Converto ") +
                            "${index + 1}/${pending.size}: " + job.info.name)
                    runCatching {
                        withContext(Dispatchers.IO) {
                            convertJob(ctx, job,
                                cancelled = { handle.cancelled ||
                                    UiSession.convertCancel },
                                forceLocal = localFallback,
                                onProgress = { p, phase ->
                                    handle.progress(
                                        (index + p) / pending.size,
                                        phase ?: ((if (onServer)
                                            "Server casa: " else "Converto ") +
                                            "${index + 1}/${pending.size}: " +
                                            job.info.name))
                                })
                        }
                    }.onSuccess {
                        done++
                        lastFile = job.outFile
                        lastMime = mimeFor(job.format)
                        lastSaved = job.result
                    }.onFailure {
                        if (handle.cancelled || UiSession.convertCancel)
                            throw InterruptedException("Annullato")
                        errors++
                        job.error = (it.message ?: "Errore") +
                            if (onServer) " Puoi riprovare, oppure " +
                                "scegli Telefono per convertire in locale."
                            else ""
                        job.progress = -1f
                        AppState.addLog("Conversione fallita " +
                            "${job.info.name}: " + it.message)
                    }
                }
            } finally {
                UiSession.convertRunning = false
            }
            onMessage("Conversione completata")
            BgResult(
                "Convertiti $done/${pending.size}" +
                    (if (errors > 0)
                        ", $errors errori (dettagli in coda)" else "") +
                    (lastSaved?.let { " · ultimo: $it" } ?: ""),
                lastFile, lastMime)
        }
    }

    fun requestStart() {
        val pending = jobs.filter { it.result == null }
        if (pending.isEmpty()) {
            onMessage("Niente da convertire: coda già completata")
            return
        }
        val serverJobs = pending.filter { it.processing == "Server casa" }
        if (serverJobs.isEmpty()) { startQueue(localFallback = false); return }
        val blocked = serverJobs.firstNotNullOfOrNull { job ->
            serverBlockReason(job.format, job.interpolate)
                ?.let { job.info.name to it }
        }
        if (blocked != null) {
            onMessage("${blocked.first}: ${blocked.second}")
            return
        }
        if (!ServerPrefs.configured(ctx)) {
            onMessage("Server casa non configurato: imposta URL e " +
                "token nella card Server casa")
            onOpenServerConfig()
            return
        }
        // Preflight breve: se è giù proponiamo il telefono prima di
        // qualsiasi upload; se risponde chiediamo il consenso.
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
                AppState.addLog("Server casa pronto: " + health.summary())
                showServerConsent = true
            }.onFailure {
                AppState.addLog("Server casa non pronto: " + it.message)
                serverDownMsg = it.message ?: "Server non raggiungibile"
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, top = 4.dp, bottom = 112.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MainSuiteCard {
            Text("Convertitore audio/video",
                style = MaterialTheme.typography.titleMedium)
            Text(
                "Puoi convertire DA (decoder in ingresso, legge i file):\n" +
                "• " + (engines.vp8Dec?.describeYesNo()
                    ?: "VP8: NO — assente su questo telefono") + "\n" +
                "• " + (engines.vp9Dec?.describeYesNo()
                    ?: "VP9: NO — assente su questo telefono") + "\n" +
                "• " + (engines.opusDec?.describeYesNo()
                    ?: "Opus: NO — assente su questo telefono") + "\n" +
                "• " + (engines.vorbisDec?.describeYesNo()
                    ?: "Vorbis: NO — assente su questo telefono") +
                "\n\nPuoi esportare IN (encoder in uscita, crea i file):\n" +
                "• H.264 (MP4): " + (if (engines.h264) "SÌ" else "NO") +
                " · HEVC (MP4): " + (if (engines.hevc) "SÌ" else "NO") +
                " · VP9 (WebM): " + (if (engines.vp9) "SÌ" else "NO") +
                "\n• AAC: " + (if (engines.aac) "SÌ" else "NO") +
                " · Opus: " + (if (engines.opus) "SÌ" else "NO") +
                "\n\nAttenzione a non confonderli: se VP9 in uscita è NO, " +
                "significa solo che non puoi creare un nuovo file WebM/VP9. " +
                "NON impedisce di leggere un WebM VP9 scaricato da YouTube e " +
                "convertirlo in MP4 H.264 per il TV Box: per quello conta " +
                "il decoder VP9 in ingresso qui sopra, che deve essere SÌ.\n" +
                "MP3 con jump3r/LAME, FLAC/WAV encoder originali. " +
                "Niente FFmpeg e niente download YouTube integrato: " +
                "AVI/MKV in uscita non inclusi; se un decoder VP8/VP9 " +
                "in ingresso manca o la sorgente supera il suo limite, " +
                "l'app lo dichiara (nessun fallback software libvpx integrato).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { picker.launch(arrayOf("video/*", "audio/*", "video/webm",
                        "video/x-matroska", "application/x-matroska",
                        "application/octet-stream")) }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Aggiungi file", maxLines = 1, softWrap = false)
            }
            Text("Elaborazione per file (qui sotto, in ogni scheda): " +
                "Telefono oppure Server casa (notebook, porta 8790, " +
                "ffmpeg/NVENC). Sul server vanno MP4/MP4 HEVC/WebM e " +
                "MP3/M4A/OGG con gli stessi parametri; FLAC/WAV e " +
                "Fluidifica restano sul telefono. Invio solo dopo il " +
                "tuo consenso, risultato in Download/VideoLibera.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onOpenServerConfig) {
                Text(if (ServerPrefs.configured(ctx))
                    "Server casa: ${serverHostLabel(ServerPrefs.url(ctx))} · configura"
                    else "Configura Server casa",
                    maxLines = 1, softWrap = false)
            }
        }
        if (jobs.isEmpty()) {
            MainSuiteCard {
                Text("Coda vuota. Aggiungi un video o un audio, oppure " +
                    "condividilo qui da un'altra app (anche VoceLibera e " +
                    "AudioLibera).", style = MaterialTheme.typography.bodyMedium)
            }
        }
        jobs.forEach { job ->
            JobCard(job, engines,
                onRemove = { if (!running) jobs.remove(job) },
                onMessage = onMessage)
        }
        if (jobs.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !running && !checkingServer,
                    onClick = { requestStart() }) {
                    Text(if (checkingServer) "Provo il server…"
                        else "Converti coda",
                        maxLines = 1, softWrap = false) }
                if (running) OutlinedButton(onClick = {
                    UiSession.convertCancel = true
                    BackgroundWork.cancelKind(BgKind.CONVERT)
                }) {
                    Text("Annulla", maxLines = 1, softWrap = false)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showServerConsent) {
        val serverJobs = jobs.filter {
            it.result == null && it.processing == "Server casa" }
        val totalBytes = serverJobs.sumOf { it.info.sizeBytes }
        val url = ServerPrefs.url(ctx)
        AlertDialog(
            onDismissRequest = { showServerConsent = false },
            title = { Text("Inviare al Server casa?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Destinazione: ${serverHostLabel(url)} " +
                        "(${routeLabel(classifyServerUrl(url))})")
                    serverJobs.forEach { job ->
                        Text("• ${job.info.name} — " +
                            if (job.info.sizeBytes > 0)
                                fmtSize(job.info.sizeBytes)
                            else "dimensione non nota")
                    }
                    if (totalBytes > 0) Text(
                        "Upload totale: ${fmtSize(totalBytes)}. " +
                            "L'elaborazione avviene sul notebook " +
                            "(motore NVENC/CPU dichiarato durante il " +
                            "lavoro) e il risultato torna in " +
                            "Download/VideoLibera. Puoi annullare " +
                            "dalla notifica: il job sul server viene " +
                            "annullato e cancellato.")
                    ConnectionSafetyText(url)
                }
            },
            confirmButton = {
                Button(onClick = {
                    showServerConsent = false
                    startQueue(localFallback = false)
                }) { Text("Invia al server") }
            },
            dismissButton = {
                TextButton(onClick = { showServerConsent = false }) {
                    Text("Annulla") }
            })
    }
    serverDownMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { serverDownMsg = null },
            title = { Text("Server casa non raggiungibile") },
            text = { Text(msg + "\n\nVuoi convertire la coda sul " +
                "telefono invece? Nessun file è stato inviato.") },
            confirmButton = {
                Button(onClick = {
                    serverDownMsg = null
                    startQueue(localFallback = true)
                }) { Text("Converti sul telefono") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        serverDownMsg = null
                        requestStart()
                    }) { Text("Riprova server") }
                    TextButton(onClick = { serverDownMsg = null }) {
                        Text("Annulla") }
                }
            })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobCard(job: ConvertJob, engines: com.davide.videolibera.media.EngineStatus,
                    onRemove: () -> Unit, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val info = job.info
    MainSuiteCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(info.name, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2)
                Text(info.summary(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Close, contentDescription = "Rimuovi dalla coda")
            }
        }
        // Decoder reale per questa sorgente (VP8/VP9/Opus/Vorbis inclusi).
        val decLine = remember(info) {
            listOfNotNull(
                info.videoMime?.let { decoderCapability(it, info.width,
                    info.height, info.fps.roundToInt()) },
                info.audioMime?.let { decoderCapability(it) })
                .joinToString(" · ") { it.describe() }
        }
        if (decLine.isNotBlank()) Text("Decoder in ingresso per questo file: $decLine",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChipRow("Elaborazione", listOf("Telefono", "Server casa"),
            job.processing) {
            job.processing = it; job.result = null; job.error = null
            job.serverEngine = null
        }
        if (job.processing == "Server casa") {
            val reason = serverBlockReason(job.format, job.interpolate)
            if (reason != null) Text("⚠ $reason",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            else Text("Sul notebook (ffmpeg, motore NVENC/CPU " +
                "dichiarato durante il lavoro) con formato, " +
                "risoluzione, fps, bitrate, taglio, rotazione e crop " +
                "qui sotto. Consenso esplicito prima dell'invio; " +
                "risultato in Download/VideoLibera.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job.format in listOf("MP3", "M4A", "OGG") &&
                (job.sampleRate != 0 || job.channels != 0)) Text(
                "⚠ Frequenza/canali scelti non sono nel protocollo " +
                    "server in questa passata: sul server restano " +
                    "quelli sorgente. Per applicarli scegli Telefono.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            if (!ServerPrefs.configured(ctx)) Text(
                "Server casa non ancora configurato: ingranaggio in " +
                    "alto → card Server casa (URL/token dal TXT sul " +
                    "Desktop o QR).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        val formats = buildList {
            if (info.hasVideo) {
                add("MP4")
                if (engines.hevc) add("MP4 HEVC")
                if (engines.vp9 && engines.opus) add("WebM")
            }
            if (info.hasAudio) {
                addAll(listOf("MP3", "M4A"))
                if (engines.opus) add("OGG")
                addAll(listOf("FLAC", "WAV"))
            }
        }
        ChipRow(if (info.hasVideo) "Formato di uscita (audio = estrazione)"
                else "Formato di uscita",
            formats, job.format) { job.format = it; job.tvPreset = false
                job.result = null; job.error = null }
        if (!engines.hevc && info.hasVideo)
            Text("Esportazione MP4 HEVC non disponibile: encoder HEVC in uscita assente su questo telefono.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!engines.vp9 && info.hasVideo)
            Text("Esportazione WebM/VP9 non disponibile: encoder VP9 in uscita assente. Puoi comunque convertire DA un WebM VP9 verso MP4 H.264 se il decoder VP9 in ingresso sopra è SÌ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (info.hasVideo) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    job.format = "MP4"; job.resolution = "1080p"; job.fps = 30
                    job.videoKbps = 8000; job.audioKbps = 160
                    job.tvPreset = true; job.ytPreset = false
                    job.result = null; job.error = null
                }) { Text("Preset TV Box 1080p", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    job.format = "MP4"; job.resolution = "720p"; job.fps = 30
                    job.videoKbps = 4500; job.audioKbps = 160
                    job.tvPreset = true; job.ytPreset = false
                    job.result = null; job.error = null
                }) { Text("TV Box 720p", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    job.format = "MP4"; job.resolution = "1080p"; job.fps = 0
                    job.videoKbps = 12000; job.audioKbps = 320; job.ytPreset = true
                    job.tvPreset = false
                    job.result = null; job.error = null
                }) { Text("Preset YouTube 1080p", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    job.format = "MP4"; job.resolution = "720p"; job.fps = 0
                    job.videoKbps = 8000; job.audioKbps = 320; job.ytPreset = true
                    job.tvPreset = false
                    job.result = null; job.error = null
                }) { Text("YouTube 720p", maxLines = 1, softWrap = false) }
            }
            if (job.tvPreset) Text(
                "Preset TV Box attivo: MP4 H.264 High@4.1, max " +
                (if (job.resolution == "720p") "1280×720" else "1920×1080") +
                " a 30 fps, AAC-LC stereo 48 kHz, faststart (moov " +
                "davanti) per partire subito. Sorgente interlacciata: " +
                "nessun deinterlace dedicato, i frame passano progressivi.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
            Text("Preset YouTube: MP4 H.264/AAC, fps originale (max 60), " +
                "bitrate consigliati. Loudness -14 LUFS non applicata nel " +
                "convertitore (audio ricodificato senza normalizzazione).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job.ytPreset) YoutubeDisclaimer()
        }
        if (job.format in listOf("MP4", "MP4 HEVC", "WebM")) {
            val encMime = when (job.format) {
                "WebM" -> "video/x-vnd.on2.vp9"
                "MP4 HEVC" -> "video/hevc"
                else -> "video/avc"
            }
            val effFps = if (job.interpolate) 60 else if (job.fps == 0)
                info.fps.roundToInt().coerceIn(1, 60).let { if (it == 0) 30 else it }
                else job.fps
            val resDims = mapOf("2160p" to (3840 to 2160),
                "1440p" to (2560 to 1440), "1080p" to (1920 to 1080),
                "720p" to (1280 to 720), "480p" to (854 to 480),
                "360p" to (640 to 360))
            val disabledRes = resDims.filter { (_, d) ->
                !encoderCapability(encMime, d.first, d.second, effFps).supports
            }.keys
            val (tw, th) = targetSize(info, job.resolution, job.rotation)
            val disabledFps = listOf(24, 25, 30, 50, 60).filter { f ->
                !encoderCapability(encMime, tw, th, f).supports
            }.map { it.toString() }.toSet()
            ChipRow("Risoluzione (massimo, mai upscale silenzioso)",
                listOf("Originale", "2160p", "1440p", "1080p", "720p",
                    "480p", "360p"),
                job.resolution, disabledRes) {
                job.resolution = it; job.tvPreset = false }
            ChipRow("Fotogrammi al secondo",
                listOf("Originali", "24", "25", "30", "50", "60"),
                if (job.fps == 0) "Originali" else job.fps.toString(),
                disabledFps) {
                job.fps = it.toIntOrNull() ?: 0; job.tvPreset = false
            }
            if (info.fps in 18f..32f && job.format != "WebM") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fluidifica 30→60 fps (interpolazione movimento)",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium)
                    Switch(job.interpolate, {
                        job.interpolate = it
                        if (it) { job.fps = 60; job.tvPreset = false
                            job.ytPreset = false; job.rotation = 0
                            job.fillCrop = false
                            job.videoKbps = maxOf(job.videoKbps,
                                recommendedVideoKbps(tw, th, 60,
                                    job.format != "MP4")) }
                        job.result = null; job.error = null
                    })
                }
                if (job.interpolate) {
                    ChipRow("Qualità interpolazione",
                        listOf("Veloce", "Qualità"),
                        job.interpolateQuality.label) {
                        job.interpolateQuality =
                            if (it == "Veloce") InterpolateQuality.FAST
                            else InterpolateQuality.QUALITY
                    }
                    Text("Fotogrammi intermedi sintetizzati dal moto " +
                        "stimato (optical flow classico, non AI, non " +
                        "duplicati). Durata e audio invariati. Possibili " +
                        "artefatti su occlusioni, movimenti rapidi e " +
                        "bordi complessi; sui tagli scena niente morph. " +
                        "Solo SDR 8 bit, rotazione 0. Elaborazione lunga " +
                        "e telefono caldo: prova prima una clip breve, " +
                        "meglio alimentato. Stima prudente 4K Qualità: " +
                        "circa 10-30× la durata della clip.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (disabledRes.isNotEmpty() || disabledFps.isNotEmpty()) {
                val cap = encoderCapability(encMime)
                Text("Combinazioni disabilitate: l'encoder ${cap.name} " +
                    "arriva a ${cap.maxW}×${cap.maxH}" +
                    (if (cap.maxFps > 0) "@${cap.maxFps}" else "") +
                    " per questo formato.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val srcLong = max(info.displayW, info.displayH)
            val capLong = resDims[job.resolution]?.first ?: srcLong
            if (capLong > srcLong && srcLong > 0) Text(
                "Sorgente ${info.displayW}×${info.displayH} più piccola " +
                "di ${job.resolution}: l'uscita resta ${tw}×${th}, " +
                "niente upscale inventato (nessun dettaglio in più).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!job.interpolate && info.fps > 0 &&
                effFps > info.fps.roundToInt()) Text(
                "Fps uscita $effFps sopra i ${info.fps.roundToInt()} " +
                "sorgente: frame duplicati, nessuna fluidità nuova.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job.resolution in listOf("1440p", "2160p") || effFps >= 60)
                Text("⚠ ${job.resolution} a $effFps fps: conversione " +
                    "lunga, telefono caldo e batteria in calo. Meglio " +
                    "alimentato e con spazio libero abbondante.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            val recKbps = recommendedVideoKbps(tw, th, effFps,
                job.format != "MP4")
            Text("Bitrate video: ${job.videoKbps} kbps " +
                "(consigliato per ${tw}×${th}@$effFps: ~$recKbps kbps)",
                style = MaterialTheme.typography.labelLarge)
            Slider(job.videoKbps.toFloat(), { job.videoKbps = it.roundToInt() },
                valueRange = 400f..60000f)
            OutlinedButton(onClick = { job.videoKbps = recKbps }) {
                Text("Usa bitrate consigliato", maxLines = 1, softWrap = false)
            }
            ChipRow("Rotazione aggiuntiva", listOf("0°", "90°", "180°", "270°"),
                "${job.rotation}°") { job.rotation = it.removeSuffix("°").toInt() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Riempi ritagliando (crop)", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium)
                Switch(job.fillCrop, { job.fillCrop = it })
            }
        }
        if (job.format in listOf("MP3", "M4A", "OGG") ||
            job.format in listOf("MP4", "MP4 HEVC", "WebM")) {
            Text("Bitrate audio: ${job.audioKbps} kbps",
                style = MaterialTheme.typography.labelLarge)
            Slider(job.audioKbps.toFloat(), { job.audioKbps = it.roundToInt() },
                valueRange = 64f..320f)
        }
        if (job.format in listOf("MP3", "M4A", "OGG", "FLAC", "WAV")) {
            ChipRow("Frequenza", listOf("Originale", "44100", "48000", "22050", "16000"),
                if (job.sampleRate == 0) "Originale" else job.sampleRate.toString()) {
                job.sampleRate = it.toIntOrNull() ?: 0
            }
            ChipRow("Canali", listOf("Originali", "Stereo", "Mono"),
                when (job.channels) { 2 -> "Stereo"; 1 -> "Mono"; else -> "Originali" }) {
                job.channels = when (it) { "Stereo" -> 2; "Mono" -> 1; else -> 0 }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(job.trimStartSec, { job.trimStartSec = it },
                label = { Text("Taglio inizio (s)") }, singleLine = true,
                modifier = Modifier.weight(1f))
            OutlinedTextField(job.trimEndSec, { job.trimEndSec = it },
                label = { Text("Taglio fine (s)") }, singleLine = true,
                modifier = Modifier.weight(1f))
        }
        val est = estimateBytes(job)
        if (est > 0) Text("Dimensione stimata: ~${fmtSize(est)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (job.progress >= 0f) {
            LinearProgressIndicator(progress = { job.progress },
                Modifier.fillMaxWidth())
            Text("${(job.progress * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodySmall)
        }
        job.error?.let {
            Text("Errore: $it", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium)
        }
        job.result?.let { res ->
            Text("Fatto: $res" + (job.serverEngine?.let {
                " · motore $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                job.outFile?.let { f ->
                    OutlinedButton(onClick = { shareFile(ctx, f, mimeFor(job.format)) }) {
                        Icon(Icons.Filled.Share, contentDescription = null,
                            Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Condividi", maxLines = 1, softWrap = false)
                    }
                    if (job.format in listOf("MP4", "MP4 HEVC")) OutlinedButton(onClick = {
                        shareYouTube(ctx, f, info.name.substringBeforeLast('.'),
                            youtubeDescription(info.name.substringBeforeLast('.'), ""),
                            onMessage)
                    }) { Text("YouTube", maxLines = 1, softWrap = false) }
                    if (job.format in listOf("MP3", "M4A", "OGG", "FLAC", "WAV")) {
                        OutlinedButton(onClick = {
                            sendAudioToSuite(ctx, f, "com.davide.audiolibera",
                                info.name, onMessage)
                        }) { Text("AudioLibera", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = {
                            sendAudioToSuite(ctx, f, "com.davide.vocelibera",
                                info.name, onMessage)
                        }) { Text("VoceLibera", maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
    }
}

private fun mimeFor(format: String) = when (format) {
    "MP4", "MP4 HEVC" -> "video/mp4"; "WebM" -> "video/webm"; "MP3" -> "audio/mpeg"
    "M4A" -> "audio/mp4"; "OGG" -> "audio/ogg"; "FLAC" -> "audio/flac"
    else -> "audio/wav"
}

private fun estimateBytes(job: ConvertJob): Long {
    val durSec = job.info.durationMs / 1000.0
    if (durSec <= 0) return 0
    val kbps = when (job.format) {
        "MP4", "MP4 HEVC", "WebM" -> job.videoKbps + job.audioKbps
        "MP3", "M4A", "OGG" -> job.audioKbps
        "WAV" -> (if (job.sampleRate == 0) job.info.sampleRate else job.sampleRate) *
            (if (job.channels == 0) max(1, job.info.channels) else job.channels) * 16 / 1000
        "FLAC" -> 700 // verbatim: stima larga dichiarata
        else -> 0
    }
    return (kbps * 1000.0 / 8 * durSec).toLong()
}

private suspend fun convertJob(ctx: Context, job: ConvertJob,
                               cancelled: () -> Boolean,
                               forceLocal: Boolean = false,
                               onProgress: (Float, String?) -> Unit =
                                   { _, _ -> }) {
    val info = job.info
    val trimStartMs = ((job.trimStartSec.replace(',', '.').toDoubleOrNull() ?: 0.0)
        * 1000).toLong()
    val trimEndMs = ((job.trimEndSec.replace(',', '.').toDoubleOrNull() ?: 0.0)
        * 1000).toLong()
    fun prog(p: Float, phase: String? = null) {
        job.progress = p; onProgress(p, phase)
    }
    prog(0f)
    // Server casa: stessi parametri Converti mappati sul protocollo
    // 8790; consenso già chiesto in UI, fallback locale già deciso lì.
    if (job.processing == "Server casa" && !forceLocal) {
        val reason = serverBlockReason(job.format, job.interpolate)
        if (reason != null) throw IllegalStateException(reason)
        val (w, h) = if (job.tvPreset)
            targetSizeTv(info, job.resolution, job.rotation)
            else targetSize(info, job.resolution, job.rotation)
        val fpsRaw = if (job.fps == 0)
            info.fps.roundToInt().coerceIn(1, 60).let { if (it == 0) 30 else it }
            else job.fps
        val fps = if (job.tvPreset) minOf(fpsRaw, 30) else fpsRaw
        val presetName = when {
            job.tvPreset -> "TV Box ${job.resolution}"
            job.ytPreset -> "YouTube ${job.resolution}"
            else -> null
        }
        val params = mapConvertParams(
            format = job.format, targetW = w, targetH = h, fps = fps,
            videoKbps = job.videoKbps, audioKbps = job.audioKbps,
            trimStartMs = trimStartMs, trimEndMs = trimEndMs,
            rotation = job.rotation, fillCrop = job.fillCrop,
            srcDisplayW = info.displayW, srcDisplayH = info.displayH,
            presetName = presetName, hasAudio = info.hasAudio)
            ?: throw IllegalStateException(
                "Formato ${job.format} non inviabile al server")
        val run = runOnServer(ctx, info.uri, info.name, params,
            cancelled) { p, phase -> prog(p, phase) }
        val saved = saveToDownloads(ctx, run.file, run.resultName,
            mimeForContainer(params.container))
        AppState.addLog("Convertito sul Server casa ${info.name} -> " +
            "$saved (${fmtSize(run.file.length())}, motore " +
            "${run.engineLabel})")
        job.outFile = run.file
        job.serverEngine = run.engineLabel
        job.result = saved
        job.error = null
        job.progress = -1f
        return
    }
    val baseName = info.name.substringBeforeLast('.')
    val outFile: File
    val outName: String
    when (job.format) {
        "MP4", "MP4 HEVC", "WebM" -> {
            val (w, h) = if (job.tvPreset)
                targetSizeTv(info, job.resolution, job.rotation)
                else targetSize(info, job.resolution, job.rotation)
            val fpsRaw = if (job.fps == 0)
                info.fps.roundToInt().coerceIn(1, 60).let { if (it == 0) 30 else it }
                else job.fps
            val fps = if (job.interpolate) 60
                else if (job.tvPreset) minOf(fpsRaw, 30) else fpsRaw
            outFile = transcodeVideo(ctx, info, VideoOptions(
                outW = w, outH = h, fps = fps,
                videoBitrateKbps = job.videoKbps,
                audioBitrateKbps = job.audioKbps,
                webm = job.format == "WebM",
                rotationDeg = job.rotation, fillCrop = job.fillCrop,
                trimStartMs = trimStartMs, trimEndMs = trimEndMs,
                includeAudio = info.hasAudio,
                tvBox = job.tvPreset && !job.interpolate,
                hevc = job.format == "MP4 HEVC",
                interpolate = job.interpolate,
                interpolateQuality = job.interpolateQuality),
                onProgress = { p -> prog(p) }, cancelled = cancelled)
            outName = baseName +
                (if (job.interpolate) "-fluidifica60" else "") + "." +
                if (job.format == "WebM") "webm" else "mp4"
        }
        else -> {
            var audio = decodeAudio(ctx, info.uri, info.name) { p ->
                prog(p * 0.4f)
            }
            audio = trimPcm(audio, trimStartMs, trimEndMs)
            val sr = if (job.sampleRate == 0) audio.sampleRate else job.sampleRate
            val ch = if (job.channels == 0) audio.channels else job.channels
            audio = convertAudio(audio, sr, ch)
            if (cancelled()) throw InterruptedException("Annullato")
            outFile = when (job.format) {
                "MP3" -> File(ctx.cacheDir, "conv_${System.nanoTime()}.mp3").also { f ->
                    f.outputStream().use { writeMp3(audio, job.audioKbps, it) }
                    prog(0.9f)
                }
                "FLAC" -> File(ctx.cacheDir, "conv_${System.nanoTime()}.flac").also { f ->
                    f.outputStream().use { writeFlac(audio, 16, true, it) }
                    prog(0.9f)
                }
                "WAV" -> File(ctx.cacheDir, "conv_${System.nanoTime()}.wav").also { f ->
                    f.outputStream().use { writeWav(audio, 16, true, it) }
                    prog(0.9f)
                }
                "M4A" -> encodeAudioFile(ctx, audio, opus = false,
                    job.audioKbps, { p -> prog(0.4f + p * 0.55f) },
                    cancelled)
                "OGG" -> encodeAudioFile(ctx, audio, opus = true,
                    job.audioKbps, { p -> prog(0.4f + p * 0.55f) },
                    cancelled)
                else -> throw IllegalStateException("Formato ${job.format} non supportato")
            }
            outName = "$baseName.${job.format.lowercase()}"
        }
    }
    val saved = saveToDownloads(ctx, outFile, outName, mimeFor(job.format))
    AppState.addLog("Convertito ${info.name} -> $saved (${fmtSize(outFile.length())})")
    job.outFile = outFile
    job.result = saved
    job.error = null
    job.progress = -1f
}

private fun targetSize(info: MediaInfo, resolution: String,
                       extraRotation: Int): Pair<Int, Int> {
    var w = info.displayW; var h = info.displayH
    if (extraRotation % 180 == 90) { val t = w; w = h; h = t }
    if (w <= 0 || h <= 0) { w = 1280; h = 720 }
    val cap = when (resolution) {
        "2160p" -> 3840; "1440p" -> 2560
        "1080p" -> 1920; "720p" -> 1280; "480p" -> 854; "360p" -> 640
        else -> Int.MAX_VALUE
    }
    val longSide = max(w, h)
    if (longSide > cap) {
        val k = cap.toFloat() / longSide
        w = (w * k).roundToInt(); h = (h * k).roundToInt()
    }
    // H.264/VP9 vogliono dimensioni pari.
    w = (w / 2 * 2).coerceAtLeast(2); h = (h / 2 * 2).coerceAtLeast(2)
    return w to h
}

/** Preset TV Box: fit dentro 1920×1080 (o 1280×720), mai upscale. */
private fun targetSizeTv(info: MediaInfo, resolution: String,
                         extraRotation: Int): Pair<Int, Int> {
    var w = info.displayW; var h = info.displayH
    if (extraRotation % 180 == 90) { val t = w; w = h; h = t }
    if (w <= 0 || h <= 0) { w = 1280; h = 720 }
    val (boxW, boxH) = if (resolution == "720p") 1280 to 720 else 1920 to 1080
    val k = minOf(1f, boxW.toFloat() / w, boxH.toFloat() / h)
    w = (w * k).roundToInt(); h = (h * k).roundToInt()
    w = (w / 2 * 2).coerceAtLeast(2); h = (h / 2 * 2).coerceAtLeast(2)
    return w to h
}

internal fun shareFile(ctx: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(ctx,
        "${ctx.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(intent, "Condividi"))
}

private fun sendAudioToSuite(ctx: Context, file: File, pkg: String,
                             title: String, onMessage: (String) -> Unit) {
    if (ctx.packageManager.getLaunchIntentForPackage(pkg) == null) {
        onMessage("App non installata: uso la condivisione normale")
        shareFile(ctx, file, "audio/*")
        return
    }
    val uri = FileProvider.getUriForFile(ctx,
        "${ctx.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "audio/*"
        setPackage(pkg)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(SuiteContract.EXTRA_ORIGIN, ctx.packageName)
        putExtra(SuiteContract.EXTRA_TITLE, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { ctx.startActivity(intent) }
        .onFailure { onMessage("Invio fallito: ${it.message}") }
}

/** Ponte live: base (+ voce guida) a KaraokeLibera, contratto suite
 *  completo con ClipData (grant su entrambi gli URI). */
private fun sendKaraokeToKaraokeLibera(
    ctx: Context, state: KaraokeState, onMessage: (String) -> Unit,
) {
    val info = state.baseInfo
    if (info == null) { onMessage("Scegli prima una base"); return }
    val baseFile = info.uri.path?.let { File(it) }
    if (baseFile == null || !baseFile.exists()) {
        onMessage("Base non più disponibile in cache: riselezionala")
        AppState.addLog("Ponte KaraokeLibera: base non in cache (${info.uri})")
        return
    }
    if (ctx.packageManager.getLaunchIntentForPackage(
            "com.davide.karaokelibera") == null) {
        onMessage("KaraokeLibera non installata: la trovi in Aspetto → " +
            "Le tue app. Intanto condivido la base normalmente")
        AppState.addLog("Ponte KaraokeLibera: app mancante, ripiego condivisione")
        shareFile(ctx, baseFile, "audio/*")
        return
    }
    try {
        val baseUri = FileProvider.getUriForFile(
            ctx, "${ctx.packageName}.fileprovider", baseFile)
        val guideUri = state.guideFile?.takeIf { it.exists() }?.let {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it)
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/*"
            setPackage("com.davide.karaokelibera")
            putExtra(Intent.EXTRA_STREAM, baseUri)
            putExtra(Intent.EXTRA_TITLE, state.title)
            putExtra(SuiteContract.EXTRA_ORIGIN, "VideoLibera")
            putExtra(SuiteContract.EXTRA_TITLE, state.title)
            putExtra(SuiteContract.EXTRA_ARTIST, state.artist)
            putExtra(SuiteContract.EXTRA_DURATION_MS, info.durationMs)
            putExtra(SuiteContract.EXTRA_MODE, "karaoke")
            if (guideUri != null) putExtra(SuiteContract.EXTRA_GUIDE_URI, guideUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri(state.title, baseUri).apply {
                if (guideUri != null) addItem(android.content.ClipData.Item(guideUri))
            }
        }
        ctx.startActivity(intent)
        AppState.addLog("Ponte KaraokeLibera: base+guida inviate " +
            "(\"${state.title}\", guida=${guideUri != null})")
    } catch (e: Exception) {
        onMessage("Invio a KaraokeLibera fallito: ${e.message}")
        AppState.addLog("Ponte KaraokeLibera fallito: ${e.message}")
    }
}

// ---------------- Karaoke ----------------

class KaraokeState {
    var baseInfo by mutableStateOf<MediaInfo?>(null)
    var basePcm by mutableStateOf<PcmAudio?>(null)
    var guideFile by mutableStateOf<File?>(null)
    var guideName by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var lines by mutableStateOf<List<LyricLine>>(emptyList())
    var offsetMs by mutableStateOf(0L)
    var sourceNote by mutableStateOf<String?>(null)
    /** Volume voce guida nel mix export (0 = solo base). */
    var guideGain by mutableStateOf(0.25f)
    /** Timer pallini prima delle frasi (anteprima ed export). */
    var timerSettings by mutableStateOf(
        com.davide.videolibera.media.KaraokeTimerSettings())
    // Karaoke IA da canzone completa (Server casa).
    var aiRunning by mutableStateOf(false)
    var aiProgress by mutableStateOf(-1f)
    var aiPhase by mutableStateOf<String?>(null)
    var aiError by mutableStateOf<String?>(null)
    var aiEngine by mutableStateOf<String?>(null)
    var aiProject by mutableStateOf<
        com.davide.videolibera.media.KaraokeProject?>(null)
    @Volatile var aiCancel = false
    var importing by mutableStateOf(false)
    var importError by mutableStateOf<String?>(null)
    // Export in background: stato di processo, sopravvive alla UI.
    var exporting by mutableStateOf(false)
    var exportProgress by mutableStateOf(-1f)
    var exportResult by mutableStateOf<String?>(null)
    var exportFile by mutableStateOf<File?>(null)
    @Volatile var exportCancel = false
    // Taglio silenzio/intro non distruttivo: l'originale resta intatto,
    // taglio e offset testo ricalcolato valgono per anteprima/export.
    var intro by mutableStateOf<IntroAnalysis?>(null)
    var trimApplied by mutableStateOf(false)
    var trimStartMs by mutableStateOf(0L)
    var trimEndMs by mutableStateOf(0L) // 0 = fino in fondo
    val effTrimStartMs: Long get() = if (trimApplied) trimStartMs else 0L
    val effOffsetMs: Long get() = offsetMs - effTrimStartMs
    // Campi interfaccia Karaoke in sessione (v2.6.0): cambiando
    // sezione e tornando restano aspetto/qualità/sfondo/testo in
    // modifica/preset/posizione anteprima, non ripartono da zero.
    val aspectState = mutableStateOf("16:9")
    val qualityState = mutableStateOf("720p")
    val fpsState = mutableStateOf(30)
    val bgPresetState = mutableStateOf("Viola notte")
    val bgImageState = mutableStateOf<Bitmap?>(null)
    val showWaveState = mutableStateOf(true)
    val semitonesState = mutableIntStateOf(0)
    val searchingState = mutableStateOf(false)
    val searchResultsState = mutableStateOf<List<LrcResult>>(emptyList())
    val editorTextState = mutableStateOf("")
    val showEditorState = mutableStateOf(false)
    val tapModeState = mutableStateOf(false)
    val ytPresetState = mutableStateOf(false)
    val loopIngressState = mutableStateOf(false)
    val previewPositionState = mutableStateOf(0L)
    /** URI base già caricata nel player anteprima (posizione da tenere). */
    var previewLoadedUri: String? = null

    /** Copia streaming in cache: il grant URI del mittente può scadere e
     *  il file (WAV Teorema ~35 MB) non va mai letto tutto in RAM. */
    private fun copyToCache(ctx: Context, uri: Uri, label: String): File {
        val name = displayName(ctx, uri)
        val dir = File(ctx.cacheDir, "karaoke_import").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\p{L}\\p{N} _\\-.]"), "_")
            .trim().ifBlank { label }
        val out = File(dir, safe)
        val input = ctx.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Stream non apribile ($label)")
        input.buffered().use { inp ->
            out.outputStream().buffered().use { inp.copyTo(it, 128 * 1024) }
        }
        AppState.addLog("Karaoke $label copiata in cache: ${out.length() / 1024} KB")
        return out
    }

    suspend fun loadBase(ctx: Context, uri: Uri, title: String?, artist: String?) {
        importError = null
        val local = copyToCache(ctx, uri, "base")
        val localUri = Uri.fromFile(local)
        val info = probe(ctx, localUri)
        AppState.addLog("Karaoke base: ${info.name} ${info.summary()} " +
            "(${local.length() / 1024} KB), decodifica…")
        val pcm = decodeAudio(ctx, localUri, info.name)
        baseInfo = info
        basePcm = pcm
        if (!title.isNullOrBlank()) this.title = title
        else if (this.title.isBlank())
            this.title = info.name.substringBeforeLast('.')
                .replace(Regex("(?i)[-_]\\s*(base|karaoke|strumentale|voce).*"), "")
                .trim()
        if (!artist.isNullOrBlank()) this.artist = artist
        AppState.addLog("Karaoke base pronta: ${pcm.frames} frame, " +
            "${pcm.sampleRate} Hz, ${pcm.channels} canali")
        intro = analyzeIntro(pcm)
        trimApplied = false
        trimStartMs = intro?.startMs ?: 0L
        trimEndMs = intro?.endMs ?: 0L
        intro?.let {
            AppState.addLog("Analisi intro: tipo=${it.kind} inizio=${it.startMs}ms " +
                "fine=${it.endMs}ms rumore=${"%.1f".format(it.noiseDb)}dB " +
                "piccoIntro=${"%.1f".format(it.introPeakDb)}dB")
        }
    }

    /** Guida: solo copia+probe ora, decodifica rimandata all'export
     *  (niente seconda traccia float intera in RAM durante l'import). */
    suspend fun loadGuide(ctx: Context, uri: Uri) {
        val local = copyToCache(ctx, uri, "voce guida")
        val info = probe(ctx, Uri.fromFile(local))
        guideFile = local
        guideName = info.name
        AppState.addLog("Karaoke voce guida pronta: ${info.name} ${info.summary()}")
    }
}

/** Stepper chiaro -/+ con reset: testi mai tagliati, target grandi. */
@Composable
private fun StepperRow(label: String, valueText: String,
                       onMinus: () -> Unit, onPlus: () -> Unit,
                       onReset: () -> Unit, minusEnabled: Boolean = true,
                       plusEnabled: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onMinus, enabled = minusEnabled,
                modifier = Modifier.weight(1f)) {
                Text("−", fontSize = 20.sp, maxLines = 1)
            }
            Text(valueText, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1.4f), maxLines = 2)
            OutlinedButton(onClick = onPlus, enabled = plusEnabled,
                modifier = Modifier.weight(1f)) {
                Text("+", fontSize = 20.sp, maxLines = 1)
            }
            OutlinedButton(onClick = onReset,
                modifier = Modifier.weight(1.2f)) {
                Text("Reset", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun KaraokeScreen(state: KaraokeState,
                          onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Campi in sessione (KaraokeState): restano cambiando sezione.
    var aspect by state.aspectState
    var quality by state.qualityState
    var karaokeFps by state.fpsState
    var bgPreset by state.bgPresetState
    var bgImage by state.bgImageState
    var showWave by state.showWaveState
    var karaokeSemitones by state.semitonesState
    var searching by state.searchingState
    var results by state.searchResultsState
    var editorText by state.editorTextState
    var showEditor by state.showEditorState
    val exporting = state.exporting
    val exportProgress = state.exportProgress
    val exportResult = state.exportResult
    val exportFile = state.exportFile
    val requestNotif = rememberNotifPermissionRequester(onMessage)
    var tapMode by state.tapModeState
    var ytPreset by state.ytPresetState
    var loopIngress by state.loopIngressState

    // Player anteprima sulla base.
    val player = remember { MediaPlayer() }
    var playing by remember { mutableStateOf(false) }
    var positionMs by state.previewPositionState
    DisposableEffect(Unit) { onDispose { runCatching { player.release() } } }
    LaunchedEffect(state.baseInfo?.uri) {
        val uri = state.baseInfo?.uri ?: return@LaunchedEffect
        // Stessa base già caricata (ritorno da un'altra sezione):
        // ricarica il player ma tiene la posizione anteprima.
        val sameBase = state.previewLoadedUri == uri.toString()
        runCatching {
            player.reset(); player.setDataSource(ctx, uri); player.prepare()
            if (sameBase && positionMs > 0) {
                player.seekTo((positionMs + state.effTrimStartMs).toInt())
            } else {
                positionMs = 0
            }
            playing = false
            state.previewLoadedUri = uri.toString()
        }.onFailure { AppState.addLog("Player anteprima: ${it.message}") }
    }
    LaunchedEffect(playing, loopIngress, state.effOffsetMs, state.lines) {
        while (playing) {
            positionMs = (runCatching { player.currentPosition.toLong() }
                .getOrDefault(positionMs + state.effTrimStartMs) -
                state.effTrimStartMs).coerceAtLeast(0L)
            if (loopIngress) {
                val first = state.lines.firstOrNull { it.startMs >= 0 }?.startMs
                if (first != null) {
                    val entryPos = first - state.effOffsetMs
                    val loopStart = (entryPos - 3000).coerceAtLeast(0L)
                    val loopEnd = entryPos + 4000
                    if (positionMs >= loopEnd) {
                        runCatching { player.seekTo(
                            (loopStart + state.effTrimStartMs).toInt()) }
                        positionMs = loopStart
                    }
                }
            }
            if (!runCatching { player.isPlaying }.getOrDefault(false)) playing = false
            delay(50)
        }
    }

    val basePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) BackgroundWork.run(ctx, BgKind.IMPORT,
            "Importazione base karaoke", tab = "karaoke") { handle ->
            state.importing = true
            try {
                handle.progress(-1f, "Copio e decodifico la base…")
                withContext(Dispatchers.IO) {
                    state.loadBase(ctx, uri, null, null) }
                onMessage("Base karaoke pronta")
                BgResult("Base karaoke pronta: " +
                    (state.baseInfo?.name ?: ""))
            } catch (e: Exception) {
                onMessage("Base non leggibile: ${e.message}")
                throw e
            } finally { state.importing = false }
        }
    }
    val guidePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) BackgroundWork.run(ctx, BgKind.IMPORT,
            "Importazione voce guida", tab = "karaoke") { handle ->
            try {
                handle.progress(-1f, "Copio la voce guida…")
                withContext(Dispatchers.IO) { state.loadGuide(ctx, uri) }
                onMessage("Voce guida pronta")
                BgResult("Voce guida pronta")
            } catch (e: Exception) {
                onMessage("Voce guida non leggibile: ${e.message}")
                throw e
            }
        }
    }
    val lyricsPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                val text = ctx.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("File vuoto")
                val parsed = parseLrc(text)
                withContext(Dispatchers.Main) {
                    if (parsed.isNotEmpty()) {
                        state.lines = parsed
                        state.sourceNote = "Testo importato da " +
                            displayName(ctx, uri) + " (${parsed.size} righe sync)"
                    } else {
                        state.lines = plainToLines(text)
                        state.sourceNote = "Testo semplice importato: " +
                            "sincronizzalo con Tap-sync"
                    }
                }
            }.onFailure { withContext(Dispatchers.Main) {
                onMessage("Testo non leggibile: ${it.message}") } }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it)
                }
            }.onSuccess { bmp ->
                withContext(Dispatchers.Main) { bgImage = bmp }
            }
        }
    }

    val (bgTop, bgBottom, accent) = when (bgPreset) {
        "Blu mare" -> Triple(0xFF0D2B5C.toInt(), 0xFF0E7C86.toInt(), 0xFFFFD54F.toInt())
        "Rosso palco" -> Triple(0xFF4A0E18.toInt(), 0xFF8E1B2E.toInt(), 0xFFFFC107.toInt())
        "Verde neon" -> Triple(0xFF06281C.toInt(), 0xFF0B5C3F.toInt(), 0xFF69F0AE.toInt())
        else -> Triple(0xFF181240.toInt(), 0xFF083C5A.toInt(), 0xFFFFC107.toInt())
    }
    val longSide = when (quality) {
        "2160p" -> 3840; "1440p" -> 2560; "1080p" -> 1920; else -> 1280
    }
    val (outW, outH) = when (aspect) {
        "9:16" -> (longSide * 9 / 16) to longSide
        "1:1" -> (longSide * 9 / 16) to (longSide * 9 / 16)
        else -> longSide to (longSide * 9 / 16)
    }
    val style = KaraokeStyle(width = outW, height = outH, fps = karaokeFps,
        videoBitrateKbps = if (ytPreset) when (quality) {
            "2160p" -> if (karaokeFps >= 60) 45000 else 35000
            "1440p" -> if (karaokeFps >= 60) 24000 else 16000
            "1080p" -> if (karaokeFps >= 60) 12000 else 8000
            else -> if (karaokeFps >= 60) 7500 else 5000
        } else recommendedKaraokeKbps(outW, outH, karaokeFps),
        audioBitrateKbps = if (ytPreset) 320 else 192,
        bgTop = bgTop, bgBottom = bgBottom, accent = accent,
        bgImage = bgImage, showWaveform = showWave,
        title = state.title, artist = state.artist,
        timer = state.timerSettings)
    val peaksArr = remember(state.basePcm) {
        state.basePcm?.let { peaks(it, 160) } ?: FloatArray(0)
    }
    val fullDurationMs = state.baseInfo?.durationMs ?: 0L
    val durationMs = if (state.trimApplied && fullDurationMs > 0)
        ((if (state.trimEndMs > 0) state.trimEndMs else fullDurationMs) -
            state.trimStartMs).coerceAtLeast(0L) else fullDurationMs
    // Chiavi esplicite: offset/trim devono ridisegnare subito, anche in pausa.
    val preview = remember(positionMs, state.lines, state.offsetMs,
        state.timerSettings,
        state.trimApplied, state.trimStartMs, style, peaksArr, durationMs) {
        val w = 640; val h = (640f * outH / outW).roundToInt().coerceAtLeast(120)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawKaraokeFrame(Canvas(bmp), w, h, positionMs, state.lines,
            state.effOffsetMs, peaksArr, durationMs, style)
        bmp
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, top = 4.dp, bottom = 112.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        KaraokeAiCard(state, onMessage, onPlayFrom = { ms ->
            if (state.baseInfo == null) {
                onMessage("Prima crea o scegli la base")
            } else {
                val target = (ms + state.effTrimStartMs).coerceAtLeast(0L)
                runCatching {
                    player.seekTo(target.toInt())
                    player.start()
                }
                positionMs = ms.coerceAtLeast(0L)
                playing = true
            }
        })
        MainSuiteCard {
            Text("Video karaoke", style = MaterialTheme.typography.titleMedium)
            Text("Base da VoceLibera/AudioLibera o file locale, testo " +
                "sincronizzato da LRCLIB (gratuito, su richiesta) o importato. " +
                "Musixmatch non incluso: richiede chiave personale (futuro). " +
                "Se pubblichi il video, verifica i diritti sul testo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { basePicker.launch(arrayOf("audio/*", "video/*")) }) {
                    Text("Scegli base", maxLines = 1, softWrap = false)
                }
                OutlinedButton(onClick = { guidePicker.launch(arrayOf("audio/*")) }) {
                    Text("Voce guida", maxLines = 1, softWrap = false)
                }
            }
            if (state.importing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Importo la base…", style = MaterialTheme.typography.bodyMedium)
            }
            state.importError?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error)
            }
            state.baseInfo?.let {
                Text("Base: ${it.name} · ${it.summary()}",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {
                    sendKaraokeToKaraokeLibera(ctx, state, onMessage)
                }) {
                    Text("Canta in KaraokeLibera (live/TV)",
                        maxLines = 1, softWrap = false)
                }
                Text("Manda base e voce guida alla serata live: coda " +
                    "cantanti, tonalità, microfono e uscita TV.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.guideName?.let {
                Text("Voce guida: $it", style = MaterialTheme.typography.bodyMedium)
                Text("Volume voce guida: ${(state.guideGain * 100).roundToInt()}%" +
                    if (state.guideGain == 0f) " (esclusa)" else "",
                    style = MaterialTheme.typography.labelLarge)
                Slider(state.guideGain, { state.guideGain = it }, valueRange = 0f..1f)
            }
        }
        // Taglio silenzio/intro proposto, non distruttivo.
        state.intro?.takeIf { it.kind != IntroKind.NESSUNO || it.endMs > 0 }?.let { ia ->
            MainSuiteCard {
                Text("Inizio e coda della base",
                    style = MaterialTheme.typography.titleMedium)
                Text(when (ia.kind) {
                    IntroKind.SILENZIO ->
                        "Silenzio iniziale rilevato: il suono inizia a " +
                            "${"%.1f".format(state.trimStartMs / 1000.0)} s. " +
                            "Posso tagliare l'attesa senza toccare l'originale."
                    IntroKind.INTRO_BASSA ->
                        "Prima del brano c'è un intro a basso volume " +
                            "(picco ${"%.0f".format(ia.introPeakDb)} dB): potrebbe " +
                            "essere musica vera, non la taglio alla cieca. " +
                            "Il taglio proposto rimuove solo il silenzio prima " +
                            "dell'intro (${"%.1f".format(state.trimStartMs / 1000.0)} s)."
                    IntroKind.NESSUNO -> "Nessun silenzio iniziale rilevato."
                } + if (ia.endMs > 0)
                    " Coda silenziosa: fine proposta a " +
                        "${"%.1f".format(state.trimEndMs / 1000.0)} s." else "",
                    style = MaterialTheme.typography.bodyMedium)
                if (state.trimApplied) Text(
                    "Taglio applicato: inizio ${state.trimStartMs} ms" +
                        (if (state.trimEndMs > 0) ", fine ${state.trimEndMs} ms" else "") +
                        ". Offset testo ricalcolato: ${state.effOffsetMs} ms " +
                        "(originale ${state.offsetMs} ms). Anteprima ed export " +
                        "partono dal taglio; l'originale resta intatto.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.trimApplied) Button(onClick = {
                        state.trimApplied = true
                        AppState.addLog("Taglio intro applicato: " +
                            "${state.trimStartMs}..${state.trimEndMs}ms, " +
                            "offset testo ${state.offsetMs}->${state.effOffsetMs}ms")
                    }) { Text("Applica taglio", maxLines = 1, softWrap = false) }
                    else OutlinedButton(onClick = { state.trimApplied = false }) {
                        Text("Mantieni intro", maxLines = 1, softWrap = false)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Inizio", style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = {
                        state.trimStartMs = (state.trimStartMs - 100).coerceAtLeast(0)
                    }) { Text("−100 ms", maxLines = 1, softWrap = false) }
                    Text("${state.trimStartMs} ms",
                        style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { state.trimStartMs += 100 }) {
                        Text("+100 ms", maxLines = 1, softWrap = false)
                    }
                }
                if (ia.endMs > 0) Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Fine", style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = {
                        state.trimEndMs = (state.trimEndMs - 100)
                            .coerceAtLeast(state.trimStartMs + 1000)
                    }) { Text("−100 ms", maxLines = 1, softWrap = false) }
                    Text("${state.trimEndMs} ms",
                        style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { state.trimEndMs += 100 }) {
                        Text("+100 ms", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        // Anteprima sincronizzata.
        MainSuiteCard {
            Text("Anteprima", style = MaterialTheme.typography.titleMedium)
            Image(preview.asImageBitmap(), contentDescription = "Anteprima karaoke",
                Modifier.fillMaxWidth().aspectRatio(outW.toFloat() / outH)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black))
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = {
                    if (state.baseInfo == null) {
                        onMessage("Prima scegli la base"); return@IconButton
                    }
                    if (playing) { player.pause(); playing = false }
                    else {
                        if (player.currentPosition < state.effTrimStartMs)
                            player.seekTo(state.effTrimStartMs.toInt())
                        player.start(); playing = true
                    }
                }) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playing) "Pausa" else "Riproduci",
                        Modifier.size(32.dp))
                }
                Text("${fmtDur(positionMs)} / ${fmtDur(durationMs)}",
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (durationMs > 0) Slider(
                value = positionMs.toFloat(),
                onValueChange = {
                    positionMs = it.toLong()
                    runCatching { player.seekTo(
                        (it.toLong() + state.effTrimStartMs).toInt()) }
                },
                valueRange = 0f..durationMs.toFloat())
            if (state.lines.isNotEmpty()) {
                val lyricNowMs = positionMs + state.effOffsetMs
                val curIdx = currentLineIndex(state.lines, lyricNowMs)
                Text("Riga ora: " + (state.lines.getOrNull(curIdx)?.text
                    ?: "(ingresso, nessuna riga)") +
                    " · prossima: " + (state.lines.getOrNull(curIdx + 1)?.text
                    ?: "—"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Offset testo: " + when {
                    state.offsetMs > 0 -> "+${state.offsetMs} ms · testo ANTICIPATO"
                    state.offsetMs < 0 -> "${state.offsetMs} ms · testo RITARDATO"
                    else -> "0 ms · nessuna correzione"
                } + " (si aggiorna subito, anche in pausa)",
                    style = MaterialTheme.typography.labelLarge)
                Slider(state.offsetMs.toFloat(),
                    { state.offsetMs = it.roundToInt().toLong() },
                    valueRange = -5000f..5000f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        state.offsetMs = (state.offsetMs - 500).coerceAtLeast(-5000)
                    }, Modifier.weight(1f)) {
                        Text("Ritarda −500", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = {
                        state.offsetMs = (state.offsetMs - 100).coerceAtLeast(-5000)
                    }, Modifier.weight(1f)) {
                        Text("−100 ms", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = {
                        state.offsetMs = (state.offsetMs + 100).coerceAtMost(5000)
                    }, Modifier.weight(1f)) {
                        Text("+100 ms", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = {
                        state.offsetMs = (state.offsetMs + 500).coerceAtMost(5000)
                    }, Modifier.weight(1f)) {
                        Text("Anticipa +500", maxLines = 1, softWrap = false) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { state.offsetMs = 0 },
                        Modifier.weight(1f)) {
                        Text("Azzera offset", maxLines = 1, softWrap = false) }
                    Button(onClick = {
                        val first = state.lines.firstOrNull { it.startMs >= 0 }
                        if (first == null || state.baseInfo == null) {
                            onMessage("Serve base e testo con tempi")
                        } else {
                            loopIngress = !loopIngress
                            if (loopIngress) {
                                val start = (first.startMs - state.effOffsetMs - 3000)
                                    .coerceAtLeast(0L)
                                positionMs = start
                                runCatching {
                                    player.seekTo((start + state.effTrimStartMs).toInt())
                                    player.start()
                                }
                                playing = true
                            }
                        }
                    }, Modifier.weight(1.4f)) {
                        Text(if (loopIngress) "Ferma loop ingresso"
                            else "Loop ingresso voce",
                            maxLines = 1, softWrap = false) }
                }
                Text("Usa il loop ingresso: ascolta l'attacco e tocca " +
                    "Anticipa/Ritarda finché la riga si illumina insieme " +
                    "alla voce. Export usa lo stesso offset.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (tapMode) {
                val nextUntimed = state.lines.indexOfFirst { it.startMs < 0 }
                Text(if (nextUntimed >= 0)
                    "Tap-sync: premi al momento giusto per «${state.lines[nextUntimed].text}»"
                    else "Tutte le righe hanno un tempo.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(enabled = nextUntimed >= 0, onClick = {
                    val updated = state.lines.toMutableList()
                    updated[nextUntimed] = updated[nextUntimed]
                        // t testo = posizione + effOffset; quindi start = pos + offset - trim.
                        .copy(startMs = positionMs + state.offsetMs - state.effTrimStartMs)
                    state.lines = updated.sortedBy { it.startMs }
                }) { Text("Segna riga ora", maxLines = 1, softWrap = false) }
            }
        }
        // Testo.
        MainSuiteCard {
            Text("Testo sincronizzato", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(state.title, { state.title = it },
                    label = { Text("Titolo") }, singleLine = true,
                    modifier = Modifier.weight(1f))
                OutlinedTextField(state.artist, { state.artist = it },
                    label = { Text("Artista") }, singleLine = true,
                    modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !searching && state.title.isNotBlank(),
                    onClick = {
                        searching = true
                        scope.launch(Dispatchers.IO) {
                            runCatching { LrcLib.search(state.title, state.artist) }
                                .onSuccess { r ->
                                    withContext(Dispatchers.Main) {
                                        results = r; searching = false
                                        if (r.isEmpty()) onMessage(
                                            "Nessun testo trovato su LRCLIB")
                                    }
                                }
                                .onFailure { e ->
                                    withContext(Dispatchers.Main) {
                                        searching = false
                                        onMessage("Ricerca fallita: ${e.message}")
                                    }
                                }
                        }
                    }) {
                    Icon(Icons.Filled.Search, contentDescription = null,
                        Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (searching) "Cerco…" else "Cerca su LRCLIB",
                        maxLines = 1, softWrap = false)
                }
                OutlinedButton(onClick = {
                    lyricsPicker.launch(arrayOf("text/*", "application/octet-stream"))
                }) { Text("Importa .lrc/.txt", maxLines = 1, softWrap = false) }
            }
            results.forEach { r ->
                val durDiff = if (durationMs > 0 && r.durationSec > 0)
                    abs(r.durationSec - durationMs / 1000.0) else 0.0
                Column(Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(10.dp)) {
                    Text("${r.trackName} — ${r.artistName}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold)
                    Text((if (r.albumName.isNotBlank()) "${r.albumName} · " else "") +
                        "durata ${fmtDur((r.durationSec * 1000).toLong())} · " +
                        if (r.hasSync) "sincronizzato" else "solo testo",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (durDiff > 8) Text(
                        "⚠ Durata diversa dalla base di " +
                            "${durDiff.roundToInt()}s: potrebbe essere un'altra " +
                            "versione (live/remix/radio edit), la sync potrebbe non quadrare.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = {
                        val synced = r.syncedLyrics
                        if (synced != null) {
                            state.lines = parseLrc(synced)
                            state.sourceNote = "Testo LRCLIB sincronizzato " +
                                "(${state.lines.size} righe) — fonte lrclib.net"
                        } else if (r.plainLyrics != null) {
                            state.lines = plainToLines(r.plainLyrics)
                            state.sourceNote = "Testo LRCLIB senza tempi: " +
                                "sincronizzalo con Tap-sync — fonte lrclib.net"
                        }
                        results = emptyList()
                    }) { Text("Usa questo testo", maxLines = 1, softWrap = false) }
                }
            }
            state.sourceNote?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.lines.isNotEmpty()) {
                Text("${state.lines.size} righe · " +
                    "${state.lines.count { it.startMs >= 0 }} con tempo",
                    style = MaterialTheme.typography.bodyMedium)
                Text("Offset testo: ${state.offsetMs} ms — regolalo nella " +
                    "scheda Anteprima qui sopra, dove vedi subito l'effetto " +
                    "(+ anticipa, − ritarda).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        editorText = toLrc(state.lines, state.title,
                            state.artist, state.offsetMs)
                        showEditor = !showEditor
                    }) { Text("Modifica testo", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = { tapMode = !tapMode }) {
                        Text(if (tapMode) "Chiudi tap-sync" else "Tap-sync",
                            maxLines = 1, softWrap = false)
                    }
                }
                if (showEditor) {
                    OutlinedTextField(editorText, { editorText = it },
                        label = { Text("Testo LRC [mm:ss.xx] riga") },
                        modifier = Modifier.fillMaxWidth().height(220.dp))
                    Button(onClick = {
                        val parsed = parseLrc(editorText)
                        if (parsed.isNotEmpty()) {
                            state.lines = parsed
                            state.offsetMs = 0
                            state.sourceNote = "Testo modificato a mano " +
                                "(${parsed.size} righe)"
                            showEditor = false
                        } else {
                            state.lines = plainToLines(editorText)
                            state.sourceNote = "Testo senza tempi: usa Tap-sync"
                            showEditor = false
                        }
                    }) { Text("Applica testo", maxLines = 1, softWrap = false) }
                }
            }
        }
        // Stile ed export.
        MainSuiteCard {
            Text("Stile ed export", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    aspect = "16:9"; quality = "1080p"; ytPreset = true
                }) { Text("Preset YouTube 1080p", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    aspect = "16:9"; quality = "720p"; ytPreset = true
                }) { Text("YouTube 720p", maxLines = 1, softWrap = false) }
            }
            if (ytPreset) Text(
                "Preset YouTube attivo: MP4 H.264/AAC, bitrate consigliati, " +
                    "loudness approssimata a circa -14 LUFS (stima RMS, non " +
                    "misura EBU R128 certificata), picco max -1 dB.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
            if (ytPreset) YoutubeDisclaimer()
            Text("Tonalità karaoke", style = MaterialTheme.typography.titleMedium)
            Text("Traspone base e voce guida nell'export video. La durata " +
                "non cambia, quindi l'offset del testo resta invariato. " +
                "L'anteprima audio qui sopra resta alla tonalità originale: " +
                "la trasposizione si applica all'export.",
                style = MaterialTheme.typography.bodySmall)
            StepperRow("Semitoni (−12…+12)",
                (if (karaokeSemitones > 0) "+" else "") + "$karaokeSemitones st",
                onMinus = { if (karaokeSemitones > -12) karaokeSemitones-- },
                onPlus = { if (karaokeSemitones < 12) karaokeSemitones++ },
                onReset = { karaokeSemitones = 0 },
                minusEnabled = karaokeSemitones > -12,
                plusEnabled = karaokeSemitones < 12)
            if (kotlin.math.abs(karaokeSemitones) >= 7) Text(
                "⚠ Oltre ±7 semitoni gli artefatti si sentono (grana, " +
                    "formante spostato sulla voce guida).",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            ChipRow("Formato", listOf("16:9", "9:16", "1:1"), aspect) { aspect = it }
            val karaokeDims = mapOf("720p" to 1280, "1080p" to 1920,
                "1440p" to 2560, "2160p" to 3840).mapValues { (_, ls) ->
                when (aspect) {
                    "9:16" -> (ls * 9 / 16) to ls
                    "1:1" -> (ls * 9 / 16) to (ls * 9 / 16)
                    else -> ls to (ls * 9 / 16)
                }
            }
            val disabledQuality = karaokeDims.filter { (_, d) ->
                !encoderCapability("video/avc", d.first, d.second,
                    karaokeFps).supports
            }.keys
            val disabledKaraokeFps = listOf(30, 60).filter { f ->
                !encoderCapability("video/avc", outW, outH, f).supports
            }.map { it.toString() }.toSet()
            ChipRow("Qualità", listOf("720p", "1080p", "1440p", "2160p"),
                quality, disabledQuality) { quality = it }
            ChipRow("Fotogrammi al secondo", listOf("30", "60"),
                karaokeFps.toString(), disabledKaraokeFps) {
                karaokeFps = it.toInt() }
            if (disabledQuality.isNotEmpty() ||
                disabledKaraokeFps.isNotEmpty()) {
                val cap = encoderCapability("video/avc")
                Text("Combinazioni disabilitate: l'encoder H.264 " +
                    "${cap.name} arriva a ${cap.maxW}×${cap.maxH}" +
                    (if (cap.maxFps > 0) "@${cap.maxFps}" else "") + ".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Export ${outW}×${outH}@$karaokeFps · bitrate " +
                "${style.videoBitrateKbps} kbps · dimensione stimata ~" +
                fmtSize(((style.videoBitrateKbps + style.audioBitrateKbps)
                    .toLong() * 1000 / 8) * (durationMs / 1000)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (quality in listOf("1440p", "2160p") || karaokeFps >= 60)
                Text("⚠ Export ${quality} a $karaokeFps fps: rendering " +
                    "lungo, telefono caldo e batteria in calo. Meglio " +
                    "alimentato e con spazio libero abbondante. Testo e " +
                    "grafica nascono alla risoluzione scelta: a 4K sono " +
                    "davvero più nitidi, non un upscale.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            ChipRow("Sfondo", listOf("Viola notte", "Blu mare", "Rosso palco",
                "Verde neon"), bgPreset) { bgPreset = it; bgImage = null }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { imagePicker.launch(arrayOf("image/*")) }) {
                    Text("Immagine sfondo", maxLines = 1, softWrap = false)
                }
                if (bgImage != null) Text("Immagine attiva",
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Waveform in basso", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium)
                Switch(showWave, { showWave = it })
            }
            if (exportProgress >= 0f) {
                LinearProgressIndicator(progress = { exportProgress },
                    Modifier.fillMaxWidth())
                Text("Export ${(exportProgress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall)
            }
            exportResult?.let {
                Text("Fatto: $it", style = MaterialTheme.typography.bodyMedium)
                exportFile?.let { f ->
                    OutlinedButton(onClick = { shareFile(ctx, f, "video/mp4") }) {
                        Icon(Icons.Filled.Share, contentDescription = null,
                            Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Condividi video", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(onClick = {
                        shareYouTube(ctx, f,
                            youtubeTitle(state.title, state.artist),
                            youtubeDescription(state.title, state.artist),
                            onMessage)
                    }) { Text("Condividi su YouTube", maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(
                            "YouTube titolo e descrizione",
                            youtubeTitle(state.title, state.artist) + "\n\n" +
                                youtubeDescription(state.title, state.artist)))
                        onMessage("Titolo e descrizione copiati")
                    }) { Text("Copia titolo/descrizione", maxLines = 1, softWrap = false) }
                }
            }
            Text("⚠ La descrizione con crediti NON impedisce Content ID, " +
                "reclami o blocchi: decide sempre il titolare dei diritti. " +
                "Consiglio: carica prima come non in elenco e controlla " +
                "l'esito copyright in YouTube Studio prima di pubblicare.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !exporting && state.basePcm != null,
                    onClick = {
                        requestNotif()
                        state.exporting = true
                        state.exportCancel = false
                        state.exportProgress = 0f
                        // Snapshot parametri: l'export continua fuori
                        // app anche se la schermata viene distrutta.
                        val styleSnap = style
                        val gainSnap = state.guideGain
                        val ytSnap = ytPreset
                        val semiSnap = karaokeSemitones
                        val outWSnap = outW; val outHSnap = outH
                        BackgroundWork.run(ctx, BgKind.KARAOKE,
                            "Export video karaoke " +
                                "${outWSnap}x$outHSnap") { handle ->
                            try {
                                val (file, saved) =
                                    withContext(Dispatchers.IO) {
                                        handle.progress(-1f,
                                            "Preparo audio (base, " +
                                                "guida, mix)…")
                                        val base = state.basePcm!!
                                        val guidePcm = state.guideFile
                                            ?.let { gf ->
                                                decodeAudio(ctx,
                                                    Uri.fromFile(gf),
                                                    state.guideName
                                                        ?: gf.name)
                                            }
                                        if (handle.cancelled ||
                                            state.exportCancel)
                                            throw InterruptedException(
                                                "Annullato")
                                        val mixedFull = mixPcm(base,
                                            guidePcm,
                                            if (guidePcm != null)
                                                gainSnap else 0f)
                                        val mixedNorm = if (ytSnap)
                                            normalizeApproxLufs(mixedFull,
                                                -14.0) else mixedFull
                                        val mixedTrim =
                                            if (state.trimApplied)
                                                trimPcm(mixedNorm,
                                                    state.trimStartMs,
                                                    state.trimEndMs)
                                            else mixedNorm
                                        handle.progress(-1f,
                                            if (semiSnap != 0)
                                                "Trasposizione " +
                                                    "$semiSnap semitoni…"
                                            else "Preparo audio…")
                                        val mixed = pitchShiftPcm(
                                            mixedTrim, semiSnap)
                                        if (handle.cancelled ||
                                            state.exportCancel)
                                            throw InterruptedException(
                                                "Annullato")
                                        val timed = state.lines
                                            .filter { it.startMs >= 0 }
                                        val f = exportKaraoke(ctx, mixed,
                                            timed, state.effOffsetMs,
                                            styleSnap,
                                            onProgress = { p ->
                                                state.exportProgress = p
                                                handle.progress(p,
                                                    "Rendering video " +
                                                        "karaoke…")
                                            },
                                            cancelled = {
                                                handle.cancelled ||
                                                    state.exportCancel })
                                        handle.progress(0.99f,
                                            "Salvataggio in Download…")
                                        val name = (state.title
                                            .ifBlank { "karaoke" }
                                            .replace(
                                                Regex("[^A-Za-z0-9 _-]"),
                                                "").trim()
                                            .ifBlank { "karaoke" }) +
                                            " karaoke.mp4"
                                        f to saveToDownloads(ctx, f,
                                            name, "video/mp4")
                                    }
                                state.exportFile = file
                                state.exportResult = saved
                                onMessage("Video karaoke pronto")
                                BgResult("Salvato in $saved",
                                    file, "video/mp4")
                            } catch (e: Exception) {
                                if (handle.cancelled ||
                                    state.exportCancel) {
                                    onMessage("Export karaoke annullato")
                                    throw InterruptedException("Annullato")
                                }
                                AppState.addLog("Export karaoke " +
                                    "fallito: ${e.message}")
                                onMessage("Export fallito: ${e.message}")
                                throw e
                            } finally {
                                state.exporting = false
                                state.exportProgress = -1f
                            }
                        }
                    }) {
                    Text("Esporta video MP4 ${outW}×${outH}",
                        maxLines = 1, softWrap = false)
                }
                if (exporting) OutlinedButton(onClick = {
                    state.exportCancel = true
                    BackgroundWork.cancelKind(BgKind.KARAOKE)
                }) {
                    Text("Annulla", maxLines = 1, softWrap = false)
                }
            }
            if (state.basePcm == null)
                Text("Scegli prima la base (o inviala da VoceLibera con " +
                    "«Crea video karaoke»).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(24.dp))
    }
}


@Composable
private fun CrashBanner(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val crash by AppState.lastCrash.collectAsState()
    if (crash == null) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("VideoLibera si è chiusa per un errore",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer)
            Text("Il dettaglio è salvato nel log: copialo e invialo, " +
                "così capiamo cosa correggere.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                        "VideoLibera log", AppState.fullLogText()))
                    onMessage("Log copiato")
                }) { Text("Copia log", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "VideoLibera log errore")
                        putExtra(Intent.EXTRA_TEXT, AppState.fullLogText())
                    }
                    runCatching {
                        ctx.startActivity(Intent.createChooser(send, "Invia log"))
                    }.onFailure { onMessage("Condivisione fallita: ${it.message}") }
                }) { Text("Condividi log", maxLines = 1, softWrap = false) }
                TextButton(onClick = { AppState.dismissCrash() }) {
                    Text("Chiudi", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}


@Composable
private fun YoutubeDisclaimer() {
    Text("⚠ Copyright: crediti e descrizione non impediscono Content ID, " +
        "reclami o blocchi — decide il titolare dei diritti. Carica prima " +
        "come non in elenco e controlla l'esito in YouTube Studio.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
}

private fun youtubeTitle(title: String, artist: String): String {
    val t = title.ifBlank { "Karaoke" }
    return if (artist.isBlank()) "$t (base karaoke)"
           else "$artist - $t (base karaoke)"
}

private fun youtubeDescription(title: String, artist: String): String {
    val credit = listOf(artist, title).filter { it.isNotBlank() }
        .joinToString(" - ").ifBlank { "Brano originale" }
    return "Base karaoke di: $credit\n\n" +
        "Video realizzato per uso personale e non commerciale, " +
        "senza monetizzazione.\n" +
        "Tutti i diritti sul brano, sul testo e sulla registrazione " +
        "originale appartengono ai rispettivi proprietari (artista, " +
        "autori ed editori).\n" +
        "Se sei il titolare dei diritti e desideri la rimozione di " +
        "questo video, contattami e lo rimuoverò prontamente."
}

private fun shareYouTube(ctx: Context, file: File, title: String,
                         description: String, onMessage: (String) -> Unit) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "video/*"
        setPackage("com.google.android.youtube")
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, title)
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, description)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = android.content.ClipData.newRawUri(title, uri)
    }
    runCatching { ctx.startActivity(intent) }
        .onSuccess { AppState.addLog("Condivisione YouTube avviata: $title") }
        .onFailure {
            AppState.addLog("App YouTube non disponibile, share normale: ${it.message}")
            onMessage("App YouTube non trovata: uso la condivisione normale")
            shareFile(ctx, file, "video/mp4")
        }
}

/** Loudness approssimata: RMS verso target dBFS, picco limitato a -1 dB.
 *  Stima dichiarata, non misura LUFS EBU R128 certificata. */
private fun normalizeApproxLufs(a: PcmAudio, targetDb: Double): PcmAudio {
    if (a.data.isEmpty()) return a
    var sum = 0.0; var peak = 0f
    for (v in a.data) { sum += v.toDouble() * v; if (abs(v) > peak) peak = abs(v) }
    val rms = kotlin.math.sqrt(sum / a.data.size)
    if (rms <= 1e-9 || peak <= 0f) return a
    val target = Math.pow(10.0, targetDb / 20.0)
    var gain = (target / rms).toFloat()
    val maxGain = 0.891f / peak
    if (gain > maxGain) gain = maxGain
    AppState.addLog("Loudness approssimata YouTube: RMS " +
        "${"%.1f".format(20 * kotlin.math.log10(rms))} dB -> target " +
        "$targetDb dB, guadagno ${"%.2f".format(gain)}x")
    if (abs(gain - 1f) < 0.01f) return a
    val out = FloatArray(a.data.size) { a.data[it] * gain }
    return a.copy(data = out)
}
