package com.hybris.app.data.backup

import kotlinx.serialization.Serializable
import com.hybris.app.i18n.tr

/**
 * Backup della libreria: brani (senza i file scaricati), cuori, playlist, tag, ascolti e testi.
 * I nomi dei campi sono il formato del file: non cambiarli, o i backup vecchi non si leggono più.
 */
@Serializable
data class BackupSnapshot(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val appVersion: String = "",
    val exportedAt: Long = 0L,
    val tracks: List<BTrack> = emptyList(),
    val playlists: List<BPlaylist> = emptyList(),
    val tags: List<BTag> = emptyList(),
    val plays: List<BPlay> = emptyList(),
    val lyrics: List<BLyrics> = emptyList(),
    /** Dalla 1.05(beta). I backup più vecchi non lo hanno: vale lista vuota. */
    val followed: List<BFollow> = emptyList()
) {
    companion object {
        const val FORMAT = "hybris-backup"
        /** Formato dei backup fatti con la 1.00(beta), che aveva anche la sincronizzazione: si leggono uguale. */
        const val OLD_FORMAT = "hybris-sync"
        const val VERSION = 1
    }
}

@Serializable
data class BTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long = 0L,
    val lowThumb: String = "",
    val highThumb: String = "",
    val favorite: Boolean = false,
    val favoriteAt: Long = 0L,
    val lastPlayedAt: Long = 0L
)

@Serializable
data class BPlaylist(
    val uid: String,
    val name: String,
    val source: String = "local",
    val sourceUrl: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val trackIds: List<String> = emptyList()
) {
    /** Stessa playlist anche se creata su un altro telefono: stesso link d'origine, o se locale lo stesso nome. */
    val matchKey: String
        get() = sourceUrl?.takeIf { it.isNotBlank() }?.let { "url:${it.trim()}" }
            ?: "name:$source:${name.trim().lowercase()}"
}

@Serializable
data class BTag(val trackId: String, val tag: String, val createdAt: Long = 0L)

@Serializable
data class BPlay(
    val trackId: String,
    val title: String,
    val artist: String,
    val primaryArtist: String,
    val thumbUrl: String = "",
    val startedAt: Long,
    val listenedMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val skipped: Boolean,
    val source: String = "",
    val recommended: Boolean = false,
    /** Puntata di un podcast (come `podcast` su Windows, che lo scrive solo se vero). */
    val podcast: Boolean = false
)

@Serializable
data class BFollow(val id: String, val name: String, val thumbUrl: String? = null, val followedAt: Long = 0L)

@Serializable
data class BLyrics(
    val trackId: String,
    val synced: String? = null,
    val plain: String? = null,
    val instrumental: Boolean = false,
    val fetchedAt: Long = 0L,
    val durationSec: Double = 0.0,
    val offsetMs: Long = 0L
)

/** Cosa aggiungere alla libreria importando un backup. Non contiene mai cancellazioni. */
data class ImportPlan(
    val newTracks: List<BTrack>,
    val hearts: List<BTrack>,
    val lastPlayed: Map<String, Long>,
    val newPlaylists: List<BPlaylist>,
    /** uid della playlist locale → brani da aggiungere in fondo. */
    val appends: Map<String, List<String>>,
    val tags: List<BTag>,
    val plays: List<BPlay>,
    val lyrics: List<BLyrics>,
    val follows: List<BFollow> = emptyList()
) {
    val isEmpty: Boolean
        get() = newTracks.isEmpty() && hearts.isEmpty() && newPlaylists.isEmpty() && appends.isEmpty() &&
            tags.isEmpty() && plays.isEmpty() && lyrics.isEmpty() && follows.isEmpty()

    fun describe(): String {
        fun n(count: Int, one: String, many: String) = "$count ${if (count == 1) one else many}"
        val added = appends.values.sumOf { it.size }
        val parts = buildList {
            if (newPlaylists.isNotEmpty()) add(n(newPlaylists.size, tr("playlist nuova"), tr("playlist nuove")))
            if (added > 0) add(n(added, tr("brano aggiunto"), tr("brani aggiunti")) + " a " + n(appends.size, "playlist", "playlist"))
            if (hearts.isNotEmpty()) add(n(hearts.size, tr("cuore"), tr("cuori")))
            if (tags.isNotEmpty()) add(tr("{0} tag", tags.size))
            if (plays.isNotEmpty()) add(n(plays.size, tr("ascolto"), tr("ascolti")))
            if (lyrics.isNotEmpty()) add(n(lyrics.size, tr("testo"), tr("testi")))
            if (follows.isNotEmpty()) add(n(follows.size, tr("artista seguito"), tr("artisti seguiti")))
        }
        return if (parts.isEmpty()) tr("nessuna novità") else parts.joinToString(", ")
    }
}

