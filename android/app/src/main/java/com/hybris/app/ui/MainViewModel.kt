package com.hybris.app.ui

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import com.hybris.app.model.SkippedImport
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.hybris.app.MusicApp
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.extractor.SongLookRule
import com.hybris.app.data.local.PlaylistEntity
import com.hybris.app.data.local.PlaylistSummary
import com.hybris.app.data.local.TrackEntity
import com.hybris.app.data.personal.toTrack
import com.hybris.app.data.local.toEntity
import com.hybris.app.data.prefs.UserSettings
import com.hybris.app.data.releases.Release
import com.hybris.app.data.releases.Upcoming
import com.hybris.app.data.releases.needsApple
import com.hybris.app.data.releases.playable
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.data.ytmusic.AlbumPage
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.ArtistPage
import com.hybris.app.data.ytmusic.BrowseRef
import com.hybris.app.data.ytmusic.PlaylistItem
import com.hybris.app.data.ytmusic.PlaylistPage
import com.hybris.app.data.ytmusic.SearchAll
import com.hybris.app.data.ytmusic.SearchDurations
import com.hybris.app.data.ytmusic.SearchFilter
import com.hybris.app.data.ytmusic.TopResult
import com.hybris.app.data.ytmusic.SearchRanking
import com.hybris.app.player.PlaybackDiagnostics
import com.hybris.app.model.AudioQuality
import com.hybris.app.model.PlaylistImportProgress
import com.hybris.app.model.RepeatModeUi
import com.hybris.app.model.Track
import com.hybris.app.player.AudioCacheProvider
import com.hybris.app.player.MusicPlaybackService
import com.hybris.app.player.PlaybackEventBus
import com.hybris.app.player.PlaybackStateStore
import com.hybris.app.player.SmartShuffle
import com.hybris.app.data.stats.StatsPeriod
import com.hybris.app.data.stats.StatsRepository
import com.hybris.app.data.stats.StatsSummary
import com.hybris.app.data.stats.fixedLabel
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.data.local.TrackTagEntity
import com.hybris.app.data.tags.Tags
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.hybris.app.data.innertube.InnerTubeBotCheckException
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.random.Random
import com.hybris.app.i18n.tr

data class PlayerUiState(
    val currentTrack: Track? = null,
    val sourceLabel: String = "Hybris",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleMode: ShuffleMode = ShuffleMode.OFF,
    val repeatMode: RepeatModeUi = RepeatModeUi.OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false
) {
    val shuffleEnabled: Boolean get() = shuffleMode != ShuffleMode.OFF
}

/** Il brano prima e quello dopo nell'ordine di ascolto: per lo scorrimento su player e mini player. */
data class Neighbors(val previous: Track? = null, val next: Track? = null)

/** Un brano della coda: [index] è la posizione nella coda del player. */
data class QueueEntry(val index: Int, val key: String, val track: Track)

data class QueueUi(
    val current: Track? = null,
    /** Prossimi brani, nell'ordine in cui suoneranno. */
    val upcoming: List<QueueEntry> = emptyList()
)

/** Fine importazione con brani rimasti fuori. */
data class ImportReport(val playlistId: Long, val playlistName: String, val skipped: List<SkippedImport>)

/** Download di più brani insieme (selezione in una playlist). */
data class BulkDownloadUi(val done: Int, val total: Int, val failed: Int)

/** Stato del pannello testo del player. */
sealed interface LyricsUi {
    data object Hidden : LyricsUi
    data object Loading : LyricsUi
    data class Ready(val result: LyricsResult) : LyricsUi
    data class Failed(val message: String) : LyricsUi
}

/** Spento → casuale → intelligente (con consigli) → spento, come su Spotify. */
enum class ShuffleMode { OFF, ON, SMART }

data class ImportUiState(
    val isImporting: Boolean = false,
    val progress: PlaylistImportProgress? = null,
    val error: String? = null
)

data class SuggestUiState(
    /** Testo a cui si riferiscono i suggerimenti. */
    val query: String = "",
    val local: List<com.hybris.app.data.search.LocalSuggestion> = emptyList(),
    /** Artisti, brani, album e playlist con immagine (Track, ArtistItem, AlbumItem, PlaylistItem). */
    val items: List<Any> = emptyList(),
    val texts: List<String> = emptyList()
) {
    val isEmpty: Boolean get() = local.isEmpty() && items.isEmpty() && texts.isEmpty()
}

/** Cosa si cerca: musica o podcast, mai mescolati. */
enum class SearchMode(private val labelIt: String) {
    MUSIC("Musica"), PODCAST("Podcast");

    val label: String get() = tr(labelIt)
}

data class SearchUiState(
    val query: String = "",
    val mode: SearchMode = SearchMode.MUSIC,
    /** Modalità Podcast: programmi e puntate. */
    val shows: List<com.hybris.app.data.ytmusic.PodcastItem> = emptyList(),
    val episodes: List<Track> = emptyList(),
    /** Testo dei risultati mostrati (il campo può essere già cambiato). */
    val searchedQuery: String = "",
    val filter: SearchFilter = SearchFilter.ALL,
    /** Brani: quelli della sezione "Tutto" o del filtro Brani. */
    val results: List<Track> = emptyList(),
    val top: TopResult? = null,
    val artists: List<ArtistItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val hasSearched: Boolean = false,
    /** true se YouTube Music non ha risposto e si sono usati i video di YouTube. */
    val isFallback: Boolean = false
) {
    val isEmpty: Boolean
        get() = results.isEmpty() && top == null && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty() &&
            shows.isEmpty() && episodes.isEmpty()
}

