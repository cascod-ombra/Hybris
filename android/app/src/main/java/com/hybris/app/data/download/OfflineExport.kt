package com.hybris.app.data.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hybris.app.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Esporta i brani scaricati (Libreria › Offline) in una cartella scelta, con nomi leggibili
 * ("Artista - Titolo.webm" o ".m4a"): da lì si aprono con VLC o si convertono in MP3. Uguale su
 * Windows (windows/src/export.rs).
 */
object OfflineExport {
    private val RESERVED = setOf("con", "prn", "aux", "nul") + (1..9).flatMap { listOf("com$it", "lpt$it") }
    private const val MAX_STEM = 120

    private fun clean(s: String): String =
        s.map { c -> if (c.isISOControl() || c in "\\/:*?\"<>|") ' ' else c }.joinToString("")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * "Artista - Titolo.ext" valido su Android, Windows e chiavette FAT; [taken] (minuscolo) evita
     * i doppioni nella stessa esportazione: il secondo diventa "… (2).ext".
     */
    fun fileName(artist: String, title: String, ext: String, taken: MutableSet<String>): String {
        val a = clean(artist)
        val t = clean(title)
        var stem = when {
            a.isNotEmpty() && t.isNotEmpty() -> "$a - $t"
            t.isNotEmpty() -> t
            a.isNotEmpty() -> a
            else -> "Brano"
        }
        if (stem.codePointCount(0, stem.length) > MAX_STEM) stem = stem.substring(0, stem.offsetByCodePoints(0, MAX_STEM))
        stem = stem.trimEnd('.', ' ').ifEmpty { "Brano" }
        if (stem.lowercase() in RESERVED) stem += "_"
        val e = ext.trimStart('.')
        var name = "$stem.$e"
        var n = 2
        while (!taken.add(name.lowercase())) {
            name = "$stem ($n).$e"
            n++
        }
        return name
    }

    fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "m4a", "mp4" -> "audio/mp4"
        "webm" -> "audio/webm"
        "opus", "ogg" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        else -> "application/octet-stream"
    }

    data class Report(val copied: Int, val already: Int, val failed: Int)

    /**
     * Copia i file nella cartella [tree] scelta con il selettore di sistema. Un file con lo stesso
     * nome e la stessa grandezza c'è già: si salta (un'esportazione ripetuta non fa doppioni).
     */
    suspend fun export(context: Context, tracks: List<Track>, tree: Uri): Report = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // Quello che c'è già nella cartella: nome → grandezza.
        val existing = HashMap<String, Long>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        runCatching {
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                while (c.moveToNext()) existing[c.getString(0).lowercase()] = if (c.isNull(1)) -1L else c.getLong(1)
            }
        }
        val taken = HashSet<String>()
        var copied = 0
        var already = 0
        var failed = 0
        for (t in tracks) {
            val src = t.localFilePath?.let(::File)?.takeIf { it.isFile }
            if (src == null) { failed++; continue }
            val ext = src.extension.ifEmpty { "webm" }
            val len = src.length()
            var name = fileName(t.artist, t.title, ext, taken)
            // Stesso nome ma file diverso: un altro nome, mai sovrascrivere.
            while (existing[name.lowercase()]?.let { it != len } == true) name = fileName(t.artist, t.title, ext, taken)
            if (existing[name.lowercase()] == len) { already++; continue }
            // Il tipo che il telefono associa all'estensione: così non ne aggiunge una seconda.
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: mimeOf(ext)
            val ok = runCatching {
                val doc = DocumentsContract.createDocument(resolver, dir, mime, name) ?: error("cartella non scrivibile")
                try {
                    resolver.openOutputStream(doc)?.use { out -> src.inputStream().use { it.copyTo(out) } } ?: error("cartella non scrivibile")
                } catch (e: Throwable) {
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    throw e
                }
            }.onFailure { com.hybris.app.player.PlaybackDiagnostics.log("Esportazione di ${t.id} non riuscita: ${it.message}") }.isSuccess
            if (ok) copied++ else failed++
        }
        Report(copied, already, failed)
    }
}
