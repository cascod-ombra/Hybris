package com.hybris.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// ------------------------------------------------------------------ Cache URL audio (TTL)

/**
 * URL googlevideo già estratto, con la sua scadenza. Prima di chiamare InnerTube si
 * controlla qui: un brano riascoltato entro qualche ora non richiede nuove estrazioni.
 */
@Entity(tableName = "stream_urls", primaryKeys = ["videoId", "quality"])
data class StreamUrlEntity(
    val videoId: String,
    val quality: String,
    val url: String,
    val mimeType: String,
    val extension: String,
    val bitrateKbps: Int,
    val expiresAt: Long,
    val createdAt: Long
)

@Dao
interface StreamUrlDao {
    @Query("SELECT * FROM stream_urls WHERE videoId = :videoId AND quality = :quality AND expiresAt > :now LIMIT 1")
    fun getValid(videoId: String, quality: String, now: Long): StreamUrlEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: StreamUrlEntity)

    @Query("DELETE FROM stream_urls WHERE videoId = :videoId")
    fun delete(videoId: String)

    @Query("DELETE FROM stream_urls WHERE expiresAt <= :now")
    fun purgeExpired(now: Long): Int

    @Query("DELETE FROM stream_urls WHERE mimeType LIKE 'audio/mp4%'")
    fun deleteAac(): Int

    @Query("SELECT COUNT(*) FROM stream_urls WHERE expiresAt > :now")
    fun countValid(now: Long): Int
}

// ------------------------------------------------------------------ Ascolti (statistiche)

/**
 * Un ascolto di un brano. Come su Spotify conta come "riproduzione" solo se dura almeno
 * 30 secondi; gli ascolti più brevi servono comunque allo shuffle intelligente (salti).
 */
@Entity(
    tableName = "play_events",
    indices = [Index("startedAt"), Index("trackId")]
)
data class PlayEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: String,
    val title: String,
    val artist: String,
    /** Primo artista ("A e B" → "A"): la chiave per le classifiche artisti. */
    val primaryArtist: String,
    val thumbUrl: String,
    val startedAt: Long,
    val listenedMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val skipped: Boolean,
    val source: String,
    val recommended: Boolean,
    /** Puntata di un podcast (MUSIC_VIDEO_TYPE_PODCAST_EPISODE): fuori da statistiche e Wrapped. */
    @ColumnInfo(defaultValue = "0") val podcast: Boolean = false
)

data class StatsTotals(
    val listenedMs: Long,
    val plays: Int,
    val tracks: Int,
    val artists: Int
)

data class TopTrackRow(
    val trackId: String,
    val title: String,
    val artist: String,
    val thumbUrl: String,
    val plays: Int,
    val listenedMs: Long
)

data class TopArtistRow(
    val name: String,
    val thumbUrl: String,
    val plays: Int,
    val tracks: Int,
    val listenedMs: Long
)

data class BucketRow(val bucket: String, val listenedMs: Long)

data class TrackHistoryRow(
    val trackId: String,
    val plays: Int,
    val completes: Int,
    val skips: Int,
    val lastAt: Long
)

@Dao
interface StatsDao {
    @Insert
    suspend fun insert(event: PlayEventEntity)

    @Query(
        """SELECT COALESCE(SUM(listenedMs), 0) AS listenedMs,
                  COALESCE(SUM(CASE WHEN listenedMs >= 30000 THEN 1 ELSE 0 END), 0) AS plays,
                  COUNT(DISTINCT CASE WHEN listenedMs >= 30000 THEN trackId END) AS tracks,
                  COUNT(DISTINCT CASE WHEN listenedMs >= 30000 THEN primaryArtist END) AS artists
           FROM play_events WHERE startedAt >= :from AND startedAt < :to AND podcast = 0 AND durationMs < 1800000"""
    )
    suspend fun totals(from: Long, to: Long): StatsTotals

    @Query(
        """SELECT trackId, MAX(title) AS title, MAX(artist) AS artist, MAX(thumbUrl) AS thumbUrl,
                  COUNT(*) AS plays, SUM(listenedMs) AS listenedMs
           FROM play_events
           WHERE startedAt >= :from AND startedAt < :to AND listenedMs >= 30000 AND podcast = 0 AND durationMs < 1800000
           GROUP BY trackId ORDER BY plays DESC, listenedMs DESC LIMIT :limit"""
    )
    suspend fun topTracks(from: Long, to: Long, limit: Int): List<TopTrackRow>

