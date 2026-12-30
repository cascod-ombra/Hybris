package com.hybris.app.player

import android.app.PendingIntent
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.app.NotificationManagerCompat
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.hybris.app.widget.WidgetUpdater
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hybris.app.HybrisActivity
import com.hybris.app.MusicApp
import com.hybris.app.model.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hybris.app.i18n.tr

@OptIn(UnstableApi::class)
class MusicPlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    /** La libreria per Android Auto (stessa sessione e stesso player dell'app). */
    private lateinit var carLibrary: CarLibrary
    private lateinit var player: ExoPlayer
    @Volatile private var stopOnTaskRemoved = false

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pauseTimeoutJob: Job? = null
    private var consecutiveErrors = 0

    /** Tentativi di recupero sul brano corrente (si azzerano quando torna a suonare). */
    private var recoveryMediaId: String? = null
    private var recoveryAttempts = 0
    private var recoveryJob: Job? = null

    /** Pausa causata dalla rete assente: si riparte da soli quando torna. */
    private var resumeWhenOnline = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var stateStore: PlaybackStateStore
    private lateinit var tracker: PlayTracker
    private var prefetchJob: Job? = null

    /** Suono: normalizzazione ed equalizzatore (AudioFx), crossfade (Crossfader). */
    private val fx = AudioFxProcessor()
    @Volatile private var fxSettings = AudioFx.Settings()
    @Volatile private var crossfadeMs = 0
    private var fxRenderer: FxAudioRenderer? = null
    private lateinit var crossfader: Crossfader
    private val stateWriter = Dispatchers.IO.limitedParallelism(1)
    private var positionSaverJob: Job? = null
    private var widgetUpdater: WidgetUpdater? = null
    private var castBridge: CastBridge? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as MusicApp
        stateStore = PlaybackStateStore(this)
        // appScope: la scrittura finale deve sopravvivere alla chiusura del servizio.
        tracker = PlayTracker(app.appScope, app.stats)
        PlaybackDiagnostics.init(this)
        PlaybackDiagnostics.log("servizio avviato")

        // Come Spotify: si scarica in fretta quasi tutto il brano (fino a 10 minuti, ~10 MB
        // al massimo) così un buco di rete di qualche decina di secondi non si sente, e la
        // radio 4G/5G può tornare a dormire. Si riparte dopo 2 s di dati, o 5 s dopo uno stallo.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 120_000,
                /* maxBufferMs = */ 600_000,
                /* bufferForPlaybackMs = */ 2_000,
                /* bufferForPlaybackAfterRebufferMs = */ 5_000
            )
            .build()

        val mediaSourceFactory = DefaultMediaSourceFactory(
            app.audioCacheProvider.createSmartDataSourceFactory(gatedForPlayback = true)
        ).setLoadErrorHandlingPolicy(PatientLoadErrorPolicy())

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        Loudness.init(filesDir)
        // Solo renderer audio: nessun decoder video viene mai istanziato. Il renderer porta la
        // catena del suono (normalizzazione, equalizzatore, limitatore).
        val audioOnlyRenderers = RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf(FxAudioRenderer(this, handler, audioListener, fx).also { fxRenderer = it })
        }

        player = ExoPlayer.Builder(this, audioOnlyRenderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        // Riprende la coda dell'ultima sessione, in pausa e senza preparare:
        // nessun traffico di rete finché l'utente non preme Play.
        stateStore.load()?.let { s ->
            player.setMediaItems(s.items, s.index, s.positionMs)
            player.shuffleModeEnabled = s.shuffle
            player.repeatMode = s.repeatMode
        }
        player.addListener(playerListener)
        player.addAnalyticsListener(diagnosticsListener)
        // Chromecast: il dispositivo scelto in "Dove ascolti" suona la coda, il telefono resta muto.
        castBridge = CastBridge(
            player, serviceScope, app.audioCacheProvider.createSmartDataSourceFactory(gatedForPlayback = false),
            filesDir, com.hybris.app.BuildConfig.DEBUG
        ).also { it.start() }
        // Widget della schermata home: legge lo stato del player, non lo comanda.
        widgetUpdater = WidgetUpdater(this, player, serviceScope).also { it.start() }
        // Puntate dei podcast: riprendono da dove le avevi lasciate.
        player.addListener(PodcastResume(player, com.hybris.app.data.podcast.PodcastLibrary.get(this), serviceScope).also { it.start() })
        // La coda ripristinata qui sopra non passa dal listener: senza questo il cancello non
        // conoscerebbe il brano corrente e ExoPlayer caricherebbe subito anche i successivi.
        NextTrackGate.onCurrent(player.currentMediaItem?.mediaId)

        // Videoclip sostituito dal brano: copertina e durata del brano in coda e in libreria.
        serviceScope.launch {
            com.hybris.app.data.extractor.SongLooks.flow.collect { (id, song) -> applyLook(id, song) }
        }
        // Puntata di podcast: anche gli ascolti salvati prima di saperlo escono da statistiche e Wrapped.
        serviceScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.hybris.app.data.extractor.Podcasts.flow.collect { id -> runCatching { app.stats.markPodcast(id) } }
        }

        // Timer di spegnimento: a tempo mette in pausa allo scadere, "fine brano" usa la pausa a
        // fine elemento di ExoPlayer (così il brano dopo non parte nemmeno per un istante).
        serviceScope.launch {
            SleepTimer.state.collect { st ->
                sleepJob?.cancel()
                player.pauseAtEndOfMediaItems = st is SleepTimer.State.EndOfTrack
                if (st is SleepTimer.State.At) {
                    sleepJob = serviceScope.launch {
                        delay(SleepTimer.remainingMs(st) ?: 0L)
                        player.pause()
                        SleepTimer.cancel()
                    }
                }
            }
        }

        // Crossfade: un player usa e getta suona la coda del brano che finisce (vedi Crossfader).
        crossfader = Crossfader(
            scope = serviceScope,
            main = { player },
            mainFx = fx,
            newFader = { id ->
                val faderFx = AudioFxProcessor().apply {
                    setSettings(fxSettings)
                    setTrackLoudness(Loudness.get(id))
                }
                ExoPlayer.Builder(this, RenderersFactory { h, _, l, _, _ -> arrayOf(FxAudioRenderer(this, h, l, faderFx)) })
                    .setMediaSourceFactory(DefaultMediaSourceFactory(app.audioCacheProvider.createSmartDataSourceFactory(gatedForPlayback = false)))
                    .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
                    .build().also { it.setPlaybackSpeed(player.playbackParameters.speed) } to faderFx
            },
            // Mentre si trasmette niente crossfade: suonerebbe dal telefono.
            fadeMs = { if (castBridge?.active == true) 0 else crossfadeMs },
            trace = com.hybris.app.BuildConfig.DEBUG,
            log = { PlaybackDiagnostics.log(it) }
        )

        // Suono cambiato nelle impostazioni: vale subito, anche sul brano in corso.
        serviceScope.launch {
            app.prefsRepository.settingsFlow
                .map { Triple(it.normalize, it.eqOn, it.eqGains) to it.crossfadeS }
                .distinctUntilChanged()
                .collect { (s, cf) ->
                    fxSettings = AudioFx.Settings(s.first, s.second, s.third)
                    fx.setSettings(fxSettings)
                    crossfadeMs = cf * 1000
                }
        }

        // Velocità di riproduzione: vale subito e resta per i brani dopo (tono invariato).
        serviceScope.launch {
            app.prefsRepository.settingsFlow
                .map { it.speed }
                .distinctUntilChanged()
                .collect { s -> if (player.playbackParameters.speed != s) player.setPlaybackSpeed(s) }
        }

        // "Ferma la musica se chiudi l'app": letto da onTaskRemoved.
        serviceScope.launch {
            app.prefsRepository.settingsFlow
                .map { it.stopOnTaskRemoved }
                .distinctUntilChanged()
                .collect { stopOnTaskRemoved = it }
        }

        // Qualità cambiata nelle impostazioni: vale subito, per il brano in ascolto e per la coda.
        serviceScope.launch {
            app.prefsRepository.settingsFlow
                .map { it.audioQuality }
                .distinctUntilChanged()
                .collect { applyQuality(it) }
        }

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HybrisActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        carLibrary = CarLibrary(app)
        // Android Auto e la schermata di blocco mostrano i salti da ±10 s al posto di brano
        // precedente/successivo se il player li offre: alla sessione si nascondono (l'app non li usa).
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .remove(Player.COMMAND_SEEK_BACK)
                    .remove(Player.COMMAND_SEEK_FORWARD)
                    .build()

            override fun isCommandAvailable(command: Int): Boolean =
                command != Player.COMMAND_SEEK_BACK && command != Player.COMMAND_SEEK_FORWARD &&
                    super.isCommandAvailable(command)
        }
        mediaSession = MediaLibrarySession.Builder(this, sessionPlayer, sessionCallback)
            .setSessionActivity(sessionActivity)
            .build()
    }

    /**
     * I MediaItem inviati dal MediaController possono perdere l'URI locale nel passaggio
     * alla sessione: lo si ricostruisce da requestMetadata o dal mediaId.
     */
    private val sessionCallback = object : MediaLibrarySession.Callback {
        /**
         * Staccando il telefono dall'auto la musica non deve ripartire dall'altoparlante: si mette
         * in pausa, dopo qualche secondo (una riconnessione breve non la interrompe).
         */
        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (!CarLibrary.isAndroidAuto(controller.packageName)) return
            serviceScope.launch {
                delay(CAR_DISCONNECT_GRACE_MS)
                val stillConnected = session.connectedControllers.any { CarLibrary.isAndroidAuto(it.packageName) }
                if (!stillConnected && player.isPlaying) player.pause()
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            // Brano scelto dall'auto ("item/<lista>/<id>"): si aggiunge il brano vero.
            if (mediaItems.any { LibraryIds.parseItem(it.mediaId) != null }) {
                return serviceScope.future {
                    mediaItems.flatMap { item ->
                        val parsed = LibraryIds.parseItem(item.mediaId)
                        if (parsed == null) listOf(withStreamUri(item))
                        else carLibrary.queueFor(item.mediaId)?.let { (items, start) -> listOf(items[start]) }.orEmpty()
                    }.toMutableList()
                }
            }
            return Futures.immediateFuture(mediaItems.map(::withStreamUri).toMutableList())
        }

        /**
         * L'auto sceglie un brano o una lista: si mette in coda tutta la lista (dal brano
         * toccato). Le richieste dell'app non hanno id della libreria e seguono la via di sempre.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // Ricerca vocale dall'auto ("metti … su Hybris"): brani della libreria che corrispondono.
            val query = mediaItems.singleOrNull()?.requestMetadata?.searchQuery
            if (query != null) {
                return serviceScope.future {
                    val (items, start) = carLibrary.searchQueue(query)
                        ?: throw IllegalArgumentException("Nessun brano per \"$query\"")
                    MediaSession.MediaItemsWithStartPosition(items, start, C.TIME_UNSET)
                }
            }
            val single = mediaItems.singleOrNull()?.mediaId
            if (single != null && (LibraryIds.parseItem(single) != null || LibraryIds.parseList(single) != null)) {
                return serviceScope.future {
                    val (items, start) = carLibrary.queueFor(single)
                        ?: throw IllegalArgumentException("Lista vuota o inesistente: $single")
                    MediaSession.MediaItemsWithStartPosition(items, start, C.TIME_UNSET)
                }
            }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!CarLibrary.canBrowse(browser.packageName, packageName)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            return Futures.immediateFuture(LibraryResult.ofItem(carLibrary.root(), params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!CarLibrary.canBrowse(browser.packageName, packageName)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            return serviceScope.future {
                val all = carLibrary.children(parentId)
                    ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                LibraryResult.ofItemList(LibraryIds.page(all, page, pageSize), params)
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!CarLibrary.canBrowse(browser.packageName, packageName)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            return serviceScope.future {
                carLibrary.item(mediaId)?.let { LibraryResult.ofItem(it, null) }
                    ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        }

        private fun withStreamUri(item: MediaItem): MediaItem {
            val uri = item.localConfiguration?.uri
                ?: item.requestMetadata.mediaUri
                ?: (application as MusicApp).personalFiles.uriFor(item.mediaId)
                ?: AudioCacheProvider.buildUri(item.mediaId, AudioQuality.HIGH)
            return item.buildUpon().setUri(uri).build()
        }

        /** Play da cuffie/notifica quando il servizio era stato fermato e la coda è vuota. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val s = stateStore.load()
                ?: return Futures.immediateFailedFuture(IllegalStateException("Nessuna coda da riprendere"))
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(s.items, s.index, s.positionMs)
            )
        }
    }

    private fun savePosition() {
        if (player.mediaItemCount == 0) return
        stateStore.savePosition(
            player.currentMediaItemIndex,
            player.currentPosition,
            player.shuffleModeEnabled,
            player.repeatMode
        )
    }

    private fun saveQueue() {
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        serviceScope.launch(stateWriter) { runCatching { stateStore.saveQueue(items) } }
    }

    /** Vero mentre si cambiano gli URI per la qualità: non è un cambio di brano. */
    private var swappingQuality = false

    /**
     * Porta alla qualità [quality] i brani in streaming della coda (yt://…?q=). Il brano in
     * ascolto riparte dallo stesso punto con il nuovo flusso; quelli offline non cambiano.
     * Ordine casuale, posizione e play/pausa restano come sono.
     */
    private fun applyQuality(quality: AudioQuality) {
        val count = player.mediaItemCount
        if (count == 0) return
        val items = (0 until count).map { player.getMediaItemAt(it) }
        fun needs(item: MediaItem): Boolean {
            val uri = item.localConfiguration?.uri ?: return false
            return uri.scheme == AudioCacheProvider.SCHEME && uri.getQueryParameter("q") != quality.name
        }
        if (items.none(::needs)) return
        val updated = items.map { item ->
            if (!needs(item)) item else {
                val uri = AudioCacheProvider.buildUri(item.mediaId, quality)
                item.buildUpon()
                    .setUri(uri)
                    .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(uri).build())
                    .build()
            }
        }
        // Ordine dello shuffle normale di ExoPlayer, da rimettere dopo la sostituzione.
        val timeline = player.currentTimeline
        val shuffled = ArrayList<Int>(count)
        var w = timeline.getFirstWindowIndex(true)
        while (w != C.INDEX_UNSET && shuffled.size < count) {
            shuffled += w
            w = timeline.getNextWindowIndex(w, Player.REPEAT_MODE_OFF, true)
        }
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        val current = items[index]
        swappingQuality = true
        try {
            if (needs(current)) {
                player.setMediaItems(updated, index, position)
            } else {
                // Brano corrente offline: si cambiano solo gli altri, senza interromperlo.
                if (index > 0) player.replaceMediaItems(0, index, updated.subList(0, index))
                if (index + 1 < count) player.replaceMediaItems(index + 1, count, updated.subList(index + 1, count))
            }
            if (shuffled.size == count && shuffled.toSet().size == count) {
                player.setShuffleOrder(
                    androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(shuffled.toIntArray(), System.nanoTime())
                )
            }
        } finally {
            swappingQuality = false
        }
        NextTrackGate.onCurrent(player.currentMediaItem?.mediaId)
        PlaybackDiagnostics.log(
            "Qualità ${quality.name}: ${items.count(::needs)} brani della coda aggiornati" +
                if (needs(current)) ", brano in ascolto ricaricato da ${position / 1000} s" else ""
        )
    }

    private var sleepJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Timer "fine brano" scattato: si spegne, il brano dopo riparte normalmente al prossimo play.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                SleepTimer.state.value is SleepTimer.State.EndOfTrack
            ) SleepTimer.cancel()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tracker.onPlayingChanged(isPlaying, player.currentMediaItem, player.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
            if (::crossfader.isInitialized) crossfader.onPlayingChanged(isPlaying)
            if (isPlaying) schedulePrefetch() else prefetchJob?.cancel()
            if (isPlaying) {
                consecutiveErrors = 0
                recoveryAttempts = 0
                resumeWhenOnline = false
                stopWaitingForNetwork()
                keepForegroundWhilePaused = false
                pauseTimeoutJob?.cancel()
                player.setWakeMode(C.WAKE_MODE_NETWORK)
                // Se il processo viene ucciso mentre suona si perde al massimo mezzo minuto.
                positionSaverJob?.cancel()
                positionSaverJob = serviceScope.launch {
                    while (true) {
                        delay(POSITION_SAVE_INTERVAL_MS)
                        savePosition()
                    }
                }
            } else {
                positionSaverJob?.cancel()
                savePosition()
                keepForegroundWhilePaused = true
                schedulePauseTimeout()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            NextTrackGate.onCurrent(mediaItem?.mediaId)
            // Stesso brano con un altro flusso (cambio qualità): l'ascolto continua, non si conta di nuovo.
            if (swappingQuality) return
            recoveryJob?.cancel()
            // Il passaggio del crossfade è un seek nostro: per le statistiche il brano è finito da solo.
            val own = ::crossfader.isInitialized && crossfader.ownTransition
            if (!own && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && ::crossfader.isInitialized) crossfader.onUserAction()
            tracker.onTransition(mediaItem, if (own) Player.MEDIA_ITEM_TRANSITION_REASON_AUTO else reason, player.isPlaying)
            fetchLoudnessIfMissing(mediaItem)
            savePosition()
            if (player.isPlaying) schedulePrefetch()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                tracker.updateDuration(player.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
            }
            if (playbackState == Player.STATE_ENDED) restartQueue()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                saveQueue()
                // Coda cambiata (shuffle intelligente, riordino): il "prossimo" va ricalcolato.
                NextTrackGate.onCurrent(player.currentMediaItem?.mediaId)
                if (player.isPlaying) schedulePrefetch()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            // Dopo un seek il tempo che manca alla fine cambia: si riprogramma il pre-fetch.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && player.isPlaying) schedulePrefetch()
            if (reason == Player.DISCONTINUITY_REASON_SEEK && ::crossfader.isInitialized && !crossfader.ownTransition) crossfader.onUserAction()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = savePosition()

        override fun onRepeatModeChanged(repeatMode: Int) = savePosition()

        override fun onPlayerError(error: PlaybackException) {
            handlePlayerError(error)
        }
    }

    /**
     * Coda finita (playlist, ascoltati di recente, top 50 di un artista…): si ricomincia dal primo
     * brano. Con lo shuffle acceso l'ordine si rimescola, così il secondo giro è diverso dal primo.
     */
    private fun restartQueue() {
        val count = player.mediaItemCount
        if (count == 0 || player.repeatMode != Player.REPEAT_MODE_OFF) return
        if (player.shuffleModeEnabled && count > 1) {
            player.setShuffleOrder(
                androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(count, System.nanoTime())
            )
        }
        val first = player.currentTimeline.getFirstWindowIndex(player.shuffleModeEnabled)
        if (first == C.INDEX_UNSET) return
        PlaybackDiagnostics.log("coda finita: si ricomincia" + if (player.shuffleModeEnabled) " rimescolata" else "")
        player.seekTo(first, 0L)
        player.play()
    }

    /**
     * Durante la pausa il servizio resta in foreground per [PAUSE_TIMEOUT_MS].
     * Se uscisse subito, dopo ~1 minuto Android lo fermerebbe e congelerebbe il processo
     * prima di onDestroy: la notifica resterebbe visibile ma il suo Play andrebbe perso.
     * In pausa ExoPlayer non tiene wake-lock, quindi il foreground non costa batteria.
     */
    private var keepForegroundWhilePaused = false

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val pausedWithQueue = keepForegroundWhilePaused &&
            player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE
        super.onUpdateNotification(session, startInForegroundRequired || pausedWithQueue)
    }

    /**
     * Dopo 5 minuti in pausa: chiude le connessioni OkHttp (il modem può tornare a dormire),
     * rilascia il wake-lock di rete e chiude il servizio mentre il processo è ancora attivo,
     * così la notifica sparisce davvero. Coda e posizione restano salvate per la ripresa.
     */
    /**
     * Pre-fetching intelligente: l'URL del brano successivo si estrae solo negli ultimi
     * [PREFETCH_WINDOW_MS] del brano corrente (niente estrazioni inutili se si salta prima).
     * Il ciclo dorme fino al momento giusto invece di controllare ogni secondo.
     */
    private fun schedulePrefetch() {
        prefetchJob?.cancel()
        prefetchJob = serviceScope.launch {
            val mediaId = player.currentMediaItem?.mediaId ?: return@launch
            while (true) {
                val duration = player.duration
                if (duration == C.TIME_UNSET || duration <= 0) { delay(2_000); continue }
                val remaining = (duration - player.currentPosition) / player.playbackParameters.speed.coerceAtLeast(0.1f)
                // Con il crossfade il successivo serve prima: fader da allineare (12 s) + dissolvenza.
                val wait = remaining.toLong() - maxOf(PREFETCH_WINDOW_MS, crossfadeMs + 16_000L)
                if (wait > 0) { delay(wait.coerceAtMost(30_000L)); continue }
                break
            }
            if (player.currentMediaItem?.mediaId != mediaId) return@launch
            val nextIndex = player.nextMediaItemIndex
            if (nextIndex == C.INDEX_UNSET) return@launch
            val next = player.getMediaItemAt(nextIndex)
            val uri = next.localConfiguration?.uri ?: return@launch
            if (uri.scheme != AudioCacheProvider.SCHEME) return@launch // offline: niente rete
            val videoId = uri.lastPathSegment ?: return@launch
            NextTrackGate.openNext(videoId)
            val quality = AudioQuality.parse(uri.getQueryParameter("q")) ?: AudioQuality.HIGH
            val app = application as MusicApp
            val started = System.currentTimeMillis()
            val extracted = withContext(Dispatchers.IO) {
                runCatching { app.audioCacheProvider.prefetch(videoId, quality) }
            }
            extracted.onSuccess { fresh ->
                PlaybackDiagnostics.log(
                    if (fresh) "Pre-fetch URL di $videoId negli ultimi 15 s: ${System.currentTimeMillis() - started} ms"
                    else "Pre-fetch $videoId: URL o audio già pronti"
                )
            }.onFailure { PlaybackDiagnostics.error("Pre-fetch $videoId fallito", it) }
        }
    }

    /**
     * Brano in cache o offline mai risolto da questa versione: il suo volume non si sa. Lo si
     * chiede a YouTube in sottofondo (una volta sola, poi resta in Loudness) e vale appena arriva.
     */
    private fun fetchLoudnessIfMissing(item: MediaItem?) {
        val id = item?.mediaId ?: return
        if (!fxSettings.normalize || Loudness.get(id) != null) return
        val app = application as MusicApp
        app.appScope.launch {
            val q = app.prefsRepository.getCurrentQuality()
            runCatching { app.extractor.extractBestAudioStream(id, q) }
                .onSuccess { fxRenderer?.loudnessArrived(id) }
                .onFailure { PlaybackDiagnostics.log("Volume di $id non disponibile: ${it.message}") }
        }
    }

    /** Attesa della fine di un'interruzione (vedi [InterruptionResume]). */
    private var interruptionJob: Job? = null

    /**
     * Un'altra app ha preso l'audio per sempre (ExoPlayer ha messo in pausa). Se l'opzione è
     * attiva, si controlla ogni secondo e si riprende quando ha finito. Il servizio resta in
     * foreground per tutta l'attesa (vedi [schedulePauseTimeout]), così da sfondo può ripartire.
     */
    private fun watchInterruption() {
        interruptionJob?.cancel()
        val audio = getSystemService(android.media.AudioManager::class.java) ?: return
        val app = application as MusicApp
        interruptionJob = serviceScope.launch {
            if (!app.prefsRepository.settingsFlow.first().resumeAfterInterruption) return@launch
            PlaybackDiagnostics.log("Interruzione da un'altra app: riprendo quando finisce (al massimo 30 min)")
            val rule = InterruptionResume()
            val since = android.os.SystemClock.elapsedRealtime()
            while (true) {
                delay(InterruptionResume.POLL_MS)
                if (player.playWhenReady || player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE) return@launch
                val busy = audio.isMusicActive ||
                    audio.mode != android.media.AudioManager.MODE_NORMAL ||
                    audio.activeRecordingConfigurations.isNotEmpty()
                val elapsed = android.os.SystemClock.elapsedRealtime() - since
                when (rule.step(elapsed, busy)) {
                    InterruptionResume.Decision.WAIT -> Unit
                    InterruptionResume.Decision.RESUME -> {
                        PlaybackDiagnostics.log("Interruzione finita dopo ${elapsed / 1000} s: riprendo")
                        interruptionJob = null
                        player.play()
                        return@launch
                    }
                    InterruptionResume.Decision.GIVE_UP -> {
                        PlaybackDiagnostics.log("Interruzione più lunga di 30 min: resto in pausa")
                        return@launch
                    }
                }
            }
        }
    }

    private fun stopWatchingInterruption(why: String?) {
        val job = interruptionJob ?: return
        interruptionJob = null
        if (!job.isActive) return
        job.cancel()
        if (why != null) PlaybackDiagnostics.log("Ripresa automatica annullata: $why")
    }

    private fun schedulePauseTimeout() {
        pauseTimeoutJob?.cancel()
        pauseTimeoutJob = serviceScope.launch {
            delay(PAUSE_TIMEOUT_MS)
            // In attesa della fine di un'interruzione si resta pronti a ripartire.
            interruptionJob?.takeIf { it.isActive }?.join()
            delay(1_000)
            if (player.isPlaying) return@launch
            player.setWakeMode(C.WAKE_MODE_NONE)
            withContext(Dispatchers.IO) {
                (application as MusicApp).okHttpClient.connectionPool.evictAll()
            }
            if (!player.playWhenReady) {
                keepForegroundWhilePaused = false
                savePosition()
                // Se la UI è collegata il servizio sopravvive (bound) ma esce dal foreground.
                mediaSession?.let { onUpdateNotification(it, false) }
                pauseAllPlayersAndStopSelf()
            }
        }
    }

    /**
     * Politica degli errori pensata per il telefono vero, dove la rete va e viene:
     *  - offline: pausa e ripresa automatica appena torna la rete;
     *  - errore di rete/HTTP con rete presente: si riprova sullo stesso brano, dalla stessa
     *    posizione, con attese crescenti (1, 2, 4, 8 s) e URL rinnovato;
     *  - brano davvero non riproducibile (privato, rimosso): si passa al successivo.
     */
    private fun handlePlayerError(error: PlaybackException) {
        val app = application as MusicApp
        val mediaId = player.currentMediaItem?.mediaId
        val title = player.currentMediaItem?.mediaMetadata?.title ?: "brano"
        val online = app.networkMonitor.isOnline()
        PlaybackDiagnostics.error(
            "ERRORE ${error.errorCodeName} su $mediaId pos=${player.currentPosition} online=$online", error
        )

        // File personale spostato o cancellato: niente rete da riprovare, si passa al successivo.
        if (mediaId != null && com.hybris.app.data.personal.PersonalFiles.isPersonal(mediaId)) {
            PlaybackEventBus.emit(tr("\"{0}\" non si apre più: il file è stato spostato o cancellato.", title))
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
            return
        }

        // Download eliminato mentre il brano era in coda: si passa allo streaming, stessa posizione.
        val current = player.currentMediaItem
        val currentUri = current?.localConfiguration?.uri
        if (current != null && currentUri?.scheme == "file" && !java.io.File(currentUri.path.orEmpty()).exists()) {
            val index = player.currentMediaItemIndex
            val position = player.currentPosition
            serviceScope.launch {
                val streamUri = AudioCacheProvider.buildUri(current.mediaId, app.prefsRepository.getCurrentQuality())
                PlaybackDiagnostics.log("file offline sparito per ${current.mediaId}: passo allo streaming")
                player.replaceMediaItem(
                    index,
                    current.buildUpon()
                        .setUri(streamUri)
                        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(streamUri).build())
                        .build()
                )
                player.seekTo(index, position)
                player.prepare()
                player.play()
            }
            return
        }

        if (!online) {
            player.playWhenReady = false
            resumeWhenOnline = true
            waitForNetwork()
            PlaybackEventBus.emit(tr("Connessione persa: riprendo \"{0}\" appena torna la rete.", title))
            return
        }

        val unplayable = generateSequence<Throwable>(error) { it.cause }.any { it is UnplayableTrackException }
        if (!unplayable && mediaId != null && isRecoverable(error)) {
            if (recoveryMediaId != mediaId) {
                recoveryMediaId = mediaId
                recoveryAttempts = 0
            }
            if (recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
                val wait = 1_000L shl recoveryAttempts
                recoveryAttempts++
                app.audioCacheProvider.invalidate(mediaId)
                PlaybackDiagnostics.log("recupero $recoveryAttempts/$MAX_RECOVERY_ATTEMPTS tra $wait ms")
                recoveryJob?.cancel()
                recoveryJob = serviceScope.launch {
                    delay(wait)
                    if (player.currentMediaItem?.mediaId != mediaId) return@launch
                    if (!app.networkMonitor.isOnline()) {
                        resumeWhenOnline = true
                        waitForNetwork()
                        return@launch
                    }
                    player.prepare()
                    player.play()
                }
                return
            }
        }

        consecutiveErrors++
        PlaybackEventBus.emit(tr("Impossibile riprodurre \"{0}\": {1}", title, error.cause?.message ?: error.errorCodeName))

        // Evita di scorrere tutta la coda se ogni brano fallisce (es. YouTube cambia formato).
        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
            consecutiveErrors = 0
            player.playWhenReady = false
            return
        }
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    /** Errori di I/O transitori: rete, HTTP, timeout, estrazione fallita per motivi di rete. */
    private fun isRecoverable(error: PlaybackException): Boolean {
        if (isNetworkError(error)) return true
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> true
            else -> false
        }
    }

    private fun waitForNetwork() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                serviceScope.launch {
                    // Il DNS e il routing del nuovo collegamento non sono subito pronti.
                    delay(1_500)
                    if (!resumeWhenOnline || player.playWhenReady) return@launch
                    PlaybackDiagnostics.log("rete tornata: riprendo")
                    resumeWhenOnline = false
                    recoveryAttempts = 0
                    stopWaitingForNetwork()
                    player.prepare()
                    player.play()
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
    }

    private fun stopWaitingForNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
    }

    private fun isNetworkError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) return true
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is java.net.UnknownHostException ||
                cause is java.net.ConnectException ||
                cause is java.net.SocketTimeoutException ||
                cause is java.net.NoRouteToHostException
            ) return true
            cause = cause.cause
        }
        return false
    }

    private fun findHttpCode(error: Throwable): Int? {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
            cause = cause.cause
        }
        return null
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // App chiusa dai recenti: in pausa si chiude subito (processo ancora attivo); mentre suona
        // continua, a meno che nelle impostazioni si sia scelto di fermarla.
        if (stopOnTaskRemoved || !player.playWhenReady || player.mediaItemCount == 0) {
            keepForegroundWhilePaused = false
            savePosition()
            pauseAllPlayersAndStopSelf()
        }
    }

    private fun applyLook(id: String, song: com.hybris.app.model.Track) {
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            if (item.mediaId != id) continue
            val meta = item.mediaMetadata
            val old = meta.artworkUri?.toString().orEmpty()
            val high = "hqdefault" in old || "maxres" in old || "sddefault" in old || "w544" in old
            val extras = android.os.Bundle(meta.extras ?: android.os.Bundle()).apply {
                if (song.durationSec > 0) putLong(PlaybackStateStore.EXTRA_DURATION, song.durationSec)
            }
            val art = if (high) song.highResThumbUrl else song.lowResThumbUrl
            if (art.isBlank()) continue
            player.replaceMediaItem(
                i,
                item.buildUpon().setMediaMetadata(meta.buildUpon().setArtworkUri(android.net.Uri.parse(art)).setExtras(extras).build()).build()
            )
        }
        val app = application as MusicApp
        serviceScope.launch(Dispatchers.IO) {
            runCatching { app.database.musicDao().setLook(id, song.lowResThumbUrl, song.highResThumbUrl, song.durationSec) }
                .onFailure { PlaybackDiagnostics.error("Copertina del brano per $id non salvata", it) }
        }
        PlaybackDiagnostics.log("Copertina e durata di $id dal brano ${song.id}")
    }

    override fun onDestroy() {
        PlaybackDiagnostics.log("servizio chiuso")
        tracker.flush()
        prefetchJob?.cancel()
        if (::crossfader.isInitialized) crossfader.shutdown()
        castBridge?.shutdown()
        castBridge = null
        savePosition()
        stopWaitingForNetwork()
        widgetUpdater?.stop((application as MusicApp).appScope)
        widgetUpdater = null
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
        // Media3 lascia la notifica "staccata" se il servizio era già fuori dal foreground:
        // senza sessione i suoi pulsanti non farebbero nulla, quindi la si toglie.
        NotificationManagerCompat.from(this).cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
    }

    /** Registra nel diario perché la musica si ferma o si inceppa. */
    private val diagnosticsListener = object : AnalyticsListener {
        private var bufferingSince = 0L

        override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                stopWatchingInterruption(if (playWhenReady) null else tr("pausa ({0})", reason))
            } else {
                watchInterruption()
            }
            val why = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "comando"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> tr("FOCUS AUDIO PERSO (altra app)")
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> tr("cuffie scollegate")
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remoto"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> tr("fine brano")
                Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> tr("sospeso troppo a lungo")
                else -> tr("motivo {0}", reason)
            }
            PlaybackDiagnostics.log("playWhenReady=$playWhenReady ($why) pos=${player.currentPosition}")
        }

        override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
            val why = when (playbackSuppressionReason) {
                Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "nessuna"
                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> tr("focus audio temporaneo (notifica/chiamata)")
                Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT -> tr("uscita audio non adatta")
                else -> tr("motivo {0}", playbackSuppressionReason)
            }
            PlaybackDiagnostics.log("sospensione: $why")
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            when (state) {
                Player.STATE_BUFFERING -> {
                    bufferingSince = System.currentTimeMillis()
                    if (player.playWhenReady) {
                        PlaybackDiagnostics.log("buffering pos=${player.currentPosition} buffer=${player.bufferedPosition}")
                    }
                }
                Player.STATE_READY -> if (bufferingSince > 0) {
                    PlaybackDiagnostics.log("pronto dopo ${System.currentTimeMillis() - bufferingSince} ms")
                    bufferingSince = 0
                }
                Player.STATE_ENDED -> PlaybackDiagnostics.log("coda finita")
                else -> Unit
            }
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: java.io.IOException,
            wasCanceled: Boolean
        ) {
            PlaybackDiagnostics.error("errore di caricamento (ExoPlayer riprova) byte=${loadEventInfo.bytesLoaded}", error)
        }

        override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
            PlaybackDiagnostics.log("brano ${mediaItem?.mediaId} (motivo $reason)")
        }
    }

    /**
     * ExoPlayer riprova da solo i caricamenti falliti mentre suona ciò che ha in buffer.
     * Default: 3 tentativi. Qui 10, con attesa 0..5 s, e nessun tentativo per i brani
     * che non si potranno mai riprodurre.
     */
    private class PatientLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(MIN_LOAD_RETRIES) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.any { it is UnplayableTrackException }) {
                return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    companion object {
        private const val PAUSE_TIMEOUT_MS = 5L * 60L * 1000L
        private const val CAR_DISCONNECT_GRACE_MS = 3_000L
        private const val MAX_CONSECUTIVE_ERRORS = 3
        private const val MAX_RECOVERY_ATTEMPTS = 4
        private const val MIN_LOAD_RETRIES = 10
        private const val POSITION_SAVE_INTERVAL_MS = 30_000L
        private const val PREFETCH_WINDOW_MS = 15_000L
    }
}
