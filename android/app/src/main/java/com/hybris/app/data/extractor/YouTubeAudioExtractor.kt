package com.hybris.app.data.extractor

import com.hybris.app.data.innertube.InnerTubeAudioFormat
import com.hybris.app.data.innertube.InnerTubeClient
import com.hybris.app.data.innertube.InnerTubeClientConfig
import com.hybris.app.data.innertube.InnerTubeHttpException
import com.hybris.app.data.innertube.InnerTubePlayerResult
import com.hybris.app.data.innertube.InnerTubeRole
import com.hybris.app.data.innertube.InnerTubeUnplayableException
import com.hybris.app.data.innertube.PlayerClientRotation
import com.hybris.app.player.PlaybackDiagnostics
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.model.AudioQuality
import com.hybris.app.model.ResolvedAudioStream
import com.hybris.app.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

data class ExtractedYouTubePlaylist(
    val title: String,
    val tracks: List<Track>,
    val skipped: List<com.hybris.app.model.SkippedImport> = emptyList()
)

/** Esito della prova dei client InnerTube su un brano. */
sealed class ChainOutcome {
    data class Found(val stream: ResolvedAudioStream, val client: InnerTubeClientConfig) : ChainOutcome()

    /**
     * Nessun client ha dato audio. [unplayableReason] è il motivo se TUTTI i client hanno
     * detto che il brano non è riproducibile (privato, rimosso…): lì riprovare non serve.
     */
    data class Failed(val unplayableReason: String?, val reasons: List<String>) : ChainOutcome()
}

/**
 * Estrazione audio e ricerca sul client InnerTube in Kotlin (Ktor). Per l'audio si provano
 * in ordine i client della catena (ricordando quello che ha funzionato); solo se nessuno
 * va si passa a NewPipeExtractor, l'ultima riserva.
 */
