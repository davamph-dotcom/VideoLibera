package com.davide.videolibera.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.BgKind
import com.davide.videolibera.media.BgResult
import com.davide.videolibera.media.KaraokeProject
import com.davide.videolibera.media.KaraokeTimerSettings
import com.davide.videolibera.media.TimerPosition
import com.davide.videolibera.media.displayName
import com.davide.videolibera.media.effectiveConfidence
import com.davide.videolibera.media.fmtDur
import com.davide.videolibera.media.isDubbia
import com.davide.videolibera.media.karaokeProjectToJson
import com.davide.videolibera.media.nudgeLine
import com.davide.videolibera.media.parseKaraokeProject
import com.davide.videolibera.media.replaceLineText
import com.davide.videolibera.media.toLrc
import com.davide.videolibera.server.ServerPrefs
import com.davide.videolibera.server.classifyServerUrl
import com.davide.videolibera.server.routeLabel
import com.davide.videolibera.server.runKaraokeAiOnServer
import com.davide.videolibera.server.serverHostLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Campi Karaoke IA in sessione (v2.6.0): canzone scelta, lingua,
 * testo incollato e correzione in corso restano cambiando sezione
 * e tornando; il consenso resta un dialogo locale, mai persistito.
 */
private object KaraokeAiSession {
    val songUriState = mutableStateOf<Uri?>(null)
    val songNameState = mutableStateOf<String?>(null)
    val languageState = mutableStateOf("Automatico")
    val lyricsTextState = mutableStateOf("")
    val showLyricsFieldState = mutableStateOf(false)
    val audioModeState = mutableStateOf("Base + voce guida")
    val allowModelDownloadState = mutableStateOf(false)
    val editIndexState = mutableStateOf(-1)
    val editTextState = mutableStateOf("")
}

/**
 * Scheda "Crea da canzone completa": canzone originale -> Server casa
 * separa voce/base, trascrive il canto parola per parola e restituisce
 * progetto sincronizzato; qui consenso, progresso per fasi, timer,
 * editor di correzione frasi ed export LRC avanzato/JSON.
 */
