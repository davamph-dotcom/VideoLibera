package com.davide.videolibera

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import com.davide.videolibera.media.BackgroundWork
import com.davide.videolibera.media.YouTubeUrl
import com.davide.videolibera.ui.VideoLiberaApp

/**
 * Contratto suite: extra standard per origine/titolo, più artista,
 * durata e traccia guida per il ponte karaoke da VoceLibera.
 * - ORIGIN: package dell'app mittente
 * - TITLE / ARTIST: titolo e artista per ricerca testo LRCLIB
 * - DURATION_MS: durata attesa, per avviso versione incompatibile
 * - GUIDE_URI: voce guida opzionale (secondo stream)
 * - MODE: "karaoke" apre direttamente la scheda Karaoke
 */
object SuiteContract {
    const val EXTRA_ORIGIN = "com.davide.suite.ORIGIN"
    const val EXTRA_TITLE = "com.davide.suite.TITLE"
    const val EXTRA_ARTIST = "com.davide.suite.ARTIST"
    const val EXTRA_DURATION_MS = "com.davide.suite.DURATION_MS"
    const val EXTRA_GUIDE_URI = "com.davide.suite.GUIDE_URI"
    const val EXTRA_MODE = "com.davide.suite.MODE"
}

data class IncomingShare(
    val uris: List<Uri>,
    val origin: String?,
    val title: String?,
    val artist: String?,
    val durationMs: Long,
    val guideUri: Uri?,
    val mode: String?,
    /** Link YouTube condiviso (ACTION_SEND text/plain o ACTION_VIEW):
     *  apre la sezione Scarica precompilata, con analisi automatica
     *  se il link è riconosciuto. */
    val youtubeLink: String? = null,
    val youtubeAutoAnalyze: Boolean = false,
    /** Tap su notifica lavoro background: riapri questa scheda
     *  (proposta editor / risultato), senza importare file. */
    val openTab: String? = null,
    val stamp: Long = System.nanoTime(),
)

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf<IncomingShare?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(applicationContext)
        BackgroundWork.init(applicationContext)
        incoming.value = runCatching { extract(intent) }
            .onFailure { AppState.addLog("Intent ingresso illeggibile: ${it.message}") }
            .getOrNull()
        setContent { VideoLiberaApp(incoming.value) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runCatching { extract(intent) }
            .onFailure { AppState.addLog("Intent ingresso illeggibile: ${it.message}") }
            .getOrNull()?.let { incoming.value = it }
    }

    private fun extract(intent: Intent?): IncomingShare? {
        if (intent == null) return null
        // Tap su notifica di lavoro background: solo riapertura scheda.
        intent.getStringExtra(BackgroundWork.EXTRA_OPEN_TAB)?.let { tab ->
            AppState.addLog("Riapertura da notifica lavoro: scheda $tab")
            return IncomingShare(
                uris = emptyList(), origin = null, title = null,
                artist = null, durationMs = 0L, guideUri = null,
                mode = null, openTab = tab)
        }
        val componentMode = when (intent.component?.className?.substringAfterLast('.')) {
            "ConvertAlias" -> "convert"
            "StoriesAlias" -> "stories"
            "EditAlias" -> "editor"
            "KaraokeAlias" -> "karaoke"
            "DownloadAlias" -> "download"
            else -> null
        }
        fun streamUris(): List<Uri> {
            val found = linkedSetOf<Uri>()
            // WhatsApp e altre app non sono coerenti: alcuni mettono lo
            // stream solo in ClipData, altri solo in EXTRA_STREAM, altri
            // in entrambi. Raccogli tutto, senza duplicati.
            intent.clipData?.let { cd ->
                for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let(found::add)
            }
            when (intent.action) {
                Intent.ACTION_VIEW -> intent.data?.takeIf {
                    it.scheme == "content" || it.scheme == "file" }?.let(found::add)
                Intent.ACTION_SEND -> {
                    val uri = if (Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                    uri?.let(found::add)
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val list = if (Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                    list?.let(found::addAll)
                }
            }
            return found.toList()
        }
        val uris = streamUris()
        val sharedText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString?.takeIf {
                it.startsWith("http", ignoreCase = true) }
            else -> null
        }
        // Un video WhatsApp può avere anche didascalia EXTRA_TEXT: se
        // c'è uno stream, è un file, mai un link da scaricare.
        if (uris.isEmpty() && !sharedText.isNullOrBlank()) {
            val id = YouTubeUrl.extractVideoId(sharedText)
            AppState.addLog("Handoff link: action=${intent.action} " +
                "alias=${componentMode ?: "-"} youtube=" +
                if (id != null) "id=$id" else "non riconosciuto")
            return IncomingShare(
                uris = emptyList(), origin = null, title = null,
                artist = null, durationMs = 0L, guideUri = null,
                mode = "download",
                youtubeLink = id?.let { YouTubeUrl.canonicalUrl(it) }
                    ?: sharedText.trim(),
                youtubeAutoAnalyze = id != null)
        }
        if (uris.isEmpty()) {
            if (intent.action in listOf(Intent.ACTION_SEND,
                    Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW))
                AppState.addLog("Handoff senza stream: action=${intent.action} " +
                    "type=${intent.type ?: "-"} alias=${componentMode ?: "-"} " +
                    "clipItems=${intent.clipData?.itemCount ?: 0} " +
                    "extraStream=${intent.hasExtra(Intent.EXTRA_STREAM)}")
            return null
        }
        val explicitGuide = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(SuiteContract.EXTRA_GUIDE_URI, Uri::class.java)
        else @Suppress("DEPRECATION")
            intent.getParcelableExtra(SuiteContract.EXTRA_GUIDE_URI) as? Uri
        // Nei ponti suite il secondo ClipData è la guida; nelle
        // condivisioni generiche karaoke il secondo file è guida solo
        // se l'utente ha scelto esplicitamente Karaoke.
        val guide = explicitGuide ?: if (
            (componentMode == "karaoke" ||
                intent.getStringExtra(SuiteContract.EXTRA_MODE) == "karaoke") &&
            uris.size > 1) uris[1] else null
        return IncomingShare(
            uris = uris,
            origin = intent.getStringExtra(SuiteContract.EXTRA_ORIGIN),
            title = intent.getStringExtra(SuiteContract.EXTRA_TITLE)
                ?: intent.getStringExtra(Intent.EXTRA_TITLE)
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT),
            artist = intent.getStringExtra(SuiteContract.EXTRA_ARTIST),
            durationMs = intent.getLongExtra(SuiteContract.EXTRA_DURATION_MS, 0L),
            guideUri = guide,
            mode = componentMode ?: intent.getStringExtra(SuiteContract.EXTRA_MODE),
        ).also {
            AppState.addLog("Handoff: action=${intent.action} type=${intent.type ?: "-"} " +
                "mode=${it.mode ?: "-"} origin=${it.origin ?: "-"} " +
                "stream=${it.uris.size} guida=${if (it.guideUri != null) "sì" else "no"} " +
                "durataMs=${it.durationMs} clipItems=${intent.clipData?.itemCount ?: 0} " +
                "grant=${intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0}")
        }
    }

}
