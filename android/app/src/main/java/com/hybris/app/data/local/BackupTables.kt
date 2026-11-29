package com.hybris.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Letture in blocco e scritture per esportare e importare il backup. */
@Dao
abstract class BackupDao {
    @Query("SELECT * FROM tracks")
    abstract suspend fun allTracks(): List<TrackEntity>

    @Query("SELECT * FROM playlists")
    abstract suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position")
    abstract suspend fun allCrossRefs(): List<PlaylistTrackCrossRef>

    @Query("SELECT * FROM track_tags")
    abstract suspend fun allTags(): List<TrackTagEntity>

    @Query("SELECT * FROM play_events")
    abstract suspend fun allPlays(): List<PlayEventEntity>

    @Query("SELECT * FROM lyrics")
    abstract suspend fun allLyrics(): List<LyricsEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertTracksIfAbsent(items: List<TrackEntity>)

    @Query("UPDATE tracks SET isFavorite = :favorite, favoriteAt = :at WHERE id = :id")
    abstract suspend fun setFavorite(id: String, favorite: Boolean, at: Long)

    @Query("UPDATE tracks SET lastPlayedAt = :at WHERE id = :id AND lastPlayedAt < :at")
    abstract suspend fun raiseLastPlayed(id: String, at: Long)

    @Insert
    abstract suspend fun insertPlaylist(p: PlaylistEntity): Long

    @Query("SELECT MAX(position) FROM playlist_tracks WHERE playlistId = :playlistId")
    abstract suspend fun maxPosition(playlistId: Long): Int?

    @Query("UPDATE playlists SET updatedAt = :at WHERE id = :playlistId")
    abstract suspend fun touchPlaylist(playlistId: Long, at: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCrossRefs(refs: List<PlaylistTrackCrossRef>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertTags(tags: List<TrackTagEntity>)

    @Insert
    abstract suspend fun insertPlays(plays: List<PlayEventEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertLyrics(items: List<LyricsEntity>)
}

/** 1.00(beta), dalla 1.5.2: identità stabile delle playlist, data dell'ultima modifica e del cuore (servono anche al backup). */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `tracks` ADD COLUMN `favoriteAt` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `playlists` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `playlists` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
        // Ogni playlist esistente riceve la sua identità; "modificata" quando è stata creata.
        db.execSQL("UPDATE `playlists` SET `uid` = lower(hex(randomblob(16))) WHERE `uid` = ''")
        db.execSQL("UPDATE `playlists` SET `updatedAt` = `createdAt`")
    }
}

/** 1.01(beta): tolta la sincronizzazione, la tabella delle "lapidi" (creata dalla 1.00(beta)) non serve più. */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `sync_tombstones`")
    }
}
