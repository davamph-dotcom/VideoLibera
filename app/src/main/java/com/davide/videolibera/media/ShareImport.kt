package com.davide.videolibera.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.davide.videolibera.AppState
import java.io.File

data class ImportedShareFile(val file: File, val originalName: String, val mime: String) {
    val uri: Uri get() = Uri.fromFile(file)
}

/** Copia immediata di uno stream condiviso: il grant temporaneo di
 * WhatsApp/altre app può scadere o non coprire ClipData/EXTRA_STREAM
 * allo stesso modo. Da qui in poi converter/editor/karaoke usano solo
 * il file locale, con nome originale conservato. */
fun copySharedToCache(ctx: Context, uri: Uri, route: String): ImportedShareFile {
    val resolver = ctx.contentResolver
    var name = displayName(ctx, uri)
    var declaredSize = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                if (!c.isNull(1)) declaredSize = c.getLong(1)
            }
        }
    }.onFailure { AppState.addLog("Condivisione $route: metadati URI non leggibili: ${it.message}") }
    val mime = resolver.getType(uri)?.lowercase().orEmpty()
    if (!name.contains('.')) {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        if (!ext.isNullOrBlank()) name = "$name.$ext"
    }
    val safe = name.replace(Regex("""[^\p{L}\p{N} _\-.]"""), "_").trim()
        .ifBlank { "file-condiviso" }
    val dir = File(ctx.cacheDir, "shared_import/$route").apply { mkdirs() }
    var out = File(dir, safe)
    if (out.exists()) {
        val stem = safe.substringBeforeLast('.', safe)
        val ext = safe.substringAfterLast('.', "")
        var n = 2
        while (out.exists()) {
            out = File(dir, if (ext.isBlank()) "$stem ($n)" else "$stem ($n).$ext")
            n++
        }
    }
    val input = resolver.openInputStream(uri)
        ?: throw IllegalStateException("Stream condiviso non apribile: $name")
    try {
        input.buffered().use { inp ->
            out.outputStream().buffered().use { inp.copyTo(it, 128 * 1024) }
        }
    } catch (e: Exception) {
        out.delete()
        throw e
    }
    require(out.length() > 0) { "File condiviso vuoto: $name" }
    AppState.addLog("Condivisione $route importata: nome=$name mime=${mime.ifBlank { "-" }} " +
        "byte=${out.length()} dichiarati=$declaredSize cache=${out.name}")
    return ImportedShareFile(out, name, mime)
}
