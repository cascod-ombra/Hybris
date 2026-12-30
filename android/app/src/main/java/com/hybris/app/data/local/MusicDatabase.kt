package com.hybris.app.data.local

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.hybris.app.model.Track
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val lowResThumbUrl: String,
    val highResThumbUrl: String,
    val isFavorite: Boolean = false,
    val lastPlayedAt: Long = 0L,
    val localFilePath: String? = null,
    /** Quando è cambiato il cuore (0 = prima della sincronizzazione): tra due dispositivi vince l'ultimo. */
    @ColumnInfo(defaultValue = "0") val favoriteAt: Long = 0L
) {
    fun toDomain() = Track(
        id = id,
        title = title,
        artist = artist,
        durationSec = durationSec,
        lowResThumbUrl = lowResThumbUrl,
        highResThumbUrl = highResThumbUrl,
        isFavorite = isFavorite,
        localFilePath = localFilePath
    )
}

fun Track.toEntity(lastPlayedAt: Long = 0L) = TrackEntity(
    id = id,
    title = title,
    artist = artist,
    durationSec = durationSec,
    lowResThumbUrl = lowResThumbUrl,
    highResThumbUrl = highResThumbUrl,
    isFavorite = isFavorite,
    lastPlayedAt = lastPlayedAt,
    localFilePath = localFilePath
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    /** "local", "youtube" o "spotify" */
    val source: String = "local",
    val sourceUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Identità stabile tra dispositivi (l'id numerico è solo locale). */
    @ColumnInfo(defaultValue = "") val uid: String = java.util.UUID.randomUUID().toString().replace("-", ""),
    /** Ultima modifica di nome o brani: tra due dispositivi vince la più recente. */
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = System.currentTimeMillis(),
    /**
     * Posto nella libreria (crescente). Chi riordina a mano scrive 0, 1, 2…; una playlist nuova
     * ha -ora, sempre minore, quindi compare in cima come prima della 1.15.
     */
    @ColumnInfo(defaultValue = "0") val sortOrder: Long = -System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index("trackId")]
)
data class PlaylistTrackCrossRef(
    val playlistId: Long,
    val trackId: String,
    val position: Int
)

data class PlaylistSummary(
    @Embedded val playlist: PlaylistEntity,
    @ColumnInfo(name = "trackCount") val trackCount: Int,
    @ColumnInfo(name = "coverUrl") val coverUrl: String?
)

