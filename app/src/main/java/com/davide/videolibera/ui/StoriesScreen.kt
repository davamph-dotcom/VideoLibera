package com.davide.videolibera.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.BgKind
import com.davide.videolibera.media.BgResult
import com.davide.videolibera.media.MediaInfo
import com.davide.videolibera.media.STORIES_AUDIO_KBPS
import com.davide.videolibera.media.StoriesFraming
import com.davide.videolibera.media.StoryPartPlan
import com.davide.videolibera.media.StoryPartResult
import com.davide.videolibera.media.fmtDurTenths
import com.davide.videolibera.media.fmtSize
import com.davide.videolibera.media.planStoryParts
import com.davide.videolibera.media.probe
import com.davide.videolibera.media.splitForStories
import com.davide.videolibera.media.storiesEstimateBytes
import com.davide.videolibera.media.storiesFps
import com.davide.videolibera.media.storiesOutputSize
import com.davide.videolibera.media.storiesVideoKbps
import com.davide.videolibera.media.storyThumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class StoriesPreset(val label: String, val seconds: Int?) {
    INSTAGRAM("Instagram · 60 s", 60),
    WHATSAPP("WhatsApp · 90 s", 90),
    PERSONALIZZATO("Personalizzato", null),
}

/**
 * Stato di processo della scheda Storie: sopravvive a UI/Activity,
 * il lavoro in background si riaggancia qui (come Converti/Karaoke).
 */
class StoriesState {
    var info by mutableStateOf<MediaInfo?>(null)
    var preset by mutableStateOf(StoriesPreset.INSTAGRAM)
    var customSec by mutableIntStateOf(30)
    var framing by mutableStateOf(StoriesFraming.ORIGINALE)
    var running by mutableStateOf(false)
    var progress by mutableStateOf(-1f)
    var phase by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var results by mutableStateOf<List<StoryPartResult>>(emptyList())
    /** Prossima parte da condividere in sequenza (0-based). */
    var nextShareIndex by mutableIntStateOf(0)
    var thumbs by mutableStateOf<List<Bitmap?>>(emptyList())

    val limitSec: Int
        get() = preset.seconds ?: customSec

    val presetLabel: String
        get() = when (preset) {
            StoriesPreset.INSTAGRAM -> "Instagram 60s"
            StoriesPreset.WHATSAPP -> "WhatsApp 90s"
            StoriesPreset.PERSONALIZZATO -> "Personalizzato ${customSec}s"
        }

    /** Nuovo video: azzera risultati/condivisione, tiene le scelte. */
    fun loadInfo(newInfo: MediaInfo) {
        info = newInfo
        error = null
        results = emptyList()
        nextShareIndex = 0
        progress = -1f
        phase = ""
        thumbs = emptyList()
    }
}

/** Stessa card suite delle altre schede (copia locale file-private,
 *  come in SuiteScreens: nessun conflitto di dichiarazione). */
