package com.hybris.app.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.hybris.app.BuildConfig
import com.hybris.app.data.local.AppDatabase
import com.hybris.app.data.local.LyricsEntity
import com.hybris.app.data.local.PlayEventEntity
import com.hybris.app.data.local.PlaylistEntity
import com.hybris.app.data.local.PlaylistTrackCrossRef
import com.hybris.app.data.local.TrackEntity
import com.hybris.app.data.local.TrackTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException

class BackupException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Esporta la libreria in un file scelto dall'utente e la reimporta (anche su un altro telefono). */
class BackupRepository(private val context: Context, private val db: AppDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val mutex = Mutex()

    suspend fun snapshot(): BackupSnapshot = withContext(Dispatchers.IO) {
        val dao = db.backupDao()
        val refs = dao.allCrossRefs().groupBy { it.playlistId }
        BackupSnapshot(
            appVersion = BuildConfig.VERSION_NAME,
            exportedAt = System.currentTimeMillis(),
            tracks = dao.allTracks().map {
                BTrack(it.id, it.title, it.artist, it.durationSec, it.lowResThumbUrl, it.highResThumbUrl, it.isFavorite, it.favoriteAt, it.lastPlayedAt)
            },
            playlists = dao.allPlaylists().map { p ->
                BPlaylist(p.uid, p.name, p.source, p.sourceUrl, p.createdAt, p.updatedAt, refs[p.id].orEmpty().sortedBy { it.position }.map { it.trackId })
            },
            tags = dao.allTags().map { BTag(it.trackId, it.tag, it.createdAt) },
            plays = dao.allPlays().map {
                BPlay(it.trackId, it.title, it.artist, it.primaryArtist, it.thumbUrl, it.startedAt, it.listenedMs, it.durationMs, it.completed, it.skipped, it.source, it.recommended, it.podcast)
            },
            lyrics = dao.allLyrics().map { BLyrics(it.trackId, it.synced, it.plain, it.instrumental, it.fetchedAt, it.durationSec, it.offsetMs) },
            followed = db.followDao().followed().map { BFollow(it.id, it.name, it.thumbUrl, it.followedAt) }
        )
    }

    fun encode(s: BackupSnapshot): ByteArray = json.encodeToString(BackupSnapshot.serializer(), s).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): BackupSnapshot = decodeBytes(bytes)

    /** Importa un backup già letto (dalla cartella del backup): aggiunge quello che manca, come [importFrom]. */
    suspend fun importSnapshot(backup: BackupSnapshot): ImportPlan = mutex.withLock {
        withContext(Dispatchers.IO) {
            val plan = BackupImport.plan(snapshot(), backup)
            if (!plan.isEmpty) apply(plan)
            plan
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

        /** Legge un file di backup (anche quelli della cartella del backup, che hanno campi in più: ignorati). */
        fun decodeBytes(bytes: ByteArray): BackupSnapshot {
            val s = try {
                json.decodeFromString(BackupSnapshot.serializer(), bytes.toString(Charsets.UTF_8).trimStart('\uFEFF'))
            } catch (e: Exception) {
                throw BackupException("il file non è un backup di Hybris", e)
            }
            if (s.format != BackupSnapshot.FORMAT && s.format != BackupSnapshot.OLD_FORMAT) throw BackupException("il file non è un backup di Hybris")
            if (s.version > BackupSnapshot.VERSION) throw BackupException("il backup viene da una versione più nuova di Hybris: aggiorna l'app")
            return s
        }
    }

    /** Backup completo in un file scelto dall'utente (anche su Google Drive, tramite il selettore di Android). */
    suspend fun exportTo(uri: Uri): Int = withContext(Dispatchers.IO) {
        val s = snapshot()
        val bytes = encode(s)
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw BackupException("file non scrivibile")).use { it.write(bytes) }
        s.playlists.size
    }

    /** Importa un backup aggiungendo quello che manca: non toglie né sostituisce niente. */
    suspend fun importFrom(uri: Uri): ImportPlan = mutex.withLock {
        withContext(Dispatchers.IO) {
            val bytes = (context.contentResolver.openInputStream(uri) ?: throw BackupException("file non leggibile")).use { it.readBytes() }
            val plan = BackupImport.plan(snapshot(), decode(bytes))
            if (!plan.isEmpty) apply(plan)
            plan
        }
    }

    private suspend fun apply(plan: ImportPlan) {
        val dao = db.backupDao()
        db.withTransaction {
            dao.insertTracksIfAbsent(plan.newTracks.map {
                TrackEntity(
                    id = it.id, title = it.title, artist = it.artist, durationSec = it.durationSec,
                    lowResThumbUrl = it.lowThumb, highResThumbUrl = it.highThumb,
                    isFavorite = it.favorite, lastPlayedAt = it.lastPlayedAt, favoriteAt = it.favoriteAt
                )
            })
            for (t in plan.hearts) dao.setFavorite(t.id, true, t.favoriteAt)
            for ((id, at) in plan.lastPlayed) dao.raiseLastPlayed(id, at)

            val now = System.currentTimeMillis()
            for (p in plan.newPlaylists) {
                val id = dao.insertPlaylist(
                    PlaylistEntity(
                        name = p.name, source = p.source, sourceUrl = p.sourceUrl,
                        createdAt = p.createdAt.takeIf { it > 0 } ?: now,
                        updatedAt = now,
                        sortOrder = -(p.createdAt.takeIf { it > 0 } ?: now),
                        uid = p.uid.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString().replace("-", "")
                    )
                )
                dao.insertCrossRefs(p.trackIds.mapIndexed { i, t -> PlaylistTrackCrossRef(id, t, i) })
            }
            if (plan.appends.isNotEmpty()) {
                val idByUid = dao.allPlaylists().associate { it.uid to it.id }
                for ((uid, trackIds) in plan.appends) {
                    val id = idByUid[uid] ?: continue
                    val start = (dao.maxPosition(id) ?: -1) + 1
                    dao.insertCrossRefs(trackIds.mapIndexed { i, t -> PlaylistTrackCrossRef(id, t, start + i) })
                    dao.touchPlaylist(id, now)
                }
            }

            dao.insertTags(plan.tags.map { TrackTagEntity(it.trackId, it.tag, it.createdAt) })
            dao.insertPlays(plan.plays.map {
                PlayEventEntity(
                    trackId = it.trackId, title = it.title, artist = it.artist, primaryArtist = it.primaryArtist,
                    thumbUrl = it.thumbUrl, startedAt = it.startedAt, listenedMs = it.listenedMs, durationMs = it.durationMs,
                    completed = it.completed, skipped = it.skipped, source = it.source, recommended = it.recommended,
                    podcast = it.podcast
                )
            })
            dao.insertLyrics(plan.lyrics.map {
                LyricsEntity(it.trackId, it.synced, it.plain, it.instrumental, "lrclib", it.fetchedAt, it.durationSec, it.offsetMs)
            })
            // Uscite lette al prossimo controllo (checkedAt = 0): quelle già presenti non contano come nuove.
            db.followDao().followAll(plan.follows.map {
                com.hybris.app.data.local.FollowedArtistEntity(it.id, it.name, it.thumbUrl, it.followedAt.takeIf { at -> at > 0 } ?: now)
            })
        }
    }
}
