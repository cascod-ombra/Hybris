package com.hybris.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.prefs.UserPreferencesRepository
import com.hybris.app.model.AudioQuality
import com.hybris.app.data.innertube.InnerTubeUnplayableException
import com.hybris.app.data.local.StreamUrlDao
import com.hybris.app.data.local.StreamUrlEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Catena di sorgenti dati:
 *   DefaultDataSource  ──file://──▶ brani offline (0 byte di rete)
 *          │
 *          └─yt://──▶ CacheDataSource (SimpleCache LRU 0–2048 MB, chiave = URI virtuale stabile)
 *                     (a 0 MB si salta: YtDataSource diretto, l'audio resta nel buffer in RAM del player)
 *                          └─▶ YtDataSource (yt:// → URL googlevideo, rinnovato su 403/410)
 *                                   │  URL: memoria → Room (con scadenza) → InnerTube
 *                                   └─▶ OkHttpDataSource
 *
 * La chiave di cache è l'URI virtuale `yt://audio/<id>?q=<qualità>`, quindi non dipende
 * dalla scadenza degli URL di YouTube: un brano già ascoltato non consuma più rete.
 */
@OptIn(UnstableApi::class)
class AudioCacheProvider(
    context: Context,
    okHttpClient: OkHttpClient,
    private val extractor: YouTubeAudioExtractor,
    private val prefs: UserPreferencesRepository,
    private val urlDao: StreamUrlDao
) {
    companion object {
        private const val DEFAULT_URL_TTL_MS = 4L * 60L * 60L * 1000L
        private const val EXPIRY_SAFETY_MS = 10L * 60L * 1000L
        private const val MAX_URL_REFRESHES = 2
        /** Un 403 su un URL più giovane di così indica un client bloccato, non un URL scaduto. */
        private const val FRESH_URL_MS = 30L * 60L * 1000L
        private const val PREFETCH_SKIP_CACHED_BYTES = 512L * 1024L
        const val SCHEME = "yt"
        /** Metadato della cache: ID da cui viene l'audio salvato (il brano, se ha sostituito il videoclip). */
        private const val META_SRC = "hybris-src"

        fun buildUri(videoId: String, quality: AudioQuality): Uri =
            Uri.parse("$SCHEME://audio/$videoId?q=${quality.name}")
    }

    private val appContext = context.applicationContext
    val cacheDir = File(appContext.cacheDir, "media_audio_cache")

    /** Limite scelto nelle impostazioni (0–2048 MB): si può cambiare con l'app aperta. */
    private val evictor = AdjustableLruEvictor()

    /** Limite in MB, null finché le impostazioni non sono state lette. */
    @Volatile private var limitMb: Int? = null

    /**
     * A 0 MB niente disco: si decide a ogni apertura di una sorgente, quindi il cambio vale già
     * per la prossima richiesta del brano in ascolto. Se il limite non è ancora noto (primi
     * istanti dopo l'avvio) lo si legge dalle preferenze: meglio un'attesa breve che scrivere
     * su disco con la cache spenta. Bloccante: si chiama dal thread di caricamento.
     */
    fun diskCacheEnabled(): Boolean =
        (limitMb ?: runCatching { runBlocking { prefs.settingsFlow.first().cacheLimitMb } }.getOrDefault(1)) > 0

    val simpleCache: SimpleCache by lazy {
        val dbProvider = StandaloneDatabaseProvider(appContext)
        SimpleCache(cacheDir, evictor, dbProvider)
    }

    /** Applica il limite e, se è sceso, elimina subito i brani ascoltati meno di recente. Bloccante. */
    fun setCacheLimitMb(mb: Int) {
        limitMb = mb
        val bytes = mb.toLong() * 1024L * 1024L
        if (evictor.maxBytes == bytes) return
        evictor.setMaxBytes(bytes, simpleCache)
        // A 0 MB l'evictor ha già tolto tutte le parti finite; si tolgono anche le chiavi rimaste.
        if (mb == 0) clearCache()
        PlaybackDiagnostics.log("Limite cache audio: $mb MB (in uso ${simpleCache.cacheSpace / (1024 * 1024)} MB)")
    }

    private data class ResolvedUrl(val url: String, val expiresAt: Long, val resolvedAt: Long)

    /** URL già risolti: evita una nuova estrazione a ogni richiesta Range/seek. */
    private val resolvedUrls = ConcurrentHashMap<String, ResolvedUrl>()

    private val dbExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val okHttpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)

    /**
     * yt:// → URL googlevideo, con rinnovo trasparente: se il server risponde 403/410/404
     * (URL scaduto, cambio di rete Wi-Fi↔4G che cambia IP) si estrae un URL nuovo e si
     * riapre nello stesso open(), senza che il player veda l'errore.
     */
    private inner class YtDataSource(
        private val upstream: HttpDataSource,
        private val gated: Boolean,
        private val writesToCache: Boolean = true
    ) : DataSource {
        override fun addTransferListener(transferListener: TransferListener) =
            upstream.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri
            if (uri.scheme != SCHEME) return upstream.open(dataSpec)

            val videoId = uri.lastPathSegment ?: throw IOException("Video ID mancante: $uri")
            val quality = uri.getQueryParameter("q")
                ?.let { AudioQuality.parse(it) }
                ?: runBlocking { prefs.getCurrentQuality() }
            // Riproduzione: un brano che non è quello corrente si apre solo negli ultimi 15 s.
            if (gated) NextTrackGate.awaitTurn(videoId)

            var attempt = 0
            var rejectedMime: String? = null
            while (true) {
                val url = resolveStreamUrl(videoId, quality)
                // A metà brano un altro client può dare un altro formato (Opus → AAC): i byte non
                // combaciano con quelli già letti. Si butta la cache e il brano riparte da capo
                // sulla stessa posizione (recupero automatico del player).
                if (dataSpec.position > 0L) {
                    val key = dataSpec.key ?: uri.toString()
                    val mime = mimeOfUrl(url)
                    val before = rejectedMime ?: cachedMime(key)
                    if (mime != null && before != null && mime != before) {
                        runCatching { simpleCache.removeResource(key) }
                        PlaybackDiagnostics.log("$videoId: formato cambiato a metà ($before → $mime), riparto dalla stessa posizione")
                        // ParserException e non IOException: ExoPlayer non deve riprovare dallo stesso byte.
                        throw ParserException.createForMalformedContainer("Formato audio cambiato", null)
                    }
                }
                try {
                    val length = upstream.open(withRangeHeader(dataSpec.withUri(Uri.parse(url))))
                    if (writesToCache) markSource(dataSpec.key ?: uri.toString(), extractor.audioSource(videoId))
                    openedId = videoId; openedAt = System.currentTimeMillis(); bytesRead = 0L; startByte = dataSpec.position
                    return length
                } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    runCatching { upstream.close() }
                    val refreshable = e.responseCode == 403 || e.responseCode == 410 || e.responseCode == 404
                    if (!refreshable || attempt >= MAX_URL_REFRESHES) throw e
                    attempt++
                    rejectedMime = mimeOfUrl(url)
                    val u = Uri.parse(url)
                    val sent = e.dataSpec.httpRequestHeaders.keys.joinToString(",")
                    PlaybackDiagnostics.log(
                        "HTTP ${e.responseCode} su $videoId (byte ${dataSpec.position}): nuovo URL, tentativo $attempt" +
                            " | c=${u.getQueryParameter("c")} itag=${u.getQueryParameter("itag")} ip=${u.getQueryParameter("ip")}" +
                            " pot=${u.getQueryParameter("pot") != null} n=${u.getQueryParameter("n") != null} intestazioni=$sent" +
                            " risposta=${e.responseBody.take(120).toByteArray().toString(Charsets.UTF_8).replace('\n', ' ')}"
                    )
                    // Un URL appena dato e già rifiutato non è scaduto: il client va cambiato.
                    if (e.responseCode == 403) {
                        val fresh = resolvedUrls.values.firstOrNull { it.url == url }
                        if (fresh != null && System.currentTimeMillis() - fresh.resolvedAt < FRESH_URL_MS) extractor.onStreamRejected(url, fresh.resolvedAt)
                    }
                    invalidate(videoId)
                    // Dal secondo rifiuto si butta anche l'audio in cache di questo brano: su un
                    // telefono (28/11) tutti i client davano 403 finché la cache non si è svuotata.
                    if (attempt >= 2) runCatching { simpleCache.removeResource(dataSpec.key ?: uri.toString()) }
                }
            }
        }

        /**
         * googlevideo rallenta a ~17 KB/s (circa 140 kbps) le richieste SENZA intestazione Range,
         * cioè proprio quelle che ExoPlayer fa quando apre un brano dall'inizio: sotto i 128/160 kbps
         * dell'audio, quindi il brano si blocca finché non è in cache. Con Range, anche aperto
         * ("bytes=0-"), il server risponde a piena velocità. Le richieste con offset o lunghezza
         * hanno già il loro Range, messo da Media3.
         */
        private fun withRangeHeader(spec: DataSpec): DataSpec =
            if (spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong() &&
                spec.httpRequestHeaders.keys.none { it.equals("Range", ignoreCase = true) }
            ) spec.withAdditionalHeaders(mapOf("Range" to "bytes=0-")) else spec

        // Diagnostica: velocità reale della rete per ogni richiesta (byte letti / tempo da apertura a chiusura).
        private var openedId: String? = null
        private var openedAt = 0L
        private var bytesRead = 0L
        private var startByte = 0L

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = upstream.read(buffer, offset, length)
            if (n > 0) bytesRead += n
            return n
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            val id = openedId
            if (id != null && bytesRead >= 64 * 1024) {
                val ms = (System.currentTimeMillis() - openedAt).coerceAtLeast(1)
                PlaybackDiagnostics.log("rete $id: ${bytesRead / 1024} KB da byte $startByte in $ms ms = ${bytesRead / ms} KB/s")
            }
            openedId = null
            upstream.close()
        }
    }


    /**
     * URL del brano: memoria → database Room (se non scaduto) → nuova estrazione InnerTube.
     * Bloccante: va chiamata da un thread di caricamento o di I/O, mai dal thread UI.
     */
    private fun resolveStreamUrl(videoId: String, quality: AudioQuality): String {
        val key = "$videoId|${quality.name}"
        resolvedUrls[key]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.url }
        // Pre-fetch e caricamento possono chiedere lo stesso brano insieme: una sola estrazione.
        return synchronized(resolveLocks.getOrPut(key) { Any() }) { resolveLocked(videoId, quality, key) }
    }

    private val resolveLocks = ConcurrentHashMap<String, Any>()

    private fun resolveLocked(videoId: String, quality: AudioQuality, key: String): String {
        val now = System.currentTimeMillis()
        resolvedUrls[key]?.takeIf { it.expiresAt > now }?.let { return it.url }
        runCatching { urlDao.getValid(videoId, quality.name, now) }.getOrNull()?.let { saved ->
            resolvedUrls[key] = ResolvedUrl(saved.url, saved.expiresAt, saved.createdAt)
            PlaybackDiagnostics.log("URL per $videoId dal database (scade tra ${(saved.expiresAt - now) / 60_000} min)")
            return saved.url
        }

        val started = System.currentTimeMillis()
        val stream = try {
            extractor.extractBestAudioStreamBlocking(videoId, quality)
        } catch (e: InnerTubeUnplayableException) {
            // Video privato, rimosso, bloccato per età/paese: riprovare non serve.
            throw UnplayableTrackException(e.message ?: "Brano non disponibile", e)
        } catch (e: IOException) {
            PlaybackDiagnostics.error("Estrazione $videoId fallita", e)
            throw e
        } catch (e: Exception) {
            PlaybackDiagnostics.error("Estrazione $videoId fallita", e)
            throw IOException("Estrazione audio non riuscita: ${e.message}", e)
        }
        PlaybackDiagnostics.log("URL per $videoId da ${stream.source}: ${stream.bitrateKbps} kbps ${stream.extension} in ${System.currentTimeMillis() - started} ms")
        val expireParam = Uri.parse(stream.url).getQueryParameter("expire")?.toLongOrNull()
        val expiresAt = when {
            expireParam != null -> expireParam * 1000L - EXPIRY_SAFETY_MS
            stream.expiresInSeconds > 0 -> now + stream.expiresInSeconds * 1000L - EXPIRY_SAFETY_MS
            else -> now + DEFAULT_URL_TTL_MS
        }
        resolvedUrls[key] = ResolvedUrl(stream.url, expiresAt, now)
        runCatching {
            urlDao.upsert(
                StreamUrlEntity(
                    videoId = videoId, quality = quality.name, url = stream.url,
                    mimeType = stream.mimeType, extension = stream.extension,
                    bitrateKbps = stream.bitrateKbps, expiresAt = expiresAt, createdAt = now
                )
            )
        }
        return stream.url
    }

    /**
     * Pre-fetching: prepara l'URL del brano successivo (memoria + Room) senza scaricare audio.
     * Restituisce true se è servita una nuova estrazione. Bloccante: chiamare su Dispatchers.IO.
     */
    fun prefetch(videoId: String, quality: AudioQuality): Boolean {
        val key = "$videoId|${quality.name}"
        val now = System.currentTimeMillis()
        if (resolvedUrls[key]?.let { it.expiresAt > now } == true) return false
        if (runCatching { urlDao.getValid(videoId, quality.name, now) }.getOrNull() != null) return false
        // Se è già quasi tutto in cache audio non serve nemmeno l'URL.
        if (simpleCache.getCachedBytes(buildUri(videoId, quality).toString(), 0, Long.MAX_VALUE) > PREFETCH_SKIP_CACHED_BYTES) return false
        resolveStreamUrl(videoId, quality)
        return true
    }

    /**
     * Passaggio a "sempre Opus" (1.08(beta)), una volta sola: toglie dalla cache audio i brani
     * salvati in AAC (file MP4: "ftyp" nei byte 4–8) e dal database i loro URL, così al
     * prossimo ascolto arrivano in Opus. I download offline non si toccano. Bloccante.
     */
    fun dropCachedAac(): Int {
        var removed = 0
        val head = ByteArray(8)
        simpleCache.keys.toList().forEach { key ->
            if (!key.startsWith("$SCHEME://")) return@forEach
            val first = simpleCache.getCachedSpans(key).firstOrNull { it.position == 0L && it.isCached } ?: return@forEach
            val file = first.file ?: return@forEach
            val isMp4 = runCatching {
                file.inputStream().use { it.read(head) == head.size } && String(head, 4, 4, Charsets.US_ASCII) == "ftyp"
            }.getOrDefault(false)
            if (isMp4 && runCatching { simpleCache.removeResource(key) }.isSuccess) removed++
        }
        resolvedUrls.clear()
        runCatching { urlDao.deleteAac() }
        return removed
    }

    /**
     * 1.09(beta), una volta sola: "Bilanciato" non esiste più. I brani in cache con quella
     * qualità non verrebbero più letti (la chiave è l'URI con ?q=), quindi si tolgono subito
     * per liberare spazio invece di aspettare che escano da soli. Bloccante.
     */
    fun dropRetiredQuality(): Int {
        var removed = 0
        simpleCache.keys.toList().forEach { key ->
            if (key.startsWith("$SCHEME://") && key.endsWith("q=BALANCED") &&
                runCatching { simpleCache.removeResource(key) }.isSuccess
            ) removed++
        }
        resolvedUrls.keys.removeAll { it.endsWith("|BALANCED") }
        return removed
    }

    /** Elimina dal database gli URL scaduti (chiamata all'avvio, in background). */
    fun purgeExpiredUrls(): Int = runCatching { urlDao.purgeExpired(System.currentTimeMillis()) }.getOrDefault(0)

    /** Da chiamare dopo un HTTP 403/410: l'URL è scaduto o legato a un altro IP. */
    fun invalidate(videoId: String) {
        resolvedUrls.keys.removeAll { it.startsWith("$videoId|") }
        // Room non si può usare sul thread principale: lì si cancella in background.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            dbExecutor.execute { runCatching { urlDao.delete(videoId) } }
        } else {
            runCatching { urlDao.delete(videoId) }
        }
    }

    private fun mimeOfUrl(url: String): String? = runCatching { Uri.parse(url).getQueryParameter("mime") }.getOrNull()

    /** Formato dell'inizio del brano in cache ("ftyp" = MP4/AAC), null se l'inizio non c'è. */
    private fun cachedMime(key: String): String? {
        val file = simpleCache.getCachedSpans(key).firstOrNull { it.position == 0L && it.isCached }?.file ?: return null
        val head = ByteArray(8)
        return runCatching {
            if (file.inputStream().use { it.read(head) } != head.size) null
            else if (String(head, 4, 4, Charsets.US_ASCII) == "ftyp") "audio/mp4" else "audio/webm"
        }.getOrNull()
    }

    private fun markSource(key: String, src: String) {
        runCatching { simpleCache.applyContentMetadataMutations(key, ContentMetadataMutations().set(META_SRC, src)) }
    }

    private val swapChecked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Chiamato quando un download offline ha l'audio del videoclip: lo riscarica col brano. */
    var onSwappedOffline: ((String) -> Unit)? = null

    /**
     * Prima di aprire un brano già salvato (cache, URL nel database o file offline) con l'audio
     * del video stesso, controlla se il video va sostituito dal brano (una richiesta di pochi KB,
     * una volta per brano a sessione; senza rete si suona quello che c'è). Se sì, l'audio
     * vecchio si scarta: la cache e l'URL si buttano, l'offline si suona dalla rete e si riscarica.
     */
    private inner class SwapCheckDataSource(private val inner: DataSource) : DataSource by inner {
        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri
            if (uri.scheme == SCHEME) {
                val videoId = uri.lastPathSegment
                if (videoId != null) checkStream(videoId, dataSpec.key ?: uri.toString())
            } else if (uri.scheme == "file") {
                val name = uri.lastPathSegment.orEmpty()
                val videoId = name.substringBeforeLast('.')
                if (!videoId.contains('~') && videoId.isNotEmpty() && uri.path?.contains("/offline_audio/") == true &&
                    runCatching { extractor.swapFor(videoId) }.getOrNull() != null
                ) {
                    val quality = runBlocking { prefs.getCurrentQuality() }
                    PlaybackDiagnostics.log("$videoId: il download offline ha l'audio del videoclip, suono il brano e lo riscarico")
                    onSwappedOffline?.invoke(videoId)
                    return inner.open(dataSpec.withUri(buildUri(videoId, quality)))
                }
            }
            return inner.open(dataSpec)
        }

        private fun checkStream(videoId: String, key: String) {
            // Una volta per brano e processo: prima si ripeteva a ogni nuovo tentativo di apertura,
            // e scartava di nuovo l'URL del brano appena risolto (che sta sotto lo stesso ID).
            if (!swapChecked.add(videoId)) return
            val src = simpleCache.getContentMetadata(key).get(META_SRC, null as String?)
            if (src != null && src != videoId) return
            val quality = Uri.parse(key).getQueryParameter("q") ?: return
            val stored = simpleCache.getCachedBytes(key, 0, Long.MAX_VALUE) > 0 ||
                resolvedUrls.containsKey("$videoId|$quality") ||
                runCatching { urlDao.getValid(videoId, quality, System.currentTimeMillis()) }.getOrNull() != null
            if (!stored) return
            val song = runCatching { extractor.swapFor(videoId) }.getOrNull() ?: return
            PlaybackDiagnostics.log("$videoId: l'audio salvato è del videoclip, lo scarto per il brano $song")
            runCatching { simpleCache.removeResource(key) }
            invalidate(videoId)
        }
    }

    /** [gatedForPlayback] = true solo per il player; i download non aspettano nessuno. */
    fun createSmartDataSourceFactory(gatedForPlayback: Boolean = false): DataSource.Factory {
        val cacheFactory = CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory { YtDataSource(okHttpDataSourceFactory.createDataSource(), gatedForPlayback) }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val direct = DataSource.Factory { YtDataSource(okHttpDataSourceFactory.createDataSource(), gatedForPlayback, writesToCache = false) }
        // DefaultDataSource gestisce da sé file:// e delega gli schemi sconosciuti (yt://) alla
        // cache, oppure direttamente alla rete se la cache è a 0 MB.
        val base = DefaultDataSource.Factory(appContext) { DiskOrDirectDataSource(cacheFactory, direct) }
        return if (gatedForPlayback) DataSource.Factory { SwapCheckDataSource(base.createDataSource()) } else base
    }

    /** Sceglie cache o rete diretta all'apertura, non alla creazione: così il limite vale subito. */
    private inner class DiskOrDirectDataSource(
        private val cached: DataSource.Factory,
        private val direct: DataSource.Factory
    ) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            current?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val source = (if (diskCacheEnabled()) cached else direct).createDataSource()
            listeners.forEach(source::addTransferListener)
            current = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            (current ?: throw IOException("Sorgente non aperta")).read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            val c = current
            current = null
            c?.close()
        }
    }

    /** Byte occupati in cache. Bloccante: chiamare da un thread di I/O. */
    fun cacheUsageBytes(): Long = simpleCache.cacheSpace

    /** Svuota la cache audio (le parti in riproduzione restano bloccate e vengono saltate). */
    fun clearCache() {
        simpleCache.keys.toList().forEach { key ->
            runCatching { simpleCache.removeResource(key) }
        }
    }
}

/** Il brano non si potrà mai riprodurre (privato, rimosso, bloccato): si salta senza riprovare. */
class UnplayableTrackException(message: String, cause: Throwable) : IOException(message, cause)