@Composable
private fun SuiteCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme
                .surfaceContainerLow)) {
        Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoriesScreen(state: StoriesState, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val requestNotif = rememberNotifPermissionRequester(onMessage)
    val info = state.info
    val limitSec = state.limitSec
    val plan: List<StoryPartPlan> = remember(info, limitSec) {
        val inf = info
        if (inf == null || inf.durationMs <= 0) emptyList()
        else runCatching { planStoryParts(inf.durationMs, limitSec) }
            .onFailure {
                AppState.addLog("Piano Storie non calcolabile: " +
                    it.message)
            }.getOrDefault(emptyList())
    }

    // Miniature anteprima: rigenerate a cambio video/limite, una a
    // una in background, cancellate se le scelte cambiano.
    LaunchedEffect(info?.uri, limitSec, plan.size) {
        val inf = info ?: return@LaunchedEffect
        if (plan.isEmpty()) return@LaunchedEffect
        state.thumbs = List(plan.size) { null }
        withContext(Dispatchers.IO) {
            storyThumbnails(ctx, inf, plan,
                cancelled = { !isActive },
                onThumb = { i, bmp ->
                    val cur = state.thumbs
                    if (i in cur.indices)
                        state.thumbs = cur.toMutableList()
                            .also { it[i] = bmp }
                })
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { probe(ctx, uri) }
                .onSuccess { probed ->
                    withContext(Dispatchers.Main) {
                        if (!probed.hasVideo) {
                            state.error = "Serve un video: " +
                                "${probed.name} non ha una traccia video"
                            onMessage(state.error!!)
                        } else {
                            state.loadInfo(probed)
                            onMessage("Video pronto per Storie: " +
                                probed.name)
                        }
                    }
                }
                .onFailure {
                    AppState.addLog("Probe Storie fallito: ${it.message}")
                    withContext(Dispatchers.Main) {
                        state.error = "File non leggibile: ${it.message}"
                        onMessage(state.error!!)
                    }
                }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SuiteCard {
            Text("Dividi per Storie/Stato",
                style = MaterialTheme.typography.titleMedium)
            Text(
                "Taglia un video lungo in parti numerate pronte per " +
                    "Instagram (60 s) o WhatsApp (90 s), senza perdere " +
                    "audio tra una parte e l'altra: la parte successiva " +
                    "inizia esattamente dove finisce la precedente.\n" +
                    "Puoi anche condividere un video da un'altra app " +
                    "scegliendo \"Dividi per Storie/Stato con " +
                    "VideoLibera\" nel menu Condividi.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = !state.running, onClick = {
                picker.launch(arrayOf("video/*", "video/x-matroska",
                    "application/x-matroska",
                    "application/octet-stream"))
            }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (info == null) "Scegli video"
                     else "Cambia video",
                    maxLines = 1, softWrap = false)
            }
            if (info != null) {
                Text(info.name, fontWeight = FontWeight.Bold)
                Text(info.summary() +
                    " · durata ${fmtDurTenths(info.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!info.hasAudio) Text(
                    "Questo video non ha traccia audio: le parti " +
                        "saranno senza audio, come la sorgente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (info != null) {
            SuiteCard {
                Text("Durata massima per parte",
                    style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement =
                    Arrangement.spacedBy(6.dp)) {
                    StoriesPreset.entries.forEach { p ->
                        FilterChip(
                            selected = state.preset == p,
                            enabled = !state.running,
                            onClick = { state.preset = p },
                            label = { Text(p.label, maxLines = 1,
                                softWrap = false) })
                    }
                }
                if (state.preset == StoriesPreset.PERSONALIZZATO) {
                    Text("Secondi per parte",
                        style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement =
                        Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60, 90).forEach { sec ->
                            FilterChip(
                                selected = state.customSec == sec,
                                enabled = !state.running,
                                onClick = { state.customSec = sec },
                                label = { Text("$sec s", maxLines = 1,
                                    softWrap = false) })
                        }
                    }
                }
                Text("Inquadratura",
                    style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement =
                    Arrangement.spacedBy(6.dp)) {
                    StoriesFraming.entries.forEach { f ->
                        FilterChip(
                            selected = state.framing == f,
                            enabled = !state.running,
                            onClick = { state.framing = f },
                            label = { Text(f.label, maxLines = 1,
                                softWrap = false) })
                    }
                }
                Text(when (state.framing) {
                    StoriesFraming.ORIGINALE ->
                        "Formato e proporzioni originali (lato lungo " +
                            "max 1920, mai ingrandito)."
                    StoriesFraming.VERTICALE_CROP ->
                        "Verticale 9:16 a tutto schermo: ritaglia i " +
                            "lati (centro del video), niente bande nere. " +
                            "Max 1080×1920."
                    StoriesFraming.VERTICALE_LETTERBOX ->
                        "Verticale 9:16 con tutto il video visibile " +
                            "e bande nere sopra/sotto. Max 1080×1920."
                }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)

                val (outW, outH) = storiesOutputSize(info, state.framing)
                Text(
                    "Uscita: MP4 H.264 ${outW}×${outH} a " +
                        "${storiesFps(info)} fps, ~" +
                        "${storiesVideoKbps(info, state.framing)} kbps" +
                        (if (info.hasAudio)
                            " + audio AAC $STORIES_AUDIO_KBPS kbps"
                         else "") +
                        " · stima totale ~" +
                        fmtSize(storiesEstimateBytes(info, state.framing)) +
                        "\nRe-encode necessario e dichiarato: tagliare " +
                        "senza ricodificare permetterebbe solo tagli " +
                        "ai keyframe, con parti più lunghe del limite " +
                        "e audio tagliato a caso. Qui i confini sono " +
                        "accurati (fotogramma/campione) e audio e " +
                        "video restano sincronizzati; in cambio la " +
                        "qualità è quella del bitrate qui sopra e il " +
                        "lavoro richiede tempo (continua in " +
                        "background con notifica).\n" +
                        "Le parti piene durano 0,1 s meno del limite: " +
                        "è il margine perché il contenitore non " +
                        "superi mai il limite per arrotondamenti " +
                        "audio/video. Nessun audio perso: i confini " +
                        "sono contigui, come vedi in anteprima.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SuiteCard {
                Text("Anteprima: ${plan.size} " +
                    if (plan.size == 1) "parte" else "parti",
                    style = MaterialTheme.typography.titleMedium)
                if (plan.size == 1) Text(
                    "Il video sta già nel limite: verrà creata una " +
                        "sola parte (con l'inquadratura scelta).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                plan.forEach { part ->
                    val thumb = state.thumbs.getOrNull(part.index - 1)
                    Row(
                        Modifier.fillMaxWidth()
                            .semantics {
                                contentDescription =
                                    "Parte ${part.index} di " +
                                        "${part.total}, da " +
                                        fmtDurTenths(part.startMs) +
                                        " a " +
                                        fmtDurTenths(part.endMs) +
                                        ", durata " +
                                        fmtDurTenths(part.durationMs)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.width(54.dp)
                                .aspectRatio(
                                    if (state.framing ==
                                        StoriesFraming.ORIGINALE &&
                                        info.displayH > 0)
                                        (info.displayW.toFloat() /
                                            info.displayH)
                                            .coerceIn(0.4f, 2.2f)
                                    else 9f / 16f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black),
                            contentAlignment = Alignment.Center) {
                            if (thumb != null) Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = null,
                                contentScale = when (state.framing) {
                                    StoriesFraming.VERTICALE_CROP ->
                                        ContentScale.Crop
                                    else -> ContentScale.Fit
                                },
                                modifier = Modifier.fillMaxSize())
                            else Text("${part.index}",
                                color = Color.White,
                                style = MaterialTheme.typography
                                    .titleMedium)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Parte ${part.index} di ${part.total}",
                                fontWeight = FontWeight.Bold)
                            Text(
                                "${fmtDurTenths(part.startMs)} – " +
                                    "${fmtDurTenths(part.endMs)} · " +
                                    "durata " +
                                    fmtDurTenths(part.durationMs),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant)
                        }
                    }
                }
            }

            if (state.running) {
                SuiteCard {
                    Text(state.phase.ifBlank { "Divisione in corso…" },
                        style = MaterialTheme.typography.bodyMedium)
                    if (state.progress >= 0f) {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            Modifier.fillMaxWidth())
                        Text("${(state.progress * 100).roundToInt()}% · " +
                            "continua anche uscendo dall'app " +
                            "(notifica con Annulla)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant)
                    }
                    OutlinedButton(onClick = {
                        BackgroundWork.cancelKind(BgKind.STORIES)
                    }) {
                        Text("Annulla divisione", maxLines = 1,
                            softWrap = false)
                    }
                }
            } else {
                Button(
                    enabled = plan.isNotEmpty(),
                    onClick = {
                        startStoriesSplit(ctx, state, onMessage,
                            requestNotif)
                    },
                    modifier = Modifier.fillMaxWidth()) {
                    Text("Dividi in ${plan.size} " +
                        if (plan.size == 1) "parte" else "parti",
                        maxLines = 1, softWrap = false)
                }
            }
        }

        state.error?.let { err ->
            SuiteCard {
                Text("Problema", fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error)
                Text(err, style = MaterialTheme.typography.bodyMedium)
                Text("Dettagli nel log tecnico (ingranaggio in alto " +
                    "→ Info e log).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { state.error = null }) {
                    Text("Chiudi avviso", maxLines = 1,
                        softWrap = false)
                }
            }
        }

        if (state.results.isNotEmpty()) {
            StoriesResultsCard(state, onMessage)
        }

        SuiteCard {
            Text("Limiti da sapere",
                style = MaterialTheme.typography.titleMedium)
            Text(
                "• Instagram/WhatsApp possono cambiare i limiti e " +
                    "ricomprimono comunque le Storie/Stato: la " +
                    "qualità finale la decide la piattaforma.\n" +
                    "• Video protetti (DRM) o con codec che il " +
                    "telefono non decodifica: la divisione si ferma " +
                    "con un errore chiaro, mai parti mute o nere in " +
                    "silenzio (nero solo se la traccia video finisce " +
                    "prima dell'audio, dichiarato nel log).\n" +
                    "• Sorgenti HDR: l'uscita è SDR, la resa dei " +
                    "colori dipende dal decoder del telefono.\n" +
                    "• Le parti restano in Download/VideoLibera/" +
                    "Storie anche dopo la condivisione.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Solo padding trasparente di fine scorrimento: nessuna
        // zona morta, il contenuto arriva fino in fondo.
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoriesResultsCard(state: StoriesState,
                               onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val results = state.results
    SuiteCard {
        Text("Parti pronte: ${results.size}",
            style = MaterialTheme.typography.titleMedium)
        Text("Salvate in Download/VideoLibera/Storie. Per Storie/" +
            "Stato condividi una alla volta, in ordine: alcune app " +
            "accettano un solo video per volta o riordinano quelli " +
            "inviati tutti insieme.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (state.nextShareIndex < results.size) {
            val next = results[state.nextShareIndex]
            Button(
                onClick = {
                    if (shareStoryPart(ctx, next, onMessage))
                        state.nextShareIndex++
                },
                modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Share, contentDescription = null,
                    Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Condividi parte ${next.plan.index} di " +
                    "${next.plan.total} (in sequenza)",
                    maxLines = 1, softWrap = false)
            }
        } else {
            Text("Sequenza completata: hai condiviso tutte le " +
                "${results.size} parti in ordine.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.nextShareIndex > 0) OutlinedButton(onClick = {
                state.nextShareIndex--
            }) {
                Text("Torna alla parte precedente", maxLines = 1,
                    softWrap = false)
            }
            if (results.size > 1) OutlinedButton(onClick = {
                shareAllStoryParts(ctx, results, onMessage)
            }) {
                Icon(Icons.Filled.Share, contentDescription = null,
                    Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Condividi tutte (${results.size})",
                    maxLines = 1, softWrap = false)
            }
        }

        results.forEach { part ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(part.displayName,
                        fontWeight = FontWeight.Bold)
                    Text(
                        "Durata reale " +
                            fmtDurTenths(part.actualDurationMs) +
                            " · ${part.width}×${part.height} · " +
                            fmtSize(part.sizeBytes) +
                            if (part.hasAudio) " · con audio"
                            else " · senza audio",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant)
                }
                OutlinedButton(onClick = {
                    shareStoryPart(ctx, part, onMessage)
                }) {
                    Icon(Icons.Filled.Share,
                        contentDescription = "Condividi parte " +
                            "${part.plan.index}",
                        Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Parte ${part.plan.index}", maxLines = 1,
                        softWrap = false)
                }
            }
        }
    }
}

