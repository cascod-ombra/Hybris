package com.hybris.app.data.personal

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.hybris.app.data.local.MusicDao
import com.hybris.app.data.local.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import com.hybris.app.i18n.tr

/**
 * I tuoi file audio: cartelle seguite e file singoli scelti dal telefono.
 *
 * Ogni file diventa un brano con id `local-<impronta>`, ricavato da nome e dimensione del file:
 * lo stesso file aggiunto sul PC ha lo stesso id, così una playlist sincronizzata lo ritrova.
 * Un brano personale che su questo telefono non c'è resta in elenco ma grigio ("solo sull'altro
 * dispositivo") e diventa suonabile appena si aggiunge lo stesso file.
 *
 * L'indice sta in un file JSON dell'app (niente tabelle nuove nel database); i brani vanno anche
 * nella tabella dei brani, così preferiti, playlist, statistiche e cronologia funzionano come per
 * gli altri.
 */
class PersonalFiles(private val context: Context, private val dao: () -> MusicDao) {

    @Serializable
    data class Source(val uri: String, val folder: Boolean, val name: String)

    @Serializable
    data class Entry(
        val id: String,
        val uri: String,
        val name: String,
        val size: Long,
        val title: String,
        val artist: String,
        val durationSec: Long,
        /** Copertina incorporata salvata come file (`file://…`), o vuota. */
        val art: String = "",
        /** Da quale cartella o file scelto viene. */
        val source: String = ""
    )

