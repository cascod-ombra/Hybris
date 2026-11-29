package com.hybris.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hybris.app.data.releases.Release
import com.hybris.app.data.releases.ReleaseKind
import com.hybris.app.model.Track
import kotlinx.coroutines.flow.Flow

/** Artista seguito. [checkedAt] = ultimo controllo riuscito delle uscite (0 = mai). */
@Entity(tableName = "followed_artists")
data class FollowedArtistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val thumbUrl: String?,
    val followedAt: Long,
    val checkedAt: Long = 0L
)

/**
 * Giorno di uscita di un album/singolo (browseId) o di un brano (videoId), letto una volta da
 * YouTube e tenuto: non cambia. Vale per tutti gli artisti, seguiti o no.
 */
@Entity(tableName = "release_dates")
data class ReleaseDateEntity(@PrimaryKey val id: String, val releasedAt: Long)

/** Uscite viste per un artista seguito (album, singoli/EP, featuring). */
@Entity(tableName = "artist_releases", primaryKeys = ["artistId", "kind", "itemId"])
data class ReleaseEntity(
    val artistId: String,
    val kind: String,
    val itemId: String,
    val artistName: String,
    val title: String,
    val subtitle: String,
    val thumbUrl: String?,
    val year: Int?,
    val firstSeenAt: Long,
    val baseline: Boolean,
    val position: Int,
    val albumId: String?,
    /** Titoli normalizzati dei brani di un album, separati da a capo. */
    val trackTitles: String,
    /** Solo per i featuring: il brano. */
    val trackArtist: String?,
    val durationSec: Long,
    val lowThumb: String?,
    val highThumb: String?
) {
    fun toRelease() = Release(
        artistId = artistId,
        artistName = artistName,
        id = itemId,
        kind = runCatching { ReleaseKind.valueOf(kind) }.getOrDefault(ReleaseKind.SINGLE),
        title = title,
        subtitle = subtitle,
        thumbUrl = thumbUrl,
        year = year,
        firstSeenAt = firstSeenAt,
        baseline = baseline,
        position = position,
        track = if (kind == ReleaseKind.FEATURE.name) Track(
            id = itemId, title = title, artist = trackArtist ?: artistName, durationSec = durationSec,
            lowResThumbUrl = lowThumb ?: "https://i.ytimg.com/vi/$itemId/mqdefault.jpg",
            highResThumbUrl = highThumb ?: "https://i.ytimg.com/vi/$itemId/hqdefault.jpg"
        ) else null,
        albumId = albumId,
        trackTitles = trackTitles.split('\n').filter { it.isNotBlank() }.toSet()
    )

    companion object {
        fun of(r: Release) = ReleaseEntity(
            artistId = r.artistId,
            kind = r.kind.name,
            itemId = r.id,
            artistName = r.artistName,
            title = r.title,
            subtitle = r.subtitle,
            thumbUrl = r.thumbUrl,
            year = r.year,
            firstSeenAt = r.firstSeenAt,
            baseline = r.baseline,
            position = r.position,
            albumId = r.albumId,
            trackTitles = r.trackTitles.joinToString("\n"),
            trackArtist = r.track?.artist,
            durationSec = r.track?.durationSec ?: 0L,
            lowThumb = r.track?.lowResThumbUrl,
            highThumb = r.track?.highResThumbUrl
        )
    }
}

@Dao
abstract class FollowDao {
    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC")
    abstract fun followedFlow(): Flow<List<FollowedArtistEntity>>

    @Query("SELECT * FROM followed_artists")
    abstract suspend fun followed(): List<FollowedArtistEntity>

    @Query("SELECT * FROM followed_artists WHERE id = :id")
    abstract suspend fun followedById(id: String): FollowedArtistEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun follow(artist: FollowedArtistEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun followAll(artists: List<FollowedArtistEntity>)

    @Query("UPDATE followed_artists SET checkedAt = :at, name = :name, thumbUrl = COALESCE(:thumb, thumbUrl) WHERE id = :id")
    abstract suspend fun markChecked(id: String, at: Long, name: String, thumb: String?)

    @Query("DELETE FROM followed_artists WHERE id = :id")
    abstract suspend fun deleteFollow(id: String)

    @Query("DELETE FROM artist_releases WHERE artistId = :artistId")
    abstract suspend fun deleteReleases(artistId: String)

    @Query("SELECT * FROM artist_releases WHERE artistId IN (SELECT id FROM followed_artists)")
    abstract fun releasesFlow(): Flow<List<ReleaseEntity>>

    @Query("SELECT * FROM artist_releases WHERE artistId IN (SELECT id FROM followed_artists)")
    abstract suspend fun followedReleases(): List<ReleaseEntity>

    @Query("SELECT * FROM artist_releases WHERE artistId = :artistId")
    abstract suspend fun releasesOf(artistId: String): List<ReleaseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertReleases(items: List<ReleaseEntity>)

    @Query("SELECT * FROM release_dates WHERE id IN (SELECT itemId FROM artist_releases)")
    abstract fun releaseDatesFlow(): Flow<List<ReleaseDateEntity>>

    @Query("SELECT * FROM release_dates WHERE id IN (:ids)")
    abstract suspend fun releaseDates(ids: List<String>): List<ReleaseDateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertReleaseDates(items: List<ReleaseDateEntity>)

    @Transaction
    open suspend fun unfollow(id: String) {
        deleteFollow(id)
        deleteReleases(id)
    }

    /** Sostituisce le uscite salvate di un artista con quelle aggiornate. */
    @Transaction
    open suspend fun replaceReleases(artistId: String, items: List<ReleaseEntity>, checkedAt: Long, name: String, thumb: String?) {
        // Se nel frattempo hai smesso di seguirlo, non si riscrive niente.
        if (followedById(artistId) == null) return
        deleteReleases(artistId)
        upsertReleases(items)
        markChecked(artistId, checkedAt, name, thumb)
    }
}

/** 1.06(beta): giorno di uscita, per mettere le uscite in ordine. */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `release_dates` (`id` TEXT NOT NULL, `releasedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
    }
}

/** 1.05(beta): artisti seguiti e loro uscite. */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `followed_artists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`thumbUrl` TEXT, `followedAt` INTEGER NOT NULL, `checkedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `artist_releases` (`artistId` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`itemId` TEXT NOT NULL, `artistName` TEXT NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, " +
                "`thumbUrl` TEXT, `year` INTEGER, `firstSeenAt` INTEGER NOT NULL, `baseline` INTEGER NOT NULL, " +
                "`position` INTEGER NOT NULL, `albumId` TEXT, `trackTitles` TEXT NOT NULL, `trackArtist` TEXT, " +
                "`durationSec` INTEGER NOT NULL, `lowThumb` TEXT, `highThumb` TEXT, " +
                "PRIMARY KEY(`artistId`, `kind`, `itemId`))"
        )
    }
}
