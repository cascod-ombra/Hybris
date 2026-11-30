package com.hybris.app.data.importer

import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.local.MusicDao
import com.hybris.app.data.local.PlaylistEntity
import com.hybris.app.data.local.toEntity
import com.hybris.app.player.PlaybackDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import com.hybris.app.i18n.tr

/**
 * Unione a tre vie tra la playlist di YouTube (remota), la copia nel telefono (locale) e
 * l'elenco remoto visto all'ultima lettura (base). Logica pura, coperta dai test.
 *
 * - Brani comparsi nella remota dall'ultima volta → in fondo alla locale, se non ci sono già.
 * - Brani spariti dalla remota → tolti dalla locale, solo se c'erano anche nella base.
 * - Quello che l'utente ha aggiunto o tolto a mano nel telefono resta com'è.
 * - Senza base (playlist importate prima della 1.19) si aggiungono solo i brani mancanti, non
 *   si toglie niente: non si sa cosa l'utente abbia tolto di proposito.
 * - Remota vuota → nessun cambio: di solito è una lettura fallita o una playlist diventata
 *   privata, non una playlist svuotata davvero.
 */
object YtPlaylistMerge {
    data class Plan(val add: List<String>, val remove: List<String>) {
        val isEmpty: Boolean get() = add.isEmpty() && remove.isEmpty()
    }

    fun plan(base: List<String>?, remote: List<String>, local: List<String>): Plan {
        if (remote.isEmpty()) return Plan(emptyList(), emptyList())
        val localSet = local.toHashSet()
        val remoteSet = remote.toHashSet()
        val baseSet = base?.toHashSet()
        val add = remote.distinct().filter { it !in localSet && (baseSet == null || it !in baseSet) }
        val remove = base?.distinct()?.filter { it !in remoteSet && it in localSet }.orEmpty()
        return Plan(add, remove)
    }

    /** I Mix ("RD…", tranne le playlist editoriali "RDCLAK") cambiano a ogni lettura: non si seguono. */
    fun isFollowable(listId: String): Boolean = !listId.startsWith("RD") || listId.startsWith("RDCLAK")
}

/**
 * Tiene aggiornate le playlist importate da YouTube / YouTube Music: all'avvio, ogni
 * [PERIOD_MS] con l'app attiva e quando se ne apre una. La base di ogni playlist è un file
 * di ID in filesDir/yt_sync, per uid (stabile anche dopo un ripristino del backup).
 */
class YtPlaylistSync(
    private val dao: MusicDao,
    private val extractor: YouTubeAudioExtractor,
    filesDir: File
) {
    companion object {
        const val PERIOD_MS = 30L * 60L * 1000L
        const val ON_OPEN_MIN_MS = 2L * 60L * 1000L
    }

    private val dir = File(filesDir, "yt_sync")
    private val mutex = Mutex()

    private fun fileOf(uid: String) = File(dir, "${uid.filter { it.isLetterOrDigit() }.ifEmpty { "x" }}.txt")

    private fun keyOf(p: PlaylistEntity) = p.uid.ifBlank { "id${p.id}" }

    private fun readBase(key: String): List<String>? =
        runCatching { fileOf(key).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() } }.getOrNull()

    private fun writeBase(key: String, ids: List<String>) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "${fileOf(key).name}.tmp")
            tmp.writeText(ids.joinToString("\n"))
            if (!tmp.renameTo(fileOf(key))) { fileOf(key).delete(); tmp.renameTo(fileOf(key)) }
        }.onFailure { PlaybackDiagnostics.error("Base della playlist non salvata", it) }
    }

    /** Dopo un'importazione: l'elenco appena letto è la base delle prossime letture. */
    suspend fun rememberBase(playlistId: Long, ids: List<String>) = withContext(Dispatchers.IO) {
        val p = dao.playlistById(playlistId) ?: return@withContext
        writeBase(keyOf(p), ids)
    }

    /** Tutte le playlist collegate, se l'ultima lettura è più vecchia di [minIntervalMs]. Quante sono cambiate. */
    suspend fun syncAll(minIntervalMs: Long = PERIOD_MS): Int = withContext(Dispatchers.IO) {
        var changed = 0
        for (p in dao.linkedYoutubePlaylists()) {
            if (syncLocked(p, minIntervalMs)) changed++
        }
        changed
    }

    /** Una playlist sola (quando si apre). true se è cambiata. */
    suspend fun syncOne(playlistId: Long, minIntervalMs: Long = ON_OPEN_MIN_MS): Boolean = withContext(Dispatchers.IO) {
        val p = dao.playlistById(playlistId) ?: return@withContext false
        if (p.source != "youtube" || p.sourceUrl.isNullOrBlank()) return@withContext false
        syncLocked(p, minIntervalMs)
    }

    private suspend fun syncLocked(p: PlaylistEntity, minIntervalMs: Long): Boolean = mutex.withLock {
        val url = p.sourceUrl ?: return false
        val listId = runCatching { YouTubeAudioExtractor.playlistIdFromUrl(url) }.getOrNull() ?: return false
        if (!YtPlaylistMerge.isFollowable(listId)) return false
        val key = keyOf(p)
        val f = fileOf(key)
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < minIntervalMs) return false
        val remote = try {
            extractor.extractYouTubePlaylist(url).getOrThrow().tracks
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PlaybackDiagnostics.log("Playlist \"${p.name}\": aggiornamento da YouTube non riuscito (${e.message})")
            return false
        }
        if (remote.isEmpty()) return false
        // La playlist può essere stata cancellata mentre si leggeva.
        if (dao.playlistById(p.id) == null) return false
        val remoteIds = remote.map { it.id }
        val plan = YtPlaylistMerge.plan(readBase(key), remoteIds, dao.trackIdsOf(p.id))
        if (!plan.isEmpty) {
            val byId = remote.associateBy { it.id }
            if (plan.add.isNotEmpty()) dao.addTracksToPlaylist(p.id, plan.add.mapNotNull { byId[it]?.toEntity() })
            if (plan.remove.isNotEmpty()) dao.removeManyFromPlaylist(p.id, plan.remove)
            PlaybackDiagnostics.log("Playlist \"${p.name}\" aggiornata da YouTube: +${plan.add.size} −${plan.remove.size}")
        }
        writeBase(key, remoteIds)
        !plan.isEmpty
    }
}
