package com.hybris.app.data.importer

import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.local.MusicDao
import com.hybris.app.data.local.PlaylistEntity
import com.hybris.app.data.local.toEntity
import com.hybris.app.model.PlaylistImportProgress
import com.hybris.app.model.PlaylistImportResult
import com.hybris.app.model.SkippedImport
import com.hybris.app.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import com.hybris.app.data.innertube.InnerTubeBotCheckException
import java.io.IOException
import java.text.Normalizer
import kotlin.math.abs
import kotlin.random.Random
import com.hybris.app.i18n.tr

private data class SpotifyTrackSeed(
    val title: String,
    val artist: String,          // primi due artisti separati da spazio: usato per la ricerca
    val durationSec: Long,
    val displayArtist: String = artist, // tutti gli artisti, separati da virgola
    val uri: String = ""
)

private data class ParsedSpotifyPlaylist(
    val name: String,
    val tracks: List<SpotifyTrackSeed>,
    /** Voci della playlist lette ma non importabili (podcast, file locali, dati non letti). */
    val dropped: List<SkippedImport> = emptyList(),
    /** Token anonimo della pagina embed: serve a leggere la playlist oltre i primi 100 brani. */
    val accessToken: String? = null
)

/**
 * Importatore unificato senza login né chiavi API.
 * - YouTube: PlaylistExtractor paginato.
 * - Spotify: pagina embed pubblica (nome e primi 100 brani), poi l'elenco completo dal
 *   servizio del player web con il token anonimo dell'embed, senza limite di brani;
 *   poi ogni brano viene cercato su YouTube scegliendo la corrispondenza migliore
 *   per durata e titolo, con throttling morbido anti-429.
 */