    @Query(
        """SELECT primaryArtist AS name, MAX(thumbUrl) AS thumbUrl, COUNT(*) AS plays,
                  COUNT(DISTINCT trackId) AS tracks, SUM(listenedMs) AS listenedMs
           FROM play_events
           WHERE startedAt >= :from AND startedAt < :to AND listenedMs >= 30000 AND podcast = 0 AND durationMs < 1800000
           GROUP BY primaryArtist ORDER BY listenedMs DESC, plays DESC LIMIT :limit"""
    )
    suspend fun topArtists(from: Long, to: Long, limit: Int): List<TopArtistRow>

    /** Minuti per ora del giorno (00–23, ora locale). */
    @Query(
        """SELECT strftime('%H', startedAt / 1000, 'unixepoch', 'localtime') AS bucket,
                  SUM(listenedMs) AS listenedMs
           FROM play_events WHERE startedAt >= :from AND startedAt < :to AND podcast = 0 AND durationMs < 1800000
           GROUP BY bucket"""
    )
    suspend fun byHour(from: Long, to: Long): List<BucketRow>

    /** Minuti per giorno (AAAA-MM-GG, ora locale). */
    @Query(
        """SELECT strftime('%Y-%m-%d', startedAt / 1000, 'unixepoch', 'localtime') AS bucket,
                  SUM(listenedMs) AS listenedMs
           FROM play_events WHERE startedAt >= :from AND startedAt < :to AND podcast = 0 AND durationMs < 1800000
           GROUP BY bucket ORDER BY bucket"""
    )
    suspend fun byDay(from: Long, to: Long): List<BucketRow>

    /** Artisti ascoltati per la prima volta in assoluto nel periodo. */
    @Query(
        """SELECT COUNT(*) FROM (
               SELECT primaryArtist, MIN(startedAt) AS firstAt FROM play_events
               WHERE listenedMs >= 30000 AND podcast = 0 AND durationMs < 1800000 GROUP BY primaryArtist
           ) WHERE firstAt >= :from AND firstAt < :to"""
    )
    suspend fun newArtists(from: Long, to: Long): Int

    @Query("SELECT MIN(startedAt) FROM play_events")
    suspend fun firstEventAt(): Long?

    @Query(
        """SELECT trackId, COUNT(*) AS plays,
                  SUM(CASE WHEN completed THEN 1 ELSE 0 END) AS completes,
                  SUM(CASE WHEN skipped THEN 1 ELSE 0 END) AS skips,
                  MAX(startedAt) AS lastAt
           FROM play_events WHERE trackId IN (:ids) GROUP BY trackId"""
    )
    suspend fun history(ids: List<String>): List<TrackHistoryRow>

    @Query("SELECT DISTINCT trackId FROM play_events WHERE startedAt >= :since")
    suspend fun playedSince(since: Long): List<String>

    @Query("DELETE FROM play_events")
    suspend fun clear()

    /** `trackId` è una puntata di podcast: lo diventano anche i suoi ascolti già salvati. */
    @Query("UPDATE play_events SET podcast = 1 WHERE trackId = :trackId AND podcast = 0")
    suspend fun markPodcast(trackId: String)

    companion object {
        const val MIN_PLAY_MS = 30_000L
        /**
         * Oltre questa durata non è un brano (puntate di prima del tipo salvato, mix di ore, album
         * interi in un video): non entra in statistiche e Wrapped. Uguale a LONG_PLAY_MS su Windows.
         */
        const val LONG_PLAY_MS = 30 * 60_000L
    }
}

/** v1 → v2: aggiunge cache URL e ascolti senza toccare brani e playlist esistenti. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `stream_urls` (`videoId` TEXT NOT NULL, `quality` TEXT NOT NULL, " +
                "`url` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `extension` TEXT NOT NULL, " +
                "`bitrateKbps` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`videoId`, `quality`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `play_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, " +
                "`primaryArtist` TEXT NOT NULL, `thumbUrl` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, " +
                "`listenedMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `completed` INTEGER NOT NULL, " +
                "`skipped` INTEGER NOT NULL, `source` TEXT NOT NULL, `recommended` INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_startedAt` ON `play_events` (`startedAt`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_trackId` ON `play_events` (`trackId`)")
    }
}
