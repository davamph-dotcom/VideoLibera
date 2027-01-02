package com.davide.videolibera.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davide.videolibera.AppState
import com.davide.videolibera.ui.theme.AppPalette
import com.davide.videolibera.ui.theme.BackgroundStyle
import com.davide.videolibera.ui.theme.ThemeMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Schermate comuni della suite (v1.2), aperte dall'ingranaggio flottante:
 * Aspetto (stessi sfondi/temi/palette di TrascriviLibera), Le tue app,
 * Info/limiti/licenze e log tecnico copiabile.
 */

@Composable
private fun SuiteCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    background: BackgroundStyle, onBackground: (BackgroundStyle) -> Unit,
    themeMode: ThemeMode, onThemeMode: (ThemeMode) -> Unit,
    palette: AppPalette, onPalette: (AppPalette) -> Unit,
    animated: Boolean, onAnimated: (Boolean) -> Unit,
    glassIntensity: Float, onGlassIntensity: (Float) -> Unit,
    onBack: () -> Unit, onMessage: (String) -> Unit,
    // SuiteMotion: parametri opzionali. Se App.kt non li passa (null),
    // la schermata legge/scrive da sola le chiavi motion_enabled /
    // motion_style nelle SharedPreferences "videolibera" esistenti
    // (default ON + Fluido, nessuna preferenza esistente toccata).
    // Quando App.kt solleverà lo stato alla radice, basta passarli:
    // la persistenza resta comunque garantita qui sotto.
    motionEnabled: Boolean? = null,
    onMotionEnabled: ((Boolean) -> Unit)? = null,
    motionStyle: MotionStyle? = null,
    onMotionStyle: ((MotionStyle) -> Unit)? = null,
    systemAnimations: Boolean? = null,
) {
    val ctx = LocalContext.current
    var motionOnState by remember { mutableStateOf(SuiteMotionPrefs.isEnabled(ctx)) }
    var motionStyleState by remember { mutableStateOf(SuiteMotionPrefs.style(ctx)) }
    val motionOn = motionEnabled ?: motionOnState
    val motionPreset = motionStyle ?: motionStyleState
    val systemAnim = systemAnimations ?: rememberSystemAnimationsEnabled()
    fun setMotionOn(v: Boolean) {
        motionOnState = v
        SuiteMotionPrefs.setEnabled(ctx, v)
        onMotionEnabled?.invoke(v)
    }
    fun setMotionPreset(v: MotionStyle) {
        motionStyleState = v
        SuiteMotionPrefs.setStyle(ctx, v)
        onMotionStyle?.invoke(v)
    }
    // La schermata stessa usa subito la taratura scelta (pressione a
    // molla sulle righe sfondo), anche prima che App.kt fornisca i
    // CompositionLocal alla radice.
    CompositionLocalProvider(
        LocalSuiteMotionEnabled provides (motionOn && systemAnim),
        LocalSuiteMotionStyle provides motionPreset,
    ) {
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(
            PaddingValues(start = 16.dp, end = 16.dp,
                top = insets.calculateTopPadding() + 12.dp,
                bottom = insets.calculateBottomPadding() + 32.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ContrastIconButton(Icons.AutoMirrored.Filled.ArrowBack,
                "Indietro", onClick = onBack, size = 44.dp, iconSize = 24.dp)
            Column {
                HaloText("Aspetto", style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                HaloText("Sfondo, tema, colori e le tue app",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false)
            }
        }
        SuiteCard {
            Text("Sfondo", style = MaterialTheme.typography.titleLarge)
            BackgroundStyle.entries.forEach { style ->
                val selected = background == style
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant,
                            RoundedCornerShape(20.dp),
                        )
                        .suiteClickable { onBackground(style) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BackgroundPreview(style)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(style.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                        Text(
                            style.desc, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (selected) Text("✓", style = MaterialTheme.typography.titleLarge)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Animazione sfondo", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Si mette in pausa da sola durante elaborazioni ed export",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = animated, onCheckedChange = onAnimated)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Animazioni interfaccia", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Movimento a molla SuiteMotion: pressione, cambio " +
                            "sezione, schede che si espandono. In pausa " +
                            "durante elaborazioni ed export." +
                            if (!systemAnim) {
                                " Le animazioni di sistema sono " +
                                    "disattivate: restano ridotte anche qui."
                            } else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = motionOn, onCheckedChange = ::setMotionOn)
            }
            Text("Stile animazioni", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MotionStyle.entries.forEach { style ->
                    FilterChip(
                        selected = motionPreset == style,
                        onClick = { setMotionPreset(style) },
                        label = { Text(style.label, maxLines = 1, softWrap = false) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                motionPreset.desc,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (background != BackgroundStyle.MINIMALE) {
                Text("Intensità vetro: ${(glassIntensity * 100).toInt()}%", style = MaterialTheme.typography.bodyLarge)
                Slider(
                    value = glassIntensity,
                    onValueChange = onGlassIntensity,
                    valueRange = 0f..1f,
                    thumb = {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(2.dp, MaterialTheme.colorScheme.onPrimary, CircleShape)
                        )
                    },
                )
            }
        }
        SuiteCard {
            Text("Tema", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { onThemeMode(mode) },
                        label = { Text(mode.label, maxLines = 1, softWrap = false) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text("Colori", style = MaterialTheme.typography.titleLarge)
            Text(
                "\"Sistema\" segue i colori Material You del telefono; cerchi e forme " +
                    "geometriche seguono la palette scelta.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppPalette.entries.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { entry ->
                        FilterChip(
                            selected = palette == entry,
                            onClick = { onPalette(entry) },
                            label = { Text(entry.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Box(Modifier.size(12.dp).clip(CircleShape).background(entry.seed)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        ServerCasaCard(onMessage)
        SuiteAppsCard(onMessage)
        SuiteUpdateCard(onMessage)
        ShareAppCard(onMessage)
        InfoCard()
        LogCard(onMessage)
        Spacer(Modifier.height(8.dp))
    }
    }
}

private data class SuiteApp(val name: String, val desc: String, val pkg: String)

private val suiteApps = listOf(
    SuiteApp("GuidedDebloat", "Debloat guidato senza root", "com.example.guideddebloat"),
    SuiteApp("All the Way Transfer", "Trasferimento dati Android → Android", "com.davide.allthewaytransfer"),
    SuiteApp("VoceLibera", "Voce e base separate sul telefono", "com.davide.vocelibera"),
    SuiteApp("TrascriviLibera", "Trascrizione offline con interlocutori", "com.davide.trascrivilibera"),
    SuiteApp("AudioLibera", "Editor audio fine sul telefono", "com.davide.audiolibera"),
    SuiteApp("KaraokeLibera", "Serata karaoke live e TV", "com.davide.karaokelibera"),
)

@Composable
private fun SuiteAppsCard(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    // Le tre app della suite sono dichiarate in <queries> nel manifest:
    // rilevamento affidabile senza QUERY_ALL_PACKAGES.
    val installed = remember {
        suiteApps.associate { it.pkg to (ctx.packageManager.getLaunchIntentForPackage(it.pkg) != null) }
    }
    SuiteCard {
        Text("Le tue app", style = MaterialTheme.typography.titleLarge)
        Text(
            "La suite: stesso aspetto e stesso ingranaggio in ogni app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        suiteApps.forEach { app ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(app.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                    Text(
                        app.desc, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (installed[app.pkg] == true) {
                    Button(onClick = {
                        val intent = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
                        if (intent != null) {
                            AppState.addLog("Suite: apro ${app.name}")
                            ctx.startActivity(intent)
                        } else onMessage("${app.name} non avviabile")
                    }) { Text("Apri", maxLines = 1, softWrap = false) }
                } else {
                    Text(
                        "Non installata", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoCard() {
    SuiteCard {
        Text("Info, limiti e licenze", style = MaterialTheme.typography.titleLarge)
        Text(
            "• VideoLibera v2.7.0: convertitore audio/video, divisione per " +
                "Storie/Stato, editor e creatore di video " +
                "karaoke, sul telefono o sul Server casa (notebook), " +
                "senza account né pubblicità. " +
                "Codice originale, nessun codice di CapCut/Concat/OpenCut.\n" +
                "• Interfaccia ibrida: header compatto, stato in una " +
                "riga scorribile e chip di sezione piccoli; una " +
                "sezione alla volta (Converti, Editor, Karaoke, " +
                "Scarica, Storie). Nell'Editor anteprima e timeline " +
                "sempre visibili, controlli/montaggio/export " +
                "collassabili sotto. Campi e lavori restano in memoria " +
                "cambiando sezione; ingranaggio Aspetto in basso a " +
                "destra sopra la barra di sistema, pressione lunga = " +
                "pannello rapido.\n" +
                "• Storie/Stato (sezione Storie o Condividi → \"Dividi per " +
                "Storie/Stato con VideoLibera\"): parti numerate Instagram " +
                "60 s, WhatsApp 90 s o personalizzate 15/30/60/90 s, " +
                "anteprima con miniature e durate, inquadratura originale " +
                "o verticale 9:16 crop/letterbox, salvataggio in " +
                "Download/VideoLibera/Storie e condivisione sequenziale " +
                "una alla volta o tutte insieme. Re-encode MP4 H.264/AAC " +
                "sempre dichiarato: è l'unico modo per confini accurati " +
                "senza perdere audio tra le parti (il taglio senza " +
                "ricodifica cadrebbe solo ai keyframe). Parti piene da " +
                "limite-0,1 s come margine anti-sforamento; limiti e " +
                "ricompressione finali li decidono Instagram/WhatsApp.\n" +
                "• Convertitore: motori hardware Android (MediaCodec/MediaMuxer). " +
                "Ingresso WebM/MKV VP8/VP9 se i decoder del telefono li " +
                "supportano; uscita MP4 H.264/HEVC e WebM VP9/Opus se gli " +
                "encoder in uscita li supportano (VP9 in uscita NO non " +
                "impedisce di convertire un WebM VP9 in MP4 per TV Box). " +
                "Audio MP3 (jump3r/LAME LGPL-2.1), M4A/AAC, " +
                "OGG/Opus, FLAC e WAV secondo gli encoder reali del dispositivo. " +
                "Combinazioni non supportate sono dichiarate, mai errori silenziosi. " +
                "Fluidifica 30→60 fps in Converti: interpolazione di " +
                "movimento classica (block matching + warp, non AI), " +
                "solo SDR 8 bit; artefatti possibili su occlusioni e " +
                "movimenti rapidi, elaborazione lunga a 4K. " +
                "Niente FFmpeg: formati rari (AVI, MKV in uscita, codec esotici) " +
                "non sono inclusi in v1.\n" +
                "• Server casa (ingranaggio → card Server casa, porta 8790): " +
                "in Converti scegli per file Telefono o Server casa " +
                "(MP4/MP4 HEVC/WebM, MP3/M4A/OGG con gli stessi " +
                "parametri; FLAC/WAV e Fluidifica restano locali); " +
                "nell'Editor il server esporta una clip video " +
                "singola con taglio, la timeline multi-clip resta " +
                "sul telefono. Invio solo dopo consenso esplicito " +
                "con dimensione/destinazione, upload a blocchi con " +
                "ripresa, motore NVENC/CPU dichiarato, risultato in " +
                "Download/VideoLibera. Server giù = proposta di " +
                "elaborazione locale, mai silenziosa. Fuori casa via " +
                "Tailscale: se la connessione è in relay l'upload di " +
                "video grandi può essere lento; a casa la LAN è più " +
                "veloce. Token salvato solo cifrato sul telefono.\n" +
                "• Karaoke: testi sincronizzati da LRCLIB (gratuito, senza chiave, " +
                "scaricati su richiesta, fonte attribuita) o importati .lrc/.txt " +
                "(anche LRC avanzato con tempi parola). Musixmatch NON è " +
                "incluso: richiede chiave/licenza personale. I testi " +
                "appartengono ai rispettivi autori/editori: se pubblichi " +
                "il video, verifica i diritti.\n" +
                "• Karaoke IA da canzone completa (Karaoke → Crea da " +
                "canzone completa): il Server casa separa voce/base " +
                "(MDX) e trascrive il canto parola per parola " +
                "(faster-whisper medium, modelli scaricati separatamente " +
                "sul notebook solo su consenso, mai nell'APK). Invio " +
                "solo dopo consenso esplicito, motore GPU/CPU " +
                "dichiarato, nessun fallback silenzioso. La " +
                "trascrizione può sbagliare parole (cori, voci " +
                "sovrapposte, rap): correggi nell'editor frasi o " +
                "fornisci il testo, che viene mappato sui tempi IA " +
                "(dichiarato: non è allineamento acustico forzato). " +
                "Timer a 4 pallini prima delle frasi configurabile " +
                "(sinistra/destra/entrambi/nessuno).\n" +
                "• Evidenziazione parola per parola con tempi reali " +
                "quando disponibili (karaoke IA, LRC avanzato); con " +
                "LRC classico resta la stima progressiva nella riga, " +
                "dichiarata. Animazioni interfaccia SuiteMotion in " +
                "Aspetto (Morbido/Fluido/Vivace, Fluido predefinito); pressione " +
                "lunga sull'ingranaggio = pannello rapido tema/animazioni/" +
                "sfondo senza lasciare la sezione.\n" +
                "• Lavori in background: analisi, import, conversioni, " +
                "export e download continuano uscendo dall'app " +
                "(foreground service con notifica di fase, % reale, " +
                "tempo rimanente e Annulla; esito in notifica + log). " +
                "Limiti Android: circa 6 ore di foreground service in " +
                "24h su Android 15+, chiusura forzata dalle impostazioni " +
                "o kill aggressivo del produttore interrompono il lavoro " +
                "(dichiarato interrotto alla riapertura, mai ripreso a " +
                "metà in silenzio); senza permesso notifiche il lavoro " +
                "gira ma progresso/esito possono restare nascosti.\n" +
                "• Condividi app (Aspetto, ingranaggio): invia l'APK " +
                "installato (base + eventuali split, SHA-256 mostrato) " +
                "tramite Quick Share/Bluetooth/Wi-Fi Direct dal menu " +
                "di sistema, salvataggio in Download/VideoLibera " +
                "(ZIP con LEGGIMI e SHA256SUMS se ci sono split) o QR " +
                "locale temporaneo con token (10 minuti, stessa " +
                "Wi-Fi o hotspot, download con ripresa Range). " +
                "Richiede Android 8.0+ arm64; i modelli AI " +
                "scaricabili non sono inclusi nell'APK condiviso.\n" +
                "• Licenze: VideoLibera GPL-3.0; ZXing Apache-2.0 (QR); jump3r/LAME LGPL-2.1 " +
                "(lame.sourceforge.io); Jetpack Compose/Material3 Apache-2.0; " +
                "testi LRCLIB (lrclib.net). Sfondi Tech e Stile PS2 nerd " +
                "disegni originali, nessun asset Sony.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun LogCard(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val entries by AppState.log.collectAsState()
    val crash by AppState.lastCrash.collectAsState()
    // Log completo persistente (sopravvive a crash/chiusura), non solo
    // le righe della sessione corrente.
    val logText = remember(entries, crash) { AppState.fullLogText() }
    SuiteCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Log tecnico", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("VideoLibera log", logText))
                onMessage("Log copiato")
            }) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Copia log", maxLines = 1, softWrap = false)
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Text(
                logText.ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace, fontSize = 11.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val send = android.content.Intent(
                    android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT,
                        "VideoLibera log")
                    putExtra(android.content.Intent.EXTRA_TEXT, logText)
                }
                runCatching {
                    ctx.startActivity(android.content.Intent.createChooser(
                        send, "Invia log"))
                }.onFailure { onMessage("Condivisione fallita: ${it.message}") }
            }) { Text("Condividi log", maxLines = 1, softWrap = false) }
            if (logText.isNotEmpty()) {
                OutlinedButton(onClick = { AppState.clearLog() }) {
                    Text("Svuota log", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun BackgroundPreview(
    style: BackgroundStyle,
    modifier: Modifier = Modifier.size(width = 72.dp, height = 52.dp),
) {
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                when (style) {
                    BackgroundStyle.MINIMALE -> Brush.verticalGradient(
                        listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.surfaceContainer))
                    BackgroundStyle.CERCHI -> Brush.linearGradient(
                        listOf(Color(0xFF1D2B64), Color(0xFF3A1C71), Color(0xFF0E4D45)))
                    BackgroundStyle.TECH -> Brush.verticalGradient(
                        listOf(Color(0xFF02040F), Color(0xFF0A1B4D)))
                    BackgroundStyle.PS2NERD -> Brush.radialGradient(
                        listOf(Color(0xFF12307E), Color(0xFF02040F)))
                }
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            when (style) {
                BackgroundStyle.MINIMALE -> {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.9f),
                        topLeft = Offset(size.width * 0.15f, size.height * 0.25f),
                        size = Size(size.width * 0.7f, size.height * 0.22f),
                        cornerRadius = CornerRadius(8f, 8f),
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.7f),
                        topLeft = Offset(size.width * 0.15f, size.height * 0.58f),
                        size = Size(size.width * 0.5f, size.height * 0.22f),
                        cornerRadius = CornerRadius(8f, 8f),
                    )
                }
                BackgroundStyle.CERCHI -> {
                    drawCircle(Color(0xFF4D7CFE).copy(alpha = 0.75f), size.width * 0.34f,
                        Offset(size.width * 0.24f, size.height * 0.38f))
                    drawCircle(Color(0xFFB388FF).copy(alpha = 0.70f), size.width * 0.38f,
                        Offset(size.width * 0.80f, size.height * 0.68f))
                    drawCircle(Color(0xFF2EE6A8).copy(alpha = 0.60f), size.width * 0.27f,
                        Offset(size.width * 0.56f, size.height * 0.14f))
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.28f),
                        topLeft = Offset(size.width * 0.14f, size.height * 0.30f),
                        size = Size(size.width * 0.72f, size.height * 0.42f),
                        cornerRadius = CornerRadius(10f, 10f),
                    )
                }
                BackgroundStyle.TECH -> {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xFF4D7CFE).copy(alpha = 0.55f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.45f),
                            radius = size.width * 0.55f,
                        ),
                        radius = size.width * 0.55f,
                        center = Offset(size.width * 0.5f, size.height * 0.45f),
                    )
                    val horizon = size.height * 0.84f
                    val towerColors = listOf(
                        Color(0xFF4D7CFE), Color(0xFFB388FF), Color(0xFF2EE6A8), Color(0xFF4DD0E1))
                    listOf(0.16f to 0.42f, 0.38f to 0.72f, 0.60f to 0.52f, 0.82f to 0.64f)
                        .forEachIndexed { i, (x, hgt) ->
                            val tw = size.width * 0.15f
                            val x0 = size.width * x - tw / 2
                            val yTop = horizon - size.height * hgt
                            val dx = tw * 0.42f; val dy = -tw * 0.32f
                            val color = towerColors[i % towerColors.size]
                            val front = Path().apply {
                                moveTo(x0, horizon); lineTo(x0, yTop)
                                lineTo(x0 + tw, yTop); lineTo(x0 + tw, horizon); close()
                            }
                            val top = Path().apply {
                                moveTo(x0, yTop); lineTo(x0 + dx, yTop + dy)
                                lineTo(x0 + tw + dx, yTop + dy); lineTo(x0 + tw, yTop); close()
                            }
                            val side = Path().apply {
                                moveTo(x0 + tw, yTop); lineTo(x0 + tw + dx, yTop + dy)
                                lineTo(x0 + tw + dx, horizon + dy); lineTo(x0 + tw, horizon); close()
                            }
                            drawPath(front, Brush.verticalGradient(
                                listOf(color.copy(alpha = 0.75f), color.copy(alpha = 0.22f)),
                                startY = yTop, endY = horizon))
                            drawPath(side, color.copy(alpha = 0.30f))
                            drawPath(top, Color.White.copy(alpha = 0.55f))
                            drawPath(front, Color.White.copy(alpha = 0.85f), style = Stroke(1.4f))
                            drawPath(top, Color.White.copy(alpha = 0.9f), style = Stroke(1.4f))
                        }
                    for (i in 0 until 16) {
                        drawCircle(Color.White.copy(alpha = 0.85f), 1.6f,
                            Offset(size.width * ((i * 37) % 100) / 100f,
                                size.height * ((i * 53) % 75) / 100f))
                    }
                }
                BackgroundStyle.PS2NERD -> {
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.56f
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = 0.85f),
                                Color(0xFF4D7CFE).copy(alpha = 0.45f), Color.Transparent),
                            center = Offset(cx, cy), radius = size.width * 0.42f),
                        radius = size.width * 0.42f, center = Offset(cx, cy))
                    val ringColors = listOf(
                        Color(0xFF4D7CFE), Color(0xFFB388FF),
                        Color(0xFF2EE6A8), Color(0xFF4DD0E1))
                    for (ring in 0..2) {
                        val r = size.width * (0.16f + ring * 0.13f)
                        drawOval(
                            color = ringColors[ring].copy(alpha = 0.75f),
                            topLeft = Offset(cx - r, cy - r * 0.42f),
                            size = Size(r * 2f, r * 0.84f),
                            style = Stroke(1.4f))
                        val count = 6 + ring * 4
                        for (i in 0 until count) {
                            val a = i.toFloat() / count * 2f * PI.toFloat() + ring * 0.4f
                            val bx = cx + cos(a) * r
                            val by = cy + sin(a) * r * 0.42f
                            val tw = size.width * 0.055f
                            val th = size.height * (0.52f - ring * 0.13f) *
                                (0.75f + ((i * 37) % 10) / 40f)
                            val color = ringColors[(i + ring) % ringColors.size]
                            val front = Path().apply {
                                moveTo(bx - tw / 2, by); lineTo(bx - tw / 2, by - th)
                                lineTo(bx + tw / 2, by - th); lineTo(bx + tw / 2, by); close()
                            }
                            drawPath(front, Brush.verticalGradient(
                                listOf(color.copy(alpha = 0.80f), color.copy(alpha = 0.20f)),
                                startY = by - th, endY = by))
                            drawPath(front, Color.White.copy(alpha = 0.85f), style = Stroke(1.1f))
                        }
                    }
                    val tw = size.width * 0.07f
                    val th = size.height * 0.72f
                    val front = Path().apply {
                        moveTo(cx - tw / 2, cy); lineTo(cx - tw / 2, cy - th)
                        lineTo(cx + tw / 2, cy - th); lineTo(cx + tw / 2, cy); close()
                    }
                    drawPath(front, Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.95f),
                            Color(0xFF4D7CFE).copy(alpha = 0.35f)),
                        startY = cy - th, endY = cy))
                    drawPath(front, Color.White, style = Stroke(1.4f))
                    for (i in 0 until 14) {
                        drawCircle(Color.White.copy(alpha = 0.85f), 1.5f,
                            Offset(size.width * ((i * 41) % 100) / 100f,
                                size.height * ((i * 59) % 70) / 100f))
                    }
                }
            }
        }
    }
}

/**
 * Logica pura del pannello rapido (testabile JVM): ordine tema come
 * in anteprima, chiave hint una tantum, soglia chiusura a trascino.
 */
object QuickPanelLogic {
    const val HINT_KEY = "quick_panel_hint_seen"
    const val DISMISS_DRAG_PX = 260f
    val themeOrder: List<ThemeMode> = listOf(
        ThemeMode.CHIARO, ThemeMode.SCURO, ThemeMode.SISTEMA)
    fun shouldShowHint(seen: Boolean): Boolean = !seen
    fun shouldDismissOnDrag(offsetPx: Float): Boolean =
        offsetPx > DISMISS_DRAG_PX
    fun shortBackgroundLabel(style: BackgroundStyle): String =
        when (style) {
            BackgroundStyle.MINIMALE -> "Minimale"
            BackgroundStyle.CERCHI -> "Cerchi"
            BackgroundStyle.TECH -> "Tech"
            BackgroundStyle.PS2NERD -> "PS2"
        }
}

/**
 * Pannello rapido (pilota VideoLibera v2.5.0): pressione lunga
 * sull'ingranaggio. Solo le scelte frequenti (tema, animazioni,
 * sfondo) con effetto immediato restando sulla sezione corrente;
 * palette/server/Le tue app/aggiornamenti restano in Aspetto
 * completo, niente duplicazioni. Chiusura: trascino in giu'
 * dall'impugnatura, tocco fuori, Indietro (gestito dal chiamante).
 * Entrata a molla SuiteMotion secondo preset; animazioni spente o
 * ridotte dal sistema = comparsa immediata.
 */
@Composable
fun QuickPanelSheet(
    visible: Boolean,
    themeMode: ThemeMode, onThemeMode: (ThemeMode) -> Unit,
    motionEnabled: Boolean, onMotionEnabled: (Boolean) -> Unit,
    motionStyle: MotionStyle, onMotionStyle: (MotionStyle) -> Unit,
    background: BackgroundStyle, onBackground: (BackgroundStyle) -> Unit,
    onOpenAppearance: () -> Unit,
    onDismiss: () -> Unit,
) {
    val motionOn = LocalSuiteMotionEnabled.current
    val tokens = rememberMotionTokens()
    var dragY by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(visible) { if (!visible) dragY = 0f }
    AnimatedVisibility(
        visible = visible,
        enter = if (motionOn) fadeIn(tokens.softSpring) else EnterTransition.None,
        exit = if (motionOn) fadeOut(tokens.softSpring) else ExitTransition.None,
    ) {
        Box(Modifier.fillMaxSize()) {
            // Velo: tocco fuori chiude, la sezione sotto non si tocca.
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember {
                            MutableInteractionSource() },
                        indication = null,
                    ) { onDismiss() }
            )
            AnimatedVisibility(
                visible = visible,
                enter = if (motionOn) slideInVertically(
                    animationSpec = tokens.slideSpring,
                    initialOffsetY = { it },
                ) else EnterTransition.None,
                exit = if (motionOn) slideOutVertically(
                    animationSpec = tokens.slideSpring,
                    targetOffsetY = { it },
                ) else ExitTransition.None,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                val bottomInset = WindowInsets.systemBars
                    .asPaddingValues().calculateBottomPadding()
                Column(
                    Modifier.fillMaxWidth()
                        .graphicsLayer {
                            translationY = dragY.coerceAtLeast(0f)
                        }
                        .clip(RoundedCornerShape(
                            topStart = 28.dp, topEnd = 28.dp))
                        .background(MaterialTheme.colorScheme
                            .surfaceContainerLow.copy(alpha = 0.97f))
                        .border(1.dp, MaterialTheme.colorScheme
                            .outlineVariant.copy(alpha = 0.6f),
                            RoundedCornerShape(
                                topStart = 28.dp, topEnd = 28.dp))
                        .padding(start = 20.dp, end = 20.dp, top = 10.dp,
                            bottom = bottomInset + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Impugnatura + titolo: zona di trascino in giu'.
                    Column(
                        Modifier.fillMaxWidth()
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (QuickPanelLogic
                                                .shouldDismissOnDrag(dragY))
                                            onDismiss()
                                        dragY = 0f
                                    },
                                    onDragCancel = { dragY = 0f },
                                ) { change, dragAmount ->
                                    change.consume()
                                    dragY = (dragY + dragAmount)
                                        .coerceAtLeast(0f)
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(width = 44.dp, height = 5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colorScheme
                                    .onSurfaceVariant.copy(alpha = 0.45f))
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Pannello rapido",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.Start))
                        Text(
                            "Le scelte frequenti, senza entrare in Aspetto",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Start))
                    }
                    Text("Tema", style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QuickPanelLogic.themeOrder.forEach { mode ->
                            FilterChip(
                                selected = themeMode == mode,
                                onClick = { onThemeMode(mode) },
                                label = { Text(mode.label, maxLines = 1,
                                    softWrap = false) },
                                colors = contrastChipColors(),
                                border = contrastChipBorder(themeMode == mode),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Animazioni",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        Switch(checked = motionEnabled,
                            onCheckedChange = onMotionEnabled)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MotionStyle.entries.forEach { style ->
                            FilterChip(
                                selected = motionStyle == style,
                                onClick = { onMotionStyle(style) },
                                enabled = motionEnabled,
                                label = { Text(style.label, maxLines = 1,
                                    softWrap = false) },
                                colors = contrastChipColors(),
                                border = contrastChipBorder(
                                    motionStyle == style),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text("Sfondo", style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BackgroundStyle.entries.forEach { style ->
                            val selected = background == style
                            Column(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .border(
                                        if (selected) 2.5.dp else 1.dp,
                                        if (selected) MaterialTheme
                                            .colorScheme.primary
                                        else MaterialTheme.colorScheme
                                            .outlineVariant,
                                        RoundedCornerShape(16.dp))
                                    .suiteClickable { onBackground(style) }
                                    .padding(4.dp),
                                horizontalAlignment =
                                    Alignment.CenterHorizontally,
                            ) {
                                BackgroundPreview(style,
                                    Modifier.fillMaxWidth().height(44.dp))
                                Text(
                                    (if (selected) "✓ " else "") +
                                        QuickPanelLogic
                                            .shortBackgroundLabel(style),
                                    style = MaterialTheme.typography
                                        .labelMedium,
                                    fontWeight = if (selected)
                                        FontWeight.Bold else null,
                                    maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    TextButton(
                        onClick = onOpenAppearance,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text("Apri Aspetto completo  ›",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}
