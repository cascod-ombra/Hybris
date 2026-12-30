package com.hybris.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.hybris.app.data.download.OfflineDownloadManager
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.extractor.YouTubeStreamHeadersInterceptor
import com.hybris.app.data.importer.PlaylistImporter
import com.hybris.app.data.local.AppDatabase
import com.hybris.app.data.prefs.NetworkMonitor
import com.hybris.app.data.prefs.UserPreferencesRepository
import com.hybris.app.player.AudioCacheProvider
import com.hybris.app.data.innertube.InnerTubeClient
import com.hybris.app.data.innertube.InnerTubeConfigRepository
import com.hybris.app.data.stats.StatsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.player.PlaybackDiagnostics
import java.io.File
import java.util.concurrent.TimeUnit
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.Appearance
import com.hybris.app.ui.theme.IdleCover
import androidx.compose.ui.graphics.Color

class MusicApp : Application(), ImageLoaderFactory {
    private companion object {
        const val KEY_OPUS_ONLY = "opus_only_1_08"
        const val KEY_TWO_LEVELS = "two_levels_1_09"
    }


    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(YouTubeStreamHeadersInterceptor { innerTubeConfig })
            .build()
    }

    val prefsRepository: UserPreferencesRepository by lazy {
        UserPreferencesRepository(this)
    }

    val networkMonitor: NetworkMonitor by lazy {
        NetworkMonitor(this)
    }

    val database: AppDatabase by lazy {
        AppDatabase.getInstance(this)
    }

    /** Copertine delle playlist scelte a mano. */
    val playlistCovers: com.hybris.app.data.playlist.PlaylistCoverStore by lazy {
        com.hybris.app.data.playlist.PlaylistCoverStore(java.io.File(filesDir, "playlist_covers"))
    }

    /** I tuoi file audio (cartelle e file scelti dal telefono). */
    val personalFiles: com.hybris.app.data.personal.PersonalFiles by lazy {
        com.hybris.app.data.personal.PersonalFiles(this) { database.musicDao() }
    }

    /** Scope dell'applicazione per i lavori di avvio in background. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val json by lazy { InnerTubeClient.defaultJson() }

    val innerTubeConfig: InnerTubeConfigRepository by lazy {
        InnerTubeConfigRepository(this, json, BuildConfig.INNERTUBE_CONFIG_URL, BuildConfig.INNERTUBE_CONFIG_KEY)
    }

    val innerTube: InnerTubeClient by lazy {
        InnerTubeClient(okHttpClient, innerTubeConfig, json)
    }

    val extractor: YouTubeAudioExtractor by lazy {
        YouTubeAudioExtractor(
            innerTube, youTubeMusic,
            newPipe = com.hybris.app.data.extractor.NewPipeAudioFallback(okHttpClient),
            // Solo nelle build di prova: il file "force_newpipe" fa usare subito NewPipe.
            forceNewPipe = { BuildConfig.DEBUG && java.io.File(filesDir, "force_newpipe").exists() }
        )
    }

    val stats: StatsRepository by lazy {
        StatsRepository(database.statsDao())
    }

    val ytPlaylistSync: com.hybris.app.data.importer.YtPlaylistSync by lazy {
        com.hybris.app.data.importer.YtPlaylistSync(database.musicDao(), extractor, filesDir)
    }

    val playlistImporter: PlaylistImporter by lazy {
        PlaylistImporter(okHttpClient, extractor, database.musicDao()) { id, ids -> ytPlaylistSync.rememberBase(id, ids) }
    }

    /** Ricerca, pagine e radio di YouTube Music (client InnerTube WEB_REMIX). */
    val youTubeMusic: YouTubeMusicClient by lazy {
        YouTubeMusicClient(innerTube)
    }

    override fun onCreate() {
        super.onCreate()
        PlaybackDiagnostics.init(this)
        // Lingua prima di qualsiasi testo (anche notifiche del servizio).
        com.hybris.app.i18n.I18n.init(this)
        // Tema salvato prima del primo frame, così non si vede l'altro colore all'avvio.
        com.hybris.app.ui.theme.Appearance.loadAppTheme(this)
        if (HybrisThemeState.choice.adaptive) {
            val last = getSharedPreferences("adaptive_accent", MODE_PRIVATE).getInt("last_cover", 0)
            HybrisThemeState.cover = if (last == 0) IdleCover else Color(last)
        }
        appUpdater.start()
        cloud.start()
        // I tuoi file: nuovi file nelle cartelle seguite, file spariti.
        appScope.launch { if (personalFiles.index.value.sources.isNotEmpty()) personalFiles.rescan() }
        // All'avvio, in background e senza bloccare la UI: configurazione salvata, poi
        // config.json remoto (validato), poi pulizia degli URL scaduti.
        appScope.launch {
            // Limite della cache audio: applicato all'avvio e a ogni cambio nelle impostazioni.
            prefsRepository.settingsFlow
                .map { it.cacheLimitMb }
                .distinctUntilChanged()
                .collect { mb ->
                    runCatching { audioCacheProvider.setCacheLimitMb(mb) }
                        .onFailure { PlaybackDiagnostics.error("Limite cache non applicato", it) }
                }
        }
        appScope.launch {
            prefsRepository.settingsFlow
                .map { it.wifiOnlyHighResCovers }
                .distinctUntilChanged()
                .collect { wifiOnlyLargeCovers = it }
        }
        appScope.launch {
            // Playlist importate da YouTube: si allineano a quella online poco dopo l'avvio e poi
            // ogni mezz'ora finché il processo è vivo (una lettura per playlist, senza audio).
            kotlinx.coroutines.delay(20_000)
            while (true) {
                runCatching { ytPlaylistSync.syncAll() }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; PlaybackDiagnostics.error("Aggiornamento playlist YouTube", it) }
                kotlinx.coroutines.delay(com.hybris.app.data.importer.YtPlaylistSync.PERIOD_MS)
            }
        }
        appScope.launch {
            com.hybris.app.data.backup.LegacySyncCleanup.run(this@MusicApp)
            innerTubeConfig.loadSaved()
            innerTubeConfig.refresh(innerTube.http)
            val purged = audioCacheProvider.purgeExpiredUrls()
            if (purged > 0) PlaybackDiagnostics.log("URL scaduti eliminati dal database: $purged")
            // 1.08(beta): da qui solo Opus quando c'è; i brani già in cache in AAC si tolgono una volta.
            val migrations = getSharedPreferences("migrations", MODE_PRIVATE)
            if (!migrations.getBoolean(KEY_OPUS_ONLY, false)) {
                runCatching { audioCacheProvider.dropCachedAac() }
                    .onSuccess {
                        PlaybackDiagnostics.log("Solo Opus: $it brani in AAC tolti dalla cache audio")
                        migrations.edit().putBoolean(KEY_OPUS_ONLY, true).apply()
                    }
                    .onFailure { PlaybackDiagnostics.error("Pulizia AAC dalla cache non riuscita", it) }
            }
            if (!migrations.getBoolean(KEY_TWO_LEVELS, false)) {
                runCatching { audioCacheProvider.dropRetiredQuality() }
                    .onSuccess {
                        PlaybackDiagnostics.log("Due livelli: $it brani \"Bilanciato\" tolti dalla cache audio")
                        migrations.edit().putBoolean(KEY_TWO_LEVELS, true).apply()
                    }
                    .onFailure { PlaybackDiagnostics.error("Pulizia Bilanciato dalla cache non riuscita", it) }
            }
        }
    }

    val audioCacheProvider: AudioCacheProvider by lazy {
        AudioCacheProvider(this, okHttpClient, extractor, prefsRepository, database.streamUrlDao()).also { cache ->
            cache.onSwappedOffline = { id ->
                appScope.launch { offlineDownloadManager.redownloadSwapped(id, prefsRepository.getCurrentQuality()) }
            }
        }
    }

    /** Aggiornamento dell'app dalle GitHub Releases. */
    val appUpdater: com.hybris.app.data.update.AppUpdater by lazy {
        com.hybris.app.data.update.AppUpdater(this, okHttpClient, appScope)
    }

    /** Artisti seguiti e loro nuove uscite. */
    val releases: com.hybris.app.data.releases.ReleasesRepository by lazy {
        com.hybris.app.data.releases.ReleasesRepository(database.followDao(), youTubeMusic, appScope)
    }

    /** Testi (sincronizzati quando ci sono) da LRCLIB, salvati nel database. */
    val lyrics: com.hybris.app.data.lyrics.LyricsRepository by lazy {
        com.hybris.app.data.lyrics.LyricsRepository(okHttpClient, database.lyricsDao())
    }

    /** Album, anno e durate dei brani (ordinamento delle playlist). */
    val trackMeta: com.hybris.app.data.meta.TrackMetaRepository by lazy {
        com.hybris.app.data.meta.TrackMetaRepository(database.trackMetaDao(), youTubeMusic)
    }

    /** Backup della libreria su un file scelto dall'utente, e importazione. */
    val backup: com.hybris.app.data.backup.BackupRepository by lazy {
        com.hybris.app.data.backup.BackupRepository(this, database)
    }

    /** Connect & Sync con il PC sulla rete locale (comandi e libreria). */
    val connect: com.hybris.app.data.connect.ConnectManager by lazy {
        val dao = database.connectDao()
        com.hybris.app.data.connect.ConnectManager(
            scope = appScope,
            store = com.hybris.app.data.connect.ConnectStore(File(filesDir, "connect/pcs.json"), com.hybris.app.data.connect.KeystoreTokenCipher()),
            library = com.hybris.app.data.connect.ConnectLibrary(dao),
            discovery = com.hybris.app.data.connect.ConnectDiscovery(this),
            localChanges = dao.changes()
        )
    }

    /** Backup in una cartella a scelta (Storage Access Framework): nessun account, nessun server. */
    val cloud: com.hybris.app.data.cloud.CloudManager by lazy {
        com.hybris.app.data.cloud.CloudManager(
            scope = appScope,
            store = com.hybris.app.data.cloud.CloudStore(File(filesDir, "cloud/state.json")),
            open = { com.hybris.app.data.cloud.FolderTarget(this, android.net.Uri.parse(it)) },
            snapshot = { backup.snapshot() },
            decode = { com.hybris.app.data.backup.BackupRepository.decodeBytes(it) },
            importSnapshot = { backup.importSnapshot(it) },
            changes = database.connectDao().changes(),
            deviceName = listOf(android.os.Build.MANUFACTURER, android.os.Build.MODEL).joinToString(" ").trim().take(40),
            log = { PlaybackDiagnostics.log(it) },
            settings = {
                com.hybris.app.data.cloud.CloudFile.Settings(
                    // Il tema scelto, non quello che si vede: con "Segui il sistema" dipende dall'ora.
                    theme = HybrisThemeState.picked.key,
                    audioQuality = prefsRepository.getCurrentQuality().name,
                    hiddenHomeSections = Appearance.hiddenHomeSections
                )
            },
            applySettings = { (theme, quality, hidden) ->
                // true solo se qualcosa cambia davvero: altrimenti il ripristino non dice "impostazioni".
                var changed = false
                if (hidden != null && hidden != Appearance.hiddenHomeSections) {
                    kotlinx.coroutines.withContext(Dispatchers.Main) { Appearance.saveHiddenHomeSections(this@MusicApp, hidden) }
                    changed = true
                }
                com.hybris.app.ui.theme.HybrisThemeChoice.fromRestoreKey(theme, HybrisThemeState.picked)
                    ?.takeIf { it != HybrisThemeState.picked }
                    ?.let { c ->
                        kotlinx.coroutines.withContext(Dispatchers.Main) { com.hybris.app.ui.theme.Appearance.setAppTheme(this@MusicApp, c) }
                        changed = true
                    }
                com.hybris.app.model.AudioQuality.entries.firstOrNull { it.name == quality }
                    ?.takeIf { it != prefsRepository.getCurrentQuality() }
                    ?.let { prefsRepository.setAudioQuality(it); changed = true }
                changed
            }
        )
    }

    val offlineDownloadManager: OfflineDownloadManager by lazy {
        OfflineDownloadManager(this, okHttpClient, extractor, database.musicDao())
    }

    /** Coil: cache disco 100 MB, niente crossfade, dimensione decisa dal componente UI. */
    /** "Copertine grandi solo su Wi-Fi", letto dalle impostazioni (vedi onCreate). */
    @Volatile private var wifiOnlyLargeCovers = true

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .components {
                add(com.hybris.app.data.images.CoverSizeInterceptor {
                    !wifiOnlyLargeCovers || networkMonitor.isOnUnmeteredWifi()
                })
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "cover_cache"))
                    .maxSizeBytes(100L * 1024L * 1024L)
                    .build()
            }
            .crossfade(false)
            .respectCacheHeaders(false)
            .build()
}
