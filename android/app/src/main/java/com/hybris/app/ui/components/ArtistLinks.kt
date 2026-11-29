package com.hybris.app.ui.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

/**
 * Nomi degli artisti dentro una riga come "Pyrex e Sfera Ebbasta": ogni nome è un tratto a sé,
 * così toccarlo apre proprio quell'artista.
 */
object ArtistNames {
    /** Un nome nel testo: [start]..[end) sono le posizioni, [id] il canale se si conosce già. */
    data class Part(val start: Int, val end: Int, val name: String, val id: String?)

    private val separator = Regex(
        "\\s*(?:,|&|\\+|/|\\s(?:e|x|and|con|with|feat\\.?|ft\\.?|featuring)\\s)\\s*",
        RegexOption.IGNORE_CASE
    )

    fun normalize(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Prima si cercano i nomi già noti ([known]: id e nome presi da YouTube Music), così un
     * nome come "Simon & Garfunkel" resta intero; il resto si divide sui separatori usuali.
     */
    fun parts(text: String, known: List<Pair<String, String>> = emptyList()): List<Part> {
        val taken = BooleanArray(text.length)
        val out = mutableListOf<Part>()
        val lower = text.lowercase()
        for ((id, name) in known.sortedByDescending { it.second.length }) {
            val n = name.trim().lowercase()
            if (n.isEmpty()) continue
            var from = 0
            while (from <= lower.length - n.length) {
                val i = lower.indexOf(n, from)
                if (i < 0) break
                val e = i + n.length
                val wordStart = i == 0 || !text[i - 1].isLetterOrDigit()
                val wordEnd = e == text.length || !text[e].isLetterOrDigit()
                if (wordStart && wordEnd && (i until e).none { taken[it] }) {
                    for (k in i until e) taken[k] = true
                    out += Part(i, e, text.substring(i, e), id)
                    break
                }
                from = i + 1
            }
        }
        var i = 0
        while (i < text.length) {
            if (taken[i]) { i++; continue }
            var j = i
            while (j < text.length && !taken[j]) j++
            var pos = i
            val pieces = separator.findAll(text.substring(i, j)).map { (i + it.range.first) to (i + it.range.last + 1) } +
                sequenceOf(j to j)
            for ((sepStart, sepEnd) in pieces) {
                var s = pos
                var e = sepStart
                while (s < e && text[s].isWhitespace()) s++
                while (e > s && text[e - 1].isWhitespace()) e--
                if (e > s && normalize(text.substring(s, e)).isNotEmpty()) out += Part(s, e, text.substring(s, e), null)
                pos = sepEnd
            }
            i = j
        }
        return out.sortedBy { it.start }
    }
}

/**
 * Riga con i nomi degli artisti: ogni nome si tocca da solo e chiama [onArtist] con il suo
 * nome e, se si conosce, il suo id. I separatori ("e", ",", "&") non fanno niente.
 */
@Composable
fun ArtistLinks(
    text: String,
    known: List<Pair<String, String>>,
    onArtist: (name: String, id: String?) -> Unit,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = 1
) {
    val click by rememberUpdatedState(onArtist)
    val annotated = remember(text, known) {
        val parts = ArtistNames.parts(text, known)
        buildAnnotatedString {
            append(text)
            parts.forEach { p ->
                addLink(LinkAnnotation.Clickable(tag = p.id ?: p.name) { click(p.name, p.id) }, p.start, p.end)
            }
        }
    }
    BasicText(
        annotated,
        modifier = modifier,
        style = TextStyle(color = color, fontSize = fontSize, fontWeight = fontWeight),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}
