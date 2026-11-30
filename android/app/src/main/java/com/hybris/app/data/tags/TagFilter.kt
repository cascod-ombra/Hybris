package com.hybris.app.data.tags
import com.hybris.app.i18n.tr

/**
 * Tag "post-it" dei brani e filtro includi/escludi delle liste.
 * Logica pura, senza Android: è coperta dai test unitari.
 */
object Tags {
    const val MAX_LENGTH = 24

    /** "#Corsa " → "corsa". Lettere (anche accentate), cifre, _ e -; null se non resta niente. */
    fun normalize(raw: String): String? {
        val cleaned = raw.trim().trimStart('#').trim().lowercase()
            .replace(Regex("\\s+"), "-")
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .trim('-', '_')
            .take(MAX_LENGTH)
        return cleaned.ifEmpty { null }
    }

    /** "#corsa, #chill notte" → [corsa, chill, notte]: più tag in una riga sola. */
    fun parseMany(raw: String): List<String> =
        raw.split(Regex("[,;\\s]+")).mapNotNull(::normalize).distinct()

    fun label(tag: String) = "#$tag"
}

/**
 * Includi: con [matchAll] il brano deve avere tutti i tag scelti, altrimenti ne basta uno.
 * Escludi: il brano non deve averne nessuno. Lo stesso tag non può stare in entrambi.
 */
data class TagFilter(
    val include: Set<String> = emptySet(),
    val exclude: Set<String> = emptySet(),
    val matchAll: Boolean = false
) {
    val isActive: Boolean get() = include.isNotEmpty() || exclude.isNotEmpty()

    fun matches(tags: Set<String>): Boolean {
        if (exclude.isNotEmpty() && tags.any { it in exclude }) return false
        if (include.isEmpty()) return true
        return if (matchAll) tags.containsAll(include) else tags.any { it in include }
    }

    fun <T> apply(items: List<T>, tagsOf: (T) -> Set<String>): List<T> =
        if (!isActive) items else items.filter { matches(tagsOf(it)) }

    fun toggleInclude(tag: String): TagFilter =
        if (tag in include) copy(include = include - tag) else copy(include = include + tag, exclude = exclude - tag)

    fun toggleExclude(tag: String): TagFilter =
        if (tag in exclude) copy(exclude = exclude - tag) else copy(exclude = exclude + tag, include = include - tag)

    /** Breve descrizione per "In riproduzione da": "#corsa · senza #triste". */
    fun describe(): String {
        val inc = include.sorted().joinToString(if (matchAll) " + " else " o ") { Tags.label(it) }
        val exc = exclude.sorted().joinToString(", ") { Tags.label(it) }
        return listOf(inc, if (exc.isEmpty()) "" else tr("senza {0}", exc)).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Per rememberSaveable. */
    fun encode(): List<String> =
        include.map { "i:$it" } + exclude.map { "e:$it" } + listOfNotNull(if (matchAll) "all" else null)

    companion object {
        fun decode(saved: List<String>) = TagFilter(
            include = saved.filter { it.startsWith("i:") }.map { it.drop(2) }.toSet(),
            exclude = saved.filter { it.startsWith("e:") }.map { it.drop(2) }.toSet(),
            matchAll = "all" in saved
        )

        /** Tag da proporre nella barra: quelli presenti nella lista, i più usati prima, più quelli già scelti. */
        fun available(tagSets: Collection<Set<String>>, filter: TagFilter): List<String> {
            val counts = HashMap<String, Int>()
            tagSets.forEach { set -> set.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
            (filter.include + filter.exclude).forEach { counts.putIfAbsent(it, 0) }
            return counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
        }
    }
}
