package com.hybris.app.data.cloud

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException

/*
 * Backup in una cartella a scelta dell'utente (Storage Access Framework), come su Windows (cloud/ in
 * Rust): nessun account, nessun server, nessun identificativo. Se la cartella è sincronizzata da
 * Google Drive, OneDrive, Dropbox o Syncthing, il cloud lo fa quell'app.
 */

/** Perché un'operazione sulla cartella non è riuscita. */
sealed class FolderError(val message: String) {
    /** La cartella non c'è più o il permesso è stato tolto: va scelta di nuovo. */
    class Gone(val detail: String) : FolderError("La cartella del backup non è più raggiungibile: sceglila di nuovo.")
    data object Full : FolderError("Lo spazio nella cartella del backup è finito.")
    class Io(val detail: String) : FolderError("Non riesco a scrivere nella cartella del backup ($detail). Riprovo più tardi.")

    override fun toString(): String = when (this) {
        is Gone -> "Gone($detail)"
        is Io -> "Io($detail)"
        else -> javaClass.simpleName
    }
}

class FolderException(val error: FolderError) : Exception(error.toString())

/** Un file della cartella del backup. [modified] in millisecondi (0 se l'app che la ospita non lo dice). */
data class CloudItem(val name: String, val size: Long = 0, val modified: Long = 0)

/** Dove stanno i file del backup. Sostituibile nei test con una cartella in memoria. */
interface CloudTarget {
    /** Scrive (o sovrascrive) un file nella cartella del backup o in una sua sottocartella; la crea se manca. */
    suspend fun upload(name: String, body: ByteArray, folder: String? = null)

    /** File della cartella del backup (non le sottocartelle). */
    suspend fun list(): List<CloudItem>

    /** File di una sottocartella; cartella che non c'è = nessun file. */
    suspend fun listFolder(folder: String): List<CloudItem>

    suspend fun download(name: String, folder: String? = null): ByteArray

    /** Cancella un file; se non c'è già più va bene lo stesso. */
    suspend fun delete(name: String, folder: String? = null)
}

object Backup {
    /** Cartella delle copie del giorno, dentro la cartella del backup. */
    const val VERSIONS = "versions"

    fun safeName(name: String) = name.isNotEmpty() && name.length <= 100 && name.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '.' }
}

class FolderTarget(private val context: Context, private val tree: Uri) : CloudTarget {
    private val resolver get() = context.contentResolver

    private class Child(val id: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

    private val rootId: String get() = try {
        DocumentsContract.getTreeDocumentId(tree)
    } catch (e: IllegalArgumentException) {
        throw FolderException(FolderError.Gone("indirizzo non valido"))
    }

    private fun docUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** Esegue [block] traducendo gli errori del sistema in [FolderException]. */
    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: FolderException) {
            throw e
        } catch (e: SecurityException) {
            throw FolderException(FolderError.Gone("permesso tolto"))
        } catch (e: FileNotFoundException) {
            throw FolderException(FolderError.Gone("non trovata"))
        } catch (e: IllegalArgumentException) {
            throw FolderException(FolderError.Gone(e.message.orEmpty()))
        } catch (e: IOException) {
            throw FolderException(if (e.message.orEmpty().contains("ENOSPC")) FolderError.Full else FolderError.Io(e.message ?: e.javaClass.simpleName))
        } catch (e: RuntimeException) {
            // Alcune app di cloud lanciano eccezioni proprie quando sono offline o chiuse.
            throw FolderException(FolderError.Io(e.message ?: e.javaClass.simpleName))
        }
    }

    private fun children(dirId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val c = resolver.query(uri, cols, null, null, null) ?: throw FolderException(FolderError.Io("la cartella non risponde"))
        return c.use {
            buildList {
                while (it.moveToNext()) {
                    add(Child(
                        it.getString(0), it.getString(1).orEmpty(), it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                        if (it.isNull(3)) 0 else it.getLong(3), if (it.isNull(4)) 0 else it.getLong(4)
                    ))
                }
            }
        }
    }

    /** Id della sottocartella [name] di [parent]; con [create] la crea se manca. */
    private fun subFolder(parent: String, name: String, create: Boolean): String? {
        children(parent).firstOrNull { it.isDir && it.name == name }?.let { return it.id }
        if (!create) return null
        val made = DocumentsContract.createDocument(resolver, docUri(parent), DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw FolderException(FolderError.Io("cartella non creata"))
        return DocumentsContract.getDocumentId(made)
    }

    private fun dirFor(folder: String?, create: Boolean): String? {
        require(folder == null || Backup.safeName(folder))
        return if (folder == null) rootId else subFolder(rootId, folder, create)
    }

    override suspend fun upload(name: String, body: ByteArray, folder: String?) {
        require(Backup.safeName(name))
        io {
            val dir = dirFor(folder, create = true)!!
            val existing = children(dir).firstOrNull { !it.isDir && it.name == name }
            val doc = if (existing != null) docUri(existing.id) else {
                DocumentsContract.createDocument(resolver, docUri(dir), "application/json", name)
                    ?: throw FolderException(FolderError.Io("file non creato"))
            }
            // "wt": svuota e riscrive il file. Alcune app di cloud non sanno troncare: allora si
            // cancella il file e se ne crea uno nuovo (un file più corto non deve tenere i vecchi byte).
            val out = runCatching { resolver.openOutputStream(doc, "wt") }.getOrNull() ?: run {
                if (existing != null) DocumentsContract.deleteDocument(resolver, doc)
                val fresh = DocumentsContract.createDocument(resolver, docUri(dir), "application/json", name)
                    ?: throw FolderException(FolderError.Io("file non creato"))
                resolver.openOutputStream(fresh) ?: throw FolderException(FolderError.Io("file non scrivibile"))
            }
            out.use { it.write(body) }
        }
    }

    private fun files(dir: String?): List<CloudItem> =
        if (dir == null) emptyList() else children(dir).filter { !it.isDir }.map { CloudItem(it.name, it.size, it.modified) }

    override suspend fun list(): List<CloudItem> = io { files(rootId) }

    override suspend fun listFolder(folder: String): List<CloudItem> = io { files(dirFor(folder, create = false)) }

    override suspend fun download(name: String, folder: String?): ByteArray {
        require(Backup.safeName(name))
        return io {
            val dir = dirFor(folder, create = false) ?: throw FileNotFoundException(name)
            val f = children(dir).firstOrNull { !it.isDir && it.name == name } ?: throw FileNotFoundException(name)
            val input = resolver.openInputStream(docUri(f.id)) ?: throw FileNotFoundException(name)
            input.use { readLimited(it) }
        }
    }

    override suspend fun delete(name: String, folder: String?) {
        require(Backup.safeName(name))
        io {
            val dir = dirFor(folder, create = false) ?: return@io
            val f = children(dir).firstOrNull { !it.isDir && it.name == name } ?: return@io
            DocumentsContract.deleteDocument(resolver, docUri(f.id))
        }
    }

    companion object {
        private const val MAX_BODY = 32L * 1024 * 1024

        private fun readLimited(input: java.io.InputStream): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (total < MAX_BODY) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), MAX_BODY - total).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            return out.toByteArray()
        }

        /** Nome della cartella scelta, per mostrarlo nelle impostazioni. */
        fun displayName(context: Context, tree: Uri): String = runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty().ifEmpty { tree.lastPathSegment.orEmpty() }
    }
}
