package com.hybris.app.data.autoeq

import android.content.Context
import com.hybris.app.player.AudioFx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * AutoEQ: correzione delle cuffie dai profili del progetto AutoEq
 * (github.com/jaakkopasanen/AutoEq, licenza MIT). L'elenco e il profilo scelto si scaricano
 * quando servono, niente dentro l'APK. Il profilo (GraphicEQ) diventa le nostre 10 bande.
 * Uguale su Windows (windows/src/autoeq.rs).
 */
object AutoEq {
    const val BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
    private const val INDEX_MAX_AGE_MS = 30L * 24 * 3600 * 1000

    /** Un paio di cuffie: [path] è la cartella del profilo, già codificata come nell'elenco. */
    data class Entry(val name: String, val path: String, val source: String)

    /** Chi misura meglio viene prima quando le stesse cuffie hanno più profili. */
    private val SOURCES = listOf("oratory1990", "crinacle", "Rtings", "Innerfidelity", "Headphone.com Legacy")
    private fun rank(source: String): Int = SOURCES.indexOf(source).let { if (it < 0) SOURCES.size else it }

    /** Righe "- [Nome](./fonte/tipo/Nome) by fonte [on banco]"; un profilo per nome, il migliore. */
    fun parseIndex(text: String): List<Entry> {
        val best = LinkedHashMap<String, Entry>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("- [")) continue
            val mid = line.indexOf("](./")
            if (mid < 0) continue
            val close = line.indexOf(')', mid).let { first ->
                // Le parentesi nel nome ("(ANC Off)") stanno anche nel percorso: si chiude prima di " by ".
                val by = line.indexOf(") by ", mid)
                if (by >= 0) by else first
            }
            if (close < 0) continue
            val name = line.substring(3, mid).trim()
            val path = line.substring(mid + 4, close).trim()
            val source = line.substring(close + 1).removePrefix(" by ").substringBefore(" on ").trim()
            if (name.isEmpty() || path.isEmpty() || path.contains("..")) continue
            val e = Entry(name, path, source)
            val key = name.lowercase()
            val old = best[key]
            if (old == null || rank(source) < rank(old.source)) best[key] = e
        }
        return best.values.sortedBy { it.name.lowercase() }
    }

    /** Tutte le parole della ricerca devono esserci; prima chi inizia con la ricerca. */
    fun search(entries: List<Entry>, query: String, max: Int = 40): List<Entry> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val q = query.trim().lowercase()
        return entries.asSequence()
            .filter { e -> val n = e.name.lowercase(); words.all { n.contains(it) } }
            .sortedBy { if (it.name.lowercase().startsWith(q)) 0 else 1 }
            .take(max)
            .toList()
    }

    fun profileUrl(e: Entry): String = "$BASE/${e.path}/${e.path.substringAfterLast('/')}%20GraphicEQ.txt"

    /** "GraphicEQ: 20 -0.2; 21 -0.2; …" → coppie (Hz, dB). */
    fun parseGraphicEq(text: String): List<Pair<Float, Float>> {
        val body = text.substringAfter("GraphicEQ:", "")
        return body.split(';').mapNotNull { part ->
            val p = part.trim().split(Regex("\\s+"))
            if (p.size != 2) return@mapNotNull null
            val f = p[0].toFloatOrNull()
            val g = p[1].toFloatOrNull()
            if (f == null || g == null || f <= 0f || !g.isFinite()) null else f to g
        }.sortedBy { it.first }
    }

    /**
     * Le 10 bande: media del profilo nell'ottava di ogni banda, poi tutto spostato in giù
     * perché la banda più alta stia a 0 (niente saturazione), a passi di mezzo dB come i cursori.
     * Profilo vuoto o assurdo: null.
     */
    fun toBands(points: List<Pair<Float, Float>>): List<Float>? {
        if (points.size < 10) return null
        val raw = AudioFx.BANDS.map { f ->
            val lo = f / sqrt(2f)
            val hi = f * sqrt(2f)
            val inBand = points.filter { it.first in lo..hi }.map { it.second }
            if (inBand.isNotEmpty()) inBand.average().toFloat() else interpolate(points, f)
        }
        val top = raw.max()
        return raw.map { g -> (((g - top) * 2).roundToInt() / 2f).coerceIn(-AudioFx.BAND_MAX_DB, 0f).let { if (abs(it) < 0.01f) 0f else it } }
    }

    private fun interpolate(points: List<Pair<Float, Float>>, f: Float): Float {
        if (f <= points.first().first) return points.first().second
        if (f >= points.last().first) return points.last().second
        val i = points.indexOfFirst { it.first >= f }
        val (f0, g0) = points[i - 1]
        val (f1, g1) = points[i]
        val t = (ln(f) - ln(f0)) / (ln(f1) - ln(f0))
        return g0 + (g1 - g0) * t
    }

    /**
     * Cuffie che il progetto AutoEq non ha, calcolate da noi con le stesse regole (bersaglio
     * AutoEq in-ear) dalle misure pubbliche di chi è indicato. Xiaomi Buds 5 Pro: boizoff.squig.link,
     * agosto 2025, banco tipo 711, ANC acceso, media dei due lati. Il suono cambia con l'effetto scelto
     * nell'app Xiaomi, quindi c'è un profilo per effetto. Sopra gli 11 kHz quel banco non è
     * affidabile: la banda a 16 kHz segue quella a 8. Uguale su Windows.
     */
    private val BUILT_IN: Map<Entry, List<Float>> = listOf(
        "Harman AudioEFX" to listOf(-3f, -4.5f, -3.5f, -4.5f, -4.5f, -4f, -3.5f, -3.5f, 0f, 0f),
        "Harman Master" to listOf(-6.5f, -7f, -4f, -3.5f, -3f, -2f, -4f, -3.5f, 0f, 0f),
        "Audiophile" to listOf(0f, -2f, -1f, -2f, -1.5f, -1f, -2.5f, -1.5f, -1.5f, -1.5f),
        "Flat" to listOf(-0.5f, -3f, -2.5f, -2.5f, -2f, -1f, -2f, -1.5f, 0f, 0f)
    ).associate { (preset, gains) -> Entry("Xiaomi Buds 5 Pro ($preset)", "", "boizoff") to gains }

    /** L'elenco di AutoEq più le nostre; se un giorno AutoEq ha lo stesso nome, vale il suo. */
    fun withBuiltIn(entries: List<Entry>): List<Entry> {
        val names = entries.mapTo(HashSet()) { it.name.lowercase() }
        return (entries + BUILT_IN.keys.filter { it.name.lowercase() !in names }).sortedBy { it.name.lowercase() }
    }

    fun builtInBands(e: Entry): List<Float>? = BUILT_IN[e]

    private val http by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            r.body?.string() ?: throw java.io.IOException("risposta vuota")
        }

    /** L'elenco (circa 1 MB) si tiene un mese; senza rete va bene anche quello vecchio. */
    suspend fun index(context: Context): List<Entry> = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "autoeq_index.md")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < INDEX_MAX_AGE_MS
        val text = if (fresh) file.readText() else runCatching { get("$BASE/INDEX.md") }.fold(
            onSuccess = { t -> runCatching { file.writeText(t) }; t },
            onFailure = { e -> if (file.exists()) file.readText() else throw e }
        )
        withBuiltIn(parseIndex(text))
    }

    suspend fun bands(e: Entry): List<Float> = builtInBands(e) ?: withContext(Dispatchers.IO) {
        toBands(parseGraphicEq(get(profileUrl(e)))) ?: throw java.io.IOException("profilo non valido")
    }

    // Nome del profilo applicato: si mostra finché le bande restano quelle.
    private const val PREFS = "hybris_autoeq"

    fun saveApplied(context: Context, name: String, gains: List<Float>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("name", name).putString("gains", gains.joinToString(",")).apply()
    }

    /** Nome delle cuffie se le bande sono ancora quelle del profilo applicato. */
    fun applied(context: Context, gains: List<Float>): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = AudioFx.gainsFrom(p.getString("gains", null))
        val name = p.getString("name", null) ?: return null
        return name.takeIf { saved.zip(gains).all { (a, b) -> abs(a - b) < 0.01f } && gains.size == 10 }
    }
}
