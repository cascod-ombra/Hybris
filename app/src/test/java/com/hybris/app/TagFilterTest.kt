package com.hybris.app

import com.hybris.app.data.tags.TagFilter
import com.hybris.app.data.tags.Tags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagFilterTest {

    @Test
    fun normalizeCleansInput() {
        assertEquals("corsa", Tags.normalize("  #Corsa "))
        assertEquals("musica-triste", Tags.normalize("musica triste"))
        assertEquals("città", Tags.normalize("#Città!"))
        assertEquals("anni_80", Tags.normalize("##anni_80"))
        assertNull(Tags.normalize("#"))
        assertNull(Tags.normalize("   "))
        assertNull(Tags.normalize("!!!"))
        assertEquals(Tags.MAX_LENGTH, Tags.normalize("a".repeat(60))!!.length)
    }

    @Test
    fun parseManySplitsAndDeduplicates() {
        assertEquals(listOf("corsa", "chill", "notte"), Tags.parseMany("#corsa, #Chill  notte;#corsa"))
        assertEquals(emptyList<String>(), Tags.parseMany(" , ; # "))
    }

    private val songs = mapOf(
        "a" to setOf("corsa", "energia"),
        "b" to setOf("corsa", "triste"),
        "c" to setOf("chill"),
        "d" to emptySet()
    )
    private val ids = songs.keys.toList()
    private fun TagFilter.run() = apply(ids) { songs.getValue(it) }

    @Test
    fun inactiveFilterKeepsEverythingInOrder() {
        assertFalse(TagFilter().isActive)
        assertEquals(ids, TagFilter().run())
    }

    @Test
    fun includeAnyAndAll() {
        val f = TagFilter().toggleInclude("corsa").toggleInclude("chill")
        assertEquals(listOf("a", "b", "c"), f.run())
        assertEquals(emptyList<String>(), f.copy(matchAll = true).run())
        assertEquals(listOf("a"), TagFilter(include = setOf("corsa", "energia"), matchAll = true).run())
    }

    @Test
    fun excludeRemovesSongsWithAnyExcludedTag() {
        // senza tag resta visibile: escludere non richiede di averne
        assertEquals(listOf("a", "c", "d"), TagFilter(exclude = setOf("triste")).run())
        assertEquals(listOf("a"), TagFilter(include = setOf("corsa"), exclude = setOf("triste")).run())
    }

    @Test
    fun includeAndExcludeAreMutuallyExclusive() {
        val f = TagFilter().toggleInclude("corsa").toggleExclude("corsa")
        assertEquals(emptySet<String>(), f.include)
        assertEquals(setOf("corsa"), f.exclude)
        val g = f.toggleInclude("corsa")
        assertEquals(setOf("corsa"), g.include)
        assertEquals(emptySet<String>(), g.exclude)
        assertFalse(g.toggleInclude("corsa").isActive)
    }

    @Test
    fun unknownTagMatchesNothing() {
        assertEquals(emptyList<String>(), TagFilter(include = setOf("inesistente")).run())
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val f = TagFilter(setOf("corsa", "chill"), setOf("triste"), matchAll = true)
        assertEquals(f, TagFilter.decode(f.encode()))
        assertEquals(TagFilter(), TagFilter.decode(emptyList()))
    }

    @Test
    fun describeIsReadable() {
        assertEquals("#chill o #corsa · senza #triste", TagFilter(setOf("corsa", "chill"), setOf("triste")).describe())
        assertEquals("#chill + #corsa", TagFilter(setOf("corsa", "chill"), matchAll = true).describe())
        assertEquals("senza #triste", TagFilter(exclude = setOf("triste")).describe())
    }

    @Test
    fun availableSortsByUseAndKeepsSelected() {
        val list = TagFilter.available(songs.values, TagFilter(exclude = setOf("assente")))
        assertEquals("corsa", list.first())
        assertTrue("assente" in list)
        assertEquals(5, list.size)
    }
}