private fun startStoriesSplit(
    ctx: Context, state: StoriesState,
    onMessage: (String) -> Unit, requestNotif: () -> Unit,
) {
    val info = state.info ?: return
    if (state.running) return
    requestNotif()
    state.running = true
    state.error = null
    state.results = emptyList()
    state.nextShareIndex = 0
    state.progress = 0f
    state.phase = "Avvio divisione…"
    val limitSec = state.limitSec
    val presetLabel = state.presetLabel
    val framing = state.framing
    BackgroundWork.run(ctx, BgKind.STORIES,
        "Dividi per Storie/Stato: ${info.name}",
        tab = "stories") { handle ->
        try {
            val results = withContext(Dispatchers.IO) {
                splitForStories(ctx, info, limitSec, presetLabel,
                    framing,
                    onProgress = { p, phase ->
                        state.progress = p
                        state.phase = phase
                        handle.progress(p, phase)
                    },
                    cancelled = { handle.cancelled },
                    onPartDone = { part ->
                        state.results = state.results + part
                    })
            }
            state.progress = 1f
            state.phase = "Fatto: ${results.size} parti"
            onMessage("${results.size} parti salvate in " +
                "Download/VideoLibera/Storie")
            BgResult(
                "${results.size} parti pronte in " +
                    "Download/VideoLibera/Storie: condividile in " +
                    "sequenza dalla scheda Storie",
                results.firstOrNull()?.file, "video/mp4")
        } catch (e: InterruptedException) {
            state.error = "Divisione annullata: " +
                "${state.results.size} parti già completate e " +
                "salvate in Download/VideoLibera/Storie, la parte " +
                "in corso è stata scartata."
            AppState.addLog("Storie/Stato annullata: " +
                "${state.results.size} parti salvate")
            throw e
        } catch (e: Exception) {
            if (handle.cancelled) {
                state.error = "Divisione annullata: " +
                    "${state.results.size} parti già completate e " +
                    "salvate in Download/VideoLibera/Storie."
                throw InterruptedException("Annullato")
            }
            state.error = e.message ?: "Divisione non riuscita"
            AppState.addLog("Storie/Stato fallita: " +
                "${e.javaClass.simpleName}: ${e.message}")
            throw e
        } finally {
            state.running = false
        }
    }
}

