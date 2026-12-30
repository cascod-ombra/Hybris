package com.hybris.app.data.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Aggiornamento dall'app, come su Windows (windows/src/update.rs): si leggono le GitHub Releases
 * del repository pubblico (senza token) e si sceglie la versione Android più nuova di quella in uso.
 *
 * Contratto delle release:
 * - tag `android-<maggiore>.<minore>` (es. android-1.40; fino alla 1.39 anche con `-beta`);
 * - fra i file l'APK, con il `digest` SHA-256 che GitHub calcola per ogni file;
 * - nel testo, facoltativa, la riga nascosta `<!-- hybris-update: importante -->`: la versione si
 *   propone appena si apre l'app. Senza, compare solo "Installa nuova versione" nelle Impostazioni.
 */
object AppUpdate {
    const val RELEASES_URL = "https://api.github.com/repos/cascod-ombra/Hybris/releases?per_page=30"
    private const val TAG_PREFIX = "android-"
    /** Oltre questa misura un APK di Hybris non ha senso (oggi è 4,6 MB). */
    const val MAX_APK = 200L * 1024 * 1024

    data class Apk(val name: String, val url: String, val size: Long, val sha256: String)

    data class Info(
        /** Come la mostra l'app: "1.26(beta)". */
        val version: String,
        val key: Triple<Int, Int, Int>,
        val important: Boolean,
        /** Note della release senza la riga nascosta. */
        val notes: String,
        val page: String,
        /** L'APK da installare; senza (release senza APK valido) si apre la pagina della release. */
        val apk: Apk?
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * "1.25(beta)", "1.25" o "android-1.25-beta" → (1, 25, 0); "1.32.1(beta)" → (1, 32, 1).
     * Minore e patch sono numeri: "1.100" → (1, 100, 0).
     */
    fun versionKey(s: String): Triple<Int, Int, Int>? {
        val t = s.removePrefix(TAG_PREFIX)
        val end = t.indexOfFirst { !(it.isDigit() || it == '.') }.let { if (it < 0) t.length else it }
        val parts = t.substring(0, end).split('.')
        if (parts.size !in 2..3) return null
        val maj = parts[0].toIntOrNull() ?: return null
        val min = parts[1].toIntOrNull() ?: return null
        val patch = if (parts.size == 3) parts[2].toIntOrNull() ?: return null else 0
        return Triple(maj, min, patch)
    }

    private fun Triple<Int, Int, Int>.newerThan(o: Triple<Int, Int, Int>) =
        first != o.first && first > o.first ||
            first == o.first && (second != o.second && second > o.second || second == o.second && third > o.third)

    /** Il marcatore nascosto dice "importante"? */
    fun isImportant(body: String): Boolean = body.lines().any {
        val l = it.trim().lowercase()
        l.startsWith("<!--") && "hybris-update" in l && "importante" in l
    }

    /** Note leggibili: senza commenti HTML, senza "#" dei titoli, "**" e "`". */
    fun plainNotes(body: String): String {
        val out = body.lines()
            .filterNot { it.trimStart().startsWith("<!--") }
            .map { it.trimEnd().trimStart('#').trimStart().replace("**", "").replace("`", "") }
            .toMutableList()
        while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.lastIndex)
        while (out.isNotEmpty() && out.first().isBlank()) out.removeAt(0)
        return out.joinToString("\n")
    }

    private fun JsonObject.str(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    /**
     * La release Android più nuova di [current] (null se non ce n'è). Ignora bozze, tag di Windows,
     * versioni illeggibili e, per l'APK, file senza SHA-256, di misura strana o non https.
     * @throws IllegalArgumentException se la risposta non è un elenco JSON.
     */
    fun pick(body: String, current: Triple<Int, Int, Int>): Info? {
        val list = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonArray
            ?: throw IllegalArgumentException("risposta non valida")
        var best: Info? = null
        for (r in list) {
            if (r !is JsonObject) continue
            if ((r["draft"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true) continue
            val tag = r.str("tag_name") ?: continue
            if (!tag.startsWith(TAG_PREFIX)) continue
            val key = versionKey(tag) ?: continue
            if (!key.newerThan(current) || best?.let { !key.newerThan(it.key) } == true) continue
            val apk = (r["assets"] as? JsonArray).orEmpty().firstNotNullOfOrNull { a ->
                if (a !is JsonObject) return@firstNotNullOfOrNull null
                val name = a.str("name") ?: return@firstNotNullOfOrNull null
                val size = a["size"]?.jsonPrimitive?.longOrNull ?: return@firstNotNullOfOrNull null
                val digest = a.str("digest") ?: return@firstNotNullOfOrNull null
                if (!digest.startsWith("sha256:")) return@firstNotNullOfOrNull null
                val sha = digest.removePrefix("sha256:").lowercase()
                val url = a.str("browser_download_url").orEmpty()
                val ok = name.lowercase().endsWith(".apk") && size in 1..MAX_APK &&
                    sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' } && url.startsWith("https://")
                if (ok) Apk(name, url, size, sha) else null
            }
            val text = r.str("body").orEmpty()
            val shown = tag.removePrefix(TAG_PREFIX)
            val version = shown.indexOf('-').let { i -> if (i < 0) shown else "${shown.substring(0, i)}(${shown.substring(i + 1)})" }
            best = Info(version, key, isImportant(text), plainNotes(text), r.str("html_url").orEmpty(), apk)
        }
        return best
    }
}
