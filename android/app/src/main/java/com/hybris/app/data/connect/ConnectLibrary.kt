package com.hybris.app.data.connect

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.hybris.app.data.local.PlaylistEntity
import com.hybris.app.data.local.PlaylistTrackCrossRef
import com.hybris.app.data.local.TrackEntity
import com.hybris.app.i18n.tr

/** Letture e scritture della libreria per Connect (solo playlist, preferiti e dati dei brani). */
@Dao
abstract class ConnectDao {
    @Query("SELECT * FROM playlists ORDER BY sortOrder ASC, createdAt DESC")
    abstract suspend fun playlists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position")
    abstract suspend fun crossRefs(): List<PlaylistTrackCrossRef>

    @Query("SELECT id FROM tracks WHERE isFavorite = 1 ORDER BY id")
    abstract suspend fun favoriteIds(): List<String>

    /** Al massimo 500 ID per volta: le versioni vecchie di SQLite accettano 999 variabili. */
    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    abstract suspend fun tracks(ids: List<String>): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertTracksIfAbsent(items: List<TrackEntity>)

    @Query("UPDATE tracks SET isFavorite = :favorite, favoriteAt = :at WHERE id = :id")
    abstract suspend fun setFavorite(id: String, favorite: Boolean, at: Long)

    @Insert
    abstract suspend fun insertPlaylist(p: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun updatePlaylist(id: Long, name: String, updatedAt: Long)

    @Query("UPDATE playlists SET sourceUrl = :url WHERE id = :id AND (sourceUrl IS NULL OR sourceUrl = '')")
    abstract suspend fun fillSourceUrl(id: Long, url: String)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    abstract suspend fun clearTracks(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertCrossRefs(refs: List<PlaylistTrackCrossRef>)

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylistRow(id: Long)

    /**
     * Cambia a ogni modifica di playlist, brani delle playlist o tracce (Room la rilegge a ogni
     * scrittura su quelle tabelle): fa partire la sincronizzazione con il PC.
     */
    @Query("SELECT (SELECT COUNT(*) FROM playlists) + (SELECT COUNT(*) FROM playlist_tracks) + (SELECT COUNT(*) FROM tracks WHERE isFavorite = 1)")
    abstract fun changes(): kotlinx.coroutines.flow.Flow<Long>

    @Transaction
    open suspend fun apply(plan: ConnectPlan, now: Long) {
        plan.newTracks.chunked(500).forEach { insertTracksIfAbsent(it) }
        plan.favOn.forEach { setFavorite(it, true, now) }
        plan.favOff.forEach { setFavorite(it, false, now) }
        plan.delete.forEach {
            clearTracks(it)
            deletePlaylistRow(it)
        }
        plan.update.forEach { u ->
            updatePlaylist(u.id, u.name, u.updatedAt)
            if (u.url.isNotEmpty()) fillSourceUrl(u.id, u.url)
            if (u.ids != null) {
                clearTracks(u.id)
                insertCrossRefs(u.ids.mapIndexed { i, t -> PlaylistTrackCrossRef(u.id, t, i) })
            }
        }
        plan.create.forEach { p ->
            val id = insertPlaylist(PlaylistEntity(name = p.name, source = p.src, sourceUrl = p.url.ifEmpty { null }, uid = p.uid, updatedAt = p.upd, createdAt = now))
            insertCrossRefs(p.ids.mapIndexed { i, t -> PlaylistTrackCrossRef(id, t, i) })
        }
    }
}

data class LocalPlaylist(val id: Long, val uid: String, val name: String, val src: String, val url: String?, val updatedAt: Long, val ids: List<String>)
data class LocalLibrary(val playlists: List<LocalPlaylist>, val favorites: List<String>, val tracks: Map<String, TrackEntity>)

data class PlaylistUpdate(val id: Long, val name: String, val updatedAt: Long, val url: String, val ids: List<String>?)

/** Cosa cambiare sul telefono per arrivare al risultato dell'unione fatta dal PC. */
data class ConnectPlan(
    val newTracks: List<TrackEntity> = emptyList(),
    val favOn: List<String> = emptyList(),
    val favOff: List<String> = emptyList(),
    val delete: List<Long> = emptyList(),
    val update: List<PlaylistUpdate> = emptyList(),
    val create: List<SPlaylist> = emptyList()
) {
    val isEmpty get() = newTracks.isEmpty() && favOn.isEmpty() && favOff.isEmpty() && delete.isEmpty() && update.isEmpty() && create.isEmpty()
}

object ConnectLibraryLogic {
    /**
     * Uguale a keep_local_items sul PC: gli ID di YouTube vengono dall'unione, gli altri elementi
     * (file locali) restano dopo lo stesso brano di prima, o in fondo se quel brano non c'è più.
     */
    fun keepLocalItems(old: List<String>, merged: List<String>, v: Int = ConnectProtocol.VERSION): List<String> {
        val synced = { id: String -> ConnectProtocol.isSyncId(id, v) }
        if (old.filter(synced) == merged) return old
        val head = ArrayList<String>()
        val after = LinkedHashMap<String, MutableList<String>>()
        var prev: String? = null
        for (id in old) {
            when {
                synced(id) -> prev = id
                prev != null -> after.getOrPut(prev) { ArrayList() }.add(id)
                else -> head += id
            }
        }
        val out = ArrayList(head)
        for (id in merged) {
            out += id
            after.remove(id)?.let(out::addAll)
        }
        after.values.forEach(out::addAll)
        return out
    }

    /** Playlist e preferiti nella forma di Connect, già nei limiti che il PC accetta. */
    /** [v]: versione del protocollo della sessione (dalla 2 anche i tuoi file). */
    fun snapshot(lib: LocalLibrary, v: Int = ConnectProtocol.VERSION): Snapshot {
        var total = 0
        val playlists = ArrayList<SPlaylist>()
        for (p in lib.playlists) {
            if (playlists.size >= ConnectProtocol.MAX_PLAYLISTS || !Hex.isHex(p.uid, 32)) continue
            val room = minOf(ConnectProtocol.MAX_IDS_PER_PLAYLIST, ConnectProtocol.MAX_IDS_TOTAL - total)
            val ids = p.ids.filter { ConnectProtocol.isSyncId(it, v) }.distinct().take(room)
            total += ids.size
            val name = ConnectProtocol.clean(p.name.trim(), 200).ifBlank { tr("Playlist") }
            playlists += SPlaylist(
                uid = p.uid,
                name = name,
                src = if (p.src in setOf("local", "youtube", "spotify")) p.src else "local",
                url = ConnectProtocol.safeUrl(p.url),
                ids = ids,
                upd = p.updatedAt.coerceIn(0, ConnectProtocol.MAX_TIME_MS)
            )
        }
        val favs = lib.favorites.filter { ConnectProtocol.isSyncId(it, v) }.sorted().take(ConnectProtocol.MAX_TRACKS)
        val used = (playlists.flatMap { it.ids } + favs).toSortedSet()
        val tracks = used.mapNotNull { lib.tracks[it] }.take(ConnectProtocol.MAX_TRACKS).map { t ->
            WTrack(
                id = t.id,
                title = ConnectProtocol.clean(t.title, ConnectProtocol.MAX_TEXT),
                artists = ConnectProtocol.clean(t.artist, ConnectProtocol.MAX_TEXT),
                dur = t.durationSec.coerceIn(0, 24 * 3600).toInt(),
                thumb = ConnectProtocol.safeUrl(t.lowResThumbUrl.ifEmpty { t.highResThumbUrl })
            )
        }
        return Snapshot(tracks = tracks, playlists = playlists, favs = favs)
    }

    /** Stesse regole di Library::apply_sync sul PC. */
    fun plan(lib: LocalLibrary, merged: Snapshot, v: Int = ConnectProtocol.VERSION): ConnectPlan {
        val known = lib.tracks.keys
        val newTracks = merged.tracks.filter { it.id !in known }.map { w ->
            TrackEntity(id = w.id, title = w.title, artist = w.artists, durationSec = w.dur.toLong(), lowResThumbUrl = w.thumb, highResThumbUrl = w.thumb)
        }.toMutableList()
        val withMeta = known + newTracks.map { it.id }
        // Preferiti senza dati del brano: si crea il brano vuoto, così il cuore non si perde.
        merged.favs.filter { it !in withMeta }.forEach { newTracks += TrackEntity(id = it, title = "", artist = "", durationSec = 0, lowResThumbUrl = "", highResThumbUrl = "") }
        val want = merged.favs.toSet()
        val have = lib.favorites.toSet()
        val favOn = merged.favs.filter { it !in have }
        val favOff = lib.favorites.filter { it !in want && ConnectProtocol.isSyncId(it, v) }
        val keep = merged.playlists.map { it.uid }.toSet()
        val delete = lib.playlists.filter { Hex.isHex(it.uid, 32) && it.uid !in keep }.map { it.id }
        val byUid = lib.playlists.associateBy { it.uid }
        val update = ArrayList<PlaylistUpdate>()
        val create = ArrayList<SPlaylist>()
        for (sp in merged.playlists) {
            val p = byUid[sp.uid]
            if (p == null) {
                create += sp
                continue
            }
            val ids = keepLocalItems(p.ids, sp.ids, v)
            val idsChanged = ids != p.ids
            val urlFill = if (p.url.isNullOrEmpty() && sp.url.isNotEmpty()) sp.url else ""
            if (p.name != sp.name || idsChanged || urlFill.isNotEmpty()) {
                update += PlaylistUpdate(p.id, sp.name, maxOf(p.updatedAt, sp.upd), urlFill, if (idsChanged) ids else null)
            }
        }
        return ConnectPlan(newTracks, favOn, favOff, delete, update, create)
    }
}

class ConnectLibrary(private val dao: ConnectDao) {
    suspend fun local(): LocalLibrary {
        val refs = dao.crossRefs().groupBy { it.playlistId }
        val pls = dao.playlists().map { p ->
            LocalPlaylist(p.id, p.uid, p.name, p.source, p.sourceUrl, p.updatedAt, refs[p.id].orEmpty().sortedBy { it.position }.map { it.trackId })
        }
        val favs = dao.favoriteIds()
        val ids = (pls.flatMap { it.ids } + favs).distinct()
        val tracks = ids.chunked(500).flatMap { dao.tracks(it) }.associateBy { it.id }
        return LocalLibrary(pls, favs, tracks)
    }

    suspend fun snapshot(v: Int): Snapshot = ConnectLibraryLogic.snapshot(local(), v)

    /** true se è cambiato qualcosa. */
    suspend fun apply(merged: Snapshot, v: Int): Boolean {
        val plan = ConnectLibraryLogic.plan(local(), merged, v)
        if (plan.isEmpty) return false
        dao.apply(plan, System.currentTimeMillis())
        return true
    }
}
