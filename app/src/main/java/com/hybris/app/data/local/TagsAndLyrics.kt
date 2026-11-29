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
import kotlinx.coroutines.flow.Flow

/** Un tag "post-it" attaccato a un brano (senza #, già normalizzato). */
@Entity(
    tableName = "track_tags",
    primaryKeys = ["trackId", "tag"],
    indices = [Index("tag")]
)
data class TrackTagEntity(
    val trackId: String,
    val tag: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
abstract class TagDao {
    @Query("SELECT * FROM track_tags")
    abstract fun observeAll(): Flow<List<TrackTagEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(tags: List<TrackTagEntity>)

    @Query("DELETE FROM track_tags WHERE trackId = :trackId AND tag = :tag")
    abstract suspend fun delete(trackId: String, tag: String)
}

/**
 * Testo di un brano, salvato anche quando non è stato trovato (per non richiederlo a ogni
 * apertura). [synced] è in formato LRC.
 */
@Entity(tableName = "lyrics")
data class LyricsEntity(
    @PrimaryKey val trackId: String,
    val synced: String?,
    val plain: String?,
    val instrumental: Boolean,
    val source: String,
    val fetchedAt: Long,
    /** Durata (s) della versione di LRCLIB scelta; 0 = non nota (testi salvati prima della 1.5.2). */
    @ColumnInfo(defaultValue = "0") val durationSec: Double = 0.0,
    /** Spostamento scelto dall'utente: > 0 il testo arriva dopo, < 0 prima. */
    @ColumnInfo(defaultValue = "0") val offsetMs: Long = 0L
) {
    val found: Boolean get() = !synced.isNullOrBlank() || !plain.isNullOrBlank() || instrumental
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics WHERE trackId = :trackId")
    suspend fun get(trackId: String): LyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: LyricsEntity)

    @Query("UPDATE lyrics SET offsetMs = :offsetMs WHERE trackId = :trackId")
    suspend fun setOffset(trackId: String, offsetMs: Long)
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `lyrics` ADD COLUMN `durationSec` REAL NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `lyrics` ADD COLUMN `offsetMs` INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_tags` (`trackId` TEXT NOT NULL, `tag` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`, `tag`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_tags_tag` ON `track_tags` (`tag`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `lyrics` (`trackId` TEXT NOT NULL, `synced` TEXT, `plain` TEXT, " +
                "`instrumental` INTEGER NOT NULL, `source` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`trackId`))"
        )
    }
}