data class StorageUiState(
    val cacheBytes: Long = 0L,
    val offlineBytes: Long = 0L
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MusicApp
    private val dao = app.database.musicDao()

    val settings: StateFlow<UserSettings> = app.prefsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserSettings())

    /** Stato persistente (preferito / offline) di ogni brano noto, per decorare i risultati. */
    private val trackStates: StateFlow<Map<String, TrackEntity>> = dao.observeAllTracks()
        .map { list -> list.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val favorites: StateFlow<List<Track>> = dao.observeFavorites()
        .map { list -> list.map(TrackEntity::toDomain) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ------------------------------------------------------------ I tuoi file

    val personalIndex: StateFlow<com.hybris.app.data.personal.PersonalFiles.Index> get() = app.personalFiles.index
    val personalScanning: StateFlow<Boolean> get() = app.personalFiles.scanning

    /** Id dei file personali presenti su questo telefono (gli altri si vedono grigi). */
    val personalHere: StateFlow<Set<String>> = app.personalFiles.index
        .map { idx -> idx.entries.mapTo(HashSet()) { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** I tuoi file, in ordine di artista e titolo, con il cuore aggiornato. */
    val personalTracks: StateFlow<List<Track>> = combine(app.personalFiles.index, trackStates) { idx, states ->
        idx.entries
            .sortedWith(
                compareBy<com.hybris.app.data.personal.PersonalFiles.Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            .map { e -> (states[e.id] ?: e.toTrack()).toDomain() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addPersonalFolder(tree: android.net.Uri) = personalJob(tr("Cartella aggiunta")) { app.personalFiles.addFolder(tree) }

    fun addPersonalFiles(files: List<android.net.Uri>) =
        personalJob(if (files.size == 1) tr("File aggiunto") else tr("{0} file aggiunti", files.size)) { app.personalFiles.addFiles(files) }

    fun removePersonalSource(source: com.hybris.app.data.personal.PersonalFiles.Source) =
        personalJob(tr("\"{0}\" tolta dai tuoi file", source.name)) { app.personalFiles.remove(source) }

    fun rescanPersonal() = personalJob(null) { app.personalFiles.rescan() }

    private fun personalJob(done: String?, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }
                .onSuccess { if (done != null) message(done) }
                .onFailure { message(tr("I tuoi file: {0}", it.message ?: tr("errore di lettura"))) }
        }
    }

    val recent: StateFlow<List<Track>> = dao.observeRecent()
        .map { list -> list.map(TrackEntity::toDomain) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val offline: StateFlow<List<Track>> = dao.observeOffline()
        .map { list -> list.map(TrackEntity::toDomain) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val tagDao = app.database.tagDao()

    /** Tag "post-it" di ogni brano (id → tag senza #). */
    val tagsByTrack: StateFlow<Map<String, Set<String>>> = tagDao.observeAll()
        .map { rows -> rows.groupBy({ it.trackId }, { it.tag }).mapValues { it.value.toSet() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Tutti i tag usati, i più frequenti prima: suggerimenti quando se ne aggiunge uno. */
    val allTags: StateFlow<List<String>> = tagsByTrack
        .map { byTrack ->
            byTrack.values.flatten().groupingBy { it }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val playlists: StateFlow<List<PlaylistSummary>> = combine(dao.observePlaylists(), app.playlistCovers.covers) { list, covers ->
        // Copertina scelta a mano al posto di quella del primo brano.
        if (covers.isEmpty()) list else list.map { s -> covers[s.playlist.uid]?.let { s.copy(coverUrl = it) } ?: s }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _search = MutableStateFlow(SearchUiState())
    val search: StateFlow<SearchUiState> = combine(_search, trackStates) { s, states ->
        s.copy(
            results = s.results.map { it.withState(states) },
            top = (s.top as? TopResult.Song)?.let { TopResult.Song(it.track.withState(states)) } ?: s.top
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    private val _player = MutableStateFlow(PlayerUiState())

    /**
     * Connect: l'audio va al PC scelto nella finestra "Dove ascolti" (ed è collegato). Il telefono
     * allora fa da telecomando: mostra lo stato del PC e gli manda i comandi.
     */
    val routed: StateFlow<Boolean> = combine(app.connect.output, app.connect.link) { o, l ->
        o != null && l is com.hybris.app.data.connect.ConnectLink.Online && l.pc == o
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private fun remoteRouted(): com.hybris.app.data.connect.RemoteState? = if (routed.value) app.connect.remote.value else null

    val player: StateFlow<PlayerUiState> = combine(_player, trackStates, routed, app.connect.remote) { p, states, on, r ->
        val shown = if (on && r != null) remotePlayer(r) else p
        shown.copy(currentTrack = shown.currentTrack?.withState(states))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerUiState())

    private fun trackOfW(id: String, title: String, artists: String, durSec: Long, thumb: String) = knownTracks[id] ?: Track(
        id = id, title = title.ifBlank { tr("Brano") }, artist = artists, durationSec = durSec,
        lowResThumbUrl = thumb.ifBlank { YouTubeAudioExtractor.lowResThumb(id) },
        highResThumbUrl = YouTubeAudioExtractor.highResThumb(id)
    )

    private fun remotePlayer(r: com.hybris.app.data.connect.RemoteState): PlayerUiState {
        val st = r.st
        val track = st.id.takeIf { it.isNotEmpty() }?.let { trackOfW(it, st.title, st.artists, st.dur / 1000, st.thumb) }
        return PlayerUiState(
            currentTrack = track,
            sourceLabel = st.src.ifBlank { "Hybris" },
            isPlaying = st.playing,
            isBuffering = st.loading,
            positionMs = r.positionNow(),
            durationMs = st.dur,
            shuffleMode = if (st.shuffle) ShuffleMode.ON else ShuffleMode.OFF,
            repeatMode = when (st.repeat) { "one" -> RepeatModeUi.ONE; "all" -> RepeatModeUi.ALL; else -> RepeatModeUi.OFF },
            hasNext = st.cur + 1 < st.qlen || st.repeat != "off",
            hasPrevious = true
        )
    }

    /**
     * Posizione di riproduzione: aggiornata solo mentre la UI è visibile
     * (WhileSubscribed), così in background non ci sono risvegli inutili.
     */
    val positionMs: StateFlow<Long> = flow {
        while (true) {
            val r = remoteRouted()
            emit(r?.positionNow() ?: controller?.currentPosition ?: 0L)
            delay(if (r?.st?.playing == true || controller?.isPlaying == true) 500L else 1_000L)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), 0L)

    private val _import = MutableStateFlow(ImportUiState())
    val importState: StateFlow<ImportUiState> = _import.asStateFlow()

    private val _downloading = MutableStateFlow<Set<String>>(emptySet())
    val downloading: StateFlow<Set<String>> = _downloading.asStateFlow()

    private val _storage = MutableStateFlow(StorageUiState())
    val storage: StateFlow<StorageUiState> = _storage.asStateFlow()

    private val _localMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: Flow<String> = merge(_localMessages, PlaybackEventBus.messages)

    private val _importSucceeded = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val importSucceeded: Flow<Unit> = _importSucceeded

    private var controller: MediaController? = null
    private val knownTracks = HashMap<String, Track>()
    private var searchJob: Job? = null
    private var suggestJob: Job? = null

    /** Suggerimenti mentre si scrive: dalle statistiche personali e da YouTube Music. */
    private val _suggest = MutableStateFlow(SuggestUiState())
    val suggest: StateFlow<SuggestUiState> = _suggest.asStateFlow()

    private val recentStore by lazy { com.hybris.app.data.search.RecentSearchStore(app) }
    private val _recentSearches = MutableStateFlow<List<com.hybris.app.data.search.RecentSearch>>(emptyList())
    val recentSearches: StateFlow<List<com.hybris.app.data.search.RecentSearch>> = _recentSearches.asStateFlow()

    /** Artisti e brani delle statistiche (sempre), letti alla prima lettera e tenuti 5 minuti. */
    private var localPool: Pair<Long, Pair<List<com.hybris.app.data.search.LocalSuggestion>, List<String>>>? = null
    private var importJob: Job? = null

    /**
     * Brani diventati correnti nella coda attuale (1.23), nell'ordine in cui sono arrivati. Lo
     * shuffle intelligente li tiene davanti al brano corrente: prima li cancellava e "Precedente"
     * premuto due volte non tornava più al brano sentito prima. Si azzera a ogni nuova coda.
     */
    private val heardInQueue = LinkedHashSet<String>()

    private fun noteHeard(id: String) {
        heardInQueue.remove(id)
        heardInQueue.add(id)
        if (heardInQueue.size > HEARD_MAX) heardInQueue.remove(heardInQueue.first())
    }

    private val controllerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromController()
            refreshNeighbors()
            if (queueViewers > 0) refreshQueue()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId ?: return
            noteHeard(id)
            viewModelScope.launch { dao.markPlayed(id, System.currentTimeMillis()) }
        }
    }

    init {
        connectController()
        viewModelScope.launch { app.connect.events.collect(::onConnectEvent) }
        // Chromecast caduto (TV spenta, altra app, errore): si dice perché, la musica è in pausa qui.
        viewModelScope.launch {
            com.hybris.app.data.cast.CastHub.status.collect { s ->
                if (s is com.hybris.app.data.cast.CastStatus.Failed) message(tr("{0}: {1}. Ora ascolti sul telefono", s.name, s.reason))
            }
        }
        // Coda del PC nella schermata della coda mentre l'audio è lì.
        viewModelScope.launch {
            combine(routed, app.connect.remote) { on, r -> on to r }.collect { if (queueViewers > 0) refreshQueue() }
        }
        refreshStorage()
        prefetchBrowseCovers()
        // Videoclip sostituito dal brano: player e coda mostrano copertina e durata del brano.
        viewModelScope.launch {
            com.hybris.app.data.extractor.SongLooks.flow.collect { (id, song) ->
                knownTracks[id]?.let { t ->
                    knownTracks[id] = t.copy(
                        lowResThumbUrl = song.lowResThumbUrl.ifBlank { t.lowResThumbUrl },
                        highResThumbUrl = song.highResThumbUrl.ifBlank { t.highResThumbUrl },
                        durationSec = if (song.durationSec > 0) song.durationSec else t.durationSec
                    )
                }
                syncFromController()
                if (queueViewers > 0) refreshQueue()
            }
        }
    }

    private fun connectController() {
        viewModelScope.launch {
            runCatching {
                val token = SessionToken(app, ComponentName(app, MusicPlaybackService::class.java))
                MediaController.Builder(app, token).buildAsync().await()
            }.onSuccess { c ->
                controller = c
                c.addListener(controllerListener)
                c.currentMediaItem?.mediaId?.let(::noteHeard)
                syncFromController()
            }.onFailure { e ->
                if (e is CancellationException) throw e
                message(tr("Player non disponibile: {0}", e.message))
            }
        }
    }

    private fun syncFromController() {
        val c = controller ?: return
        app.connect.reportLocal(c.isPlaying, c.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty())
        val item = c.currentMediaItem
        val track = item?.let {
            (knownTracks[it.mediaId] ?: trackFromMediaItem(it))
                .copy(recommended = it.mediaMetadata.extras?.getBoolean(EXTRA_RECOMMENDED) ?: false)
        }
        val duration = c.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: ((track?.durationSec ?: 0L) * 1000L)
        _player.value = PlayerUiState(
            currentTrack = track,
            sourceLabel = item?.mediaMetadata?.extras?.getString(EXTRA_SOURCE) ?: "Hybris",
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition,
            durationMs = duration,
            shuffleMode = shuffleModeOf(c),
            repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatModeUi.ONE
                Player.REPEAT_MODE_ALL -> RepeatModeUi.ALL
                else -> RepeatModeUi.OFF
            },
            hasNext = c.hasNextMediaItem(),
            hasPrevious = c.hasPreviousMediaItem()
        )
    }

    /** Ricostruisce il brano quando la UI si ricollega a una riproduzione già in corso. */
    private fun trackFromMediaItem(item: MediaItem): Track {
        val id = item.mediaId
        val meta = item.mediaMetadata
        return trackStates.value[id]?.toDomain() ?: Track(
            id = id,
            title = meta.title?.toString() ?: tr("Brano"),
            artist = meta.artist?.toString() ?: "",
            durationSec = meta.extras?.getLong(EXTRA_DURATION) ?: 0L,
            lowResThumbUrl = YouTubeAudioExtractor.lowResThumb(id),
            highResThumbUrl = YouTubeAudioExtractor.highResThumb(id)
        )
    }

    // ------------------------------------------------------------ Riproduzione

    /**
     * [filtered]: la lista è filtrata per tag. Si riproducono solo quei brani e lo shuffle
     * intelligente non aggiunge consigli da fuori.
     */
    fun playTracks(
        tracks: List<Track>,
        startIndex: Int = 0,
        sourceLabel: String,
        shuffle: Boolean = false,
        filtered: Boolean = false
    ) {
        if (tracks.isEmpty()) return
        val c = controller ?: run {
            message(tr("Player non ancora pronto, riprova tra un attimo"))
            return
        }
        // File personali che su questo telefono non ci sono: restano fuori dalla coda, che parte
        // dal brano scelto o dal primo suonabile dopo di lui.
        val playable = tracks.filter(::isPlayableHere)
        if (playable.isEmpty()) {
            message(tr("Questi file sono solo sull'altro dispositivo"))
            return
        }
        val firstHere = tracks.drop(startIndex.coerceAtLeast(0)).firstOrNull(::isPlayableHere)
        val startIndex = firstHere?.let { f -> playable.indexOfFirst { it.id == f.id } }?.coerceAtLeast(0) ?: 0
        val tracks = playable
        viewModelScope.launch {
            val start = if (shuffle) Random.nextInt(tracks.size) else startIndex.coerceIn(0, tracks.lastIndex)
            startQueue(c, tracks, start, sourceLabel, shuffle, filtered)
        }
    }

    private suspend fun startQueue(
        c: MediaController,
        tracks: List<Track>,
        start: Int,
        sourceLabel: String,
        shuffle: Boolean,
        noRecommendations: Boolean = false
    ) {
        smartJob?.cancel()
        dao.insertTracksIfAbsent(tracks.map { it.toEntity() })
        val quality = settings.value.audioQuality
        val highResCovers = shouldUseHighResCovers()
        tracks.forEach { knownTracks[it.id] = it }
        val items = tracks.map { it.toMediaItem(quality, highResCovers, sourceLabel, noRecommendations = noRecommendations) }
        // Cronologia dalla coda di prima (1.23): il brano che stavi ascoltando e quelli già sentiti
        // prima di lui restano davanti alla nuova coda, così "Precedente" premuto due volte ci
        // torna anche quando parte un brano singolo (es. dalle righe della Home). Non con coda
        // casuale o "ripeti tutto": lì la riproduzione potrebbe ripassarci da sola.
        val carried = if (shuffle || c.repeatMode == Player.REPEAT_MODE_ALL) emptyList()
        else carriedHistory(c).filter { it.mediaId != items[start].mediaId }
        c.shuffleModeEnabled = shuffle
        heardInQueue.clear()
        carried.forEach { noteHeard(it.mediaId) }
        c.setMediaItems(carried + items, carried.size + start, 0L)
        c.prepare()
        if (routed.value && handoffToPc()) {
            app.connect.shuffle(shuffle)
            return
        }
        c.play()
    }

    private fun onConnectEvent(e: com.hybris.app.data.connect.ConnectEvent) {
        when (e) {
            is com.hybris.app.data.connect.ConnectEvent.Take -> {
                val pc = (app.connect.link.value as? com.hybris.app.data.connect.ConnectLink.Online)?.pc ?: return
                if (handoffToPc()) app.connect.setOutput(pc)
            }
            is com.hybris.app.data.connect.ConnectEvent.Handoff -> {
                val c = controller ?: return
                val m = e.msg
                val tracks = m.tracks.map { w -> trackOfW(w.id, w.title, w.artists, w.dur.toLong(), w.thumb) }
                viewModelScope.launch {
                    smartJob?.cancel()
                    dao.insertTracksIfAbsent(tracks.map { it.toEntity() })
                    tracks.forEach { knownTracks.putIfAbsent(it.id, it) }
                    val quality = settings.value.audioQuality
                    val hi = shouldUseHighResCovers()
                    val src = m.src.ifBlank { tr("Dal PC") }
                    c.shuffleModeEnabled = false
                    heardInQueue.clear()
                    c.setMediaItems(tracks.map { it.toMediaItem(quality, hi, src) }, m.start, m.pos)
                    c.prepare()
                    if (m.play) c.play()
                    message(tr("Ora suona su questo telefono"))
                }
            }
        }
    }

    /**
     * Finestra "Dove ascolti": [pc] null = questo telefono. Se la musica suona dove non deve più,
     * passa di qua o di là dal punto in cui è.
     */
    fun chooseOutput(pc: String?) {
        val connect = app.connect
        // Un PC o il telefono: smette di trasmettere alla TV e la musica continua qui.
        com.hybris.app.data.cast.CastHub.select(null)
        if (pc == null) {
            if (connect.output.value == null) return
            val wasRouted = routed.value
            connect.setOutput(null)
            if (wasRouted) connect.pull()
            return
        }
        val l = connect.link.value
        if (l !is com.hybris.app.data.connect.ConnectLink.Online || l.pc != pc) {
            connect.connect(pc)
            connect.setOutput(pc)
            message(tr("Collegamento al PC… la musica che avvii suonerà lì"))
            return
        }
        val playing = controller?.isPlaying == true
        connect.setOutput(pc)
        if (playing) handoffToPc()
    }

    /** Chromecast scelto in "Dove ascolti": la coda del telefono suona lì (vedi CastBridge). */
    fun chooseCast(d: com.hybris.app.data.cast.CastDevice) {
        if (app.connect.output.value != null) chooseOutput(null)
        com.hybris.app.data.cast.CastHub.select(d)
        if (controller?.mediaItemCount == 0) message(tr("Avvia un brano: suonerà su {0}", d.name))
    }

    // ------------------------------------------------------------ Coda

    /** Quante schermate mostrano la coda (la coda a tutto schermo e la scheda "In coda" del player). */
    private var queueViewers = 0
    private val _queue = MutableStateFlow(QueueUi())
    val queue: StateFlow<QueueUi> = _queue.asStateFlow()

    /** La coda si calcola solo mentre è aperta: con migliaia di brani non pesa sul resto. */
    fun setQueueVisible(visible: Boolean) {
        queueViewers = (queueViewers + if (visible) 1 else -1).coerceAtLeast(0)
        if (visible) refreshQueue()
    }

    private val _neighbors = MutableStateFlow(Neighbors())
    val neighbors: StateFlow<Neighbors> = _neighbors.asStateFlow()

    /** Solo due brani: si calcola a ogni evento del player senza pesare (anche con code lunghe). */
    private fun refreshNeighbors() {
        val c = controller
        if (c == null || routed.value || c.currentMediaItemIndex == C.INDEX_UNSET) {
            if (_neighbors.value != Neighbors()) _neighbors.value = Neighbors()
            return
        }
        val p = c.previousMediaItemIndex.takeIf { it != C.INDEX_UNSET && it < c.mediaItemCount }?.let { trackOf(c.getMediaItemAt(it)) }
        val n = c.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET && it < c.mediaItemCount }?.let { trackOf(c.getMediaItemAt(it)) }
        val v = Neighbors(p, n)
        if (v != _neighbors.value) _neighbors.value = v
    }

    private fun refreshQueue() {
        remoteRouted()?.let { r ->
            val st = r.st
            val up = st.queue.mapIndexedNotNull { i, w ->
                val abs = st.qoff + i
                if (abs <= st.cur) null else QueueEntry(abs, "pc$abs", trackOfW(w.id, w.title, w.artists, w.dur.toLong(), w.thumb))
            }
            _queue.value = QueueUi(remotePlayer(r).currentTrack, up)
            return
        }
        val c = controller ?: return
        val tl = c.currentTimeline
        if (tl.isEmpty || c.currentMediaItemIndex == C.INDEX_UNSET) {
            _queue.value = QueueUi()
            return
        }
        val shuffled = c.shuffleModeEnabled
        val seen = HashMap<String, Int>()
        val upcoming = ArrayList<QueueEntry>()
        var i = tl.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, shuffled)
        while (i != C.INDEX_UNSET && upcoming.size < tl.windowCount) {
            val item = c.getMediaItemAt(i)
            val n = seen.merge(item.mediaId, 1, Int::plus) ?: 1
            upcoming += QueueEntry(i, if (n == 1) item.mediaId else "${item.mediaId}#$n", trackOf(item))
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffled)
        }
        _queue.value = QueueUi(_player.value.currentTrack, upcoming)
    }

    private fun trackOf(item: MediaItem): Track =
        (knownTracks[item.mediaId] ?: trackFromMediaItem(item))
            .copy(recommended = item.mediaMetadata.extras?.getBoolean(EXTRA_RECOMMENDED) ?: false)

    /**
     * Con lo shuffle classico l'ordine di ascolto non è quello della coda: prima di modificarla
     * si fissa l'ordine casuale attuale, così quello che vedi è quello che suona.
     */
    private fun fixShuffleOrder(c: MediaController) {
        if (!c.shuffleModeEnabled) return
        val count = c.mediaItemCount
        if (count < 2) {
            c.shuffleModeEnabled = false
            return
        }
        val tl = c.currentTimeline
        val order = ArrayList<Int>(count)
        var i = tl.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && order.size < count) {
            order += i
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        val cur = c.currentMediaItemIndex
        val pos = order.indexOf(cur)
        if (pos < 0 || order.size != count) {
            c.shuffleModeEnabled = false
            return
        }
        val items = (0 until count).map { c.getMediaItemAt(it) }
        val before = order.subList(0, pos).map { items[it] }
        val after = order.subList(pos + 1, order.size).map { items[it] }
        c.shuffleModeEnabled = false
        if (cur + 1 < count) c.removeMediaItems(cur + 1, count)
        if (cur > 0) c.removeMediaItems(0, cur)
        if (before.isNotEmpty()) c.addMediaItems(0, before)
        if (after.isNotEmpty()) c.addMediaItems(after)
    }

    private suspend fun queueItemFor(c: MediaController, track: Track): MediaItem {
        dao.insertTrackIfAbsent(track.toEntity())
        knownTracks[track.id] = track
        val source = c.currentMediaItem?.mediaMetadata?.extras?.getString(EXTRA_SOURCE) ?: tr("Coda")
        val noRec = c.currentMediaItem?.mediaMetadata?.extras?.getBoolean(EXTRA_NO_RECOMMENDATIONS) == true
        val item = track.toMediaItem(settings.value.audioQuality, shouldUseHighResCovers(), source, noRecommendations = noRec)
        // Segno "messo in coda da te": i prossimi "Aggiungi in coda" vanno dopo questi, non in fondo.
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply { putBoolean(EXTRA_USER_QUEUED, true) }
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    private fun isUserQueued(item: MediaItem) = item.mediaMetadata.extras?.getBoolean(EXTRA_USER_QUEUED) == true

    /** Subito dopo il brano in riproduzione, prima di tutto il resto. */
    fun playNext(track: Track) = enqueue(listOf(track), next = true)

    /**
     * Come su Spotify: dopo il brano in riproduzione e dopo gli altri brani che hai messo in coda,
     * ma prima del resto della playlist. Se non hai altro in coda, è il brano successivo.
     */
    fun addToQueue(track: Track) = enqueue(listOf(track), next = false)

    fun addAllToQueue(tracks: List<Track>) = enqueue(tracks, next = false)

    /** Un file personale si suona solo se è anche su questo telefono; gli altri brani sempre. */
    private fun isPlayableHere(track: Track): Boolean =
        !com.hybris.app.data.personal.PersonalFiles.isPersonal(track.id) || app.personalFiles.isAvailable(track.id)

    private fun enqueue(all: List<Track>, next: Boolean) {
        // Sul PC (Connect) decide il PC; qui restano fuori i file che il telefono non ha.
        val tracks = if (routed.value) all else all.filter(::isPlayableHere)
        if (tracks.isEmpty()) {
            if (all.isNotEmpty()) message(tr("Questo file è solo sull'altro dispositivo"))
            return
        }
        if (routed.value) {
            tracks.forEach { knownTracks[it.id] = it }
            app.connect.add(tracks.map(::wTrack), next)
            message(if (tracks.size == 1) tr("In coda sul PC: {0}", tracks.first().title) else tr("In coda sul PC: {0} brani", tracks.size))
            return
        }
        val c = controller ?: run {
            message(tr("Player non ancora pronto, riprova tra un attimo"))
            return
        }
        viewModelScope.launch {
            if (c.mediaItemCount == 0) {
                startQueue(c, tracks, 0, tr("Coda"), shuffle = false)
                return@launch
            }
            fixShuffleOrder(c)
            val items = tracks.map { queueItemFor(c, it) }
            val first = c.currentMediaItemIndex + 1
            var at = first
            if (!next) {
                while (at < c.mediaItemCount && isUserQueued(c.getMediaItemAt(at))) at++
            }
            c.addMediaItems(at, items)
            if (c.playbackState == Player.STATE_ENDED || c.playbackState == Player.STATE_IDLE) c.prepare()
            val what = if (tracks.size == 1) tracks.first().title else tr("{0} brani", tracks.size)
            val ahead = at - first
            message(
                when {
                    ahead == 0 -> tr("Dopo questo: {0}", what)
                    ahead == 1 -> tr("In coda: {0}, dopo 1 brano che avevi messo in coda", what)
                    else -> tr("In coda: {0}, dopo {1} brani che avevi messo in coda", what, ahead)
                }
            )
        }
    }

    /** Sposta un brano tra i prossimi: [from] e [to] sono posizioni nell'elenco dei prossimi. */
    fun moveInQueue(from: Int, to: Int) {
        val c = controller ?: return
        if (from == to) return
        fixShuffleOrder(c)
        val base = c.currentMediaItemIndex + 1
        val count = c.mediaItemCount
        val a = base + from
        val b = base + to
        if (a !in base until count || b !in base until count) return
        c.moveMediaItem(a, b)
    }

    fun removeFromQueue(entry: QueueEntry) {
        val c = controller ?: return
        if (entry.index !in 0 until c.mediaItemCount || entry.index == c.currentMediaItemIndex) return
        if (c.getMediaItemAt(entry.index).mediaId != entry.track.id) return // coda cambiata nel frattempo
        c.removeMediaItem(entry.index)
    }

    fun playFromQueue(entry: QueueEntry) {
        if (routed.value) return app.connect.jump(entry.index, entry.track.id)
        val c = controller ?: return
        if (entry.index !in 0 until c.mediaItemCount) return
        c.seekToDefaultPosition(entry.index)
        c.play()
    }

    // ------------------------------------------------------------ Artista dal brano

    private val songArtistCache = HashMap<String, List<ArtistItem>>()

    /** Artisti del brano con la loro pagina: prima da YouTube Music, poi cercando il nome. */
    /**
     * Pagina dell'artista [name] del brano: prima tra gli artisti collegati al brano su YouTube
     * Music (stesso nome, o nome che lo contiene come "Simon & Garfunkel"), poi cercandolo.
     */
    suspend fun artistNamed(track: Track, name: String): ArtistItem? =
        artistLinkedTo(track, name) ?: artistByName(name)

    /** Come [artistNamed], ma solo tra gli artisti collegati al brano: niente ricerca per nome. */
    suspend fun artistLinkedTo(track: Track, name: String): ArtistItem? {
        val wanted = com.hybris.app.ui.components.ArtistNames.normalize(name)
        if (wanted.isEmpty()) return null
        // Gli stessi artisti del pannello: per un videoclip, quelli del brano corrispondente.
        val linked = songLinks(track).artists.ifEmpty { artistsOf(track) }
        fun n(a: ArtistItem) = com.hybris.app.ui.components.ArtistNames.normalize(a.name)
        return linked.firstOrNull { n(it) == wanted }
            ?: linked.firstOrNull { n(it).isNotEmpty() && (n(it).contains(wanted) || wanted.contains(n(it))) }
    }

    /** Artista cercato per nome: quello con lo stesso nome, altrimenti il primo risultato. */
    suspend fun artistByName(name: String): ArtistItem? {
        val wanted = com.hybris.app.ui.components.ArtistNames.normalize(name)
        val found = runCatching { app.youTubeMusic.searchFiltered(name, SearchFilter.ARTISTS).filterIsInstance<ArtistItem>() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        return found.firstOrNull { com.hybris.app.ui.components.ArtistNames.normalize(it.name) == wanted } ?: found.firstOrNull()
    }

    suspend fun artistsOf(track: Track): List<ArtistItem> {
        songArtistCache[track.id]?.let { return it }
        val linked = runCatching { app.youTubeMusic.songArtists(track.id) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        val result = linked.ifEmpty {
            val name = track.mainArtist ?: com.hybris.app.data.stats.StatsRepository.primaryArtist(track.artist)
            if (name.isBlank()) emptyList() else runCatching {
                val found = app.youTubeMusic.searchFiltered(name, SearchFilter.ARTISTS).filterIsInstance<ArtistItem>()
                val wanted = name.lowercase().filter { it.isLetterOrDigit() }
                listOfNotNull(
                    found.firstOrNull { it.name.lowercase().filter(Char::isLetterOrDigit) == wanted }
                        ?: found.firstOrNull()
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }
        if (result.isNotEmpty()) songArtistCache[track.id] = result
        return result
    }

    private val songLinksCache = HashMap<String, com.hybris.app.data.ytmusic.SongLinks>()

    /**
     * Artisti e album del brano per il menu che si apre toccando gli artisti. Una sola richiesta
     * a YouTube Music; senza artisti collegati (video caricati da utenti) si cercano per nome.
     */
    suspend fun songLinks(track: Track): com.hybris.app.data.ytmusic.SongLinks {
        songLinksCache[track.id]?.let { return it }
        val links = runCatching { app.youTubeMusic.songLinks(track.id) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        // Videoclip senza album (No Kizzy, 1.24): album e artisti del brano che lo sostituisce, o
        // del brano con lo stesso titolo e artista trovato tra i Brani. Gli artisti del brano
        // valgono più di quelli del video: nel video di "STRESSATA" YouTube collega "Mia" a un
        // altro canale con lo stesso nome, nel brano a quello giusto.
        val song = if (links?.album != null) null else runCatching { songOf(track) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val video = links?.artists.orEmpty()
        val artists = com.hybris.app.data.ytmusic.SongLinks.preferSong(video, song?.artists.orEmpty())
            .ifEmpty { artistsOf(track) }
        val album = links?.album ?: song?.album
        // Feat scritti solo nel titolo ("(con X e Y)"): si aggiungono se esiste un artista con
        // esattamente quel nome. Mai il "primo risultato": meglio un feat in meno che quello sbagliato.
        var complete = true
        val norm = com.hybris.app.ui.components.ArtistNames::normalize
        val known = artists.map { norm(it.name) }.toSet()
        val extras = com.hybris.app.data.ytmusic.SongLinks.featuredNames(track.title)
            .filter { norm(it).isNotEmpty() && norm(it) !in known }
            .mapNotNull { name ->
                runCatching { app.youTubeMusic.searchFiltered(name, SearchFilter.ARTISTS).filterIsInstance<ArtistItem>() }
                    .onFailure { if (it is CancellationException) throw it; complete = false }
                    .getOrNull()?.firstOrNull { norm(it.name) == norm(name) }
            }
        val allArtists = (artists + extras).distinctBy { it.id }
        val result = com.hybris.app.data.ytmusic.SongLinks(allArtists, album)
        if (links != null && complete) songLinksCache[track.id] = result
        if (artists.isNotEmpty() && complete) songArtistCache[track.id] = allArtists
        return result
    }

    /** Il brano (non il video) che corrisponde a [track]: quello scelto per l'audio o trovato tra i Brani. */
    private suspend fun songOf(track: Track): com.hybris.app.data.ytmusic.SongLinks? {
        val songId = app.extractor.audioSource(track.id).takeIf { it != track.id }
            ?: com.hybris.app.data.extractor.SongMatch.pick(
                com.hybris.app.data.extractor.VideoInfo("MUSIC_VIDEO_TYPE_OMV", track.title, track.artist, track.durationSec),
                app.youTubeMusic.searchSongs("${track.title} ${track.artist}", 10),
                track.id
            )?.id
            ?: return null
        return app.youTubeMusic.songLinks(songId)
    }

    /** Il "+" sull'album nel menu artisti: lo salva come playlist della libreria. */
    fun saveAlbum(album: com.hybris.app.data.ytmusic.AlbumItem) {
        viewModelScope.launch {
            loadAlbum(album.id)
                .onSuccess { page ->
                    if (resolveAlbum(page) == null) saveToLibrary(page.title, page.tracks)
                    else message(tr("In arrivo"))
                }
                .onFailure { message(tr("Album non disponibile: {0}", friendlyError(it))) }
        }
    }

    // ------------------------------------------------------------ Download di più brani

    private val _bulkDownload = MutableStateFlow<BulkDownloadUi?>(null)
    val bulkDownload: StateFlow<BulkDownloadUi?> = _bulkDownload.asStateFlow()
    private var bulkJob: Job? = null

    /** Scarica i brani scelti due alla volta; quelli già offline o in corso si saltano. */
    fun downloadTracks(tracks: List<Track>) {
        val offline = trackStates.value
        val todo = tracks.distinctBy { it.id }.filter { t ->
            !com.hybris.app.data.personal.PersonalFiles.isPersonal(t.id) && !t.isOffline && offline[t.id]?.localFilePath.isNullOrBlank() && t.id !in _downloading.value
        }
        if (todo.isEmpty()) {
            message(tr("Sono già tutti offline"))
            return
        }
        if (bulkJob?.isActive == true) {
            message(tr("C'è già un download in corso: aspetta o annullalo"))
            return
        }
        _downloading.update { it + todo.map(Track::id) }
        bulkJob = viewModelScope.launch {
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val failed = java.util.concurrent.atomic.AtomicInteger(0)
            _bulkDownload.value = BulkDownloadUi(0, todo.size, 0)
            val gate = kotlinx.coroutines.sync.Semaphore(2)
            try {
                kotlinx.coroutines.coroutineScope {
                    todo.forEach { track ->
                        launch {
                            gate.acquire()
                            try {
                                app.offlineDownloadManager.downloadTrack(track, settings.value.audioQuality)
                                    .onFailure { e ->
                                        if (e is CancellationException) throw e
                                        failed.incrementAndGet()
                                        PlaybackDiagnostics.error("Download ${track.id} non riuscito", e)
                                    }
                            } finally {
                                gate.release()
                                _downloading.update { it - track.id }
                                _bulkDownload.value = BulkDownloadUi(done.incrementAndGet(), todo.size, failed.get())
                            }
                        }
                    }
                }
                val ok = todo.size - failed.get()
                message(if (failed.get() == 0) tr("Scaricati {0} brani", ok) else tr("Scaricati {0} brani, {1} non riusciti", ok, failed.get()))
            } catch (e: CancellationException) {
                message(tr("Download annullato"))
                throw e
            } finally {
                _downloading.update { it - todo.map(Track::id).toSet() }
                _bulkDownload.value = null
                refreshStorage()
            }
        }
    }

    fun cancelBulkDownload() {
        bulkJob?.cancel()
    }

    /**
     * Connect: passa al PC la coda del telefono dal brano e dal punto in cui è, poi mette in pausa
     * il telefono. false se non c'è niente da passare o il PC non è collegato.
     */
    private fun wTrack(t: Track) = com.hybris.app.data.connect.WTrack(
        id = t.id,
        title = com.hybris.app.data.connect.ConnectProtocol.clean(t.title, com.hybris.app.data.connect.ConnectProtocol.MAX_TEXT),
        artists = com.hybris.app.data.connect.ConnectProtocol.clean(t.artist, com.hybris.app.data.connect.ConnectProtocol.MAX_TEXT),
        dur = t.durationSec.coerceIn(0, 24L * 3600).toInt(),
        thumb = com.hybris.app.data.connect.ConnectProtocol.safeUrl(t.lowResThumbUrl)
    )

    fun handoffToPc(): Boolean {
        val c = controller ?: return false
        val connect = app.connect
        if (connect.link.value !is com.hybris.app.data.connect.ConnectLink.Online) return false
        val count = c.mediaItemCount
        if (count == 0 || c.currentMediaItemIndex == C.INDEX_UNSET) return false
        // Al massimo 5000 brani attorno a quello attuale (il limite del PC per un comando).
        val from = (c.currentMediaItemIndex - 2_000).coerceAtLeast(0)
        val to = minOf(count, from + com.hybris.app.data.connect.ConnectProtocol.MAX_PLAY)
        val tracks = (from until to).map { i -> wTrack(trackOf(c.getMediaItemAt(i))) }
        val start = c.currentMediaItemIndex - from
        if (!com.hybris.app.data.connect.ConnectProtocol.isVideoId(tracks.getOrNull(start)?.id.orEmpty())) return false
        val src = c.currentMediaItem?.mediaMetadata?.extras?.getString(EXTRA_SOURCE) ?: _player.value.sourceLabel
        connect.playOnPc(tracks, start, c.currentPosition.coerceAtLeast(0), src)
        c.pause()
        return true
    }

    fun togglePlayPause() {
        if (routed.value) {
            // PC senza niente da suonare: parte da quello che c'è sul telefono.
            if (app.connect.remote.value?.st?.id.isNullOrEmpty() && handoffToPc()) return
            return app.connect.toggle()
        }
        val c = controller ?: return
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
            c.play()
        }
    }

    fun skipNext() {
        if (routed.value) return app.connect.next()
        controller?.seekToNext()
    }

    fun skipPrevious() {
        if (routed.value) return app.connect.previous()
        controller?.seekToPrevious()
    }

    /** Il brano prima, sempre (senza riavvolgere quello in corso): per lo scorrimento sul player. */
    fun skipToPreviousTrack() {
        if (routed.value) return app.connect.previous()
        val c = controller ?: return
        if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem() else seekTo(0L)
    }

    fun seekTo(positionMs: Long) {
        if (routed.value) return app.connect.seek(positionMs.coerceAtLeast(0L))
        val c = controller ?: return
        val target = positionMs.coerceAtLeast(0L)
        // Coda ripresa e non ancora caricata: il salto semplice non è disponibile e verrebbe scartato in silenzio.
        if (c.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) c.seekTo(target)
        else if (c.mediaItemCount > 0) c.seekTo(c.currentMediaItemIndex, target)
    }

    private val _smartShuffleBusy = MutableStateFlow(false)
    val smartShuffleBusy: StateFlow<Boolean> = _smartShuffleBusy.asStateFlow()
    private var smartJob: Job? = null

    /**
     * Brani già sentiti della coda attuale fino a quello corrente compreso, nell'ordine in cui
     * sono passati, segnati come cronologia ([EXTRA_HISTORY]) per la prossima coda.
     */
    private fun carriedHistory(c: Player): List<MediaItem> {
        val count = c.mediaItemCount
        val cur = c.currentMediaItemIndex
        if (count == 0 || cur !in 0 until count) return emptyList()
        val heardBefore = previousInPlayOrder(c, cur).filter { c.getMediaItemAt(it).mediaId in heardInQueue }
        return (heardBefore + cur).takeLast(CARRY_KEEP).map { i ->
            c.getMediaItemAt(i).withExtras {
                remove(EXTRA_ORIGINAL_INDEX)
                remove(EXTRA_RECOMMENDED)
                putBoolean(EXTRA_HISTORY, true)
            }
        }
    }

    /** Toglie la cronologia portata dalla coda di prima (tranne il brano corrente). */
    private fun dropCarriedHistory(c: Player) {
        val cur = c.currentMediaItemIndex
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (i != cur && c.getMediaItemAt(i).mediaMetadata.extras?.getBoolean(EXTRA_HISTORY) == true) c.removeMediaItem(i)
        }
    }

    /** Indici che nell'ordine di riproduzione attuale (casuale o no) vengono prima di [cur], dal primo. */
    private fun previousInPlayOrder(c: Player, cur: Int): List<Int> {
        val tl = c.currentTimeline
        if (tl.isEmpty) return emptyList()
        val out = ArrayList<Int>()
        var i = tl.getPreviousWindowIndex(cur, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size < tl.windowCount) {
            out += i
            i = tl.getPreviousWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        }
        return out.asReversed()
    }

    private fun shuffleModeOf(c: Player): ShuffleMode = when {
        c.currentMediaItem?.mediaMetadata?.extras?.containsKey(EXTRA_ORIGINAL_INDEX) == true -> ShuffleMode.SMART
        c.shuffleModeEnabled -> ShuffleMode.ON
        else -> ShuffleMode.OFF
    }

    fun toggleShuffle() {
        remoteRouted()?.let { return app.connect.shuffle(!it.st.shuffle) }
        val c = controller ?: return
        if (smartJob?.isActive == true) return
        when (shuffleModeOf(c)) {
            ShuffleMode.OFF -> {
                dropCarriedHistory(c)
                c.shuffleModeEnabled = true
            }
            ShuffleMode.ON -> enableSmartShuffle(c)
            ShuffleMode.SMART -> disableSmartShuffle(c)
        }
    }

    /**
     * Pulsante "Casuale" di una lista che sta già suonando: accende o spegne lo shuffle normale
     * (senza passare per quello intelligente, come invece fa il tasto del player).
     */
    fun setNormalShuffle(on: Boolean) {
        remoteRouted()?.let { return app.connect.shuffle(on) }
        val c = controller ?: return
        if (smartJob?.isActive == true) return
        when (shuffleModeOf(c)) {
            ShuffleMode.OFF -> if (on) {
                dropCarriedHistory(c)
                c.shuffleModeEnabled = true
            }
            ShuffleMode.ON -> if (!on) c.shuffleModeEnabled = false
            ShuffleMode.SMART -> if (!on) disableSmartShuffle(c)
        }
    }

    /**
     * Pulsante dello shuffle intelligente nelle playlist: se sta già suonando questa lista in
     * shuffle intelligente lo spegne (come nel player), altrimenti la avvia così.
     */
    fun playSmartShuffle(all: List<Track>, sourceLabel: String, filtered: Boolean = false) {
        val tracks = all.filter(::isPlayableHere)
        if (tracks.isEmpty()) return
        val c = controller ?: run {
            message(tr("Player non ancora pronto, riprova tra un attimo"))
            return
        }
        if (smartJob?.isActive == true) return
        val playing = c.currentMediaItem?.mediaMetadata?.extras?.getString(EXTRA_SOURCE)
        if (shuffleModeOf(c) == ShuffleMode.SMART && playing == sourceLabel) {
            disableSmartShuffle(c)
            syncFromController()
            return
        }
        smartJob = viewModelScope.launch {
            startQueue(c, tracks, Random.nextInt(tracks.size), sourceLabel, shuffle = false, noRecommendations = filtered)
            enableSmartShuffle(c)
        }
    }

    /**
     * Shuffle intelligente: riordina la coda tenendo conto dei tuoi ascolti (brani finiti
     * spesso prima, saltati o appena sentiti dopo, artisti alternati) e aggiunge un brano
     * consigliato ogni tre, preso dalla radio di YouTube Music dei brani più amati della
     * coda. Il brano in riproduzione non si interrompe.
     */
    private fun enableSmartShuffle(c: MediaController) {
        smartJob = viewModelScope.launch {
            _smartShuffleBusy.value = true
            try {
                val count = c.mediaItemCount
                if (count == 0) return@launch
                val cur = c.currentMediaItemIndex.coerceIn(0, count - 1)
                val items = (0 until count).map { i ->
                    c.getMediaItemAt(i).withExtras {
                        putInt(EXTRA_ORIGINAL_INDEX, i)
                        putBoolean(EXTRA_RECOMMENDED, false)
                    }
                }
                val current = items[cur]
                // Cronologia: i brani già sentiti che nell'ordine di prima venivano prima di quello
                // corrente restano davanti, nello stesso ordine, così "Precedente" ci torna. Si
                // mescolano solo gli altri (anche quelli saltati senza mai arrivarci).
                val history = previousInPlayOrder(c, cur)
                    .filter { items[it].mediaId in heardInQueue && items[it].mediaId != current.mediaId }
                    .takeLast(HISTORY_KEEP)
                val historySet = history.toHashSet()
                val others = items.filterIndexed { i, _ -> i != cur && i !in historySet }
                val ids = items.map { it.mediaId }
                val now = System.currentTimeMillis()
                val affinity = runCatching { app.stats.affinity(ids) }.getOrDefault(emptyMap())
                val recent = runCatching { app.stats.playedSince(now - RECENT_EXCLUDE_MS) }.getOrDefault(emptySet())

                val ordered = SmartShuffle.order(
                    others, { SmartShuffle.Candidate(it.mediaId, artistKey(it)) }, affinity, now
                )
                // Coda filtrata per tag: niente consigli, si mescolano solo i brani scelti.
                val noRec = current.mediaMetadata.extras?.getBoolean(EXTRA_NO_RECOMMENDATIONS) == true
                val wanted = if (noRec) 0 else SmartShuffle.recommendationCount(others.size)
                val seeds = SmartShuffle.seeds(ids, affinity, current.mediaId)
                val recommended = if (wanted == 0) emptyList()
                else loadRecommendations(seeds, exclude = ids.toSet() + recent, wanted)

                // La coda può essere cambiata mentre si scaricavano i consigli.
                if (c.mediaItemCount != count || c.currentMediaItem?.mediaId != current.mediaId) {
                    message(tr("La coda è cambiata, riprova lo shuffle intelligente"))
                    return@launch
                }
                dao.insertTracksIfAbsent(recommended.map { it.toEntity() })
                recommended.forEach { knownTracks[it.id] = it }
                val quality = settings.value.audioQuality
                val highRes = shouldUseHighResCovers()
                val source = current.mediaMetadata.extras?.getString(EXTRA_SOURCE) ?: "Hybris"
                val recItems = recommended.map { it.toMediaItem(quality, highRes, source, recommended = true) }
                val queue = SmartShuffle.interleave(ordered, recItems)

                c.shuffleModeEnabled = false
                val nowIndex = c.currentMediaItemIndex
                if (nowIndex + 1 < c.mediaItemCount) c.removeMediaItems(nowIndex + 1, c.mediaItemCount)
                if (nowIndex > 0) c.removeMediaItems(0, nowIndex)
                c.replaceMediaItem(0, current)
                c.addMediaItems(1, queue)
                if (history.isNotEmpty()) c.addMediaItems(0, history.map { items[it] })
                PlaybackDiagnostics.log(
                    "Shuffle intelligente: ${ordered.size} brani riordinati, ${recItems.size} consigli da ${seeds.size} semi, " +
                        "${history.size} già sentiti tenuti prima"
                )
                message(
                    if (noRec) tr("Shuffle intelligente sui soli brani filtrati")
                    else if (recItems.isEmpty()) tr("Shuffle intelligente attivo (nessun consiglio disponibile ora)")
                    else tr("Shuffle intelligente: {0} brani consigliati aggiunti", recItems.size)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaybackDiagnostics.error("Shuffle intelligente non riuscito", e)
                message(tr("Shuffle intelligente non riuscito: {0}", friendlyError(e)))
            } finally {
                _smartShuffleBusy.value = false
                syncFromController()
            }
        }
    }

    /** Toglie i consigli e rimette la coda nell'ordine originale, senza fermare la musica. */
    private fun disableSmartShuffle(c: MediaController) {
        val count = c.mediaItemCount
        if (count == 0) return
        val cur = c.currentMediaItemIndex.coerceIn(0, count - 1)
        val items = (0 until count).map { c.getMediaItemAt(it) }
        val current = items[cur]
        val pivot = if (!current.isRecommended()) current.originalIndex()
        else items.drop(cur + 1).firstOrNull { !it.isRecommended() }?.originalIndex() ?: Int.MAX_VALUE
        val own = items.filterIndexed { i, it -> i != cur && !it.isRecommended() }
            .sortedBy { it.originalIndex() }
        val (before, after) = own.partition { it.originalIndex() < pivot }
        val strip: Bundle.() -> Unit = { remove(EXTRA_ORIGINAL_INDEX) }
        if (cur + 1 < count) c.removeMediaItems(cur + 1, count)
        if (cur > 0) c.removeMediaItems(0, cur)
        c.replaceMediaItem(0, current.withExtras(strip))
        if (before.isNotEmpty()) c.addMediaItems(0, before.map { it.withExtras(strip) })
        if (after.isNotEmpty()) c.addMediaItems(after.map { it.withExtras(strip) })
        message(tr("Shuffle disattivato, consigli rimossi"))
    }

    private fun MediaItem.isRecommended(): Boolean =
        mediaMetadata.extras?.getBoolean(EXTRA_RECOMMENDED) == true

    private fun MediaItem.originalIndex(): Int =
        mediaMetadata.extras?.takeIf { it.containsKey(EXTRA_ORIGINAL_INDEX) }
            ?.getInt(EXTRA_ORIGINAL_INDEX)?.takeIf { it >= 0 } ?: Int.MAX_VALUE

    /** Radio di YouTube Music per ogni seme, alternate, senza doppioni né brani già in coda. */
    private suspend fun loadRecommendations(seeds: List<String>, exclude: Set<String>, wanted: Int): List<Track> {
        val radios = coroutineScope {
            seeds.map { seed ->
                async { runCatching { app.youTubeMusic.radio(seed) }.getOrDefault(emptyList()) }
            }.awaitAll()
        }
        val out = LinkedHashMap<String, Track>()
        val titles = HashSet<String>()
        var i = 0
        while (out.size < wanted && radios.any { i < it.size }) {
            for (radio in radios) {
                val t = radio.getOrNull(i) ?: continue
                val titleKey = t.title.lowercase().trim() + "|" + artistKey(t).lowercase()
                if (t.id in exclude || t.id in out || !titles.add(titleKey)) continue
                out[t.id] = t.copy(recommended = true)
                if (out.size >= wanted) break
            }
            i++
        }
        return out.values.toList()
    }

    private fun artistKey(item: MediaItem): String =
        item.mediaMetadata.extras?.getString(EXTRA_MAIN_ARTIST)?.takeIf { it.isNotBlank() }
            ?: StatsRepository.primaryArtist(item.mediaMetadata.artist?.toString().orEmpty())

    private fun artistKey(t: Track): String =
        t.mainArtist?.takeIf { it.isNotBlank() } ?: StatsRepository.primaryArtist(t.artist)

    private fun MediaItem.withExtras(edit: Bundle.() -> Unit): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply(edit)
        return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    fun cycleRepeatMode() {
        remoteRouted()?.let {
            return app.connect.repeat(when (it.st.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" })
        }
        val c = controller ?: return
        if (c.repeatMode == Player.REPEAT_MODE_OFF) dropCarriedHistory(c)
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun Track.toMediaItem(
        quality: AudioQuality,
        highResCover: Boolean,
        sourceLabel: String,
        recommended: Boolean = false,
        noRecommendations: Boolean = false
    ): MediaItem {
        val localFile = localFilePath?.let(::File)?.takeIf { it.exists() && it.length() > 0 }
        val uri = app.personalFiles.uriFor(id)
            ?: localFile?.let { Uri.fromFile(it) }
            ?: AudioCacheProvider.buildUri(id, quality)
        val extras = Bundle().apply {
            putString(EXTRA_SOURCE, sourceLabel)
            putLong(EXTRA_DURATION, durationSec)
            putString(EXTRA_MAIN_ARTIST, mainArtist.orEmpty())
            putBoolean(EXTRA_RECOMMENDED, recommended)
            if (recommended) putInt(EXTRA_ORIGINAL_INDEX, -1)
            if (noRecommendations) putBoolean(EXTRA_NO_RECOMMENDATIONS, true)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(Uri.parse(if (highResCover) highResThumbUrl else lowResThumbUrl))
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(metadata)
            .build()
    }

    // ------------------------------------------------------------ Libreria

    fun toggleFavorite(track: Track) {
        viewModelScope.launch {
            dao.insertTrackIfAbsent(track.toEntity())
            val nowFavorite = !(dao.getTrack(track.id)?.isFavorite ?: false)
            dao.setFavorite(track.id, nowFavorite)
            message(if (nowFavorite) tr("Aggiunto ai preferiti") else tr("Rimosso dai preferiti"))
        }
    }

    fun downloadTrack(track: Track) {
        if (com.hybris.app.data.personal.PersonalFiles.isPersonal(track.id)) return message(tr("È già un file sul telefono"))
        if (track.isOffline || track.id in _downloading.value) return
        _downloading.update { it + track.id }
        viewModelScope.launch {
            app.offlineDownloadManager.downloadTrack(track, settings.value.audioQuality)
                .onSuccess { message(tr("Disponibile offline: {0}", track.title)) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    message(tr("Download non riuscito: {0}", friendlyError(e)))
                }
            _downloading.update { it - track.id }
            refreshStorage()
        }
    }

    /** Un solo pulsante: scarica se non è offline, altrimenti elimina il download. */
    fun toggleDownload(track: Track) {
        val stored = trackStates.value[track.id]
        val offline = track.isOffline || !stored?.localFilePath.isNullOrBlank()
        if (track.id in _downloading.value) return
        if (offline) deleteDownload(track.copy(localFilePath = track.localFilePath ?: stored?.localFilePath)) else downloadTrack(track)
    }

    fun deleteDownload(track: Track) {
        viewModelScope.launch {
            app.offlineDownloadManager.deleteDownload(track)
                .onSuccess { message(tr("Download eliminato")) }
                .onFailure { message(tr("Impossibile eliminare: {0}", it.message)) }
            refreshStorage()
        }
    }

    // ------------------------------------------------------------ Tag

    /** Aggiunge uno o più tag ("#corsa #chill" o "corsa, chill"). */
    fun addTags(track: Track, raw: String) {
        val tags = Tags.parseMany(raw)
        if (tags.isEmpty()) {
            message(tr("Tag non valido: usa lettere, numeri, - o _"))
            return
        }
        viewModelScope.launch {
            dao.insertTrackIfAbsent(track.toEntity())
            tagDao.insert(tags.map { TrackTagEntity(track.id, it) })
        }
    }

    fun removeTag(track: Track, tag: String) {
        viewModelScope.launch { tagDao.delete(track.id, tag) }
    }

    // ------------------------------------------------------------ Testo

    private val lyricsVisible = MutableStateFlow(false)
    private val lyricsRetry = MutableStateFlow(0)
    /** Spostamento del testo in riproduzione: cambia subito con i pulsanti, poi si salva. */
    private val lyricsOffset = MutableStateFlow(0L)
    private var lyricsTrackId: String? = null

    /** Durata vera dell'audio di [trackId] dal player; 0 se il brano non è ancora pronto. */
    private fun realDurationMs(trackId: String): Long {
        val c = controller ?: return 0L
        if (c.currentMediaItem?.mediaId != trackId) return 0L
        return c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
    }

    /** Il testo si cerca solo con il pannello aperto, e di nuovo a ogni cambio di brano. */
    private val lyricsBase: Flow<LyricsUi> = combine(
        _player.map { it.currentTrack }.distinctUntilChanged { a, b -> a?.id == b?.id },
        lyricsVisible,
        lyricsRetry
    ) { track, visible, _ -> if (visible) track else null }
        .flatMapLatest { track ->
            if (track == null) flowOf<LyricsUi>(LyricsUi.Hidden)
            else flow<LyricsUi> {
                emit(LyricsUi.Loading)
                // La versione del testo si sceglie sulla durata vera dell'audio: al cambio brano il
                // player non la conosce ancora, e quella dei metadati può essere di un'altra versione.
                var playerMs = realDurationMs(track.id)
                var waited = 0L
                while (playerMs <= 0 && waited < DURATION_WAIT_MS) {
                    delay(200)
                    waited += 200
                    playerMs = realDurationMs(track.id)
                }
                val known = playerMs > 0
                val durationSec = if (known) (playerMs + 500) / 1000 else track.durationSec
                emit(
                    try {
                        val result = app.lyrics.load(track, durationSec, known)
                        lyricsTrackId = track.id
                        lyricsOffset.value = (result as? LyricsResult.Synced)?.offsetMs ?: 0L
                        LyricsUi.Ready(result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        PlaybackDiagnostics.error("Testo non caricato per ${track.id}", e)
                        LyricsUi.Failed(friendlyError(e))
                    }
                )
            }
        }

    val lyrics: StateFlow<LyricsUi> = combine(lyricsBase, lyricsOffset) { ui, offset ->
        val r = (ui as? LyricsUi.Ready)?.result
        if (r is LyricsResult.Synced && r.offsetMs != offset) LyricsUi.Ready(r.copy(offsetMs = offset)) else ui
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LyricsUi.Hidden)

    /** Sposta il testo del brano in riproduzione di [deltaMs]; 0 lo rimette com'era. Vale per sempre su quel brano. */
    fun shiftLyrics(deltaMs: Long) {
        val id = lyricsTrackId ?: return
        if (_player.value.currentTrack?.id != id) return
        val next = if (deltaMs == 0L) 0L else (lyricsOffset.value + deltaMs).coerceIn(-MAX_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        lyricsOffset.value = next
        viewModelScope.launch { app.lyrics.setOffset(id, next) }
    }

    fun setLyricsVisible(visible: Boolean) {
        lyricsVisible.value = visible
    }

    fun retryLyrics() {
        lyricsRetry.update { it + 1 }
    }

    fun playlistTracks(playlistId: Long): Flow<List<Track>> =
        dao.observePlaylistTracks(playlistId).map { list -> list.map(TrackEntity::toDomain) }
            .onStart {
                // Aperta una playlist importata da YouTube: si controlla se online è cambiata.
                viewModelScope.launch {
                    if (runCatching { app.ytPlaylistSync.syncOne(playlistId) }.getOrDefault(false)) message(tr("Playlist aggiornata da YouTube"))
                }
            }

    fun createPlaylist(name: String, firstTrack: Track? = null) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            dao.createPlaylistWithTracks(
                PlaylistEntity(name = clean, source = "local"),
                listOfNotNull(firstTrack?.toEntity())
            )
            message(tr("Playlist \"{0}\" creata", clean))
        }
    }

    fun addToPlaylist(playlistId: Long, playlistName: String, track: Track) {
        viewModelScope.launch {
            dao.addTrackToPlaylist(playlistId, track.toEntity())
            message(tr("Aggiunto a \"{0}\"", playlistName))
        }
    }

    fun removeFromPlaylist(playlistId: Long, track: Track) = removeTracksFromPlaylist(playlistId, listOf(track))

    // ------------------------------------------------------------ Playlist: modifica e azioni su più brani

    /** Ultima rimozione da una playlist, finché si può annullare. */
    data class RemovedTracks(
        val playlistId: Long,
        val refs: List<com.hybris.app.data.local.PlaylistTrackCrossRef>,
        val label: String
    )

    private val _lastRemoved = MutableStateFlow<RemovedTracks?>(null)
    val lastRemoved: StateFlow<RemovedTracks?> = _lastRemoved.asStateFlow()

    fun removeTracksFromPlaylist(playlistId: Long, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val refs = dao.removeManyFromPlaylist(playlistId, tracks.map { it.id })
            if (refs.isEmpty()) return@launch
            // Rimozioni una dopo l'altra (tasto meno): l'annulla le rimette tutte.
            val prev = _lastRemoved.value?.takeIf { it.playlistId == playlistId }
            val all = (prev?.refs.orEmpty() + refs).distinctBy { it.trackId }
            _lastRemoved.value = RemovedTracks(
                playlistId, all,
                if (all.size == 1) tr("Rimosso \"{0}\"", tracks.first().title) else tr("Rimossi {0} brani", all.size)
            )
        }
    }

    fun undoRemove() {
        val r = _lastRemoved.value ?: return
        _lastRemoved.value = null
        viewModelScope.launch {
            dao.restoreCrossRefs(r.playlistId, r.refs)
            message(if (r.refs.size == 1) tr("Brano rimesso") else tr("{0} brani rimessi", r.refs.size))
        }
    }

    fun forgetUndo() {
        _lastRemoved.value = null
    }

    fun addTracksToPlaylist(playlistId: Long, playlistName: String, tracks: List<Track>, quiet: Boolean = false) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val added = dao.addTracksToPlaylist(playlistId, tracks.map { it.toEntity() })
            if (quiet) return@launch
            message(
                when {
                    added == 0 -> tr("Già presenti in \"{0}\"", playlistName)
                    added == 1 -> tr("1 brano aggiunto a \"{0}\"", playlistName)
                    else -> tr("{0} brani aggiunti a \"{1}\"", added, playlistName)
                }
            )
        }
    }

    fun moveTracks(fromId: Long, toId: Long, toName: String, tracks: List<Track>) {
        if (tracks.isEmpty() || fromId == toId) return
        viewModelScope.launch {
            dao.moveTracks(fromId, toId, tracks.map { it.toEntity() })
            _lastRemoved.value = null
            message(if (tracks.size == 1) tr("Spostato in \"{0}\"", toName) else tr("{0} brani spostati in \"{1}\"", tracks.size, toName))
        }
    }

    /** Nuova playlist con questi brani; con [moveFrom] li toglie dalla playlist di partenza. */
    fun createPlaylistWith(name: String, tracks: List<Track>, moveFrom: Long? = null) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val id = dao.createPlaylistWithTracks(PlaylistEntity(name = clean, source = "local"), tracks.map { it.toEntity() })
            if (moveFrom != null) dao.removeManyFromPlaylist(moveFrom, tracks.map { it.id })
            if (id > 0) message(tr("Playlist \"{0}\" creata con {1}", clean, countText(tracks.size)))
        }
    }

    fun setFavorites(tracks: List<Track>, favorite: Boolean) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            dao.insertTracksIfAbsent(tracks.map { it.toEntity() })
            tracks.forEach { dao.setFavorite(it.id, favorite) }
            message(if (favorite) tr("{0} nei preferiti", countText(tracks.size)) else tr("{0} tolti dai preferiti", countText(tracks.size)))
        }
    }

    fun addTagsToMany(tracks: List<Track>, raw: String) {
        val tags = Tags.parseMany(raw)
        if (tags.isEmpty()) {
            message(tr("Tag non valido: usa lettere, numeri, - o _"))
            return
        }
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            dao.insertTracksIfAbsent(tracks.map { it.toEntity() })
            tagDao.insert(tracks.flatMap { t -> tags.map { TrackTagEntity(t.id, it) } })
            message(tr("Tag aggiunti a {0}", countText(tracks.size)))
        }
    }

    fun playNextAll(tracks: List<Track>) = enqueue(tracks, next = true)

    private fun countText(n: Int) = if (n == 1) tr("1 brano") else tr("{0} brani", n)

    /** Album e anno dei brani di una playlist (tabella track_meta). */
    fun playlistMeta(playlistId: Long) = app.trackMeta.observeForPlaylist(playlistId)

    /** Avanzamento della lettura di album e date: (fatti, totale), null se ferma. */
    private val _metaProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val metaProgress: StateFlow<Pair<Int, Int>?> = _metaProgress.asStateFlow()
    private var metaJob: Job? = null

    /**
     * Legge i dati mancanti: [all] = tutti i brani (ordinamento per album o data), altrimenti
     * solo quelli senza durata, al massimo [DURATION_FIX_MAX] (correzione delle durate a 0:00).
     */
    fun fetchTrackMeta(tracks: List<Track>, all: Boolean) {
        // I file personali hanno già titolo, artista e durata dai loro tag: niente YouTube.
        val online = tracks.filterNot { com.hybris.app.data.personal.PersonalFiles.isPersonal(it.id) }
        val todo = if (all) online else online.filter { it.durationSec <= 0 }.take(DURATION_FIX_MAX)
        if (todo.isEmpty() || metaJob?.isActive == true) return
        metaJob = viewModelScope.launch {
            try {
                val failed = app.trackMeta.fetchMissing(todo) { done, total ->
                    // Solo per la lettura completa: le durate si correggono in silenzio.
                    if (all && total > 0) _metaProgress.value = done to total
                }
                if (all && failed > 0) message(tr("Album e date: {0} brani non letti, riprova con la rete", failed))
            } finally {
                _metaProgress.value = null
            }
        }
    }

    /** Ricerca "Brani" per aggiungere alla playlist dalla sua schermata. */
    /**
     * Brani consigliati per una playlist (come "Brani consigliati" di Spotify): la radio di
     * YouTube Music di qualche brano a caso della playlist, senza quelli che ci sono già.
     */
    suspend fun playlistSuggestions(tracks: List<Track>, round: Int = 0): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val present = tracks.map { it.id }.toHashSet()
        val seeds = tracks.shuffled(kotlin.random.Random(tracks.size * 31 + round)).take(3)
        val lists = kotlinx.coroutines.coroutineScope {
            seeds.map { s -> async { runCatching { app.youTubeMusic.radio(s.id) }.getOrDefault(emptyList()) } }.awaitAll()
        }
        // Un po' da ciascuna radio, alternando, così non sono tutti dello stesso artista.
        val out = LinkedHashMap<String, Track>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (l in lists) {
            val t = l.getOrNull(i) ?: continue
            if (t.id !in present && t.id !in out) out[t.id] = t
        }
        return out.values.take(20)
    }

    suspend fun searchSongs(query: String): List<Track> =
        app.youTubeMusic.searchFiltered(query, SearchFilter.SONGS).filterIsInstance<Track>()

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch {
            val uid = playlists.value.firstOrNull { it.playlist.id == playlistId }?.playlist?.uid
            dao.deletePlaylist(playlistId)
            if (!uid.isNullOrBlank()) withContext(Dispatchers.IO) { app.playlistCovers.clear(uid) }
            withContext(Dispatchers.IO) { skippedFile(playlistId).delete() }
            message(tr("Playlist eliminata"))
        }
    }

    fun renamePlaylist(playlistId: Long, name: String) {
        val clean = name.trim().take(MAX_PLAYLIST_NAME)
        if (clean.isEmpty()) return
        viewModelScope.launch {
            dao.renamePlaylist(playlistId, clean)
            message(tr("Playlist rinominata"))
        }
    }

    /** Copertina della playlist da un'immagine scelta dal telefono. */
    fun setPlaylistCover(uid: String, image: android.net.Uri) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    app.playlistCovers.set(uid, { app.contentResolver.openInputStream(image) })
                }
            }.onSuccess { message(tr("Copertina cambiata")) }
                .onFailure {
                    android.util.Log.w("Hybris", tr("Copertina della playlist non salvata"), it)
                    message(tr("Immagine non usabile come copertina"))
                }
        }
    }

    fun clearPlaylistCover(uid: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.playlistCovers.clear(uid) }
            message(tr("Copertina automatica"))
        }
    }

    /** Ordine scelto a mano dei brani di una playlist (dal primo all'ultimo). */
    fun reorderPlaylistTracks(playlistId: Long, ids: List<String>) {
        viewModelScope.launch { dao.reorderPlaylistTracks(playlistId, ids) }
    }

    /** Ordine scelto a mano nella libreria (dalla prima all'ultima). */
    fun reorderPlaylists(ids: List<Long>) {
        viewModelScope.launch { dao.reorderPlaylists(ids) }
    }

    // ------------------------------------------------------------ Backup

    private val _backupBusy = MutableStateFlow(false)
    val backupBusy: StateFlow<Boolean> = _backupBusy.asStateFlow()

    fun exportBackup(uri: android.net.Uri) {
        if (_backupBusy.value) return
        viewModelScope.launch {
            _backupBusy.value = true
            try {
                val n = app.backup.exportTo(uri)
                message(tr("Backup salvato: {0} playlist, cuori, tag e ascolti", n))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaybackDiagnostics.error("Backup non salvato", e)
                message(tr("Backup non salvato: {0}", e.message ?: friendlyError(e)))
            } finally {
                _backupBusy.value = false
            }
        }
    }

    fun importBackup(uri: android.net.Uri) {
        if (_backupBusy.value) return
        viewModelScope.launch {
            _backupBusy.value = true
            try {
                val plan = app.backup.importFrom(uri)
                message(tr("Backup importato: {0}", plan.describe()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaybackDiagnostics.error("Backup non importato", e)
                message(tr("Backup non importato: {0}", e.message ?: friendlyError(e)))
            } finally {
                _backupBusy.value = false
            }
        }
    }

    // ------------------------------------------------------------ Ricerca

    fun onQueryChange(query: String) {
        _search.update { it.copy(query = query, error = null) }
        requestSuggestions(query)
    }

    /** Suggerimenti dopo una breve pausa nella scrittura; le statistiche rispondono subito. */
    private fun requestSuggestions(query: String) {
        suggestJob?.cancel()
        val q = query.trim()
        if (q.isEmpty()) {
            _suggest.value = SuggestUiState()
            return
        }
        suggestJob = viewModelScope.launch {
            val (pool, topArtists) = localSuggestionPool()
            val local = com.hybris.app.data.search.SearchSuggest.local(q, pool)
            _suggest.update { old ->
                // Le voci di YouTube Music del testo precedente restano finché arrivano le nuove.
                old.copy(query = q, local = local)
            }
            delay(SUGGEST_DEBOUNCE_MS)
            val remote = runCatching { app.youTubeMusic.suggestions(q) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: return@launch
            val localKeys = local.map { com.hybris.app.data.extractor.SongMatch.normalize(it.title) }.toSet()
            val items = remote.items.filterNot {
                val title = when (it) {
                    is Track -> it.title
                    is ArtistItem -> it.name
                    is AlbumItem -> it.title
                    is PlaylistItem -> it.title
                    else -> ""
                }
                com.hybris.app.data.extractor.SongMatch.normalize(title) in localKeys
            }.take(4)
            _suggest.value = SuggestUiState(
                query = q,
                local = local,
                items = items,
                texts = com.hybris.app.data.search.SearchSuggest.personalize(remote.texts, topArtists).take(6)
            )
        }
    }

    private suspend fun localSuggestionPool(): Pair<List<com.hybris.app.data.search.LocalSuggestion>, List<String>> {
        val now = System.currentTimeMillis()
        localPool?.takeIf { now - it.first < LOCAL_POOL_TTL_MS }?.let { return it.second }
        val pool = withContext(Dispatchers.IO) {
            runCatching {
                val (artists, tracks) = app.stats.searchCandidates()
                val list = artists.map {
                    com.hybris.app.data.search.LocalSuggestion(
                        com.hybris.app.data.search.RecentKind.ARTIST, it.name, it.name, if (it.plays == 1) tr("Artista • ascoltato 1 volta") else tr("Artista • ascoltato {0} volte", it.plays), it.thumbUrl.ifBlank { null }, "", it.plays
                    )
                } + tracks.map {
                    com.hybris.app.data.search.LocalSuggestion(
                        com.hybris.app.data.search.RecentKind.SONG, it.trackId, it.title, tr("Brano • {0}", it.artist), it.thumbUrl.ifBlank { null }, it.artist, it.plays
                    )
                }
                list to artists.map { it.name }
            }.getOrElse { emptyList<com.hybris.app.data.search.LocalSuggestion>() to emptyList() }
        }
        localPool = now to pool
        return pool
    }

    fun loadRecentSearches() {
        if (_recentSearches.value.isNotEmpty()) return
        viewModelScope.launch { _recentSearches.value = withContext(Dispatchers.IO) { recentStore.load() } }
    }

    /** Voce aperta dalla ricerca (o testo cercato): va in cima alle ricerche recenti. */
    fun rememberSearch(entry: com.hybris.app.data.search.RecentSearch) {
        val list = com.hybris.app.data.search.SearchSuggest.addRecent(_recentSearches.value, entry.copy(at = System.currentTimeMillis()))
        _recentSearches.value = list
        viewModelScope.launch(Dispatchers.IO) { recentStore.save(list) }
    }

    fun forgetSearch(entry: com.hybris.app.data.search.RecentSearch) {
        val list = _recentSearches.value.filterNot { it.kind == entry.kind && it.id == entry.id }
        _recentSearches.value = list
        viewModelScope.launch(Dispatchers.IO) { recentStore.save(list) }
    }

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) { recentStore.save(emptyList()) }
    }

    /** Cerca subito un testo scelto (suggerimento o ricerca recente). */
    fun searchFor(text: String) {
        _search.update { it.copy(query = text) }
        suggestJob?.cancel()
        search()
    }

    fun setSearchMode(mode: SearchMode) {
        if (mode == _search.value.mode) return
        _search.update { it.copy(mode = mode) }
        if (_search.value.query.isNotBlank() && _search.value.hasSearched) search()
    }

    /** Podcast: programmi seguiti, puntate salvate e punto di ripresa. */
    val podcastLibrary = com.hybris.app.data.podcast.PodcastLibrary.get(app)

    suspend fun loadPodcast(show: com.hybris.app.data.ytmusic.PodcastItem): Result<com.hybris.app.data.ytmusic.PlaylistPage> =
        runCatching { app.youTubeMusic.podcastEpisodes(show) }.onFailure {
            if (it is CancellationException) throw it
            PlaybackDiagnostics.error("Podcast non caricato", it)
        }

    fun setSearchFilter(filter: SearchFilter) {
        if (filter == _search.value.filter) return
        _search.update { it.copy(filter = filter) }
        if (_search.value.query.isNotBlank() && _search.value.hasSearched) search()
    }

    /**
     * Ricerca come Spotify, su YouTube Music: "Tutto" restituisce risultato principale,
     * brani, artisti, album e playlist; i filtri restringono a un solo tipo.
     * Se YouTube Music non risponde, per Tutto/Brani si ripiega sulla ricerca video.
     */
    fun search() {
        val query = _search.value.query.trim()
        if (query.isEmpty()) return
        val filter = _search.value.filter
        val mode = _search.value.mode
        searchJob?.cancel()
        _search.update { it.copy(isLoading = true, error = null) }
        searchJob = viewModelScope.launch {
            val result = runCatching {
                if (mode == SearchMode.PODCAST) {
                    val found = app.youTubeMusic.searchPodcasts(query)
                    SearchUiState(query = query, mode = mode, filter = filter, shows = found.shows, episodes = found.episodes)
                } else if (filter == SearchFilter.ALL) {
                    // In parallelo la lista completa dei brani: serve solo se tra i 3 di "Tutto" manca il titolo esatto.
                    val (rawAll: SearchAll, songs: List<Track>) = kotlinx.coroutines.coroutineScope {
                        val songsAsync = async {
                            runCatching { app.youTubeMusic.searchFiltered(query, SearchFilter.SONGS).filterIsInstance<Track>() }
                                .onFailure {
                                    if (it is CancellationException) throw it
                                    PlaybackDiagnostics.error("Ricerca brani (per Tutto) fallita", it)
                                }
                                .getOrDefault(emptyList())
                        }
                        app.youTubeMusic.searchAll(query) to songsAsync.await()
                    }
                    // In "Tutto" YouTube Music mostra le riproduzioni al posto della durata:
                    // la si prende dalla lista dei brani, dove c'è sempre.
                    val filled = SearchDurations.fill(rawAll, songs)
                    val topTrack = (filled.top as? com.hybris.app.data.ytmusic.TopResult.Song)?.track
                    val swapped = topTrack?.let { com.hybris.app.data.extractor.SongMatch.topSong(it, songs) }
                    val all = if (swapped != null) filled.copy(top = com.hybris.app.data.ytmusic.TopResult.Song(swapped)) else filled
                    val topSongId = (all.top as? com.hybris.app.data.ytmusic.TopResult.Song)?.track?.id
                    SearchUiState(
                        query = query, filter = filter,
                        results = SearchRanking.withExactFrom(
                            query, all.songs, songs, setOfNotNull(topSongId),
                            topArtist = (all.top as? com.hybris.app.data.ytmusic.TopResult.Artist)?.item?.name
                        ),
                        top = all.top,
                        artists = all.artists, albums = all.albums, playlists = all.playlists
                    )
                } else {
                    val items = app.youTubeMusic.searchFiltered(query, filter)
                    SearchUiState(
                        query = query, filter = filter,
                        results = SearchRanking.rank(query, items.filterIsInstance<Track>()),
                        artists = items.filterIsInstance<ArtistItem>(),
                        albums = items.filterIsInstance<AlbumItem>(),
                        playlists = items.filterIsInstance<PlaylistItem>()
                    )
                }
            }.recoverCatching { e ->
                if (e is CancellationException) throw e
                PlaybackDiagnostics.error("Ricerca YouTube Music fallita", e)
                if (mode == SearchMode.PODCAST || (filter != SearchFilter.ALL && filter != SearchFilter.SONGS)) throw e
                SearchUiState(
                    query = query, filter = filter,
                    results = SearchRanking.rank(query, app.extractor.searchTracks(query).getOrThrow()),
                    isFallback = true
                )
            }
            result.onSuccess { found ->
                // La query nel campo può essere cambiata nel frattempo: la si conserva.
                _search.update { found.copy(query = it.query, searchedQuery = query, isLoading = false, hasSearched = true) }
                // Il testo cercato va tra le recenti con l'immagine del risultato principale.
                val top = found.top
                val (thumb, what) = when (top) {
                    is TopResult.Artist -> top.item.thumbUrl to tr("Artista")
                    is TopResult.Album -> top.item.thumbUrl to tr("Album")
                    is TopResult.Playlist -> top.item.thumbUrl to tr("Playlist")
                    is TopResult.Song -> top.track.lowResThumbUrl to tr("Brano • {0}", top.track.artist)
                    null -> (found.results.firstOrNull()?.lowResThumbUrl ?: found.shows.firstOrNull()?.thumbUrl ?: found.episodes.firstOrNull()?.lowResThumbUrl) to tr("Ricerca")
                }
                if (!found.isEmpty) {
                    rememberSearch(
                        com.hybris.app.data.search.RecentSearch(
                            com.hybris.app.data.search.RecentKind.QUERY, query, query, what, thumb?.ifBlank { null }
                        )
                    )
                }
            }.onFailure { e ->
                if (e is CancellationException) return@onFailure
                _search.update {
                    it.copy(isLoading = false, error = friendlyError(e), hasSearched = true)
                }
            }
        }
    }

    // ------------------------------------------------------------ Artisti seguiti e uscite

    /** ID degli artisti seguiti. */
    val followedIds: StateFlow<Set<String>> = app.releases.followed
        .map { list -> list.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /**
     * Uscite degli artisti seguiti, tutte: la Home ne ricava "In arrivo" e "Nuove uscite", che
     * cambiano anche col passare della mezzanotte.
     */
    val newReleases: StateFlow<List<Release>> = app.releases.releases
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Uscite salvate per artista: la pagina artista si aggiorna quando finisce un controllo. */
    val releaseCounts: StateFlow<Map<String, Int>> = app.releases.releases
        .map { all -> all.groupingBy { it.artistId }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun toggleFollow(page: ArtistPage) {
        if (page.id in followedIds.value) {
            app.releases.unfollow(page.id)
            message(tr("Non segui più {0}", page.name))
        } else {
            app.releases.follow(page)
            val hidden = com.hybris.app.ui.theme.Appearance.hiddenHomeSections
            message(if (HomeSection.RELEASES.id in hidden) tr("Ora segui {0}", page.name)
                else tr("Segui {0}: le sue nuove uscite compariranno in Home", page.name))
        }
    }

    /** Controllo delle uscite (al massimo ogni 6 ore per artista), in background. */
    suspend fun refreshReleases(latest: Boolean) {
        runCatching { app.releases.refreshStale() }.onFailure { if (it is CancellationException) throw it }
        if (latest) runCatching { app.releases.fillHomeDates() }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Le uscite della pagina artista: album e singoli della pagina e, per gli artisti seguiti, i
     * featuring. La pagina ne ricava "In arrivo" e "Ultime uscite" (i singoli già dentro un album
     * recente si nascondono). [show] riceve prima quello che si sa subito e poi, se c'era qualcosa da
     * controllare, l'elenco completo: una risposta lenta di Apple non trattiene il resto.
     */
    suspend fun artistReleases(page: ArtistPage, show: (List<Release>) -> Unit): Unit = withContext(Dispatchers.IO) {
        val R = com.hybris.app.data.releases.Releases
        val now = System.currentTimeMillis()
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val stored = if (page.id in followedIds.value) app.releases.storedReleases(page.id) else emptyList()
        val fromPage = com.hybris.app.data.releases.ReleasesRepository.fromPage(page, now)
        // Uscite della pagina con data e brani già noti (artista seguito), altrimenti "viste ora".
        val own = if (stored.isNotEmpty()) R.merge(stored, fromPage, now, firstCheck = true) else fromPage.map { it.copy(baseline = true) }
        val recentAlbums = own.filter {
            it.kind == com.hybris.app.data.releases.ReleaseKind.ALBUM && (it.year ?: 0) >= year - 1 && it.trackTitles.isEmpty()
        }.take(3)
        // Anche le pagine di quello che potrebbe non essere ancora uscito (al massimo sei).
        val candidates = R.albumCandidates(app.releases.withDates(own), now, year).map { it.id }
        // Al massimo tre pagine alla volta.
        val slots = Semaphore(3)
        val pages = coroutineScope {
            (recentAlbums.map { it.id } + candidates).distinct()
                .map { id -> async { id to slots.withPermit { loadAlbum(id).getOrNull() } } }.awaitAll().toMap()
        }
        val withTracks = own.map { r ->
            pages[r.id]?.tracks?.takeIf { it.isNotEmpty() }
                ?.let { t -> r.copy(trackTitles = t.map { R.normalizeTitle(it.title) }.toSet()) } ?: r
        }
        val features = stored.filter { it.kind == com.hybris.app.data.releases.ReleaseKind.FEATURE }
        // Giorno di uscita di quelle che possono comparire, per metterle in ordine.
        suspend fun dated(skip: Set<String>): List<Release> {
            val all = app.releases.withDates(withTracks + features)
            val shown = R.artistCandidates(all, now, year).filterNot { it.id in skip }
                .sortedByDescending { R.releaseKey(it, now, year) }
            val found = app.releases.ensureDates(shown, max = 12, albums = pages).associateBy { it.kind.name + ":" + it.id }
            return all.map { found[it.kind.name + ":" + it.id] ?: it }
        }
        // Di quelli ancora da controllare si mostra solo ciò che ha già una data: potrebbero non essere usciti.
        val unknown = candidates.toSet()
        show(dated(unknown).filterNot { it.id in unknown && it.releasedAt == null && it.upcoming == null })
        if (candidates.isEmpty()) return@withContext
        coroutineScope {
            candidates.map { id -> async { slots.withPermit { pages[id]?.let { resolveAlbum(it) } } } }.awaitAll()
        }
        show(dated(emptySet()))
    }

    suspend fun resolveAlbum(page: AlbumPage): Upcoming? = app.releases.resolveAlbum(page).also { u ->
        // La pagina in memoria non deve sopravvivere all'orario di uscita.
        if (u?.exact == true) albumExpiry[page.id]?.let { albumExpiry[page.id] = minOf(it, u.at) }
    }

    // ------------------------------------------------------------ Artisti, album, playlist

    private val artistCache = HashMap<String, ArtistPage>()
    // Letti e scritti anche da più caricamenti in parallelo.
    private val albumCache = java.util.concurrent.ConcurrentHashMap<String, AlbumPage>()
    private val albumExpiry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val playlistCache = HashMap<String, PlaylistPage>()

    suspend fun loadArtist(id: String): Result<ArtistPage> = cached(artistCache, id) { app.youTubeMusic.artist(id) }

    suspend fun loadAlbum(id: String, refresh: Boolean = false): Result<AlbumPage> {
        if (refresh || (albumExpiry[id] ?: Long.MAX_VALUE) <= System.currentTimeMillis()) albumCache.remove(id)
        return cached(albumCache, id) {
            app.youTubeMusic.album(id).also { page ->
                // Una pagina che può essere in arrivo cambia: vale per poco.
                val until = com.hybris.app.data.releases.pageExpiry(
                    page, System.currentTimeMillis(), java.time.ZoneId.systemDefault()
                )
                if (until == null) albumExpiry.remove(id) else albumExpiry[id] = until
            }
        }
    }

    suspend fun loadPlaylist(id: String, params: String? = null): Result<PlaylistPage> =
        cached(playlistCache, id) { app.youTubeMusic.playlist(id, params) }
            // Una playlist di "Sfoglia tutto" appena letta aggiorna anche la copertina del riquadro.
            .onSuccess { page -> if (browseCovers.contains(id)) page.thumbUrl?.let { saveBrowseCover(id, it) } }

    /**
     * Ripete [load] finché non dà un risultato, mentre chi aspetta è a schermo. Prima un solo
     * tentativo fallito (rete assente per un attimo) lasciava la copertina grigia fino al riavvio.
     * Senza rete si aspetta che torni; in tutto al massimo sei tentativi, sempre più distanti.
     */
    suspend fun <T : Any> untilLoaded(load: suspend () -> T?): T? {
        var wait = 2_000L
        var tries = 0
        while (true) {
            load()?.let { return it }
            if (++tries >= 6) return null
            if (!app.networkMonitor.isOnline()) app.networkMonitor.awaitOnline() else {
                delay(wait)
                wait *= 2
            }
        }
    }

    /*
     * Copertine dei riquadri di "Sfoglia tutto" (1.23) e, dalla 1.38, delle Tendenze. Fino alla 1.22 ogni riquadro scaricava
     * l'intera playlist (brani compresi) a ogni avvio dell'app, solo per la copertina. Ora l'URL
     * resta salvato e il riquadro lo mostra subito (l'immagine è nella cache disco di Coil);
     * dopo 24 ore si richiede in background, con una sola richiesta leggera: se YouTube Music ha
     * cambiato la copertina della playlist (un URL nuovo), il riquadro passa a quella nuova.
     */
    private val browseCovers by lazy { app.getSharedPreferences("browse_covers", android.content.Context.MODE_PRIVATE) }

    fun savedBrowseCover(playlistId: String): String? = browseCovers.getString(playlistId, null)

    private fun saveBrowseCover(playlistId: String, url: String) {
        browseCovers.edit().putString(playlistId, url).putLong("$playlistId@at", System.currentTimeMillis()).apply()
    }

    /** Null se è vecchia o manca e la richiesta non riesce: chi chiama mostra già quella salvata. */
    suspend fun browseCover(playlistId: String): String? {
        val saved = savedBrowseCover(playlistId)
        val age = System.currentTimeMillis() - browseCovers.getLong("$playlistId@at", 0L)
        if (saved != null && age in 0 until BROWSE_COVER_TTL_MS) return saved
        val fresh = runCatching { app.youTubeMusic.playlistThumb(playlistId) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (fresh != null) saveBrowseCover(playlistId, fresh)
        return fresh
    }

    /**
     * Poco dopo l'avvio, solo su Wi-Fi: le copertine di "Sfoglia tutto" che mancano o sono
     * vecchie, sei alla volta, e le loro immagini nella cache disco. Così anche la prima apertura
     * di Cerca mostra subito i riquadri completi.
     */
    private fun prefetchBrowseCovers() {
        viewModelScope.launch {
            kotlinx.coroutines.delay(4_000)
            if (!app.networkMonitor.isOnUnmeteredWifi()) return@launch
            val ids = BROWSE_CATEGORIES.mapNotNull { it.playlists.firstOrNull()?.id }
            val start = System.currentTimeMillis()
            var fetched = 0
            ids.chunked(6).forEach { group ->
                kotlinx.coroutines.coroutineScope {
                    group.map { id ->
                        async {
                            val before = savedBrowseCover(id)
                            val url = browseCover(id) ?: return@async
                            if (url != before) fetched++
                            coil.Coil.imageLoader(app).enqueue(coil.request.ImageRequest.Builder(app).data(url).size(544).build())
                        }
                    }.forEach { it.await() }
                }
            }
            if (fetched > 0) PlaybackDiagnostics.log("Copertine di Sfoglia tutto: $fetched aggiornate in ${System.currentTimeMillis() - start} ms")
        }
    }

    suspend fun loadDiscography(ref: BrowseRef): Result<List<AlbumItem>> =
        runCatching { app.youTubeMusic.discography(ref) }.onFailure { if (it is CancellationException) throw it }

    private suspend fun <T> cached(cache: MutableMap<String, T>, key: String, load: suspend () -> T): Result<T> {
        cache[key]?.let { return Result.success(it) }
        return runCatching { load() }
            .onSuccess { cache[key] = it }
            .onFailure { e ->
                if (e is CancellationException) throw e
                PlaybackDiagnostics.error("Caricamento $key fallito", e)
            }
    }

    /** Brani decorati con preferito/offline, aggiornati quando cambiano nel database. */
    fun decorate(tracks: List<Track>): Flow<List<Track>> =
        trackStates.map { states -> tracks.map { it.withState(states) } }

    /** Play dell'artista come su Spotify: tutti i suoi brani più ascoltati, in ordine o casuale. */
    fun playArtist(page: ArtistPage, shuffle: Boolean) {
        viewModelScope.launch {
            val all = page.allSongs?.let { ref -> loadPlaylist(ref.browseId, ref.params).getOrNull()?.tracks }
            val tracks = all?.takeIf { it.isNotEmpty() } ?: page.topSongs
            if (tracks.isEmpty()) {
                message(tr("Nessun brano disponibile per {0}", page.name))
                return@launch
            }
            playTracks(tracks, 0, page.name, shuffle)
        }
    }

    fun error(e: Throwable): String = friendlyError(e)

    /** Play sul "Risultato principale": brano, artista, album o playlist. */
    fun playTopResult(top: TopResult, songs: List<Track>, sourceLabel: String) {
        viewModelScope.launch {
            when (top) {
                is TopResult.Song -> {
                    val queue = listOf(top.track) + songs.filter { it.id != top.track.id }
                    playTracks(queue, 0, sourceLabel)
                }
                is TopResult.Artist -> loadArtist(top.item.id)
                    .onSuccess { playArtist(it, shuffle = false) }
                    .onFailure { message(tr("Artista non disponibile: {0}", friendlyError(it))) }
                is TopResult.Album -> loadAlbum(top.item.id)
                    .onSuccess { page ->
                        val upcoming = resolveAlbum(page) != null
                        val tracks = if (upcoming) page.tracks.playable(page.greyed) else page.tracks
                        if (upcoming && tracks.isEmpty()) message(tr("Questo brano non è ancora uscito"))
                        else playTracks(tracks, 0, page.title, filtered = upcoming)
                    }
                    .onFailure { message(tr("Album non disponibile: {0}", friendlyError(it))) }
                is TopResult.Playlist -> loadPlaylist(top.item.id)
                    .onSuccess { playTracks(it.tracks, 0, it.title) }
                    .onFailure { message(tr("Playlist non disponibile: {0}", friendlyError(it))) }
            }
        }
    }

    /** Salva album o playlist di YouTube Music come playlist della libreria. */
    fun saveToLibrary(name: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val existing = playlists.value.firstOrNull { it.playlist.name == name }
            if (existing != null) {
                message(tr("\"{0}\" è già nella libreria", name))
                return@launch
            }
            dao.createPlaylistWithTracks(PlaylistEntity(name = name, source = "youtube"), tracks.map { it.toEntity() })
            message(tr("\"{0}\" salvato nella libreria", name))
        }
    }

    // ------------------------------------------------------------ Statistiche e Wrapped

    /** Riepilogo di un periodo; tutto calcolato in locale dagli ascolti registrati. */
    suspend fun statsSummary(period: StatsPeriod, offset: Int = 0, topLimit: Int = 10): StatsSummary =
        withContext(Dispatchers.IO) { app.stats.summary(app.stats.range(period, offset), topLimit) }

    /**
     * Wrapped da proporre in Home: quello della settimana scorsa se c'è, altrimenti
     * della settimana in corso (dopo almeno 30 minuti), altrimenti nessuno.
     */
    suspend fun suggestedWrapped(): StatsSummary? = withContext(Dispatchers.IO) {
        val last = app.stats.summary(app.stats.range(StatsPeriod.WEEK, -1), 5)
        if (!last.isEmpty) return@withContext last
        app.stats.summary(app.stats.range(StatsPeriod.WEEK, 0), 5).takeIf { it.minutes >= 30 }
    }

    fun topTracksOf(summary: StatsSummary): List<Track> = summary.topTracks.map { row ->
        knownTracks[row.trackId] ?: trackStates.value[row.trackId]?.toDomain() ?: Track(
            id = row.trackId,
            title = row.title,
            artist = row.artist,
            durationSec = 0L,
            lowResThumbUrl = row.thumbUrl.ifBlank { YouTubeAudioExtractor.lowResThumb(row.trackId) },
            highResThumbUrl = YouTubeAudioExtractor.highResThumb(row.trackId)
        )
    }

    /** Nome con date assolute: "Questa settimana" in una playlist salvata diventerebbe falso. */
    fun wrappedPlaylistName(summary: StatsSummary): String =
        tr("Wrapped · {0}", summary.range.fixedLabel())

    fun playWrapped(summary: StatsSummary) {
        playTracks(topTracksOf(summary), 0, wrappedPlaylistName(summary))
    }

    fun saveWrapped(summary: StatsSummary) {
        saveToLibrary(wrappedPlaylistName(summary), topTracksOf(summary))
    }

    fun clearStats() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.stats.clear() }
            message(tr("Statistiche azzerate"))
        }
    }

    // ------------------------------------------------------------ Diagnostica

    suspend fun diagnosticsText(): String = withContext(Dispatchers.IO) { PlaybackDiagnostics.readAll() }

    fun clearDiagnostics() {
        PlaybackDiagnostics.clear()
        message(tr("Diagnostica azzerata"))
    }

    // ------------------------------------------------------------ Importazione

    fun importPlaylist(url: String) {
        if (_import.value.isImporting || url.isBlank()) return
        importJob = viewModelScope.launch {
            _import.value = ImportUiState(isImporting = true)
            val result = app.playlistImporter.importFromUrl(url) { progress ->
                _import.update { it.copy(progress = progress) }
            }
            _import.value = ImportUiState()
            result.onSuccess {
                _importSucceeded.tryEmit(Unit)
                val skipped = when {
                    it.skipped.isEmpty() -> ""
                    it.skipped.any { s -> s.count <= 0 } -> tr(" (alcuni non importati)")
                    else -> tr(" ({0} non importati)", it.skippedCount)
                }
                message(tr("Importata \"{0}\": {1} brani{2}", it.playlistName, it.importedCount, skipped))
                if (it.skipped.isNotEmpty()) {
                    saveSkippedImports(it.playlistId, it.skipped)
                    _importReport.value = ImportReport(it.playlistId, it.playlistName, it.skipped)
                }
            }.onFailure { e ->
                if (e is CancellationException) return@onFailure
                // Mostrato dentro il dialogo, che resta aperto per correggere il link.
                _import.value = ImportUiState(error = friendlyError(e))
            }
        }
    }

    private val _importReport = MutableStateFlow<ImportReport?>(null)
    /** Elenco dei brani non importati, mostrato appena finisce l'importazione. */
    val importReport: StateFlow<ImportReport?> = _importReport.asStateFlow()

    fun dismissImportReport() {
        _importReport.value = null
    }

    /** "Non mostrare più": l'elenco dei non importati di questa playlist si cancella per sempre. */
    fun hideSkippedImports(playlistId: Long) {
        if (_importReport.value?.playlistId == playlistId) _importReport.value = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) { skippedFile(playlistId).delete() }
            message(tr("Elenco dei brani non importati nascosto per questa playlist"))
        }
    }

    private fun skippedFile(playlistId: Long) = java.io.File(app.filesDir, "import_reports/$playlistId.tsv")

    private suspend fun saveSkippedImports(playlistId: Long, skipped: List<SkippedImport>) = withContext(Dispatchers.IO) {
        runCatching {
            val f = skippedFile(playlistId)
            f.parentFile?.mkdirs()
            f.writeText(skipped.joinToString("\n") {
                "${it.label.replace('\t', ' ').replace('\n', ' ')}\t${it.reason.replace('\t', ' ').replace('\n', ' ')}\t${it.count}"
            })
        }.onFailure { PlaybackDiagnostics.error("Elenco brani non importati non salvato", it) }
    }

    /** Brani rimasti fuori quando la playlist è stata importata (vuoto se nessuno o se importata prima della 1.5.1). */
    suspend fun skippedImportsFor(playlistId: Long): List<SkippedImport> = withContext(Dispatchers.IO) {
        runCatching {
            val f = skippedFile(playlistId)
            if (!f.exists()) emptyList() else f.readLines().filter { it.isNotBlank() }.map { line ->
                val parts = line.split('\t')
                SkippedImport(parts[0], parts.getOrElse(1) { "" }, parts.getOrNull(2)?.toIntOrNull() ?: 1)
            }
        }.getOrDefault(emptyList())
    }

    fun clearImportError() {
        if (_import.value.error != null) _import.update { it.copy(error = null) }
    }

    fun cancelImport() {
        importJob?.cancel()
        _import.value = ImportUiState()
        message(tr("Importazione annullata"))
    }

    // ------------------------------------------------------------ Impostazioni

    fun setAudioQuality(quality: AudioQuality) {
        viewModelScope.launch { app.prefsRepository.setAudioQuality(quality) }
    }

    fun setNormalize(enabled: Boolean) {
        viewModelScope.launch { app.prefsRepository.setNormalize(enabled) }
    }

    fun setEqOn(enabled: Boolean) {
        viewModelScope.launch { app.prefsRepository.setEqOn(enabled) }
    }

    /** Guadagni delle bande; [on] accende o spegne insieme l'equalizzatore (null = lascia com'è). */
    fun setEqGains(gains: List<Float>, on: Boolean? = null) {
        viewModelScope.launch { app.prefsRepository.setEqGains(gains, on) }
    }

    /** Libreria › Offline › Esporta: copia i brani scaricati nella cartella scelta. */
    fun exportOffline(tracks: List<Track>, tree: android.net.Uri) {
        val list = tracks.filter { it.isOffline }
        if (list.isEmpty()) {
            message(tr("Nessun brano scaricato da esportare"))
            return
        }
        message(tr("Esporto i brani scaricati ({0})…", list.size))
        viewModelScope.launch {
            val r = com.hybris.app.data.download.OfflineExport.export(app, list, tree)
            message(
                when {
                    r.failed > 0 -> tr("Brani esportati: {0}; non riusciti: {1} (spazio o permessi della cartella?)", r.copied, r.failed)
                    r.already > 0 -> tr("Brani esportati: {0}; già nella cartella: {1}", r.copied, r.already)
                    else -> tr("Brani esportati nella cartella scelta: {0}", r.copied)
                }
            )
        }
    }

    fun setCrossfade(seconds: Int) {
        viewModelScope.launch { app.prefsRepository.setCrossfade(seconds) }
    }

    fun setStopOnTaskRemoved(enabled: Boolean) {
        viewModelScope.launch { app.prefsRepository.setStopOnTaskRemoved(enabled) }
    }

    fun setResumeAfterInterruption(enabled: Boolean) {
        viewModelScope.launch { app.prefsRepository.setResumeAfterInterruption(enabled) }
    }

    fun setWifiOnlyHighResCovers(enabled: Boolean) {
        viewModelScope.launch { app.prefsRepository.setWifiOnlyHighResCovers(enabled) }
    }

    fun setCacheLimitMb(mb: Int) {
        viewModelScope.launch {
            app.prefsRepository.setCacheLimitMb(mb)
            // Il nuovo limite lo applica MusicApp; si aspetta un attimo e si rilegge lo spazio.
            kotlinx.coroutines.delay(400)
            refreshStorage()
        }
    }

    /** Client che ha dato l'ultimo audio (InnerTube o NewPipe), per la pagina Info. */
    fun lastAudioSource(): String? = app.extractor.lastSource

    /** Catena di client "player" in uso, nell'ordine in cui verranno provati. */
    fun playerChainSummary(): String =
        app.extractor.rotation.order(app.innerTube.config.playerChain).joinToString(" › ") { it.clientName }

    fun refreshStorage() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) {
                StorageUiState(
                    cacheBytes = runCatching { app.audioCacheProvider.cacheUsageBytes() }.getOrDefault(0L),
                    offlineBytes = app.offlineDownloadManager.offlineBytes()
                )
            }
            _storage.value = state
        }
    }

    fun clearAudioCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.audioCacheProvider.clearCache() }
            refreshStorage()
            message(tr("Cache audio svuotata"))
        }
    }

    /** Copertina grande solo su Wi-Fi non a consumo, se l'opzione è attiva. */
    fun shouldUseHighResCovers(): Boolean =
        !settings.value.wifiOnlyHighResCovers || app.networkMonitor.isOnUnmeteredWifi()

    fun coverFor(track: Track): String =
        if (shouldUseHighResCovers()) track.highResThumbUrl else track.lowResThumbUrl

    /** Copertina del player: sempre quella grande, anche su rete cellulare (il resto segue l'impostazione). */
    fun playerCoverFor(track: Track): String = track.highResThumbUrl.ifBlank { track.lowResThumbUrl }

    // ------------------------------------------------------------ Utilità

    private fun Track.withState(states: Map<String, TrackEntity>): Track {
        val stored = states[id] ?: return this
        val base = copy(isFavorite = stored.isFavorite, localFilePath = stored.localFilePath)
        // Videoclip già sostituito dal brano (copertina quadrata di YouTube Music salvata): le liste
        // che arrivano da YouTube (Home, ricerca) mostrano la copertina del brano, non il fotogramma.
        val songLook = SongLookRule.isSongCover(stored.highResThumbUrl) && !SongLookRule.isSongCover(highResThumbUrl)
        return if (!songLook) base else base.copy(
            lowResThumbUrl = stored.lowResThumbUrl.ifBlank { lowResThumbUrl },
            highResThumbUrl = stored.highResThumbUrl,
            durationSec = if (stored.durationSec > 0) stored.durationSec else durationSec
        )
    }

    private fun message(text: String) {
        _localMessages.tryEmit(text)
    }

    /** Messaggio breve dalla UI (snackbar). */
    fun notify(text: String) = message(text)

    private fun friendlyError(e: Throwable): String {
        val root = generateSequence(e) { it.cause }.toList()
        return when {
            root.any { it is UnknownHostException } -> tr("nessuna connessione a Internet")
            root.any { it is SocketTimeoutException } -> tr("la rete è troppo lenta, riprova")
            root.any { it is InnerTubeBotCheckException } ->
                tr("YouTube ha chiesto una verifica (troppe richieste): riprova più tardi")
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    override fun onCleared() {
        controller?.removeListener(controllerListener)
        controller?.release()
        controller = null
        super.onCleared()
    }

    companion object {
        const val MAX_PLAYLIST_NAME = 100
        private const val BROWSE_COVER_TTL_MS = 24L * 60 * 60 * 1000
        private const val EXTRA_SOURCE = PlaybackStateStore.EXTRA_SOURCE
        private const val EXTRA_DURATION = PlaybackStateStore.EXTRA_DURATION
        private const val EXTRA_MAIN_ARTIST = PlaybackStateStore.EXTRA_MAIN_ARTIST
        private const val EXTRA_RECOMMENDED = PlaybackStateStore.EXTRA_RECOMMENDED
        private const val EXTRA_USER_QUEUED = "hybris_user_queued"
        private const val EXTRA_ORIGINAL_INDEX = PlaybackStateStore.EXTRA_ORIGINAL_INDEX
        private const val EXTRA_NO_RECOMMENDATIONS = PlaybackStateStore.EXTRA_NO_RECOMMENDATIONS

        /** Lo shuffle intelligente non consiglia brani sentiti nelle ultime 24 ore. */
        private const val RECENT_EXCLUDE_MS = 24L * 60L * 60L * 1000L
        /** Brani già sentiti tenuti come cronologia quando parte lo shuffle intelligente. */
        private const val HISTORY_KEEP = 100
        /** Brani già sentiti portati in una nuova coda (pochi: servono solo a tornare indietro). */
        private const val CARRY_KEEP = 25
        private const val EXTRA_HISTORY = PlaybackStateStore.EXTRA_HISTORY
        private const val HEARD_MAX = 1000
        private const val SUGGEST_DEBOUNCE_MS = 180L
        private const val LOCAL_POOL_TTL_MS = 5L * 60L * 1000L
        /** Attesa massima della durata vera prima di cercare il testo con quella dei metadati. */
        private const val DURATION_WAIT_MS = 6_000L
        /** Brani senza durata corretti a ogni apertura di una playlist (una richiesta ciascuno). */
        private const val DURATION_FIX_MAX = 50
        private const val MAX_LYRICS_OFFSET_MS = 60_000L
    }
}