/**
 * Importare un backup aggiunge soltanto: niente viene tolto o sostituito.
 * - brani mancanti: aggiunti; cuori: messi se nel backup c'erano e qui non sono stati tolti dopo;
 * - playlist: quelle mancanti tornano (anche se cancellate dopo il backup); in quelle che ci sono già
 *   si aggiungono in fondo i brani mancanti, senza toccare nome e ordine;
 * - tag, ascolti, testi, artisti seguiti: si aggiungono quelli che mancano.
 * Reimportare lo stesso backup non cambia niente.
 */
object BackupImport {
    fun plan(local: BackupSnapshot, backup: BackupSnapshot): ImportPlan {
        val localTracks = local.tracks.associateBy { it.id }
        val newTracks = backup.tracks.filter { it.id !in localTracks }.distinctBy { it.id }
        val known = localTracks.keys + newTracks.map { it.id }

        val hearts = backup.tracks.filter { t ->
            val l = localTracks[t.id] ?: return@filter false
            t.favorite && !l.favorite && t.favoriteAt >= l.favoriteAt
        }.distinctBy { it.id }
        val lastPlayed = backup.tracks.mapNotNull { t ->
            val l = localTracks[t.id] ?: return@mapNotNull null
            if (t.lastPlayedAt > l.lastPlayedAt) t.id to t.lastPlayedAt else null
        }.toMap()

        val localByUid = local.playlists.associateBy { it.uid }
        val backupPlaylists = backup.playlists.distinctBy { it.uid }
        val backupUids = backupPlaylists.map { it.uid }.toSet()
        val used = HashSet<String>()
        val newPlaylists = ArrayList<BPlaylist>()
        val appends = LinkedHashMap<String, List<String>>()
        for (bp in backupPlaylists) {
            val ids = bp.trackIds.filter { it in known }.distinct()
            val lp = localByUid[bp.uid]
                ?: local.playlists.filter { it.matchKey == bp.matchKey && it.uid !in backupUids && it.uid !in used }.singleOrNull()
            if (lp == null) {
                newPlaylists += bp.copy(trackIds = ids)
            } else {
                used += lp.uid
                val have = lp.trackIds.toSet()
                val missing = ids.filter { it !in have }
                if (missing.isNotEmpty()) appends[lp.uid] = missing
            }
        }

        val tagKeys = local.tags.map { it.trackId to it.tag }.toSet()
        val tags = backup.tags.filter { it.trackId in known && (it.trackId to it.tag) !in tagKeys }.distinctBy { it.trackId to it.tag }
        val playKeys = local.plays.map { it.trackId to it.startedAt }.toSet()
        val plays = backup.plays.filter { (it.trackId to it.startedAt) !in playKeys }.distinctBy { it.trackId to it.startedAt }
        val lyricIds = local.lyrics.map { it.trackId }.toSet()
        val lyrics = backup.lyrics.filter { it.trackId !in lyricIds }.distinctBy { it.trackId }

        val followedIds = local.followed.map { it.id }.toSet()
        val follows = backup.followed.filter { it.id.isNotBlank() && it.id !in followedIds }.distinctBy { it.id }

        return ImportPlan(newTracks, hearts, lastPlayed, newPlaylists, appends, tags, plays, lyrics, follows)
    }
}
