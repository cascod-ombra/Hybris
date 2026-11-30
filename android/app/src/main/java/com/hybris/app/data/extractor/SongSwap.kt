package com.hybris.app.data.extractor

import com.hybris.app.model.Track
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Videoclip → brano di YouTube Music (come songswap.rs su Windows).
 *
 * Molte playlist e il primo risultato della ricerca puntano al videoclip ufficiale (OMV) o a un
 * video caricato da utenti (UGC): l'audio ha intro e scene, dura di più e il testo sincronizzato
 * va fuori tempo. YouTube Music ha quasi sempre anche il brano "solo audio" (ATV): Patient Zero è
 * 5:12 come video e 3:46 come brano. Il tipo si legge dal player di WEB_REMIX (pochi KB, risponde
 * anche quando non dà l'audio); per i video si cerca tra i Brani lo stesso titolo dello stesso
 * artista. L'ID del brano in coda non cambia: cambia solo da dove arriva l'audio.
 */
data class VideoInfo(
    val kind: String,
    val title: String,
    val author: String,
    val lengthSec: Long,
    /** Copertina più grande data dal player di YouTube Music (quadrata per i brani). */
    val thumb: String? = null
) {
    val isVideo: Boolean get() = kind == "MUSIC_VIDEO_TYPE_OMV" || kind == "MUSIC_VIDEO_TYPE_UGC"

    /** Puntata di un podcast: non è musica (fuori da statistiche e Wrapped). */
    val isPodcast: Boolean get() = kind == "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
}

object SongMatch {
    /**
     * Quanto il brano può durare più del video: la versione del disco è spesso più lunga del
     * montaggio del videoclip (Africa: 4:31 il video, 4:56 il brano; NON METTERCI BECCO: 2:40 e
     * 3:03). Oltre il 20% (e almeno 30 s) è un'altra versione.
     */
    private fun longerTolerance(videoSec: Long): Long = maxOf(videoSec / 5, 30L)

    /** Parole dei titoli dei video che non fanno parte del titolo del brano: possono mancare nel brano. */
    private val NOISE = setOf(
        "official", "oficial", "ofical", "officiel", "officielle", "offizielles", "video", "music", "audio", "lyric",
        "lyrics", "lyrical", "visualizer", "visualiser", "visual", "performance", "mv", "hd", "4k", "8k", "clip",
        "videoclip", "ufficiale", "testo", "vevo", "full", "song", "new", "premiere", "explicit"
    )

    /**
     * Parole che indicano un'altra incisione: tra parentesi restano nel titolo e devono esserci
     * anche nel brano ("Training Season (Live)" non è il brano dell'album).
     */
    private val VERSION = setOf(
        "remix", "rmx", "mix", "edit", "live", "vivo", "acoustic", "acustico", "acustica", "unplugged", "version",
        "versione", "cover", "slowed", "sped", "reverb", "nightcore", "instrumental", "strumentale", "karaoke",
        "extended", "session", "sessions", "demo", "medley", "mashup", "piano", "orchestral", "8d", "lofi",
        "boosted", "tribute", "rework", "bootleg"
    )
    private val bracket = Regex("""[\(\[【「]([^\)\]】」]*)[\)\]】」]""")
    private val bar = Regex("""\s*[|｜]\s*""")
    private val featTail = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s.*$""")
    private val feat = Regex("""(?i)\s*[\(\[](feat\.?|ft\.?|featuring|with|con|from)\b[^\)\]]*[\)\]]""")
    private val versionTail = Regex("""(?i)\s+-\s+.*(remaster|version|edit).*$""")
    private val artistSep = Regex("""(?i)\s*(?:,|&|\+|/|\|)\s*|\s+(?:e|and|y|x|feat\.?|ft\.?|con|with)\s+""")
    private val marks = Regex("\\p{Mn}+")

    /** Minuscole senza accenti, solo lettere e cifre di ogni alfabeto. */
    fun normalize(text: String): String {
        val folded = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()
        return folded.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun tokens(text: String): Set<String> = normalize(text).split(' ').filter { it.isNotEmpty() }.toSet()

    private val authorNoise = Regex("""(?i)\s*(?:-\s*topic|vevo|official|officiel|ufficiale|music|tv)\s*$""")

    /** "MahmoodVEVO", "Anna - Topic", "SferaEbbastaOfficial" → nome dell'artista. */
    fun cleanAuthor(author: String): String {
        var a = author.trim()
        while (true) {
            val next = authorNoise.replace(a, "").trim()
            if (next == a || next.isEmpty()) return a
            a = next
        }
    }

    fun stripFeat(title: String): String = versionTail.replace(feat.replace(title, ""), "").trim()

    private fun isVersion(text: String): Boolean = normalize(text).split(' ').any { it in VERSION }

    /**
     * Titolo senza le parentesi che non indicano un'altra versione ("(Official Video)", "[4K]",
     * "(Visual)", "(Sanremo 2025)", "(Telugu)"), senza i pezzi dopo " | " (attori, regista,
     * canale), senza " ft. ..." e senza "Artista - " davanti quando l'artista è chi ha caricato il video.
     */
    fun cleanTitle(title: String, author: String): String {
        val t = bracket.replace(title) { m -> if (isVersion(m.groupValues[1])) m.value else "" }
        val segs = t.split(bar)
        // "Postinho De Gasolina | Ao Vivo Em Goiânia": il pezzo con la versione resta.
        val extra = segs.drop(1).filter { isVersion(it) }
        val parts = segs.first().split(" - ").map { featTail.replace(it, "").trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (parts.size > 1 && author.isNotBlank() && normalize(parts[0]).contains(normalize(author))) parts.removeAt(0)
        return (listOf(parts.joinToString(" - ")) + extra).joinToString(" ").trim()
    }

    /** Gli artisti uno per nome: la "e" o "the" in comune non bastano. */
    fun artistNames(author: String): List<Set<String>> =
        artistSep.split(author)
            .map { n -> tokens(n).filterNot { it == "vevo" || it == "official" || it == "topic" }.toSet() }
            .filter { it.isNotEmpty() }

    /**
     * Il primo dei risultati (YouTube Music mette prima l'originale) con lo stesso titolo,
     * un artista in comune per nome intero e una durata non più lunga del video.
     */
    /**
     * Il risultato principale di YouTube Music è spesso il videoclip, che non sta tra i Brani:
     * al suo posto il brano con lo stesso titolo e artista (null se è già un brano o non c'è).
     */
    fun topSong(top: Track, songs: List<Track>): Track? =
        if (songs.any { it.id == top.id }) null
        else pick(VideoInfo("MUSIC_VIDEO_TYPE_OMV", top.title, top.artist, top.durationSec), songs, top.id)

    fun pick(video: VideoInfo, candidates: List<Track>, videoId: String): Track? {
        val core = tokens(stripFeat(cleanTitle(video.title, video.author)))
        if (core.isEmpty()) return null
        val titleAll = tokens(video.title)
        val seedAll = titleAll + tokens(video.author)
        val artists = artistNames(video.author)
        return candidates.firstOrNull { c ->
            if (c.id == videoId) return@firstOrNull false
            val ct = tokens(stripFeat(cleanTitle(c.title, "")))
            val ca = tokens(c.artist)
            // Le parole del titolo del video che il brano deve avere: non contano quelle di contorno
            // ("Rathinamo - Official Music Video") né il nome dell'artista ("K/DA - FIRESTARTER"
            // caricato da League of Legends). Se resta vuoto si torna al titolo intero.
            val withoutNoise = core.filterNot { it in NOISE }.toSet()
            val withoutArtist = withoutNoise.filterNot { it in ca }.toSet()
            val required = listOf(withoutArtist, withoutNoise, core).first { it.isNotEmpty() }
            val sameTitle = ct.isNotEmpty() && required.all { it in ct } && ct.all { it in seedAll || it in ca }
            // Artista in comune con chi ha caricato il video, oppure scritto nel titolo fuori dal
            // nome del brano ("Perdóname - La Factoría" caricato da panamamusic).
            val titleExtra = titleAll - ct
            val sameArtist = artists.isEmpty() ||
                artists.any { name -> name.all { it in ca } } ||
                artistNames(c.artist).any { name -> name.all { it in titleExtra } }
            val lengthOk = video.lengthSec <= 0 || c.durationSec <= 0 || c.durationSec <= video.lengthSec + longerTolerance(video.lengthSec)
            sameTitle && sameArtist && lengthOk
        }
    }
}

/** Decisioni già prese per ID del video: il brano da suonare, o "" se resta il video. */
/**
 * Scambi appena decisi (ID del video, brano): il servizio e la libreria mettono copertina e
 * durata del brano al posto di quelle del videoclip, l'ID resta quello del video.
 */
object SongLooks {
    val flow = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, Track>>(extraBufferCapacity = 32)
}

/** Puntate di podcast riconosciute dal player: l'ascolto si salva già segnato, i vecchi si correggono. */
object Podcasts {
    private val ids = ConcurrentHashMap.newKeySet<String>()
    val flow = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 32)

    fun add(id: String) {
        if (ids.add(id)) flow.tryEmit(id)
    }

    fun contains(id: String): Boolean = id in ids
}

class SongSwap(
    private val info: suspend (String) -> VideoInfo?,
    private val searchSongs: suspend (String) -> List<Track>,
    private val log: (String) -> Unit
) {
    private val decided = ConcurrentHashMap<String, String>()

    /** Decisione già presa: null = da capire, "" = nessuno scambio. */
    fun known(videoId: String): String? = decided[videoId]

    /**
     * L'ID da cui prendere l'audio al posto di [videoId], o null se resta com'è.
     * Senza rete si tiene l'audio originale e non si memorizza niente.
     */
    suspend fun lookup(videoId: String): String? {
        decided[videoId]?.let { return it.ifEmpty { null } }
        val v = try {
            info(videoId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Tipo di $videoId non verificato: ${e.message}")
            return null
        } ?: return null
        if (v.isPodcast) {
            log("$videoId è una puntata di podcast: fuori da statistiche e Wrapped")
            Podcasts.add(videoId)
        }
        var swap: String? = null
        if (!v.isVideo && SongLookRule.isSongCover(v.thumb)) {
            // Già un brano: si usa la sua copertina quadrata (fino a 1080 px nel player) al posto
            // del fotogramma 480x360 di i.ytimg.com che hanno libreria e playlist importate.
            SongLooks.flow.tryEmit(videoId to SongLookRule.look(videoId, v))
        }
        if (v.isVideo) {
            // Più tentativi (1.24): titolo pulito con chi ha caricato il video, poi col nome
            // dell'artista senza "VEVO"/"Official"/"- Topic", poi il titolo da solo.
            val clean = SongMatch.cleanTitle(v.title, v.author)
            val author = SongMatch.cleanAuthor(v.author)
            val queries = listOf("$clean ${v.author}", "$clean $author", "${SongMatch.stripFeat(clean)} $author", clean)
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            var candidates: List<Track> = emptyList()
            var t: Track? = null
            var searched = 0
            for (q in queries) {
                val found = try {
                    searchSongs(q)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Ricerca del brano per $videoId non riuscita: ${e.message}")
                    if (searched == 0) return null else break
                }
                searched++
                if (candidates.isEmpty()) candidates = found
                t = SongMatch.pick(v, found, videoId)
                if (t != null) break
            }
            if (t != null) {
                log("$videoId è un video (${v.kind}, ${v.lengthSec} s): uso il brano ${t.id} \"${t.title}\" di ${t.artist} (${t.durationSec} s)")
                swap = t.id
                SongLooks.flow.tryEmit(videoId to t)
            } else {
                val seen = candidates.take(3).joinToString("; ") { "\"${it.title}\" di ${it.artist} (${it.durationSec} s)" }
                log("$videoId è un video (${v.kind}, ${v.lengthSec} s) ma tra i brani non c'è \"${v.title}\" di ${v.author}: tengo il video (primi brani: $seen)")
            }
        }
        decided[videoId] = swap.orEmpty()
        return swap
    }
}

/** Copertine: quelle quadrate di YouTube Music (brani) contro i fotogrammi dei video (i.ytimg.com). */
object SongLookRule {
    fun isSongCover(url: String?): Boolean =
        url != null && (url.contains("googleusercontent.com") || url.contains("ggpht.com"))

    private val sizeRegex = Regex("""=w(\d+)-h(\d+)[^/]*$""")

    private fun sized(url: String, px: Int): String =
        if (sizeRegex.containsMatchIn(url)) url.replace(sizeRegex, "=w$px-h$px-l90-rj") else url

    /** Aspetto del brano [videoId] stesso: copertina quadrata a 226 e 544 px, durata del player. */
    fun look(videoId: String, v: VideoInfo): Track = Track(
        id = videoId,
        title = v.title,
        artist = v.author,
        durationSec = 0L,
        lowResThumbUrl = sized(v.thumb!!, 226),
        highResThumbUrl = sized(v.thumb, 544)
    )
}
