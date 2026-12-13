package com.hybris.app.data.lyrics

import com.hybris.app.BuildConfig
import com.hybris.app.data.local.LyricsDao
import com.hybris.app.data.local.LyricsEntity
import com.hybris.app.data.stats.StatsRepository
import com.hybris.app.model.Track
import com.hybris.app.player.PlaybackDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import com.hybris.app.i18n.tr

sealed interface LyricsResult {
    /**
     * [offsetMs]: spostamento scelto dall'utente. [versionDiffSec]: quanto la versione del testo
     * differisce dal brano che suona (0 se uguale o non noto): oltre 1 s il tempo può non tornare.
     */
    data class Synced(val lines: List<LrcLine>, val offsetMs: Long = 0L, val versionDiffSec: Double = 0.0) : LyricsResult
    data class Plain(val text: String) : LyricsResult
    data object Instrumental : LyricsResult
    data object NotFound : LyricsResult
}

/**
 * Testi da LRCLIB (lrclib.net, archivio libero di testi sincronizzati, senza chiave).
 * Al servizio arrivano solo titolo, artista e durata del brano. I risultati, anche
 * "non trovato", restano nel database: un testo già visto si apre senza rete.
 */
class LyricsRepository(
    private val http: OkHttpClient,
    private val dao: LyricsDao
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * [durationKnown]: [durationSec] viene dal player (la durata vera dell'audio), non dai metadati.
     * Solo allora un testo già salvato si può ricontrollare: se era di un'altra versione, si cerca di nuovo.
     */
    suspend fun load(track: Track, durationSec: Long, durationKnown: Boolean = false): LyricsResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = dao.get(track.id)
        val stale = cached != null && durationKnown &&
            LyricsMatch.isStale(cached.synced, cached.durationSec, durationSec)
        // Un "non trovato" salvato prima della ricerca rivista (1.22) si riprova subito.
        val notFoundValid = now - (cached?.fetchedAt ?: 0L) < RETRY_NOT_FOUND_MS && (cached?.fetchedAt ?: 0L) >= MATCHING_REVISED_AT
        // Testo solo non sincronizzato (o di un'altra versione): dopo un po' si ricontrolla, così
        // quando qualcuno carica su LRCLIB quello sincronizzato arriva senza aggiornare l'app.
        // Anche lo "strumentale" si ricontrolla: può essere un errore di versione o di omonimo.
        val weakOnly = cached != null && cached.synced.isNullOrBlank() &&
            (cached.instrumental || !cached.plain.isNullOrBlank())
        val recheckPlain = weakOnly && now - cached!!.fetchedAt >= RECHECK_PLAIN_MS
        if (cached != null && !stale && !recheckPlain && (cached.found || notFoundValid)) {
            return@withContext cached.toResult(durationSec)
        }
        if (cached != null && (stale || recheckPlain)) {
            // Si cerca la versione giusta; senza rete si tiene quella salvata.
            return@withContext try {
                fetchAndStore(track, durationSec, now, cached)
            } catch (e: IOException) {
                cached.toResult(durationSec)
            }
        }
        fetchAndStore(track, durationSec, now, cached)
    }

    private suspend fun fetchAndStore(track: Track, durationSec: Long, now: Long, cached: LyricsEntity?): LyricsResult {
        val artist = LyricsMatch.cleanArtist(
            track.mainArtist?.takeIf { it.isNotBlank() } ?: StatsRepository.primaryArtist(track.artist)
        )
        val lead = LyricsMatch.leadArtist(artist)
        val title = LyricsMatch.cleanTitle(track.title)
        val bare = LyricsMatch.bareTitle(title)

        val start = System.currentTimeMillis()
        // Tutto ciò che LRCLIB ha restituito: serve per il testo di un'altra versione, in fondo.
        val seen = ArrayList<LyricsMatch.Candidate>()
        val asked = HashSet<String>()
        fun searchOnce(t: String, a: String?): LyricsMatch.Candidate? {
            if (!asked.add("$t|$a")) return null
            val list = if (a == null) searchFree(t) else search(t, a)
            seen += list
            return LyricsMatch.pick(list, artist, durationSec)
        }
        // 1) corrispondenza esatta con la durata (artista intero, poi il primo artista);
        // 2) ricerca, preferendo il testo sincronizzato; 3) col primo artista ("A e B" → "A");
        // 4) col titolo senza parentesi; 5) ricerca libera "titolo artista".
        val exact = if (durationSec > 0) (getExact(title, artist, durationSec)
            ?: if (lead != artist) getExact(title, lead, durationSec) else null) else null
        exact?.let { seen += it }
        val found = exact?.takeIf { !it.synced.isNullOrBlank() || it.instrumental }
            ?: LyricsMatch.pick(search(title, artist).also { seen += it; asked += "$title|$artist" } + listOfNotNull(exact), artist, durationSec)
            ?: searchOnce(title, lead)
            ?: (if (bare != title) searchOnce(bare, lead) else null)
            ?: searchOnce("$bare $lead", null)
            // Titoli con "|" o "/" (es. "BIN LADEN | KETAMA RIF"): ricerca libera senza i separatori.
            ?: LyricsMatch.plainTitle(bare).takeIf { it != bare }?.let { searchOnce(it, null) }
            // Artista salvato in altro modo: titolo e durata al secondo bastano (solo sincronizzato).
            ?: if (durationSec > 0) {
                if (asked.add("$title|<titolo>")) seen += searchFree(title)
                LyricsMatch.pickSameSong(seen, listOf(title, bare), durationSec)
            } else null
        // Nessuna versione con la durata giusta: il testo di un'altra versione, senza tempi.
        val other = if (found == null) LyricsMatch.pickOtherVersion(seen, artist, durationSec) else null

        var entity = LyricsEntity(
            trackId = track.id,
            synced = found?.synced?.takeIf { it.isNotBlank() },
            plain = found?.plain?.takeIf { it.isNotBlank() }
                ?: other?.let { o -> o.plain?.takeIf { it.isNotBlank() } ?: o.synced?.let { lrc -> Lrc.parse(lrc).joinToString("\n") { it.text } } },
            instrumental = found?.instrumental == true,
            source = "lrclib",
            fetchedAt = now,
            durationSec = found?.durationSec ?: other?.durationSec ?: 0.0,
            // Lo spostamento scelto vale solo per lo stesso testo.
            offsetMs = cached?.offsetMs?.takeIf { cached.synced != null && cached.synced == found?.synced } ?: 0L
        )
        if (cached != null && cached.synced != null && entity.synced == null && entity.plain == null && !entity.instrumental) {
            // Il testo salvato era di un'altra versione e quella giusta non c'è: resta leggibile, senza tempi.
            entity = entity.copy(plain = cached.plain ?: Lrc.parse(cached.synced).joinToString("\n") { it.text })
        }
        if (cached != null && cached.instrumental && entity.synced == null && entity.plain == null && !entity.instrumental) {
            // Strumentale salvato e nessun testo nuovo: resta strumentale.
            entity = entity.copy(instrumental = true)
        }
        if (cached != null && entity.synced == null && entity.plain == null && !entity.instrumental && !cached.plain.isNullOrBlank()) {
            // Ricontrollo di un testo senza tempi che non ha trovato nulla: si tiene quello di prima.
            entity = entity.copy(plain = cached.plain, durationSec = cached.durationSec)
        }
        dao.put(entity)
        PlaybackDiagnostics.log(
            "Testo per ${track.id} (durata ${durationSec}s, versione ${entity.durationSec}s" +
                (if (cached != null) tr(", ricontrollato") else "") + "): " + when {
                entity.synced != null -> "sincronizzato"
                other != null -> "solo testo, da un'altra versione"
                entity.plain != null -> "solo testo"
                entity.instrumental -> "strumentale"
                else -> "non trovato"
            } + " in ${System.currentTimeMillis() - start} ms"
        )
        return entity.toResult(durationSec)
    }

    suspend fun setOffset(trackId: String, offsetMs: Long) = withContext(Dispatchers.IO) { dao.setOffset(trackId, offsetMs) }

    private fun LyricsEntity.toResult(playingSec: Long): LyricsResult {
        val diff = if (durationSec > 0 && playingSec > 0) kotlin.math.abs(durationSec - playingSec) else 0.0
        synced?.let { Lrc.parse(it) }?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
            ?.let { return LyricsResult.Synced(it, offsetMs, diff) }
        plain?.takeIf { it.isNotBlank() }?.let { return LyricsResult.Plain(it.trim()) }
        return if (instrumental) LyricsResult.Instrumental else LyricsResult.NotFound
    }

    /** /api/get: LRCLIB accetta solo una durata entro 2 s da quella data. */
    private fun getExact(title: String, artist: String, durationSec: Long): LyricsMatch.Candidate? {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/get")
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .addQueryParameter("duration", durationSec.toString())
            .build()
        val body = fetch(url.toString()) ?: return null
        val obj = json.parseToJsonElement(body) as? JsonObject ?: return null
        return obj.toCandidate()?.takeIf { it.instrumental || it.synced != null || it.plain != null }
    }

    /** Ricerca libera (titolo e artista insieme): trova anche artisti scritti in altro modo. */
    private fun searchFree(query: String): List<LyricsMatch.Candidate> {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/search")
            .addQueryParameter("q", query)
            .build()
        val body = fetch(url.toString()) ?: return emptyList()
        val arr = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonObject)?.toCandidate() }
    }

    private fun search(title: String, artist: String): List<LyricsMatch.Candidate> {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/search")
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .build()
        val body = fetch(url.toString()) ?: return emptyList()
        val arr = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonObject)?.toCandidate() }
    }

    /** Corpo della risposta; null se 404 (non trovato); IOException per gli altri errori. */
    private fun fetch(url: String): String? {
        val request = Request.Builder().url(url)
            .header("User-Agent", "Hybris/${BuildConfig.VERSION_NAME} (Android)")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw IOException("LRCLIB HTTP ${response.code}")
            return response.body?.string()
        }
    }

    private fun JsonObject.toCandidate(): LyricsMatch.Candidate? {
        fun s(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return LyricsMatch.Candidate(
            title = s("trackName") ?: return null,
            artist = s("artistName").orEmpty(),
            durationSec = (this["duration"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            synced = s("syncedLyrics"),
            plain = s("plainLyrics"),
            instrumental = (this["instrumental"] as? JsonPrimitive)?.booleanOrNull == true
        )
    }

    companion object {
        private const val BASE = "https://lrclib.net/"
        /** Un testo non trovato si richiede di nuovo dopo 1 ora: magari nel frattempo è stato caricato. */
        internal const val RETRY_NOT_FOUND_MS = 60L * 60 * 1000
        /** Un testo solo senza tempi, o strumentale, si ricontrolla dopo 6 ore, per la versione sincronizzata. */
        internal const val RECHECK_PLAIN_MS = 6L * 60 * 60 * 1000
        /** 28/11/2026 15:00: da qui la ricerca toglie "(con X)", prova il primo artista e ignora gli accenti. */
        private const val MATCHING_REVISED_AT = 1_795_874_400_000L
    }
}
