package com.davide.videolibera.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.davide.videolibera.AppState
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.BgHandle
import com.davide.videolibera.media.BgKind
import com.davide.videolibera.media.BgResult
import com.davide.videolibera.media.DownloadCancelled
import com.davide.videolibera.media.DownloadEngine
import com.davide.videolibera.media.YouTube
import com.davide.videolibera.media.YouTubeUrl
import com.davide.videolibera.media.YtFormat
import com.davide.videolibera.media.YtKind
import com.davide.videolibera.media.YtVideo
import com.davide.videolibera.media.fmtDur
import com.davide.videolibera.media.fmtSize
import com.davide.videolibera.media.saveToDownloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File

/** Stato sezione Scarica: vive in App, sopravvive al cambio scheda. */
class DownloadState {
    var link by mutableStateOf("")
    var analyzing by mutableStateOf(false)
    var video by mutableStateOf<YtVideo?>(null)
    var error by mutableStateOf<String?>(null)
    var selectedVideo by mutableStateOf<YtFormat?>(null)
    var selectedAudio by mutableStateOf<YtFormat?>(null) // null = automatico
    var mode by mutableStateOf("Video + audio")
    var hdrFilter by mutableStateOf("Tutti")
    var downloading by mutableStateOf(false)
    var phase by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var progressText by mutableStateOf("")
    var result by mutableStateOf<String?>(null)
    var resultFile by mutableStateOf<File?>(null)
    var resultIsVideo by mutableStateOf(false)
    @Volatile var cancelRequested = false
    var job: Job? = null
    var incomingStamp = 0L
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadScreen(
    state: DownloadState,
    incomingLink: String?,
    incomingAutoAnalyze: Boolean,
    incomingStamp: Long,
    onMessage: (String) -> Unit,
    onConvert: (File, Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val requestNotif = rememberNotifPermissionRequester(onMessage)

    fun analyze() {
        val id = YouTubeUrl.extractVideoId(state.link)
        if (id == null) {
            state.error = "Link YouTube non riconosciuto. Incolla un link " +
                "youtube.com/watch, youtu.be, /shorts/ o /live/."
            AppState.addLog("Analisi rifiutata: link non YouTube " +
                "(${YouTubeUrl.redact(state.link.trim())})")
            return
        }
        if (state.analyzing || state.downloading) return
        requestNotif()
        state.analyzing = true
        state.error = null
        state.result = null
        state.resultFile = null
        state.job = BackgroundWork.run(ctx, BgKind.DOWNLOAD,
            "Analisi link YouTube") { handle ->
            try {
                handle.progress(-1f, "Cerco i formati disponibili…")
                val v = withContext(Dispatchers.IO) { YouTube.analyze(id) }
                state.video = v
                state.selectedVideo = v.videoFormats.firstOrNull()
                state.selectedAudio = null
                state.hdrFilter = "Tutti"
                state.mode = "Video + audio"
                onMessage("Formati trovati: ${v.videoFormats.size} video, " +
                    "${v.audioFormats.size} audio")
                BgResult("Formati trovati per \"${v.title}\": " +
                    "${v.videoFormats.size} video, " +
                    "${v.audioFormats.size} audio. Tocca per scegliere " +
                    "e scaricare.")
            } catch (e: Exception) {
                if (handle.cancelled)
                    throw InterruptedException("Annullato")
                state.video = null
                state.error = e.message ?: "Analisi fallita"
                throw e
            } finally {
                state.analyzing = false
            }
        }
    }

    LaunchedEffect(incomingStamp) {
        if (incomingStamp != 0L && incomingStamp != state.incomingStamp &&
            !incomingLink.isNullOrBlank()) {
            state.incomingStamp = incomingStamp
            state.link = incomingLink
            AppState.addLog("Link ricevuto da condivisione: " +
                YouTubeUrl.redact(incomingLink))
            if (incomingAutoAnalyze) analyze()
            else state.error = "Testo ricevuto senza link YouTube " +
                "riconoscibile: controlla e premi Analizza."
        }
    }

    fun startDownload() {
        val v = state.video ?: return
        val video = if (state.mode == "Solo audio") null
                    else state.selectedVideo
        val audio = when {
            state.mode == "Solo video" -> null
            video?.kind == YtKind.MUXED -> null
            else -> state.selectedAudio
                ?: video?.let { YouTube.bestAudioFor(it, v.audioFormats) }
                ?: v.audioFormats.maxByOrNull { it.bitrateBps }
        }
        if (video == null && audio == null) {
            state.error = "Seleziona almeno un formato."
            return
        }
        state.downloading = true
        state.cancelRequested = false
        state.error = null
        state.result = null
        state.resultFile = null
        state.progress = 0f
        requestNotif()
        val plan = YouTube.mergePlan(video, audio)
        AppState.addLog("Download richiesto: video=" +
            (video?.let { "itag${it.itag} ${it.resLabel} ${it.codecLabel}" +
                if (it.hdr) " ${it.hdrLabel}" else "" } ?: "-") +
            " audio=" + (audio?.let { "itag${it.itag} ${it.codecLabel} " +
                "${it.bitrateBps / 1000}kbps" } ?: "-") +
            " piano=${plan.note}")
        state.job = BackgroundWork.run(ctx, BgKind.DOWNLOAD,
            "Download: ${v.title}") { handle ->
            try {
                val out = withContext(Dispatchers.IO) {
                    downloadAndSave(ctx, state, v, video, audio, plan,
                        handle)
                }
                state.result = out.first
                state.resultFile = out.second
                state.resultIsVideo = video != null
                onMessage("Download completato")
                BgResult(out.first, out.second, out.third)
            } catch (e: DownloadCancelled) {
                state.error = "Download annullato. Il file parziale è " +
                    "conservato: riscaricando lo stesso formato riprende " +
                    "da dove era arrivato."
                AppState.addLog("Download annullato dall'utente")
                throw e
            } catch (e: Exception) {
                if (handle.cancelled || state.cancelRequested) {
                    state.error = "Download annullato. Il file " +
                        "parziale è conservato: riscaricando lo stesso " +
                        "formato riprende da dove era arrivato."
                    throw InterruptedException("Annullato")
                }
                state.error = e.message ?: "Download fallito"
                AppState.addLog("Download fallito: " +
                    "${e.javaClass.simpleName}: ${e.message}")
                throw e
            } finally {
                state.downloading = false
                state.phase = ""
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, top = 4.dp, bottom = 112.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {

        Text("Scarica da YouTube",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold)
        Text("Incolla un link o condividilo da un'altra app " +
            "(Condividi → Scarica con VideoLibera). Scegli risoluzione, " +
            "codec e HDR/SDR tra i formati reali del video, fino alla " +
            "massima disponibile.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        // Disclaimer sempre visibile.
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Text("Scarica solo contenuti tuoi, con licenza libera o per " +
                "uso personale consentito, rispettando copyright e " +
                "termini di YouTube. VideoLibera non usa account né " +
                "cookie e non aggira DRM, login, limiti di età o " +
                "restrizioni geografiche: se YouTube li richiede, " +
                "vedrai un errore chiaro.",
                Modifier.padding(14.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
        }

        DlCard {
            OutlinedTextField(
                value = state.link,
                onValueChange = { state.link = it },
                label = { Text("Link YouTube") },
                placeholder = { Text("https://youtu.be/…") },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.analyzing && !state.downloading,
                singleLine = false, maxLines = 3)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { analyze() },
                    enabled = !state.analyzing && !state.downloading &&
                        state.link.isNotBlank()) {
                    Icon(Icons.Filled.Search, contentDescription = null)
                    Text(" Analizza formati")
                }
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    val t = cm.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(ctx)?.toString()
                    if (!t.isNullOrBlank()) {
                        state.link = t.trim()
                        AppState.addLog("Link incollato dagli appunti")
                    } else onMessage("Appunti vuoti")
                }, enabled = !state.downloading) {
                    Icon(Icons.Filled.ContentPaste, contentDescription = null)
                    Text(" Incolla")
                }
            }
            if (state.analyzing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Analisi dei formati in corso…",
                    style = MaterialTheme.typography.bodySmall)
            }
        }

        state.error?.let { err ->
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(err, Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

        state.video?.let { v ->
            DlCard {
                Text(v.title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(listOfNotNull(v.uploader,
                    "durata ${fmtDur(v.durationSec * 1000)}",
                    if (v.ageLimit > 0) "limite età ${v.ageLimit}+" else null,
                    "${v.videoFormats.size} formati video · " +
                    "${v.audioFormats.size} audio").joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!v.hasHdr) Text(
                    "Nessun formato HDR restituito da YouTube per questo " +
                    "video: sono disponibili solo formati SDR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Text("Formati HDR disponibili (" +
                    v.videoFormats.filter { it.hdr }.joinToString(", ") {
                        "${it.resLabel} ${it.hdrLabel}" } +
                    "): usa il filtro Solo HDR per vederli, Solo SDR " +
                    "per escluderli.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary)
            }

            DlCard {
                Text("Cosa scaricare",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Video + audio", "Solo video", "Solo audio")
                        .forEach { m ->
                            FilterChip(selected = state.mode == m,
                                onClick = { state.mode = m },
                                enabled = !state.downloading,
                                label = { Text(m) })
                        }
                }
                if (state.mode != "Solo audio") {
                    Text("Qualità video",
                        style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Tutti", "Solo HDR", "Solo SDR").forEach { f ->
                            FilterChip(selected = state.hdrFilter == f,
                                onClick = { state.hdrFilter = f },
                                enabled = !state.downloading,
                                label = { Text(f) })
                        }
                        TextButton(onClick = {
                            val pool = filteredFormats(state, v)
                            pool.firstOrNull()?.let { state.selectedVideo = it }
                        }, enabled = !state.downloading) {
                            Text("Massima qualità")
                        }
                    }
                    val shown = filteredFormats(state, v)
                    if (shown.isEmpty()) Text(
                        "Nessun formato ${state.hdrFilter.lowercase()} " +
                        "per questo video.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    shown.forEach { f ->
                        FormatRow(f, selected = state.selectedVideo?.itag == f.itag &&
                            state.selectedVideo?.kind == f.kind,
                            enabled = !state.downloading) {
                            state.selectedVideo = f
                        }
                    }
                }
                if (state.mode != "Solo video" &&
                    state.selectedVideo?.kind != YtKind.MUXED) {
                    Text("Audio abbinato",
                        style = MaterialTheme.typography.labelLarge)
                    val auto = state.selectedVideo?.let {
                        YouTube.bestAudioFor(it, v.audioFormats) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = state.selectedAudio == null,
                            onClick = { state.selectedAudio = null },
                            enabled = !state.downloading)
                        Text("Automatico: migliore compatibile" +
                            (auto?.let { " (${it.codecLabel} " +
                                "${it.bitrateBps / 1000} kbps)" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    v.audioFormats.forEach { a ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = state.selectedAudio?.itag == a.itag &&
                                    state.selectedAudio?.audioTrackName ==
                                        a.audioTrackName,
                                onClick = { state.selectedAudio = a },
                                enabled = !state.downloading)
                            Column {
                                Text("${a.codecLabel} · " +
                                    "${a.bitrateBps / 1000} kbps" +
                                    (a.audioTrackName?.let { " · $it" } ?: "") +
                                    (a.audioLocale?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(sizeLabel(a),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant)
                            }
                        }
                    }
                }
                if (state.selectedVideo?.kind == YtKind.MUXED &&
                    state.mode != "Solo audio")
                    Text("Formato combinato: audio già incluso, nessuna " +
                        "unione necessaria.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)

                val video = if (state.mode == "Solo audio") null
                            else state.selectedVideo
                val audio = when {
                    state.mode == "Solo video" -> null
                    video?.kind == YtKind.MUXED -> null
                    else -> state.selectedAudio
                        ?: video?.let { YouTube.bestAudioFor(it, v.audioFormats) }
                        ?: v.audioFormats.maxByOrNull { it.bitrateBps }
                }
                val plan = YouTube.mergePlan(video, audio)
                val totalSize = (video?.sizeBytes ?: 0) + (audio?.sizeBytes ?: 0)
                Text(plan.note + " · totale " +
                    (if (totalSize > 0) fmtSize(totalSize) else "dimensione ignota") +
                    " · salvataggio in Download/VideoLibera",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (state.downloading) {
                    Text(state.phase,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text(state.progressText,
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = {
                        state.cancelRequested = true
                        BackgroundWork.cancelKind(BgKind.DOWNLOAD)
                        AppState.addLog("Annullamento download richiesto")
                    }) { Text("Annulla download") }
                } else {
                    Button(onClick = { startDownload() },
                        enabled = video != null || audio != null,
                        modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text(" Scarica")
                    }
                }
            }
        }

        state.result?.let { res ->
            DlCard {
                Text("Fatto", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(res, style = MaterialTheme.typography.bodyMedium)
                if (state.resultIsVideo && state.resultFile != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            onConvert(state.resultFile!!, false) }) {
                            Text("Converti")
                        }
                        OutlinedButton(onClick = {
                            onConvert(state.resultFile!!, true) }) {
                            Text("Preset TV Box 1080p")
                        }
                    }
                    Text("Converti apre il file nel Convertitore già " +
                        "precompilato; Preset TV Box applica subito MP4 " +
                        "H.264 1080p30 per TV Box limitati.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun filteredFormats(state: DownloadState, v: YtVideo): List<YtFormat> =
    when (state.hdrFilter) {
        "Solo HDR" -> v.videoFormats.filter { it.hdr }
        "Solo SDR" -> v.videoFormats.filter { !it.hdr }
        else -> v.videoFormats
    }

private fun sizeLabel(f: YtFormat): String = when {
    f.sizeBytes <= 0 -> "dimensione ignota"
    f.sizeEstimated -> "circa ${fmtSize(f.sizeBytes)} (stimata)"
    else -> fmtSize(f.sizeBytes)
}

@Composable
private fun FormatRow(f: YtFormat, selected: Boolean, enabled: Boolean,
                      onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect, enabled = enabled)
        Column {
            Text("${f.resLabel} · ${f.width}×${f.height} · ${f.codecLabel}" +
                " · ${f.hdrLabel}" +
                (if (f.kind == YtKind.MUXED) " · con audio" else " · solo video"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold
                             else FontWeight.Normal)
            Text("${"%.1f".format(f.bitrateBps / 1e6)} Mbps · " +
                sizeLabel(f) + " · itag ${f.itag}" +
                (f.colorPrimaries?.let {
                    " · " + it.removePrefix("COLOR_PRIMARIES_") } ?: "") +
                (f.colorTransfer?.let {
                    "/" + it.removePrefix(
                        "COLOR_TRANSFER_CHARACTERISTICS_") } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DlCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** Download + eventuale unione + salvataggio. Bloccante, da IO. */
private fun downloadAndSave(
    ctx: Context, state: DownloadState, v: YtVideo,
    video: YtFormat?, audio: YtFormat?,
    plan: YouTube.MergePlan,
    handle: BgHandle,
): Triple<String, File?, String> {
    fun cancelled() = state.cancelRequested || handle.cancelled
    val dir = File(ctx.cacheDir, "youtube").apply { mkdirs() }
    val totalExpected = (video?.sizeBytes ?: 0) + (audio?.sizeBytes ?: 0)
    var downloadedBase = 0L
    fun progressFor(label: String, fmt: YtFormat) =
        { done: Long, total: Long, speed: Long, eta: Long ->
            val overall = downloadedBase + done
            state.progress = if (totalExpected > 0)
                (overall.toFloat() / totalExpected).coerceIn(0f, 1f)
                else 0f
            state.phase = label
            handle.progress(state.progress, label)
            state.progressText = buildString {
                append("${fmtSize(done)}")
                if (total > 0) append(" di ${fmtSize(total)}")
                if (speed > 0) append(" · ${fmtSize(speed)}/s")
                if (eta > 0) append(" · mancano ~${fmtDur(eta * 1000)}")
            }
        }
    fun fetch(fmt: YtFormat, label: String, ext: String): File {
        val part = File(dir, "${v.videoId}-${fmt.itag}.$ext.part")
        val size = DownloadEngine.download(fmt.url, part,
            if (fmt.sizeEstimated) 0 else fmt.sizeBytes,
            isCancelled = { cancelled() },
            onProgress = progressFor(label, fmt),
            log = { AppState.addLog(it) })
        downloadedBase += size
        AppState.addLog("$label completato: $size byte verificati " +
            "(itag ${fmt.itag})")
        return part
    }

    val videoExt = if (video?.family in listOf("vp9", "vp8")) "webm" else "mp4"
    val audioExt = if (audio?.family == "aac") "m4a" else "webm"
    val videoFile = video?.let {
        fetch(it, "Scarico video ${it.resLabel} ${it.codecLabel}" +
            if (it.hdr) " ${it.hdrLabel}" else "", videoExt) }
    val audioFile = audio?.let {
        fetch(it, "Scarico audio ${it.codecLabel}", audioExt) }
    if (cancelled()) throw DownloadCancelled()

    val suffix = video?.let { " [${it.resLabel}" +
        (if (it.hdr) " ${it.hdrLabel}" else "") + "]" } ?: " [audio]"
    return when {
        plan.container != null && videoFile != null && audioFile != null -> {
            state.phase = "Unione video+audio senza ricodifica (${plan.extension.uppercase()})…"
            state.progress = 0f
            handle.progress(0f, state.phase)
            val merged = File(dir, "${v.videoId}-merged.${plan.extension}")
            try {
                YouTube.merge(videoFile, audioFile, merged, plan.container,
                    isCancelled = { cancelled() },
                    onProgress = { p ->
                        state.progress = p
                        handle.progress(p,
                            "Unione video+audio senza ricodifica…")
                        state.progressText =
                            "Unione ${(p * 100).toInt()}% · nessuna ricodifica"
                    })
            } catch (e: DownloadCancelled) {
                merged.delete(); throw e
            } catch (e: Exception) {
                // Unione fallita: non perdere il download, salva separati.
                AppState.addLog("Unione fallita (${e.javaClass.simpleName}: " +
                    "${e.message}): salvo video e audio separati")
                val sep = saveSeparate(ctx, v, video, audio, videoFile,
                    audioFile, suffix,
                    "Unione senza ricodifica non riuscita su questo " +
                    "telefono (${e.message?.take(120)}): video e audio " +
                    "salvati separati, unibili dal Convertitore.")
                return Triple(sep.first, sep.second, plan.mime)
            }
            val name = YouTube.safeFileName(v.title, suffix, plan.extension)
            state.phase = "Salvataggio in Download/VideoLibera…"
            val saved = saveToDownloads(ctx, merged, name, plan.mime)
            videoFile.delete(); audioFile.delete()
            AppState.addLog("Salvato $saved (${merged.length()} byte, " +
                "contenitore ${plan.extension})")
            Triple("Salvato in $saved · ${fmtSize(merged.length())} · " +
                plan.note + ".", merged, plan.mime)
        }
        videoFile != null && audioFile != null ->
            saveSeparate(ctx, v, video, audio, videoFile, audioFile,
                suffix, plan.note + ".").let {
                Triple(it.first, it.second, plan.mime) }
        videoFile != null -> {
            val name = YouTube.safeFileName(v.title, suffix, plan.extension)
            val saved = saveToDownloads(ctx, videoFile, name, plan.mime)
            AppState.addLog("Salvato $saved (${videoFile.length()} byte)")
            Triple("Salvato in $saved · ${fmtSize(videoFile.length())} · " +
                plan.note + ".", videoFile, plan.mime)
        }
        audioFile != null -> {
            val name = YouTube.safeFileName(v.title, suffix, plan.extension)
            val saved = saveToDownloads(ctx, audioFile, name, plan.mime)
            AppState.addLog("Salvato $saved (${audioFile.length()} byte)")
            Triple("Salvato in $saved · ${fmtSize(audioFile.length())} · " +
                plan.note + ".", audioFile, plan.mime)
        }
        else -> throw IllegalStateException("Nessun formato selezionato")
    }
}

private fun saveSeparate(
    ctx: Context, v: YtVideo, video: YtFormat?, audio: YtFormat?,
    videoFile: File, audioFile: File, suffix: String, note: String,
): Pair<String, File?> {
    val vExt = if (video?.family in listOf("vp9", "vp8")) "webm" else "mp4"
    val aExt = if (audio?.family == "aac") "m4a" else "webm"
    val vName = YouTube.safeFileName(v.title, "$suffix-video", vExt)
    val aName = YouTube.safeFileName(v.title, "$suffix-audio", aExt)
    val vSaved = saveToDownloads(ctx, videoFile, vName,
        if (vExt == "webm") "video/webm" else "video/mp4")
    val aSaved = saveToDownloads(ctx, audioFile, aName,
        if (aExt == "m4a") "audio/mp4" else "audio/webm")
    AppState.addLog("Salvati separati: $vSaved + $aSaved")
    return ("$note\nVideo: $vSaved (${fmtSize(videoFile.length())})\n" +
        "Audio: $aSaved (${fmtSize(audioFile.length())})") to videoFile
}