/** URI condivisibile: copia Download (content://) se disponibile,
 *  altrimenti copia cache via FileProvider (API < 29). */
private fun storyShareUri(ctx: Context, part: StoryPartResult): Uri =
    if (part.savedUri.scheme == "content") part.savedUri
    else FileProvider.getUriForFile(ctx,
        "${ctx.packageName}.fileprovider", part.file)

private fun shareStoryPart(ctx: Context, part: StoryPartResult,
                           onMessage: (String) -> Unit): Boolean {
    return runCatching {
        val uri = storyShareUri(ctx, part)
        val label = "Parte ${part.plan.index} di ${part.plan.total}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, label)
            putExtra(Intent.EXTRA_SUBJECT, label)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(label, uri)
        }
        ctx.startActivity(Intent.createChooser(intent,
            "Condividi $label"))
        AppState.addLog("Storie/Stato: condivisione $label " +
            "(${part.displayName})")
        true
    }.onFailure {
        AppState.addLog("Condivisione parte Storie fallita: " +
            "${it.javaClass.simpleName}: ${it.message}")
        onMessage("Condivisione non riuscita: ${it.message}")
    }.getOrDefault(false)
}

private fun shareAllStoryParts(ctx: Context,
                               parts: List<StoryPartResult>,
                               onMessage: (String) -> Unit) {
    runCatching {
        val uris = ArrayList(parts.map { storyShareUri(ctx, it) })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "video/mp4"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TITLE,
                "${parts.size} parti Storie/Stato in ordine")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("Parti Storie/Stato",
                uris.first()).apply {
                uris.drop(1).forEach {
                    addItem(ClipData.Item(it))
                }
            }
        }
        ctx.startActivity(Intent.createChooser(intent,
            "Condividi tutte le ${parts.size} parti"))
        AppState.addLog("Storie/Stato: condivisione di tutte le " +
            "${parts.size} parti insieme (alcune app possono " +
            "accettarne una sola o riordinarle)")
    }.onFailure {
        AppState.addLog("Condivisione tutte le parti Storie " +
            "fallita: ${it.javaClass.simpleName}: ${it.message}")
        onMessage("Condivisione non riuscita: ${it.message}")
    }
}