@Composable
internal fun KaraokeAiCard(
    state: KaraokeState,
    onMessage: (String) -> Unit,
    onPlayFrom: (Long) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var songUri by KaraokeAiSession.songUriState
    var songName by KaraokeAiSession.songNameState
    var language by KaraokeAiSession.languageState
    var lyricsText by KaraokeAiSession.lyricsTextState
    var showLyricsField by KaraokeAiSession.showLyricsFieldState
    var audioMode by KaraokeAiSession.audioModeState
    var allowModelDownload by KaraokeAiSession.allowModelDownloadState
    var showConsent by remember { mutableStateOf(false) }
    var editIndex by KaraokeAiSession.editIndexState
    var editText by KaraokeAiSession.editTextState

    // Timer pallini: scelta ricordata tra riavvii (default Sinistra/Auto).
    LaunchedEffect(Unit) {
        val sp = ctx.getSharedPreferences("videolibera",
            android.content.Context.MODE_PRIVATE)
        val pos = TimerPosition.entries.firstOrNull {
            it.name == sp.getString("karaoke_timer_pos", null)
        } ?: TimerPosition.SINISTRA
        state.timerSettings = state.timerSettings.copy(
            position = pos,
            windowMs = sp.getLong("karaoke_timer_window", 0L))
    }
    fun saveTimer() {
        ctx.getSharedPreferences("videolibera",
            android.content.Context.MODE_PRIVATE).edit()
            .putString("karaoke_timer_pos",
                state.timerSettings.position.name)
            .putLong("karaoke_timer_window",
                state.timerSettings.windowMs)
            .apply()
    }

    val songPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            songUri = uri
            songName = displayName(ctx, uri)
            if (state.title.isBlank()) {
                state.title = songName.orEmpty()
                    .substringBeforeLast('.').trim()
            }
        }
    }
    val lyricsPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("File vuoto")
            }.onSuccess { text ->
                withContext(Dispatchers.Main) {
                    lyricsText = text
                    showLyricsField = true
                    onMessage("Testo importato: verrà mappato sui tempi IA")
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    onMessage("Testo non leggibile: ${it.message}")
                }
            }
        }
    }

    fun startAiJob() {
        val uri = songUri ?: run {
            onMessage("Prima scegli la canzone completa"); return
        }
        if (!ServerPrefs.configured(ctx)) {
            onMessage("Server casa non configurato: ingranaggio → " +
                "Server casa (URL e token dal TXT sul Desktop)")
            return
        }
        val langCode = when (language) {
            "Italiano" -> "it"
            "Inglese" -> "en"
            else -> "auto"
        }
        val modeSnap = audioMode
        state.aiRunning = true
        state.aiCancel = false
        state.aiError = null
        state.aiProgress = 0f
        state.aiPhase = "Avvio…"
        BackgroundWork.run(ctx, BgKind.KARAOKE_IA,
            "Karaoke IA: ${songName ?: "canzone"}", tab = "karaoke") { handle ->
            try {
                val result = runKaraokeAiOnServer(
                    ctx = ctx,
                    sourceUri = uri,
                    filename = songName ?: "canzone",
                    language = langCode,
                    lyricsText = lyricsText.trim(),
                    title = state.title,
                    artist = state.artist,
                    allowModelDownload = allowModelDownload,
                    cancelled = { handle.cancelled || state.aiCancel },
                    onProgress = { p, phase ->
                        state.aiProgress = p
                        state.aiPhase = phase
                        handle.progress(p, phase)
                    },
                )
                state.aiEngine = result.engineLabel
                val projectText = result.files["progetto.json"]
                    ?.readText() ?: throw IllegalStateException(
                    "progetto.json mancante nella risposta del server")
                val project = parseKaraokeProject(projectText)
                if (project.lines.isEmpty()) throw IllegalStateException(
                    "Il server non ha trovato frasi cantate nella traccia")
                state.aiProject = project
                state.lines = project.lines
                state.offsetMs = 0
                if (project.title.isNotBlank()) state.title = project.title
                if (project.artist.isNotBlank()) state.artist = project.artist
                state.sourceNote = "Karaoke IA (${result.engineLabel}): " +
                    "${project.lines.size} frasi, " +
                    "${project.lines.sumOf { it.words.size }} parole · " +
                    when (project.alignment) {
                        "testo-fornito-mappato" ->
                            "testo fornito mappato sui tempi della " +
                                "trascrizione (non allineamento acustico)"
                        else -> "testo trascritto dall'IA, da verificare"
                    }
                // Audio finale secondo la scelta: base, originale o
                // base con voce guida regolabile.
                handle.progress(0.99f, "Preparo base e anteprima…")
                val baseFile = result.files["base.wav"]
                val voiceFile = result.files["voce.wav"]
                when (modeSnap) {
                    "Originale" -> {
                        state.loadBase(ctx, uri, state.title, state.artist)
                        state.guideFile = null
                        state.guideName = null
                        state.guideGain = 0f
                    }
                    else -> {
                        if (baseFile != null) state.loadBase(
                            ctx, Uri.fromFile(baseFile),
                            state.title, state.artist)
                        if (voiceFile != null) {
                            state.guideFile = voiceFile
                            state.guideName = "Voce separata (guida)"
                        }
                        state.guideGain =
                            if (modeSnap == "Base") 0f else 0.25f
                    }
                }
                // Il taglio intro automatico falserebbe i tempi IA:
                // mai applicato da solo su un progetto sincronizzato.
                state.trimApplied = false
                saveKaraokeProjectLocal(ctx, state)
                onMessage("Karaoke IA pronto: controlla frasi e anteprima")
                BgResult("Karaoke IA pronto: ${project.lines.size} frasi " +
                    "sincronizzate (${result.engineLabel})")
            } catch (e: Exception) {
                if (handle.cancelled || state.aiCancel) {
                    state.aiError = "Karaoke IA annullato"
                    onMessage("Karaoke IA annullato")
                    throw InterruptedException("Annullato")
                }
                state.aiError = e.message
                AppState.addLog("Karaoke IA fallito: ${e.message}")
                onMessage("Karaoke IA fallito: ${e.message}")
                throw e
            } finally {
                state.aiRunning = false
                state.aiProgress = -1f
                state.aiPhase = null
            }
        }
    }

    MainSuiteCard {
        Text("Crea da canzone completa (IA)",
            style = MaterialTheme.typography.titleMedium)
        Text("Carica la canzone originale con cantante e base: il " +
            "Server casa separa voce e base, ascolta il canto e " +
            "sincronizza il testo parola per parola, senza cercare " +
            "in un database. Poi correggi le frasi dubbie qui sotto " +
            "ed esporta il video come sempre.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                songPicker.launch(arrayOf("audio/*", "video/*"))
            }) { Text("Scegli canzone", maxLines = 1, softWrap = false) }
            OutlinedButton(onClick = {
                lyricsPicker.launch(arrayOf("text/*",
                    "application/octet-stream"))
            }) { Text("Testo .txt", maxLines = 1, softWrap = false) }
        }
        songName?.let {
            Text("Canzone: $it", style = MaterialTheme.typography.bodyMedium)
        }
        ChipRow("Lingua del canto",
            listOf("Automatico", "Italiano", "Inglese"), language) {
            language = it
        }
        ChipRow("Audio nel video finale",
            listOf("Base", "Originale", "Base + voce guida"), audioMode) {
            audioMode = it
        }
        if (audioMode == "Base + voce guida") {
            Text("Volume voce guida: " +
                "${(state.guideGain * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge)
            Slider(state.guideGain, { state.guideGain = it },
                valueRange = 0f..1f)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ho il testo della canzone (facoltativo, più preciso)",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium)
            Switch(showLyricsField, { showLyricsField = it })
        }
        if (showLyricsField) {
            OutlinedTextField(lyricsText, { lyricsText = it },
                label = { Text("Testo completo, una frase per riga") },
                modifier = Modifier.fillMaxWidth().height(160.dp))
            Text("Con il testo fornito, l'IA lo mappa sui tempi della " +
                "trascrizione: parole giuste, tempi stimati dalla voce. " +
                "Non è un allineamento acustico forzato.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Timer pallini prima delle frasi.
        ChipRow("Timer prima della frase",
            TimerPosition.entries.map { it.label },
            state.timerSettings.position.label) { label ->
            val pos = TimerPosition.entries.first { it.label == label }
            state.timerSettings = state.timerSettings.copy(position = pos)
            saveTimer()
        }
        ChipRow("Durata timer", listOf("Auto", "2 s", "3 s", "4 s"),
            when (state.timerSettings.windowMs) {
                2000L -> "2 s"; 3000L -> "3 s"; 4000L -> "4 s"
                else -> "Auto"
            }) { label ->
            state.timerSettings = state.timerSettings.copy(
                windowMs = when (label) {
                    "2 s" -> 2000L; "3 s" -> 3000L; "4 s" -> 4000L
                    else -> 0L
                })
            saveTimer()
        }
        Text("Quattro pallini si riempiono con fluidità prima " +
            "dell'attacco, solo nelle pause abbastanza lunghe.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Consenti al server di scaricare i modelli IA " +
                "(solo la prima volta, restano sul notebook)",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium)
            Switch(allowModelDownload, { allowModelDownload = it })
        }
        if (state.aiRunning) {
            if (state.aiProgress >= 0f) {
                LinearProgressIndicator(
                    progress = { state.aiProgress.coerceIn(0f, 1f) },
                    Modifier.fillMaxWidth())
                Text("Karaoke IA ${(state.aiProgress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.aiPhase?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = {
                state.aiCancel = true
                BackgroundWork.cancelKind(BgKind.KARAOKE_IA)
            }) { Text("Annulla karaoke IA", maxLines = 1, softWrap = false) }
        } else {
            Button(enabled = songUri != null, onClick = {
                if (!ServerPrefs.configured(ctx)) {
                    onMessage("Server casa non configurato: " +
                        "ingranaggio → Server casa (URL e token dal " +
                        "TXT sul Desktop)")
                } else showConsent = true
            }) {
                Text("Crea karaoke con IA sul Server casa",
                    maxLines = 1, softWrap = false)
            }
            if (songUri == null) Text(
                "Scegli prima la canzone completa.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.aiEngine?.let {
            Text("Motore usato: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
        }
        state.aiError?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error)
            Text("Controlla: notebook acceso e sveglio, server " +
                "aggiornato con modulo karaoke IA, stessa rete o " +
                "Tailscale attivo. Nessun ripiego silenzioso: senza " +
                "server la canzone non viene elaborata.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    // Editor correzione frasi del progetto IA.
    if (state.aiProject != null && state.lines.isNotEmpty()) {
        MainSuiteCard {
            Text("Correggi frasi e tempi",
                style = MaterialTheme.typography.titleMedium)
            val dubbie = state.lines.count { it.isDubbia }
            Text("${state.lines.size} frasi · " +
                "${state.lines.sumOf { it.words.size }} parole" +
                if (dubbie > 0) " · $dubbie frasi dubbie evidenziate"
                else " · nessuna frase dubbia",
                style = MaterialTheme.typography.bodyMedium)
            Text("Tocca una frase per ascoltarla da 2 secondi prima; " +
                "correggi testo o sposta i tempi. L'offset globale " +
                "si regola nell'Anteprima qui sotto.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.lines.forEachIndexed { index, line ->
                val conf = line.effectiveConfidence
                Column(Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (line.isDubbia)
                            MaterialTheme.colorScheme.errorContainer
                        else MaterialTheme.colorScheme.surfaceContainer)
                    .clickable {
                        onPlayFrom((line.startMs + state.offsetMs - 2000)
                            .coerceAtLeast(0L))
                    }
                    .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${fmtDur(line.startMs)} · ${line.text}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (line.isDubbia) FontWeight.Bold
                            else FontWeight.Normal)
                    Text(buildString {
                        append("fine ${fmtDur(line.endMs.coerceAtLeast(line.startMs))}")
                        if (conf >= 0f)
                            append(" · confidenza ${(conf * 100).roundToInt()}%")
                        if (line.isDubbia) append(" · da verificare")
                    }, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            updateAiLine(state, index,
                                nudgeLine(line, -300))
                        }) { Text("−0,3 s", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = {
                            updateAiLine(state, index,
                                nudgeLine(line, -100))
                        }) { Text("−0,1", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = {
                            updateAiLine(state, index,
                                nudgeLine(line, 100))
                        }) { Text("+0,1", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = {
                            updateAiLine(state, index,
                                nudgeLine(line, 300))
                        }) { Text("+0,3 s", maxLines = 1, softWrap = false) }
                    }
                    if (editIndex == index) {
                        OutlinedTextField(editText, { editText = it },
                            label = { Text("Testo frase") },
                            modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                updateAiLine(state, index,
                                    replaceLineText(line, editText))
                                editIndex = -1
                                scope.launch(Dispatchers.IO) {
                                    saveKaraokeProjectLocal(ctx, state)
                                }
                                onMessage("Frase corretta e progetto salvato")
                            }) {
                                Text("Applica", maxLines = 1, softWrap = false)
                            }
                            TextButton(onClick = { editIndex = -1 }) {
                                Text("Annulla")
                            }
                        }
                    } else {
                        OutlinedButton(onClick = {
                            editIndex = index
                            editText = line.text
                        }) {
                            Text("Modifica testo frase",
                                maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        val files = saveKaraokeProjectLocal(ctx, state)
                        withContext(Dispatchers.Main) {
                            if (files != null) shareFile(
                                ctx, files.first, "text/plain")
                            else onMessage("Progetto non salvabile")
                        }
                    }
                }) { Text("Condividi LRC avanzato",
                    maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        val files = saveKaraokeProjectLocal(ctx, state)
                        withContext(Dispatchers.Main) {
                            if (files != null) shareKaraokeProject(
                                ctx, files.first, files.second, onMessage)
                            else onMessage("Progetto non salvabile")
                        }
                    }
                }) { Text("LRC + JSON a KaraokeLibera",
                    maxLines = 1, softWrap = false) }
            }
            Text("Il progetto corretto resta salvato sul telefono " +
                "(cartella interna karaoke_ia) e i file condivisi " +
                "portano tempi parola per parola.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (showConsent) {
        val url = ServerPrefs.url(ctx)
        AlertDialog(
            onDismissRequest = { showConsent = false },
            title = { Text("Inviare la canzone al Server casa?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Destinazione: ${serverHostLabel(url)} " +
                        "(${routeLabel(classifyServerUrl(url))})")
                    Text("File: ${songName ?: "canzone"} · lingua $language" +
                        if (lyricsText.isNotBlank())
                            " · con testo fornito da mappare" else "")
                    Text("Il notebook separa voce e base e trascrive " +
                        "il canto. La canzone resta sul tuo server " +
                        "di casa e il job viene cancellato a fine " +
                        "lavoro." +
                        if (allowModelDownload)
                            " Hai consentito anche il download dei " +
                                "modelli IA sul notebook (solo prima volta)."
                        else "")
                }
            },
            confirmButton = {
                Button(onClick = {
                    showConsent = false
                    startAiJob()
                }) { Text("Invia e crea karaoke") }
            },
            dismissButton = {
                TextButton(onClick = { showConsent = false }) {
                    Text("Annulla")
                }
            },
        )
    }
}

private fun updateAiLine(state: KaraokeState, index: Int,
                         newLine: com.davide.videolibera.media.LyricLine) {
    val updated = state.lines.toMutableList()
    if (index !in updated.indices) return
    updated[index] = newLine
    state.lines = updated.sortedBy { it.startMs }
    state.aiProject = state.aiProject?.copy(lines = state.lines)
}

/** Salva progetto corretto (LRC avanzato + JSON) in filesDir/karaoke_ia. */
internal fun saveKaraokeProjectLocal(
    ctx: Context, state: KaraokeState,
): Pair<File, File>? {
    val project = state.aiProject ?: return null
    return runCatching {
        val dir = File(ctx.filesDir, "karaoke_ia").apply { mkdirs() }
        val base = (state.title.ifBlank { "karaoke" })
            .replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim()
            .ifBlank { "karaoke" }
        val lrc = File(dir, "$base.lrc")
        val json = File(dir, "$base-progetto.json")
        lrc.writeText(toLrc(state.lines, state.title, state.artist,
            state.offsetMs))
        json.writeText(karaokeProjectToJson(
            project.copy(lines = state.lines, title = state.title,
                artist = state.artist)))
        AppState.addLog("Progetto karaoke IA salvato: ${lrc.name}, ${json.name}")
        lrc to json
    }.onFailure {
        AppState.addLog("Salvataggio progetto karaoke IA fallito: ${it.message}")
    }.getOrNull()
}

private fun shareKaraokeProject(ctx: Context, lrc: File, json: File,
                                onMessage: (String) -> Unit) {
    val uris = arrayListOf(
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", lrc),
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", json),
    )
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "text/plain"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = android.content.ClipData.newRawUri(lrc.name, uris[0])
            .apply { addItem(android.content.ClipData.Item(uris[1])) }
        if (ctx.packageManager.getLaunchIntentForPackage(
                "com.davide.karaokelibera") != null) {
            setPackage("com.davide.karaokelibera")
        }
    }
    runCatching {
        if (intent.`package` != null) ctx.startActivity(intent)
        else ctx.startActivity(Intent.createChooser(intent,
            "Condividi progetto karaoke"))
    }.onFailure {
        onMessage("Condivisione progetto fallita: ${it.message}")
    }
}