class PlaylistImporter(
    private val okHttpClient: OkHttpClient,
    private val youtubeExtractor: YouTubeAudioExtractor,
    private val dao: MusicDao,
    /** Playlist YouTube appena importata: id e brani letti, base del suo aggiornamento automatico. */
    private val onYoutubeImported: suspend (Long, List<String>) -> Unit = { _, _ -> }
) {

    suspend fun importFromUrl(
        rawUrl: String,
        onProgress: (PlaylistImportProgress) -> Unit
    ): Result<PlaylistImportResult> = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        when {
            isSpotifyPlaylistUrl(trimmed) -> importSpotifyPlaylist(trimmed, onProgress)
            isYouTubePlaylistUrl(trimmed) -> importYouTubePlaylist(trimmed, onProgress)
            else -> Result.failure(
                IllegalArgumentException(
                    "Link non riconosciuto. Inserisci un URL playlist di YouTube o Spotify."
                )
            )
        }
    }

    private fun isSpotifyPlaylistUrl(url: String): Boolean = spotifyPlaylistId(url) != null

    private fun isYouTubePlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        val isYouTubeHost = lower.contains("youtube.com") || lower.contains("youtu.be")
        return isYouTubeHost && lower.contains("list=")
    }

    // ---------------------------------------------------------------- YouTube

    private suspend fun importYouTubePlaylist(
        url: String,
        onProgress: (PlaylistImportProgress) -> Unit
    ): Result<PlaylistImportResult> = runCatchingNonCancel {
        onProgress(PlaylistImportProgress("YouTube", tr("Lettura playlist…"), 0, 0, 0, ""))
        val extracted = youtubeExtractor.extractYouTubePlaylist(url, maxTracks = Int.MAX_VALUE) { name, count ->
            onProgress(PlaylistImportProgress("YouTube", name, count, 0, count, tr("Pagine lette: {0} brani", count)))
        }.getOrThrow()

        val playlistId = dao.createPlaylistWithTracks(
            PlaylistEntity(name = extracted.title, source = "youtube", sourceUrl = url),
            extracted.tracks.map { it.toEntity() }
        )
        runCatching { onYoutubeImported(playlistId, extracted.tracks.map { it.id }) }
        onProgress(
            PlaylistImportProgress(
                "YouTube", extracted.title, extracted.tracks.size, extracted.tracks.size,
                extracted.tracks.size, tr("Completato")
            )
        )
        PlaylistImportResult(playlistId, extracted.title, extracted.tracks.size, extracted.skipped.sumOf { it.count }, extracted.skipped)
    }

    // ---------------------------------------------------------------- Spotify

    private suspend fun importSpotifyPlaylist(
        url: String,
        onProgress: (PlaylistImportProgress) -> Unit
    ): Result<PlaylistImportResult> = runCatchingNonCancel {
        val playlistId = spotifyPlaylistId(url)
            ?: throw IllegalArgumentException("ID playlist Spotify non valido")
        onProgress(PlaylistImportProgress("Spotify", tr("Lettura playlist…"), 0, 0, 0, ""))

        val embed = fetchSpotifyEmbed(playlistId)
        if (embed.tracks.isEmpty()) throw IOException("La playlist Spotify è vuota o non pubblica")
        val parsed = try {
            fetchSpotifyAllTracks(playlistId, embed) { done, total ->
                onProgress(PlaylistImportProgress("Spotify", embed.name, 0, total, 0, tr("Lettura brani: {0} di {1}", done, total)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Il servizio completo non risponde: si importano almeno i brani della pagina embed.
            com.hybris.app.player.PlaybackDiagnostics.error("Elenco completo Spotify non letto", e)
            if (embed.tracks.size >= SPOTIFY_PAGE) {
                embed.copy(dropped = listOf(SkippedImport(tr("Brani dopo il {0}°", SPOTIFY_PAGE), tr("elenco completo Spotify non letto: riprova più tardi"), count = 0)))
            } else embed
        }

        val matched = ArrayList<Track>(parsed.tracks.size)
        val skipped = ArrayList<SkippedImport>(parsed.dropped)
        val labelById = HashMap<String, String>()
        parsed.tracks.forEachIndexed { index, seed ->
            onProgress(
                PlaylistImportProgress(
                    sourceName = "Spotify",
                    playlistTitle = parsed.name,
                    processed = index,
                    total = parsed.tracks.size,
                    matched = matched.size,
                    currentTrackLabel = "${seed.displayArtist} – ${seed.title}"
                )
            )
            val match = findBestYouTubeMatch(seed)
            val label = "${seed.displayArtist} – ${seed.title}"
            val sameVideo = match?.let { labelById[it.id] }
            when {
                match == null -> skipped += SkippedImport(label, tr("non trovato su YouTube"))
                sameVideo != null -> skipped += SkippedImport(
                    label,
                    if (sameVideo == label) tr("doppione nella playlist") else tr("abbinato allo stesso video di «{0}»", sameVideo)
                )
                else -> {
                    labelById[match.id] = label
                    // Titolo e artista puliti di Spotify, non quelli del video (spesso un canale "lyrics").
                    matched += match.copy(
                        title = seed.title.ifBlank { match.title },
                        artist = seed.displayArtist.ifBlank { match.artist }
                    )
                }
            }
            // Throttling morbido: evita raffiche che fanno scattare il 429 di YouTube.
            delay(350L + Random.nextLong(0L, 300L))
        }

        if (matched.isEmpty()) throw IOException("Nessun brano trovato su YouTube")
        val newId = dao.createPlaylistWithTracks(
            PlaylistEntity(name = parsed.name, source = "spotify", sourceUrl = url),
            matched.map { it.toEntity() }
        )
        onProgress(
            PlaylistImportProgress(
                "Spotify", parsed.name, parsed.tracks.size, parsed.tracks.size, matched.size, tr("Completato")
            )
        )
        PlaylistImportResult(newId, parsed.name, matched.size, skipped.sumOf { it.count }, skipped)
    }

    private fun fetchSpotifyEmbed(playlistId: String): ParsedSpotifyPlaylist {
        val request = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$playlistId")
            .header("User-Agent", BROWSER_UA)
            .header("Accept-Language", "it-IT,it;q=0.9,en;q=0.8")
            .build()
        val html = okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 404) throw IOException("Playlist Spotify inesistente o privata")
            if (!response.isSuccessful) throw IOException("Spotify ha risposto HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Risposta Spotify vuota")
        }
        val json = nextDataRegex.find(html)?.groupValues?.get(1)
            ?: throw IOException("Formato della pagina Spotify cambiato: dati non trovati")
        return parseSpotifyNextData(json)
    }

    /**
     * Tutti i brani, nell'ordine della playlist. I primi 100 vengono dall'embed; per gli altri
     * si leggono i metadati brano per brano, qualche richiesta alla volta.
     */
    private suspend fun fetchSpotifyAllTracks(
        playlistId: String,
        embed: ParsedSpotifyPlaylist,
        onProgress: (done: Int, total: Int) -> Unit
    ): ParsedSpotifyPlaylist = kotlinx.coroutines.coroutineScope {
        val token = embed.accessToken ?: throw IOException("Token Spotify assente")
        val uris = ArrayList<String>()
        var total = Int.MAX_VALUE
        while (uris.size < total) {
            val page = spotifyJson(
                "https://spclient.wg.spotify.com/playlist/v2/playlist/$playlistId?from=${uris.size}&length=$SPOTIFY_PAGE",
                token
            )
            total = page.optInt("length", 0)
            val items = page.optJSONObject("contents")?.optJSONArray("items") ?: JSONArray()
            if (items.length() == 0) break
            for (i in 0 until items.length()) uris += items.optJSONObject(i)?.optString("uri").orEmpty()
        }
        val known = embed.tracks.filter { it.uri.isNotEmpty() }.associateBy { it.uri }
        val trackUris = uris.filter { it.startsWith("spotify:track:") }
        // Podcast e file locali non hanno un equivalente su YouTube: si dice quali sono.
        val notTracks = uris.filter { it.isNotEmpty() && !it.startsWith("spotify:track:") }.map(::nonTrackSkip)
        if (trackUris.size <= known.size) return@coroutineScope embed.copy(dropped = notTracks)
        val missing = trackUris.filter { it !in known }
        val gate = kotlinx.coroutines.sync.Semaphore(6)
        val done = java.util.concurrent.atomic.AtomicInteger(known.size)
        val fetched = missing.map { uri ->
            async {
                gate.withPermit {
                    val seed = runCatching { fetchSpotifyTrack(uri, token) }.getOrNull()
                    onProgress(done.incrementAndGet(), trackUris.size)
                    uri to seed
                }
            }
        }.awaitAll().toMap()
        val unread = trackUris.filter { known[it] == null && fetched[it] == null }
            .map { SkippedImport(tr("Brano Spotify {0}", it.substringAfterLast(':')), tr("dati del brano non letti da Spotify")) }
        embed.copy(tracks = trackUris.mapNotNull { known[it] ?: fetched[it] }, dropped = notTracks + unread)
    }

    private fun nonTrackSkip(uri: String): SkippedImport = when {
        uri.startsWith("spotify:local:") -> {
            // spotify:local:artista:album:titolo:durata, con + al posto degli spazi
            val parts = uri.removePrefix("spotify:local:").split(':').map {
                runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it).trim()
            }
            val artist = parts.getOrNull(0).orEmpty()
            val title = parts.getOrNull(2).orEmpty()
            SkippedImport(
                listOf(artist, title).filter { it.isNotEmpty() }.joinToString(" – ").ifEmpty { tr("File locale") },
                tr("file locale di Spotify")
            )
        }
        uri.startsWith("spotify:episode:") -> SkippedImport(tr("Episodio {0}", uri.substringAfterLast(':')), tr("episodio di podcast"))
        else -> SkippedImport(uri, tr("voce non supportata"))
    }

    private fun fetchSpotifyTrack(uri: String, token: String): SpotifyTrackSeed? {
        val json = spotifyJson(
            "https://spclient.wg.spotify.com/metadata/4/track/${spotifyGid(uri.substringAfterLast(':'))}?market=from_token",
            token
        )
        val title = json.optString("name").trim()
        if (title.isEmpty()) return null
        val artistsJson = json.optJSONArray("artist") ?: JSONArray()
        val artists = (0 until artistsJson.length()).mapNotNull {
            artistsJson.optJSONObject(it)?.optString("name")?.trim()?.takeIf(String::isNotEmpty)
        }
        return SpotifyTrackSeed(
            title = title,
            artist = artists.take(2).joinToString(" "),
            durationSec = json.optLong("duration", 0L) / 1000L,
            displayArtist = artists.joinToString(", "),
            uri = uri
        )
    }

    private fun spotifyJson(url: String, token: String): JSONObject {
        val request = Request.Builder().url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        val body = okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Spotify ha risposto HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Risposta Spotify vuota")
        }
        return JSONObject(body)
    }

    private fun parseSpotifyNextData(json: String): ParsedSpotifyPlaylist {
        val root = JSONObject(json)
        // Spotify risponde 200 con una pagina "404" dentro i dati quando la playlist non è
        // visibile senza account: privata, solo nel profilo di chi la ascolta o generata per lui.
        if (root.optJSONObject("props")?.optJSONObject("pageProps")?.optInt("status", 0) == 404) {
            throw IOException(SPOTIFY_NOT_PUBLIC)
        }
        val entity = root.optJSONObject("props")?.optJSONObject("pageProps")
            ?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity")
            ?: findObjectWithKey(root, "trackList")
            ?: throw IOException("Formato della pagina Spotify cambiato: elenco brani assente")

        val name = entity.optString("name").ifBlank { entity.optString("title") }
            .ifBlank { tr("Playlist Spotify") }
        val token = root.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("settings")?.optJSONObject("session")?.optString("accessToken")
            ?.takeIf { it.isNotBlank() }
        val list = entity.optJSONArray("trackList") ?: JSONArray()
        val seeds = buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val title = item.optString("title").trim()
                if (title.isEmpty()) continue
                val artists = item.optString("subtitle")
                    .replace(' ', ' ')
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                add(
                    SpotifyTrackSeed(
                        title = title,
                        artist = artists.take(2).joinToString(" "),
                        durationSec = item.optLong("duration", 0L) / 1000L,
                        displayArtist = artists.joinToString(", "),
                        uri = item.optString("uri")
                    )
                )
            }
        }
        return ParsedSpotifyPlaylist(name, seeds, accessToken = token)
    }

    private fun findObjectWithKey(node: Any?, key: String): JSONObject? = when (node) {
        is JSONObject -> if (node.has(key)) node else node.keys().asSequence()
            .firstNotNullOfOrNull { findObjectWithKey(node.opt(it), key) }
        is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { findObjectWithKey(node.opt(it), key) }
        else -> null
    }

    // ---------------------------------------------------------------- Matching

    private suspend fun findBestYouTubeMatch(seed: SpotifyTrackSeed): Track? {
        val query = "${seed.artist} ${stripFeat(seed.title)}".trim()
        val candidates = searchWithBackoff(query) ?: return null
        val seedTitleTokens = tokens(stripFeat(seed.title))
        val seedArtistTokens = tokens(seed.artist)
        val seedNorm = normalize(seed.title)

        return candidates
            .map { candidate -> candidate to score(candidate, seed, seedTitleTokens, seedArtistTokens, seedNorm) }
            .filter { it.second > 0.0 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun score(
        candidate: Track,
        seed: SpotifyTrackSeed,
        seedTitleTokens: Set<String>,
        seedArtistTokens: Set<String>,
        seedNorm: String
    ): Double {
        val candText = normalize("${candidate.title} ${candidate.artist}")
        val candTokens = tokens(candText)
        if (seedTitleTokens.isEmpty()) return 0.0

        val titleOverlap = seedTitleTokens.count { it in candTokens }.toDouble() / seedTitleTokens.size
        val artistOverlap = if (seedArtistTokens.isEmpty()) 0.5
        else seedArtistTokens.count { it in candTokens }.toDouble() / seedArtistTokens.size

        val durationScore = if (seed.durationSec <= 0 || candidate.durationSec <= 0) 0.5 else {
            val diff = abs(candidate.durationSec - seed.durationSec)
            val tolerance = maxOf(15L, seed.durationSec / 10)
            when {
                diff <= 3 -> 1.0
                diff <= tolerance -> 1.0 - diff.toDouble() / (tolerance * 2)
                diff <= tolerance * 3 -> 0.1
                else -> -1.0
            }
        }

        // Versioni alternative scartate se l'originale non le chiede.
        val paddedCand = " $candText "
        val paddedSeed = " $seedNorm "
        val penalty = unwantedVariants.count { " $it " in paddedCand && " $it " !in paddedSeed } * 0.6

        // Titolo troppo diverso: meglio saltare il brano che importarne uno sbagliato.
        if (titleOverlap < 0.5) return 0.0
        return titleOverlap * 2.0 + artistOverlap * 1.2 + durationScore * 1.5 - penalty
    }

    private suspend fun searchWithBackoff(query: String): List<Track>? {
        repeat(3) { attempt ->
            val result = youtubeExtractor.searchTracks(query, maxResults = 8)
            result.onSuccess { return it }
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            if (error is InnerTubeBotCheckException || error?.cause is InnerTubeBotCheckException) {
                delay(4_000L * (attempt + 1)) // 429: attesa crescente prima di riprovare
            } else {
                delay(800L)
            }
        }
        return null
    }

    private inline fun <T> runCatchingNonCancel(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    companion object {
        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

        private val nextDataRegex = Regex(
            "<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>",
            RegexOption.DOT_MATCHES_ALL
        )
        private val spotifyUrlRegex =
            Regex("open\\.spotify\\.com/(?:intl-[a-z]{2}(?:-[a-zA-Z]{2})?/)?(?:embed/)?playlist/([A-Za-z0-9]{10,})")
        private val spotifyUriRegex = Regex("spotify:playlist:([A-Za-z0-9]{10,})")

        private val unwantedVariants = listOf(
            "karaoke", "cover", "live", "remix", "sped up", "slowed", "nightcore", "8d", "instrumental", "reverb"
        )

        private const val SPOTIFY_PAGE = 100
        val SPOTIFY_NOT_PUBLIC: String get() = tr("Spotify non mostra questa playlist senza il tuo account: è privata o creata solo per te. In Spotify aprila, tocca ⋯ e scegli \"Rendi pubblica\" (o copiala in una tua playlist pubblica), poi riprova.")
        private const val BASE62 = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

        /** Id base62 di Spotify ("6naxalm…") → gid esadecimale di 32 cifre usato dai metadati. */
        fun spotifyGid(base62: String): String {
            var n = java.math.BigInteger.ZERO
            val radix = java.math.BigInteger.valueOf(62)
            for (c in base62) {
                val digit = BASE62.indexOf(c)
                require(digit >= 0) { tr("Id Spotify non valido") }
                n = n.multiply(radix).add(java.math.BigInteger.valueOf(digit.toLong()))
            }
            return n.toString(16).padStart(32, '0')
        }

        fun spotifyPlaylistId(url: String): String? =
            spotifyUrlRegex.find(url)?.groupValues?.get(1) ?: spotifyUriRegex.find(url)?.groupValues?.get(1)

        private fun stripFeat(title: String): String =
            title.replace(Regex("\\s*[\\(\\[](feat\\.?|ft\\.?|with|from)[^\\)\\]]*[\\)\\]]", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+-\\s+.*(remaster|version|edit).*$", RegexOption.IGNORE_CASE), "")
                .trim()

        private fun normalize(text: String): String =
            Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .replace(Regex("[^a-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        private fun tokens(text: String): Set<String> =
            normalize(text).split(' ').filter { it.length > 1 || it.all(Char::isDigit) }.toSet()
    }
}
