package com.hybris.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Album e anno di un brano, letti da YouTube Music una sola volta (servono per ordinare
 * le playlist). Una riga senza album né anno vuol dire "cercato, non c'è" (es. video).
 */
@Entity(tableName = "track_meta")
data class TrackMetaEntity(
    @PrimaryKey val trackId: String,
    val album: String?,
    val year: Int?,
    val fetchedAt: Long
)

@Dao
abstract class TrackMetaDao {
    @Query("SELECT * FROM track_meta WHERE trackId IN (SELECT trackId FROM playlist_tracks WHERE playlistId = :playlistId)")
    abstract fun observeForPlaylist(playlistId: Long): Flow<List<TrackMetaEntity>>

    @Query("SELECT trackId FROM track_meta WHERE trackId IN (:ids)")
    abstract suspend fun knownIds(ids: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(items: List<TrackMetaEntity>)

    /** Solo dove manca: una durata già nota non viene mai sovrascritta. */
    @Query("UPDATE tracks SET durationSec = :durationSec WHERE id = :id AND durationSec <= 0")
    abstract suspend fun fillDuration(id: String, durationSec: Long)
}

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_meta` (`trackId` TEXT NOT NULL, `album` TEXT, " +
                "`year` INTEGER, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`))"
        )
    }
}