@Dao
abstract class MusicDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertTrackIfAbsent(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertTracksIfAbsent(tracks: List<TrackEntity>): List<Long>

    @Query("SELECT * FROM tracks WHERE id = :id")
    abstract suspend fun getTrack(id: String): TrackEntity?

    /** Videoclip sostituito dal brano: copertina e durata del brano (l'ID resta quello del video). */
    @Query("UPDATE tracks SET lowResThumbUrl = :low, highResThumbUrl = :high, durationSec = CASE WHEN :sec > 0 THEN :sec ELSE durationSec END WHERE id = :id")
    abstract suspend fun setLook(id: String, low: String, high: String, sec: Long)

    /** File personale: titolo, artista, durata e copertina vengono dai tag del file. */
    @Query("UPDATE tracks SET title = :title, artist = :artist, durationSec = :sec, lowResThumbUrl = :art, highResThumbUrl = :art WHERE id = :id")
    abstract suspend fun updatePersonalMeta(id: String, title: String, artist: String, sec: Long, art: String)

    @Query("UPDATE tracks SET localFilePath = :path WHERE id = :id")
    abstract suspend fun updateLocalFilePath(id: String, path: String?)

    @Query("UPDATE tracks SET isFavorite = :favorite, favoriteAt = :at WHERE id = :id")
    protected abstract suspend fun setFavoriteAt(id: String, favorite: Boolean, at: Long)

    open suspend fun setFavorite(id: String, favorite: Boolean) = setFavoriteAt(id, favorite, System.currentTimeMillis())

    @Query("UPDATE playlists SET updatedAt = :at WHERE id = :playlistId")
    protected abstract suspend fun touchPlaylist(playlistId: Long, at: Long)

    @Query("UPDATE tracks SET lastPlayedAt = :timestamp WHERE id = :id")
    abstract suspend fun markPlayed(id: String, timestamp: Long)

    @Query("SELECT * FROM tracks")
    abstract fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY title COLLATE NOCASE")
    abstract fun observeFavorites(): Flow<List<TrackEntity>>

    // Le puntate dei podcast non sono brani: fuori dagli ascoltati di recente (stanno in Libreria › Podcast).
    @Query("SELECT * FROM tracks WHERE lastPlayedAt > 0 AND id NOT IN (SELECT trackId FROM play_events WHERE podcast = 1) ORDER BY lastPlayedAt DESC LIMIT 50")
    abstract fun observeRecent(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE localFilePath IS NOT NULL ORDER BY title COLLATE NOCASE")
    abstract fun observeOffline(): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT p.*, COUNT(pt.trackId) AS trackCount,
            (SELECT t.lowResThumbUrl FROM playlist_tracks pt2
                INNER JOIN tracks t ON t.id = pt2.trackId
                WHERE pt2.playlistId = p.id ORDER BY pt2.position LIMIT 1) AS coverUrl
        FROM playlists p
        LEFT JOIN playlist_tracks pt ON pt.playlistId = p.id
        GROUP BY p.id
        ORDER BY p.sortOrder ASC, p.createdAt DESC
        """
    )
    abstract fun observePlaylists(): Flow<List<PlaylistSummary>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON pt.trackId = t.id
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position
        """
    )
    abstract fun observePlaylistTracks(playlistId: Long): Flow<List<TrackEntity>>

    @Insert
    abstract suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("SELECT * FROM playlists WHERE id = :id")
    abstract suspend fun playlistById(id: Long): PlaylistEntity?

    /** Playlist importate da YouTube con il loro link: si tengono aggiornate (YtPlaylistSync). */
    @Query("SELECT * FROM playlists WHERE source = 'youtube' AND sourceUrl IS NOT NULL AND sourceUrl != ''")
    abstract suspend fun linkedYoutubePlaylists(): List<PlaylistEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCrossRefs(refs: List<PlaylistTrackCrossRef>)

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM playlist_tracks WHERE playlistId = :playlistId")
    abstract suspend fun nextPosition(playlistId: Long): Int

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    protected abstract suspend fun deleteCrossRef(playlistId: Long, trackId: String)

    @Transaction
    open suspend fun removeFromPlaylist(playlistId: Long, trackId: String) {
        deleteCrossRef(playlistId, trackId)
        touchPlaylist(playlistId, System.currentTimeMillis())
    }

    @Query("UPDATE playlists SET sortOrder = :order WHERE id = :playlistId")
    protected abstract suspend fun setPlaylistOrder(playlistId: Long, order: Long)

    /** Nuovo ordine della libreria: [ids] dalla prima all'ultima. Le playlist non elencate non cambiano. */
    @Transaction
    open suspend fun reorderPlaylists(ids: List<Long>) {
        ids.forEachIndexed { i, id -> setPlaylistOrder(id, i.toLong()) }
    }

    @Query("UPDATE playlist_tracks SET position = :position WHERE playlistId = :playlistId AND trackId = :trackId")
    protected abstract suspend fun setTrackPosition(playlistId: Long, trackId: String, position: Int)

    /** Nuovo ordine dei brani di una playlist: [ids] dal primo all'ultimo. updatedAt sale come per ogni modifica. */
    @Transaction
    open suspend fun reorderPlaylistTracks(playlistId: Long, ids: List<String>) {
        ids.forEachIndexed { i, id -> setTrackPosition(playlistId, id, i) }
        touchPlaylist(playlistId, System.currentTimeMillis())
    }

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    protected abstract suspend fun clearPlaylistTracks(playlistId: Long)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    protected abstract suspend fun deletePlaylistRow(playlistId: Long)

    /** Nuovo nome; updatedAt sale, così tra due dispositivi vince il nome più recente. */
    @Query("UPDATE playlists SET name = :name, updatedAt = :at WHERE id = :id")
    abstract suspend fun renamePlaylist(id: Long, name: String, at: Long = System.currentTimeMillis())

    @Transaction
    open suspend fun deletePlaylist(playlistId: Long) {
        clearPlaylistTracks(playlistId)
        deletePlaylistRow(playlistId)
    }

    /** Crea una playlist con i brani nell'ordine dato, in un'unica transazione. */
    @Transaction
    open suspend fun createPlaylistWithTracks(playlist: PlaylistEntity, tracks: List<TrackEntity>): Long {
        val unique = tracks.distinctBy { it.id }
        insertTracksIfAbsent(unique)
        val playlistId = insertPlaylist(playlist)
        insertCrossRefs(unique.mapIndexed { index, t -> PlaylistTrackCrossRef(playlistId, t.id, index) })
        return playlistId
    }

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId AND trackId IN (:ids)")
    protected abstract suspend fun crossRefsOf(playlistId: Long, ids: List<String>): List<PlaylistTrackCrossRef>

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId IN (:ids)")
    protected abstract suspend fun deleteCrossRefs(playlistId: Long, ids: List<String>)

    @Query("SELECT trackId FROM playlist_tracks WHERE playlistId = :playlistId")
    abstract suspend fun trackIdsOf(playlistId: Long): List<String>

    /** Toglie più brani in un colpo; restituisce le righe tolte (con la posizione) per poterle rimettere. */
    @Transaction
    open suspend fun removeManyFromPlaylist(playlistId: Long, ids: List<String>): List<PlaylistTrackCrossRef> {
        val chunks = ids.distinct().chunked(500)
        val removed = chunks.flatMap { crossRefsOf(playlistId, it) }
        chunks.forEach { deleteCrossRefs(playlistId, it) }
        touchPlaylist(playlistId, System.currentTimeMillis())
        return removed
    }

    /** Annulla una rimozione: i brani tornano al loro posto. */
    @Transaction
    open suspend fun restoreCrossRefs(playlistId: Long, refs: List<PlaylistTrackCrossRef>) {
        insertCrossRefs(refs)
        touchPlaylist(playlistId, System.currentTimeMillis())
    }

    /** Aggiunge in fondo i brani che non ci sono già, nell'ordine dato. Restituisce quanti ne ha aggiunti. */
    @Transaction
    open suspend fun addTracksToPlaylist(playlistId: Long, tracks: List<TrackEntity>): Int {
        val unique = tracks.distinctBy { it.id }
        insertTracksIfAbsent(unique)
        val present = trackIdsOf(playlistId).toHashSet()
        val fresh = unique.filter { it.id !in present }
        val start = nextPosition(playlistId)
        insertCrossRefs(fresh.mapIndexed { i, t -> PlaylistTrackCrossRef(playlistId, t.id, start + i) })
        touchPlaylist(playlistId, System.currentTimeMillis())
        return fresh.size
    }

    /** Sposta: aggiunge a [toId] e toglie da [fromId], tutto o niente. */
    @Transaction
    open suspend fun moveTracks(fromId: Long, toId: Long, tracks: List<TrackEntity>): Int {
        val added = addTracksToPlaylist(toId, tracks)
        removeManyFromPlaylist(fromId, tracks.map { it.id })
        return added
    }

    @Transaction
    open suspend fun addTrackToPlaylist(playlistId: Long, track: TrackEntity) {
        insertTrackIfAbsent(track)
        insertCrossRefs(listOf(PlaylistTrackCrossRef(playlistId, track.id, nextPosition(playlistId))))
        touchPlaylist(playlistId, System.currentTimeMillis())
    }
}

@Database(
    entities = [
        TrackEntity::class, PlaylistEntity::class, PlaylistTrackCrossRef::class,
        StreamUrlEntity::class, PlayEventEntity::class, TrackTagEntity::class, LyricsEntity::class,
        FollowedArtistEntity::class, ReleaseEntity::class, ReleaseDateEntity::class, TrackMetaEntity::class,
        AppleLookupEntity::class
    ],
    version = 12,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun musicDao(): MusicDao
    abstract fun streamUrlDao(): StreamUrlDao
    abstract fun statsDao(): StatsDao
    abstract fun tagDao(): TagDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun backupDao(): BackupDao
    abstract fun followDao(): FollowDao
    abstract fun trackMetaDao(): TrackMetaDao
    abstract fun connectDao(): com.hybris.app.data.connect.ConnectDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "hybris.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12).build().also { instance = it }
            }
    }
}
