package com.hybris.app.data.lyrics

import kotlin.math.abs

data class LrcLine(val timeMs: Long, val text: String)

/** Testo LRC → righe ordinate nel tempo. Logica pura, coperta dai test unitari. */
object Lrc {
    private val timeTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetTag = Regex("""^\s*\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    /** Tempi parola per parola dell'LRC "enhanced": <00:12.34> */
    private val wordTag = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    fun parse(lrc: String): List<LrcLine> {
        var offsetMs = 0L
        val out = ArrayList<LrcLine>()
        for (raw in lrc.lineSequence()) {
            val offset = offsetTag.find(raw)
            if (offset != null) {
                offsetMs = offset.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            var rest = raw.trim()
            val times = ArrayList<Long>()
            while (true) {
                val m = timeTag.find(rest)?.takeIf { it.range.first == 0 } ?: break
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLong()
                times += min * 60_000L + sec * 1_000L + ms
                rest = rest.substring(m.value.length).trimStart()
            }
            if (times.isEmpty()) continue
            val text = rest.replace(wordTag, "").replace(Regex("\\s+"), " ").trim()
            // [offset:+500] = il testo arriva 500 ms prima.
            times.forEach { out += LrcLine((it - offsetMs).coerceAtLeast(0L), text) }
        }
        out.sortBy { it.timeMs }
        return out
    }

    /** Indice dell'ultima riga già iniziata a [positionMs], -1 prima della prima riga. */
    fun currentIndex(lines: List<LrcLine>, positionMs: Long): Int {
        var lo = 0
        var hi = lines.lastIndex
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }
}

/** Pulizia di titolo e artista per cercare il testo, e scelta della versione giusta. */
object LyricsMatch {
    private val noiseWords = listOf(
        "official", "video", "audio", "lyric", "testo", "visualizer", "visualiser", "remaster",
        "hd", "4k", "mv", "m/v", "clip", "feat", "ft.", "prod."
    )
    private val bracket = Regex("""\s*[(\[][^)\]]*[)\]]""")
    private val italianFeat = Regex("""^\s*[(\[]\s*con\s""")
    /** Separatori tra più artisti: "A e B", "A & B", "A x B", "A con B", "A, B". */
    private val artistJoin = Regex("""\s+(e|&|x|con|feat\.?|ft\.)\s+|,\s*|\s*/\s*""", RegexOption.IGNORE_CASE)

    /** Toglie solo le parentesi "rumore": (Official Video), [Lyrics], (feat. X), " - Topic"... */
    fun cleanTitle(title: String): String {
        var t = bracket.replace(title) { m ->
            val inner = m.value.lowercase()
            // "(con X)" è il "feat." di YouTube Music in italiano.
            if (noiseWords.any { inner.contains(it) } || italianFeat.containsMatchIn(inner)) "" else m.value
        }
        t = t.replace(Regex("""\s+(feat\.|ft\.|featuring)\s+.*$""", RegexOption.IGNORE_CASE), "")
        return t.replace(Regex("\\s+"), " ").trim().ifEmpty { title.trim() }
    }

    /** Senza nessuna parentesi: "Starting From Zero [From GTAVI: ...]" → "Starting From Zero". */
    fun bareTitle(title: String): String =
        bracket.replace(title, "").replace(Regex("\\s+"), " ").trim().ifEmpty { title.trim() }

    /**
     * Titolo senza "|" e "/": YouTube Music scrive "BIN LADEN | KETAMA RIF", LRCLIB
     * "BIN LADEN (feat. …) / KETAMA RIF (feat. …)"; con i separatori la ricerca libera non lo trova.
     */
    fun plainTitle(title: String): String =
        title.replace(Regex("""[|/\\]"""), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { title.trim() }

    fun cleanArtist(artist: String): String =
        artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""VEVO$"""), "")
            .trim()

    /** Solo il primo artista: YouTube Music scrive "Elmatadormc7 e Nuova Scena", LRCLIB "Elmatadormc7". */
    fun leadArtist(artist: String): String = artist.split(artistJoin).first().trim().ifEmpty { artist.trim() }

    /** Nomi interi di un artista (intero e ciascuno dei separati), normalizzati per il confronto. */
    private fun artistNames(artist: String): Set<String> {
        val names = artist.split(artistJoin).map { normalize(it) }.filter { it.isNotEmpty() }.toMutableSet()
        normalize(artist).takeIf { it.isNotEmpty() }?.let { names += it }
        return names
    }

    /**
     * Stesso artista per nome intero: "Khodi" non è "Khodiana", mentre "Rkomi, Khodi" contiene
     * Khodi come ospite. Il confronto per sottostringa accettava anche i nomi che iniziano allo stesso modo.
     */
    fun sameArtist(candidateArtist: String, wanted: String): Boolean =
        artistNames(candidateArtist).intersect(artistNames(wanted)).isNotEmpty()

    /** Il primo artista del risultato è quello cercato (non un ospite). */
    fun leadMatches(candidateArtist: String, wanted: String): Boolean {
        val lead = normalize(leadArtist(candidateArtist))
        return lead.isNotEmpty() && lead in artistNames(wanted)
    }

    data class Candidate(
        val title: String,
        val artist: String,
        val durationSec: Double,
        val synced: String?,
        val plain: String?,
        val instrumental: Boolean
    )

    /** Durata massima di scarto: oltre, è un'altra versione (live, remix) e il tempo non torna. */
    const val MAX_DURATION_DIFF_SEC = 3.0

    /** Stesso brano per titolo e durata: entro un secondo. */
    const val SAME_SONG_DIFF_SEC = 1.0

    /**
     * Un testo sincronizzato salvato va ricontrollato con la durata vera del brano se la sua versione
     * non è nota (salvato prima della 1.5.2, a volte senza durata) o è di un'altra lunghezza.
     */
    fun isStale(synced: String?, savedDurationSec: Double, playingSec: Long): Boolean {
        if (synced.isNullOrBlank() || playingSec <= 0) return false
        return savedDurationSec <= 0 || abs(savedDurationSec - playingSec) > MAX_DURATION_DIFF_SEC
    }

    /**
     * Sceglie il risultato migliore: stesso artista, durata vicina (se nota), testo sincronizzato
     * prima del testo semplice. Null se nessuno è affidabile.
     */
    fun pick(results: List<Candidate>, artist: String, durationSec: Long): Candidate? {
        val usable = results.filter { c ->
            val artistOk = artistNames(artist).isEmpty() || sameArtist(c.artist, artist)
            val durationOk = durationSec <= 0 || abs(c.durationSec - durationSec) <= MAX_DURATION_DIFF_SEC
            artistOk && durationOk && (c.instrumental || !c.synced.isNullOrBlank() || !c.plain.isNullOrBlank())
        }
        // Prima il primo artista (non l'ospite), poi il testo sincronizzato, poi la durata più vicina.
        return usable.minWithOrNull(
            compareBy<Candidate>({ if (leadMatches(it.artist, artist)) 0 else 1 })
                .thenBy { if (!it.synced.isNullOrBlank()) 0 else if (!it.plain.isNullOrBlank()) 1 else 2 }
                .thenBy { if (durationSec > 0) abs(it.durationSec - durationSec) else 0.0 }
        )
    }

    /**
     * Testo di un'altra versione dello stesso brano (durata diversa oltre la tolleranza): meglio
     * leggerlo senza tempi che non avere niente. Lo stesso artista, la durata più vicina.
     */
    fun pickOtherVersion(results: List<Candidate>, artist: String, durationSec: Long): Candidate? {
        if (artistNames(artist).isEmpty()) return null
        return results.filter { c ->
            sameArtist(c.artist, artist) && (!c.synced.isNullOrBlank() || !c.plain.isNullOrBlank())
        }.minByOrNull { if (durationSec > 0 && it.durationSec > 0) abs(it.durationSec - durationSec) else Double.MAX_VALUE }
    }

    /**
     * Stesso brano per titolo (intero o senza parentesi) e durata entro un secondo, con testo
     * sincronizzato: serve quando l'artista salvato in Hybris è scritto in un altro modo.
     */
    fun pickSameSong(results: List<Candidate>, titles: List<String>, durationSec: Long): Candidate? {
        if (durationSec <= 0) return null
        val wanted = titles.map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
        return results.filter { c ->
            !c.synced.isNullOrBlank() && normalize(c.title) in wanted &&
                abs(c.durationSec - durationSec) <= SAME_SONG_DIFF_SEC
        }.minByOrNull { abs(it.durationSec - durationSec) }
    }

    /** Minuscole, senza accenti né simboli: "Ultra Naté" e "Ultra Nate" sono lo stesso artista. */
    private fun normalize(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .filter { it.isLetterOrDigit() }
}