    @Serializable
    data class Index(val sources: List<Source> = emptyList(), val entries: List<Entry> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(context.filesDir, "personal_files.json")
    private val artDir = File(context.filesDir, "personal_art")
    private val lock = Mutex()

    private val _index = MutableStateFlow(load())
    val index: StateFlow<Index> = _index.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    /** URI del file su questo telefono, o null se il brano personale qui non c'è. */
    fun uriFor(id: String): Uri? = _index.value.entries.firstOrNull { it.id == id }?.uri?.let(Uri::parse)

    fun isAvailable(id: String): Boolean = _index.value.entries.any { it.id == id }

    suspend fun addFolder(tree: Uri) = addSources(listOf(tree), folder = true)

    suspend fun addFiles(files: List<Uri>) = addSources(files, folder = false)

    private suspend fun addSources(uris: List<Uri>, folder: Boolean) {
        if (uris.isEmpty()) return
        lock.withLock {
            val added = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    // Senza permesso persistente l'accesso sparirebbe al riavvio.
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }.getOrElse { return@mapNotNull null }
                    Source(uri.toString(), folder, displayName(uri, folder) ?: if (folder) tr("Cartella") else tr("File"))
                }
            }
            val sources = (_index.value.sources + added).distinctBy { it.uri }
            save(_index.value.copy(sources = sources))
        }
        rescan()
    }

    /** Toglie una cartella o un file: i brani restano nelle playlist, grigi finché non tornano. */
    suspend fun remove(source: Source) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(Uri.parse(source.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            save(_index.value.copy(sources = _index.value.sources.filter { it.uri != source.uri }))
        }
        rescan()
    }

    /**
     * Rilegge cartelle e file: nuovi file entrano, quelli spariti escono. I metadati si leggono
     * solo per i file nuovi o cambiati (stesso uri e stessa dimensione = già noto).
     */
    suspend fun rescan() {
        lock.withLock {
            _scanning.value = true
            try {
                val old = _index.value
                val known = old.entries.associateBy { it.uri to it.size }
                val found = withContext(Dispatchers.IO) {
                    old.sources.flatMap { src ->
                        val uri = Uri.parse(src.uri)
                        val files = if (src.folder) listTree(uri) else listOfNotNull(single(uri))
                        files.mapNotNull { f -> known[f.uri.toString() to f.size]?.copy(source = src.uri) ?: read(f, src.uri) }
                    }.distinctBy { it.id }
                }
                save(old.copy(entries = found))
                withContext(Dispatchers.IO) {
                    val dao = dao()
                    for (e in found) {
                        dao.insertTrackIfAbsent(e.toTrack())
                        dao.updatePersonalMeta(e.id, e.title, e.artist, e.durationSec, e.art)
                    }
                    val keepArt = found.map { it.art }.toSet()
                    artDir.listFiles().orEmpty().filter { "file://" + it.absolutePath !in keepArt }.forEach { it.delete() }
                }
            } finally {
                _scanning.value = false
            }
        }
    }

    private data class Found(val uri: Uri, val name: String, val size: Long)

    /** File audio della cartella e delle sottocartelle. */
    private fun listTree(tree: Uri): List<Found> {
        val out = ArrayList<Found>()
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return out
        val pending = ArrayDeque(listOf(rootId))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        var visited = 0
        while (pending.isNotEmpty() && visited < MAX_FOLDERS) {
            visited++
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, pending.removeFirst())
            runCatching {
                context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1).orEmpty()
                        val mime = c.getString(2).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pending.addLast(id)
                        } else if (isAudio(name, mime) && out.size < MAX_FILES) {
                            out += Found(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, c.getLong(3))
                        }
                    }
                }
            }
        }
        return out
    }

    private fun single(uri: Uri): Found? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else Found(uri, c.getString(0).orEmpty(), c.getLong(1))
        }
    }.getOrNull()

    private fun displayName(uri: Uri, folder: Boolean): String? = runCatching {
        if (folder) {
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } else single(uri)?.name
    }.getOrNull()

    /** Titolo, artista, durata e copertina dai tag; senza tag il nome del file. */
    private fun read(f: Found, source: String): Entry? {
        val id = idFor(f.name, f.size)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, f.uri)
            val title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty()
            val artist = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))?.trim().orEmpty()
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val art = r.embeddedPicture?.let { bytes ->
                artDir.mkdirs()
                val dest = File(artDir, "$id.jpg")
                dest.writeBytes(bytes)
                "file://" + dest.absolutePath
            }.orEmpty()
            Entry(
                id = id,
                uri = f.uri.toString(),
                name = f.name,
                size = f.size,
                title = title.ifEmpty { titleFromName(f.name) },
                artist = artist.ifEmpty { tr("File personale") },
                durationSec = ms / 1000,
                art = art,
                source = source
            )
        } catch (_: Exception) {
            null // file illeggibile o non audio
        } finally {
            runCatching { r.release() }
        }
    }

    private fun load(): Index = runCatching { json.decodeFromString<Index>(file.readText()) }.getOrDefault(Index())

    private fun save(index: Index) {
        _index.value = index
        runCatching {
            val tmp = File(file.parentFile, file.name + ".part")
            tmp.writeText(json.encodeToString(Index.serializer(), index))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        const val PREFIX = "local-"
        private const val MAX_FILES = 20_000
        private const val MAX_FOLDERS = 5_000
        private val AUDIO_EXT = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "aif")

        fun isPersonal(id: String) = id.startsWith(PREFIX)

        /**
         * Id del brano da nome e dimensione del file (uguale su telefono e PC): prime 16 cifre
         * esadecimali dello SHA-1 di "<nome in minuscolo>|<byte>".
         */
        fun idFor(name: String, size: Long): String {
            val digest = MessageDigest.getInstance("SHA-1").digest("${name.lowercase()}|$size".toByteArray(Charsets.UTF_8))
            return PREFIX + digest.joinToString("") { "%02x".format(it) }.take(16)
        }

        fun isAudio(name: String, mime: String): Boolean =
            mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO_EXT

        /** "01 - Artista - Titolo.flac" → "01 - Artista - Titolo" (senza estensione). */
        fun titleFromName(name: String): String = name.substringBeforeLast('.').ifBlank { name }
    }
}

fun PersonalFiles.Entry.toTrack() = TrackEntity(
    id = id,
    title = title,
    artist = artist,
    durationSec = durationSec,
    lowResThumbUrl = art,
    highResThumbUrl = art
)