class YouTubeAudioExtractor(
    private val innerTube: InnerTubeClient,
    private val music: YouTubeMusicClient,
    private val newPipe: NewPipeAudioFallback? = null,
    /** Solo per le prove (build debug): salta InnerTube e usa subito NewPipe. */
    private val forceNewPipe: () -> Boolean = { false },
    val rotation: PlayerClientRotation = PlayerClientRotation()
) {
    /** Chi ha dato l'ultimo URL audio (client InnerTube o NewPipe), per le impostazioni. */
    @Volatile var lastSource: String? = null
        private set

    suspend fun searchTracks(query: String, maxResults: Int = 20): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanQuery = query.trim()
                require(cleanQuery.isNotEmpty()) { "Scrivi qualcosa da cercare" }
                music.searchSongs(cleanQuery, maxResults)
            }
        }

    /** Playlist YouTube o YouTube Music completa (a pagine di 100), fino a [maxTracks]. */
    suspend fun extractYouTubePlaylist(
        playlistUrl: String,
        maxTracks: Int = Int.MAX_VALUE,
        onPageFetched: (playlistName: String, countSoFar: Int) -> Unit = { _, _ -> }
    ): Result<ExtractedYouTubePlaylist> = withContext(Dispatchers.IO) {
        runCatching {
            val listId = playlistIdFromUrl(playlistUrl)
            val tracks: List<Track>
            val title: String
            var skipped = emptyList<com.hybris.app.model.SkippedImport>()
            if (listId.startsWith("RD")) {
                // I Mix sono radio generate da un brano: si usa il video di partenza.
                val seed = videoIdFromUrl(playlistUrl)
                    ?: throw IllegalArgumentException("Per un Mix serve il link con il brano (v=…)")
                tracks = music.radio(seed).take(maxTracks)
                title = "Mix"
                onPageFetched(title, tracks.size)
            } else {
                val page = music.playlist(listId, maxTracks = maxTracks, onProgress = onPageFetched)
                tracks = page.tracks
                title = page.title.ifBlank { "Playlist YouTube" }
                skipped = page.skipped
            }
            if (tracks.isEmpty()) throw IOException("La playlist è vuota o privata")
            ExtractedYouTubePlaylist(title, tracks, skipped)
        }
    }

    /**
     * Sceglie il solo flusso audio (mai video) più vicino al bitrate richiesto.
     * Chiamata bloccante: va eseguita su un thread di I/O o di caricamento Media3.
     */
    fun extractBestAudioStreamBlocking(videoId: String, quality: AudioQuality): ResolvedAudioStream =
        runBlocking(Dispatchers.IO) { extractBestAudioStream(videoId, quality) }

    /** Videoclip sostituiti dal brano di YouTube Music (vedi SongSwap.kt). */
    private val songSwap = SongSwap(
        info = { music.videoInfo(it) },
        searchSongs = { music.searchSongs(it, 10) },
        log = { PlaybackDiagnostics.log(it) }
    )

    /** ID da cui arriva l'audio di [videoId]: il brano che sostituisce il videoclip, o lui stesso. */
    fun audioSource(videoId: String): String = songSwap.known(videoId)?.ifEmpty { null } ?: videoId

    /**
     * Il brano che sostituisce il videoclip [videoId], controllato adesso se non si sa ancora
     * (null se resta il video o senza rete). Bloccante: thread di I/O o di caricamento.
     */
    fun swapFor(videoId: String): String? =
        songSwap.known(videoId)?.ifEmpty { null } ?: if (songSwap.known(videoId) != null) null
        else runBlocking(Dispatchers.IO) { songSwap.lookup(videoId) }

    /**
     * Audio di [videoId]; se è un videoclip, quello del brano corrispondente. La prima volta il
     * tipo si controlla mentre si risolve il video, così i brani normali non aspettano niente.
     */
    suspend fun extractBestAudioStream(videoId: String, quality: AudioQuality): ResolvedAudioStream =
        extractWithSwap(videoId, quality).also {
            // Ricordato per ID in coda: vale poi anche per lo stesso brano in cache o offline.
            com.hybris.app.player.Loudness.remember(videoId, it.loudnessDb)
        }

    private suspend fun extractWithSwap(videoId: String, quality: AudioQuality): ResolvedAudioStream {
        songSwap.known(videoId)?.let { return extractSource(it.ifEmpty { videoId }, quality) }
        return kotlinx.coroutines.coroutineScope {
            val check = async { songSwap.lookup(videoId) }
            val original: Result<ResolvedAudioStream> = try {
                Result.success(extractSource(videoId, quality))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            val song = check.await() ?: return@coroutineScope original.getOrThrow()
            try {
                extractSource(song, quality)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaybackDiagnostics.log("Il brano $song al posto di $videoId non va (${e.message}): tengo il video")
                original.getOrThrow()
            }
        }
    }

    private suspend fun extractSource(videoId: String, quality: AudioQuality): ResolvedAudioStream {
        // Il server audio ha rifiutato da poco tutti i client: si prova subito NewPipe, invece di tornare da loro.
        if (newPipe != null && !forceNewPipe() && !rotation.isPenalized(NewPipeAudioFallback.SOURCE) &&
            innerTube.config.playerChain.all { rotation.isStreamRejected(it.clientName) }
        ) {
            try {
                return fromNewPipe(newPipe, videoId, quality)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                rotation.penalize(NewPipeAudioFallback.SOURCE, PlayerClientRotation.PENALTY_LOGIN_MS)
                PlaybackDiagnostics.log("NewPipe senza audio per $videoId (${e.message}): riprovo i client")
            }
        }
        val outcome = if (forceNewPipe()) {
            ChainOutcome.Failed(null, listOf("InnerTube saltato (prova NewPipe)"))
        } else {
            val config = innerTube.config
            val outcome = resolveWithChain(
                videoId, quality, rotation.order(config.playerChain), rotation,
                fetch = { c -> innerTube.player(videoId, c) },
                renewVisitor = { c ->
                    PlaybackDiagnostics.log("${c.clientName}: LOGIN_REQUIRED, rinnovo la sessione e riprovo")
                    innerTube.invalidateVisitor(c.clientName)
                }
            )
            // La configurazione remota si giudica solo sui client che nomina lei.
            val published = config.players.ifEmpty { listOf(config.player) }.map { it.clientName }.toSet()
            when {
                outcome is ChainOutcome.Found && outcome.client.clientName in published ->
                    innerTube.reportSuccess(InnerTubeRole.PLAYER)
                outcome is ChainOutcome.Failed && outcome.unplayableReason != null -> Unit
                else -> innerTube.reportFailure(InnerTubeRole.PLAYER, videoId)
            }
            outcome
        }
        if (outcome is ChainOutcome.Found) {
            lastSource = outcome.stream.source
            return outcome.stream
        }
        outcome as ChainOutcome.Failed
        PlaybackDiagnostics.log("Client InnerTube senza audio per $videoId: ${outcome.reasons.joinToString("; ")}")
        // Se tutti i client dicono che il brano non esiste, NewPipe direbbe lo stesso.
        outcome.unplayableReason?.let { throw InnerTubeUnplayableException(it) }
        val fallback = newPipe ?: throw IOException("Nessun client ha dato l'audio: ${outcome.reasons.joinToString("; ")}")
        return try {
            fromNewPipe(fallback, videoId, quality)
        } catch (e: NewPipeUnavailableException) {
            throw InnerTubeUnplayableException(e.message ?: "Brano non disponibile")
        }
    }

    private fun fromNewPipe(fallback: NewPipeAudioFallback, videoId: String, quality: AudioQuality): ResolvedAudioStream =
        fallback.extract(videoId, quality).also {
            lastSource = it.source
            lastNewPipeUrl = it.url
            PlaybackDiagnostics.log("Audio per $videoId da NewPipe (ultima riserva)")
        }

    /** NewPipe usa client suoi (parametro `c=` dell'URL): i suoi rifiuti non riguardano la catena. */
    @Volatile private var lastNewPipeUrl: String? = null

    /**
     * Un URL dato da un client è stato rifiutato dal server audio (403) pochi minuti dopo:
     * non è scaduto. Prima si rinnova la sessione (visitorData) del client; se il server rifiuta
     * anche la nuova, il client si mette in castigo. Bloccante: thread di caricamento.
     */
    fun onStreamRejected(url: String, resolvedAt: Long) {
        if (url == lastNewPipeUrl) {
            rotation.penalizeStream(NewPipeAudioFallback.SOURCE)
            PlaybackDiagnostics.log("Il server audio rifiuta anche l'URL di NewPipe")
            return
        }
        val client = clientOfUrl(url) ?: return
        when (rotation.onStreamRejected(client, resolvedAt)) {
            PlayerClientRotation.RejectAction.RENEW_VISITOR -> {
                runBlocking { innerTube.invalidateVisitor(client) }
                PlaybackDiagnostics.log("Il server audio rifiuta gli URL di $client: rinnovo la sessione")
            }
            PlayerClientRotation.RejectAction.STALE_URL ->
                PlaybackDiagnostics.log("URL di $client vecchio rifiutato: ne chiedo uno nuovo")
            PlayerClientRotation.RejectAction.PENALIZE ->
                PlaybackDiagnostics.log("Il server audio rifiuta ancora gli URL di $client: passo al client successivo")
        }
    }

    companion object {
        /**
         * Prova i client in ordine. Gli errori di rete e il 429 si propagano subito (cambiare
         * client non servirebbe); i rifiuti di un singolo client fanno passare al successivo.
         */
        suspend fun resolveWithChain(
            videoId: String,
            quality: AudioQuality,
            chain: List<InnerTubeClientConfig>,
            rotation: PlayerClientRotation,
            fetch: suspend (InnerTubeClientConfig) -> InnerTubePlayerResult,
            renewVisitor: suspend (InnerTubeClientConfig) -> Unit = {}
        ): ChainOutcome {
            val reasons = mutableListOf<String>()
            var unplayable: String? = null
            var allUnplayable = true
            // Un client che dà solo AAC resta di riserva: si continua a cercare l'Opus negli altri,
            // e l'AAC si usa solo se nessuno lo offre o se la ricerca si interrompe per la rete.
            var aacFallback: ChainOutcome.Found? = null
            fun useFallback(f: ChainOutcome.Found): ChainOutcome.Found = f.also { rotation.success(it.client.clientName) }
            for (c in chain) {
                val name = c.clientName
                // I client in castigo stanno in fondo: se c'è già un AAC di riserva si suona
                // quello, invece di tornare all'Opus di un client che il server ha appena rifiutato.
                if (aacFallback != null && rotation.isPenalized(name)) break
                val result = try {
                    val first = fetch(c)
                    // LOGIN_REQUIRED: di solito la sessione (visitorData) non vale più. Se ne chiede
                    // una nuova e si riprova subito lo stesso client, prima di passare oltre.
                    if (first.status == "LOGIN_REQUIRED" && rotation.mayRenewVisitor(name)) {
                        renewVisitor(c)
                        fetch(c)
                    } else first
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: InnerTubeHttpException) {
                    if (e.code !in 400..499) {
                        aacFallback?.let { return useFallback(it) }
                        throw e
                    }
                    rotation.penalize(name, PlayerClientRotation.PENALTY_REJECTED_MS)
                    reasons += "$name: HTTP ${e.code}"
                    allUnplayable = false
                    continue
                } catch (e: Exception) {
                    aacFallback?.let { return useFallback(it) }
                    throw e
                }
                when (result.status) {
                    "OK" -> {
                        val best = pickBest(result.audioFormats, quality)
                        if (best == null) {
                            rotation.penalize(name, PlayerClientRotation.PENALTY_REJECTED_MS)
                            reasons += "$name: nessun flusso audio diretto"
                            allUnplayable = false
                            continue
                        }
                        val found = ChainOutcome.Found(
                            ResolvedAudioStream(
                                url = best.url,
                                bitrateKbps = best.kbps,
                                extension = best.extension,
                                mimeType = best.baseMimeType,
                                expiresInSeconds = result.expiresInSeconds,
                                source = name,
                                loudnessDb = best.loudnessDb
                            ),
                            c
                        )
                        if (best.isOpus) {
                            rotation.success(name)
                            return found
                        }
                        if (aacFallback == null) aacFallback = found
                        reasons += "$name: solo AAC"
                        allUnplayable = false
                        continue
                    }
                    "LOGIN_REQUIRED" -> {
                        // Anche con la sessione nuova: controllo anti-bot passeggero o brano con limiti d'età.
                        rotation.penalize(name, PlayerClientRotation.PENALTY_LOGIN_MS)
                        reasons += "$name: LOGIN_REQUIRED"
                        allUnplayable = false
                    }
                    else -> {
                        // UNPLAYABLE/ERROR: di solito il brano, non il client. Nessun castigo.
                        unplayable = unplayable ?: (result.reason ?: "Brano non disponibile (${result.status})")
                        reasons += "$name: ${result.status}"
                    }
                }
            }
            aacFallback?.let { return useFallback(it) }
            return ChainOutcome.Failed(if (allUnplayable && chain.isNotEmpty()) unplayable else null, reasons)
        }

        /**
         * Solo traccia originale e senza dinamica compressa. Sempre Opus quando YouTube lo dà;
         * AAC solo se di Opus non ce n'è. Alta qualità: il bitrate più alto. Risparmio dati: il
         * più vicino a 70 kbps (Opus) o a 64 kbps (AAC).
         */
        fun pickBest(formats: List<InnerTubeAudioFormat>, quality: AudioQuality): InnerTubeAudioFormat? {
            val pool = formats.filter { it.isDefaultAudioTrack }.ifEmpty { formats }
                .let { list -> list.filterNot { it.isDrc }.ifEmpty { list } }
            val opus = pool.filter { it.isOpus }
            val (candidates, target) = if (opus.isNotEmpty()) opus to quality.targetBitrateKbps else pool to quality.aacTargetKbps
            return if (quality == AudioQuality.HIGH) candidates.maxByOrNull { it.kbps }
            else candidates.minByOrNull { abs(it.kbps - target) }
        }

        private val clientParamRegex = Regex("[?&]c=([A-Z0-9_]{2,40})(&|$)")

        /** I flussi di googlevideo dicono quale client li ha chiesti nel parametro `c`. */
        fun clientOfUrl(url: String): String? = clientParamRegex.find(url)?.groupValues?.get(1)

        private val listIdRegex = Regex("[?&]list=([A-Za-z0-9_-]+)")
        private val videoIdRegex = Regex("(?:[?&]v=|youtu\\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})")
        private val bareListIdRegex = Regex("^(PL|OL|UU|FL|LL|RD|VL)[A-Za-z0-9_-]+$")

        /** Miniatura leggera 320x180 (~10 KB), adatta alla rete cellulare. */
        fun lowResThumb(videoId: String) = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"

        /** Miniatura 480x360 per il player a schermo intero. */
        fun highResThumb(videoId: String) = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        fun videoIdFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return videoIdRegex.find(url)?.groupValues?.get(1)
        }

        fun cleanArtistName(raw: String?): String {
            val name = raw?.trim().orEmpty()
            if (name.isEmpty()) return "Artista sconosciuto"
            return name.removeSuffix(" - Topic").removeSuffix("VEVO").trim().ifEmpty { name }
        }

        fun playlistIdFromUrl(rawUrl: String): String {
            val url = rawUrl.trim()
            val id = listIdRegex.find(url)?.groupValues?.get(1)
                ?: url.takeIf { bareListIdRegex.matches(it) }
                ?: throw IllegalArgumentException("Il link non contiene l'ID di una playlist YouTube")
            return id.removePrefix("VL")
        }
    }
}
