package com.hybris.app.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.hybris.app.MusicApp
import com.hybris.app.data.local.TrackEntity
import com.hybris.app.model.AudioQuality
import com.hybris.app.player.LibraryIds.TrackList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import com.hybris.app.i18n.tr

/**
 * La libreria vista dall'auto: legge Room e costruisce i MediaItem da sfogliare e da suonare.
 * I brani da suonare sono fatti come quelli dell'app (stesso mediaId, URI ed extras), così la
 * coda partita dall'auto è la stessa coda che l'app mostra e salva.
 */
class CarLibrary(private val app: MusicApp) {

    private val dao get() = app.database.musicDao()

    fun root(): MediaItem = folder(LibraryIds.ROOT, "Hybris", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    /** Figli di un nodo; null se l'id non esiste. */
    suspend fun children(parentId: String): List<MediaItem>? = withContext(Dispatchers.IO) {
        when (parentId) {
            LibraryIds.ROOT -> listOf(
                folder(LibraryIds.PLAYLISTS, tr("Playlist"), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder(LibraryIds.FAVORITES, tr("Preferiti"), MediaMetadata.MEDIA_TYPE_PLAYLIST),
                folder(LibraryIds.RECENT, tr("Ascoltati di recente"), MediaMetadata.MEDIA_TYPE_PLAYLIST)
            )
            LibraryIds.PLAYLISTS -> dao.observePlaylists().first().map { p ->
                folder(
                    LibraryIds.playlist(p.playlist.id),
                    p.playlist.name,
                    MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    subtitle = if (p.trackCount == 1) tr("1 brano") else tr("{0} brani", p.trackCount),
                    artwork = p.coverUrl
                )
            }
            else -> LibraryIds.parseList(parentId)?.let { list ->
                tracks(list).map { browseItem(list, it) }
            }
        }
    }

    /** Un singolo nodo (cartella o brano), per onGetItem. */
    suspend fun item(mediaId: String): MediaItem? {
        if (mediaId == LibraryIds.ROOT) return root()
        LibraryIds.parseItem(mediaId)?.let { parsed ->
            val track = withContext(Dispatchers.IO) { dao.getTrack(parsed.trackId) } ?: return null
            return browseItem(parsed.list, track)
        }
        val parent = when {
            mediaId == LibraryIds.PLAYLISTS || mediaId == LibraryIds.FAVORITES || mediaId == LibraryIds.RECENT -> LibraryIds.ROOT
            LibraryIds.parseList(mediaId) != null -> LibraryIds.PLAYLISTS
            else -> return null
        }
        return children(parent)?.firstOrNull { it.mediaId == mediaId }
    }

    /**
     * Cosa suonare quando l'auto sceglie [mediaId]: un brano → tutta la sua lista partendo da
     * lui; una lista → tutta la lista dall'inizio. null se l'id non è della libreria.
     */
    suspend fun queueFor(mediaId: String): Pair<List<MediaItem>, Int>? {
        val parsed = LibraryIds.parseItem(mediaId)
        val list = parsed?.list ?: LibraryIds.parseList(mediaId) ?: return null
        val tracks = withContext(Dispatchers.IO) { tracks(list) }
        if (tracks.isEmpty()) return null
        val start = parsed?.let { p -> tracks.indexOfFirst { it.id == p.trackId } }?.coerceAtLeast(0) ?: 0
        val quality = app.prefsRepository.getCurrentQuality()
        val label = label(list)
        return tracks.map { playable(it, quality, label) } to start
    }

    /**
     * Ricerca vocale: brani della libreria il cui titolo o artista contiene tutte le parole
     * cercate, preferiti prima. Se in libreria non c'è niente si cerca su YouTube Music, come
     * dalla ricerca dell'app. Richiesta vuota ("metti un po' di musica") = i preferiti, o i
     * recenti se non ce ne sono.
     */
    suspend fun searchQueue(query: String): Pair<List<MediaItem>, Int>? {
        val words = query.lowercase().split(' ', '\t', '\n').filter { it.isNotBlank() }
        val quality = app.prefsRepository.getCurrentQuality()
        val found = withContext(Dispatchers.IO) {
            if (words.isEmpty()) {
                dao.observeFavorites().first().ifEmpty { dao.observeRecent().first() }
            } else {
                dao.observeAllTracks().first()
                    .filter { t -> matches(t.title, t.artist, words) }
                    .sortedWith(compareByDescending<TrackEntity> { it.isFavorite }.thenByDescending { it.lastPlayedAt })
            }
        }
        if (found.isNotEmpty()) return found.take(MAX_SEARCH_RESULTS).map { playable(it, quality, tr("Ricerca vocale")) } to 0
        if (words.isEmpty()) return null
        val online = runCatching { app.youTubeMusic.searchSongs(query, MAX_ONLINE_RESULTS) }.getOrDefault(emptyList())
        if (online.isEmpty()) return null
        return online.map {
            playable(it.id, it.title, it.artist, it.durationSec, it.lowResThumbUrl, it.localFilePath, quality, tr("Ricerca vocale"))
        } to 0
    }

    private suspend fun tracks(list: TrackList): List<TrackEntity> = when (list) {
        TrackList.Favorites -> dao.observeFavorites().first()
        TrackList.Recent -> dao.observeRecent().first()
        is TrackList.Playlist -> dao.observePlaylistTracks(list.playlistId).first()
    }

    private suspend fun label(list: TrackList): String = when (list) {
        TrackList.Favorites -> tr("Preferiti")
        TrackList.Recent -> tr("Ascoltati di recente")
        is TrackList.Playlist -> withContext(Dispatchers.IO) { dao.playlistById(list.playlistId)?.name } ?: tr("Playlist")
    }

    private fun folder(
        id: String,
        title: String,
        type: Int,
        subtitle: String? = null,
        artwork: String? = null
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                // Con displayTitle i browser "vecchio stile" (Android Auto) mostrano anche il sottotitolo.
                .setDisplayTitle(title)
                .setSubtitle(subtitle)
                .setArtworkUri(artwork?.takeIf { it.isNotBlank() }?.let(Uri::parse))
                .setIsBrowsable(true)
                .setIsPlayable(id != LibraryIds.ROOT && id != LibraryIds.PLAYLISTS)
                .setMediaType(type)
                .build()
        )
        .build()

    private fun browseItem(list: TrackList, track: TrackEntity): MediaItem = MediaItem.Builder()
        .setMediaId(LibraryIds.item(list, track.id))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setArtworkUri(track.lowResThumbUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        )
        .build()

    /** Come Track.toMediaItem nel ViewModel: file offline se c'è, altrimenti lo streaming. */
    private fun playable(track: TrackEntity, quality: AudioQuality, source: String): MediaItem =
        playable(track.id, track.title, track.artist, track.durationSec, track.lowResThumbUrl, track.localFilePath, quality, source)

    private fun playable(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
        thumb: String,
        localPath: String?,
        quality: AudioQuality,
        source: String
    ): MediaItem {
        val localFile = localPath?.let(::File)?.takeIf { it.exists() && it.length() > 0 }
        // I tuoi file suonano dal file scelto sul telefono, mai da YouTube.
        val uri = localFile?.let { Uri.fromFile(it) } ?: app.personalFiles.uriFor(id) ?: AudioCacheProvider.buildUri(id, quality)
        val extras = Bundle().apply {
            putString(PlaybackStateStore.EXTRA_SOURCE, source)
            putLong(PlaybackStateStore.EXTRA_DURATION, durationSec)
            putString(PlaybackStateStore.EXTRA_MAIN_ARTIST, "")
            putBoolean(PlaybackStateStore.EXTRA_RECOMMENDED, false)
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setArtworkUri(thumb.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    companion object {
        private const val MAX_SEARCH_RESULTS = 100
        private const val MAX_ONLINE_RESULTS = 20

        /** Tutte le parole cercate compaiono nel titolo o nell'artista (senza maiuscole). */
        fun matches(title: String, artist: String, words: List<String>): Boolean {
            val text = "$title $artist".lowercase()
            return words.all { it in text }
        }

        /**
         * Chi può sfogliare la libreria: l'app stessa, Android Auto, il sistema delle auto con
         * Android Automotive e l'interfaccia di sistema. Gli altri possono ancora comandare la
         * riproduzione (come prima), ma non leggere playlist e preferiti.
         */
        private val TRUSTED_BROWSERS = setOf(
            "com.google.android.projection.gearhead", // Android Auto (anche la Desktop Head Unit)
            "com.google.android.carassistant",
            "com.android.car.media", // Android Automotive
            "com.android.systemui",
            "com.google.android.googlequicksearchbox" // Assistente
        )

        /** Android Auto (anche la Desktop Head Unit), non il sistema delle auto Automotive. */
        fun isAndroidAuto(packageName: String): Boolean = packageName == "com.google.android.projection.gearhead"

        fun canBrowse(packageName: String, ownPackage: String): Boolean =
            packageName == ownPackage || packageName in TRUSTED_BROWSERS
    }
}
