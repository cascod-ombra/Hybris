package com.hybris.app.data.local

import androidx.room.ColumnInfo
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
 *
 * [upcomingExact] non null = non ancora uscito: [releasedAt] è l'istante esatto (true) o la
 * mezzanotte del giorno annunciato (false). [verified] false = data salvata prima della v12,
 * che per un album poteva essere quella del singolo di lancio: si ricontrolla.
 */
@Entity(tableName = "release_dates")
data class ReleaseDateEntity(
    @PrimaryKey val id: String,
    val releasedAt: Long,
    val upcomingExact: Boolean? = null,
    @ColumnInfo(defaultValue = "0") val verified: Boolean = true
)

/** Anche un tentativo senza risultato vale sei ore, riavvio compreso. */
@Entity(tableName = "apple_lookups")
data class AppleLookupEntity(
    @PrimaryKey val id: String,
    val checkedAt: Long,
    val day: String?,
    val failed: Boolean
)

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

    @Query("SELECT * FROM apple_lookups WHERE id = :id")
    abstract suspend fun appleLookup(id: String): AppleLookupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveAppleLookup(item: AppleLookupEntity)

    @Query("DELETE FROM release_dates WHERE id = :id")
    abstract suspend fun forgetDate(id: String)

    /** Fra le uscite appena tolte da un artista, quelle in arrivo che nessun altro ha in elenco. */
    @Query("DELETE FROM release_dates WHERE upcomingExact IS NOT NULL AND id IN (:ids) AND id NOT IN (SELECT itemId FROM artist_releases)")
    abstract suspend fun forgetWithdrawn(ids: List<String>)

    @Transaction
    open suspend fun unfollow(id: String) {
        val removed = releasesOf(id).map { it.itemId }
        deleteFollow(id)
        deleteReleases(id)
        removed.chunked(500).forEach { forgetWithdrawn(it) }
    }

    /** Sostituisce le uscite salvate di un artista con quelle aggiornate. */
    @Transaction
    open suspend fun replaceReleases(artistId: String, items: List<ReleaseEntity>, checkedAt: Long, name: String, thumb: String?) {
        // Se nel frattempo hai smesso di seguirlo, non si riscrive niente.
        if (followedById(artistId) == null) return
        // Solo quelle che aveva: la data di un album aperto da un artista non seguito resta.
        val removed = releasesOf(artistId).map { it.itemId } - items.map { it.itemId }.toSet()
        deleteReleases(artistId)
        upsertReleases(items)
        removed.chunked(500).forEach { forgetWithdrawn(it) }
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

val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `release_dates` ADD COLUMN `upcomingExact` INTEGER")
        db.execSQL("ALTER TABLE `release_dates` ADD COLUMN `verified` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `apple_lookups` (`id` TEXT NOT NULL, `checkedAt` INTEGER NOT NULL, " +
                "`day` TEXT, `failed` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}
