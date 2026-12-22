package com.davide.videolibera.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.davide.videolibera.AppState
import com.davide.videolibera.server.ServerPrefs
import com.davide.videolibera.server.ServerUrlSafety
import com.davide.videolibera.server.VIDEO_SERVER_PORT
import com.davide.videolibera.server.VideoServerClient
import com.davide.videolibera.server.classifyServerUrl
import com.davide.videolibera.server.engineLabel
import com.davide.videolibera.server.normalizeServerUrl
import com.davide.videolibera.server.parseServerQr
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Configurazione Server casa (VideoLibera Server sul notebook, porta
 * 8790): URL/token (token cifrato AES-GCM/KeyStore), avviso connessione
 * smart Tailscale/LAN/pubblico come nelle altre app suite, test con
 * identità servizio e motore dichiarato, import QR (fotocamera di
 * sistema o foto del QR, stesso pattern VoceLibera) oppure valori
 * manuali dal TXT del server sul Desktop.
 */

@Composable
internal fun ConnectionSafetyText(url: String) {
    val safety = classifyServerUrl(url) ?: return
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val green = if (dark) Color(0xFF81C784) else Color(0xFF1B7A43)
    val amber = if (dark) Color(0xFFFFCC80) else Color(0xFF9A5B00)
    val (text, color) = when (safety) {
        ServerUrlSafety.TAILSCALE ->
            "✓ Connessione protetta da Tailscale: il traffico è cifrato " +
                "nel tunnel anche se l'URL è HTTP. Se Tailscale va in " +
                "relay (niente connessione diretta) l'upload di video " +
                "grandi può essere lento: a casa preferisci l'indirizzo LAN." to green
        ServerUrlSafety.HTTPS -> "✓ Connessione HTTPS cifrata." to green
        ServerUrlSafety.LAN ->
            "⚠ HTTP in chiaro sulla rete di casa: va bene solo sulla tua " +
                "LAN fidata. Fuori casa usa l'indirizzo Tailscale (100.x) " +
                "o HTTPS; non aprire la porta sul router." to amber
        ServerUrlSafety.PUBLIC_HTTP ->
            "⛔ HTTP verso internet: token e file viaggerebbero in chiaro. " +
                "Non usarlo: passa a Tailscale (100.x) o HTTPS." to
                MaterialTheme.colorScheme.error
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
}

/** Legge un QR da una foto/screenshot (pattern VoceLibera, ZXing). */
internal fun decodeQrBitmap(bitmap: Bitmap?): String? {
    if (bitmap == null) return null
    val scaled = if (bitmap.width > 1600 || bitmap.height > 1600) {
        val ratio = 1600f / maxOf(bitmap.width, bitmap.height)
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
    } else bitmap
    val pixels = IntArray(scaled.width * scaled.height)
    scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
    val source = RGBLuminanceSource(scaled.width, scaled.height, pixels)
    val binary = BinaryBitmap(HybridBinarizer(source))
    val reader = MultiFormatReader().apply {
        setHints(mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        ))
    }
    return runCatching { reader.decode(binary).text }.getOrNull()
        ?: runCatching { reader.decodeWithState(binary).text }.getOrNull()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerCasaCard(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(ServerPrefs.url(ctx)) }
    var token by remember { mutableStateOf(ServerPrefs.token(ctx)) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    fun applyQr(text: String?) {
        val parsed = parseServerQr(text)
        if (parsed == null) {
            status = "QR non riconosciuto: serve il QR del VideoLibera " +
                "Server (videolibera://server). In alternativa copia URL " +
                "e token dal TXT del server sul Desktop."
            AppState.addLog("QR Server casa non riconosciuto")
            onMessage("QR non riconosciuto")
            return
        }
        url = parsed.first
        token = parsed.second
        ServerPrefs.save(ctx, url, token)
        status = "Configurato da QR: ${normalizeServerUrl(url)}. " +
            "Premi Test connessione per verificare identità e motore."
        onMessage("Server casa configurato da QR")
    }

    var qrPhotoFile by remember { mutableStateOf<File?>(null) }
    val qrCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()) { ok ->
        val f = qrPhotoFile
        if (ok && f != null && f.exists()) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        decodeQrBitmap(BitmapFactory.decodeFile(f.absolutePath))
                    }.getOrNull()
                }
                runCatching { f.delete() }
                applyQr(text)
            }
        }
    }
    val qrImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            decodeQrBitmap(BitmapFactory.decodeStream(input))
                        }
                    }.getOrNull()
                }
                applyQr(text)
            }
        }
    }

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Server casa", style = MaterialTheme.typography.titleLarge)
            Text(
                "VideoLibera Server sul notebook (porta $VIDEO_SERVER_PORT, " +
                    "ffmpeg con NVENC se disponibile): in Converti e " +
                    "nell'export Editor (clip singola) puoi scegliere " +
                    "Telefono o Server casa. Il file viene inviato solo " +
                    "dopo il tuo consenso esplicito, con dimensione e " +
                    "destinazione dichiarate; il risultato torna in " +
                    "Download/VideoLibera. Se il server è giù l'app te lo " +
                    "dice e ti propone l'elaborazione sul telefono, mai " +
                    "in silenzio.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "URL e token sono nel TXT del server sul Desktop del " +
                    "notebook (oppure nel suo QR, se l'installatore lo " +
                    "mostra). Il token resta salvato solo cifrato sul " +
                    "telefono (AES-GCM/KeyStore) e non finisce nei log.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(url, { url = it },
                label = { Text("URL server (es. http://192.168.1.157:$VIDEO_SERVER_PORT)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            ConnectionSafetyText(url)
            OutlinedTextField(token, { token = it },
                label = { Text("Token server") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !testing && url.isNotBlank(), onClick = {
                    val fixedUrl = normalizeServerUrl(url)
                    url = fixedUrl
                    ServerPrefs.save(ctx, fixedUrl, token)
                    testing = true
                    status = "Provo il Server casa a $fixedUrl…"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                VideoServerClient(fixedUrl, token.trim())
                                    .testConnection()
                            }
                        }
                        testing = false
                        result.onSuccess { (health, caps) ->
                            val engine = engineLabel(null,
                                caps.nvenc ?: health.nvenc)
                            status = "✓ ${health.summary()}" +
                                "\nMotore dichiarato: $engine" +
                                (caps.detail.takeIf { it.isNotBlank() }
                                    ?.let { "\n$it" } ?: "")
                            AppState.addLog("Test Server casa OK: " +
                                "${health.summary()} · $engine")
                            onMessage("Server casa raggiungibile: $engine")
                        }.onFailure {
                            status = "✗ ${it.message}"
                            AppState.addLog("Test Server casa fallito: " +
                                it.message)
                            onMessage("Server casa non raggiungibile: " +
                                "dettagli nella card Server casa")
                        }
                    }
                }) { Text(if (testing) "Provo…" else "Salva e prova connessione",
                    maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    val f = File(ctx.cacheDir, "qr-scan-videolibera.jpg")
                    qrPhotoFile = f
                    val uri = FileProvider.getUriForFile(
                        ctx, ctx.packageName + ".fileprovider", f)
                    runCatching { qrCamera.launch(uri) }.onFailure {
                        onMessage("Fotocamera non disponibile: " +
                            "importa la foto del QR")
                    }
                }) { Text("Scansiona QR", maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = {
                    runCatching { qrImport.launch(arrayOf("image/*")) }
                        .onFailure {
                            onMessage("Selettore foto non disponibile")
                        }
                }) { Text("Foto del QR", maxLines = 1, softWrap = false) }
            }
            status?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            if (ServerPrefs.configured(ctx) && status == null) {
                Text("Configurato: ${normalizeServerUrl(ServerPrefs.url(ctx))} " +
                    "(token salvato cifrato). Premi Test per verificare " +
                    "che risponda e con quale motore.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Riferimento esplicito: niente porte sul router.
            Text("Nessuna porta da aprire sul modem: in casa usa " +
                "l'indirizzo LAN del notebook, fuori casa Tailscale " +
                "(100.x) con lo stesso account. Notebook in standby = " +
                "server irraggiungibile.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
