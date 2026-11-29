package com.hybris.app

import com.hybris.app.data.stats.StatsRepository
import com.hybris.app.data.stats.TrackAffinity
import com.hybris.app.player.SmartShuffle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

class SmartShuffleTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test fun orderIsAPermutation() {
        val items = (0 until 50).map { "t$it" }
        val out = SmartShuffle.order(items, { SmartShuffle.Candidate(it, "a${it.length % 3}") }, emptyMap(), now, Random(1))
        assertEquals(items.sorted(), out.sorted())
        assertEquals(emptyList<String>(), SmartShuffle.order(emptyList<String>(), { SmartShuffle.Candidate(it, it) }, emptyMap(), now))
    }

    @Test fun lovedTracksComeEarlierSkippedAndRecentLater() {
        val items = (0 until 30).map { "t$it" }
        val affinity = mapOf(
            "t0" to TrackAffinity(plays = 10, completes = 8, skips = 0, lastAt = now - 10 * day),
            "t1" to TrackAffinity(plays = 6, completes = 0, skips = 6, lastAt = now - 10 * day),
            "t2" to TrackAffinity(plays = 1, completes = 1, skips = 0, lastAt = now - 60_000L)
        )
        var pos0 = 0.0
        var pos1 = 0.0
        var pos2 = 0.0
        var posN = 0.0
        val runs = 3000
        val rnd = Random(42)
        repeat(runs) {
            val out = SmartShuffle.order(items, { SmartShuffle.Candidate(it, it) }, affinity, now, rnd)
            pos0 += out.indexOf("t0"); pos1 += out.indexOf("t1"); pos2 += out.indexOf("t2"); posN += out.indexOf("t15")
        }
        pos0 /= runs; pos1 /= runs; pos2 /= runs; posN /= runs
        println("posizione media su 30: amato=$pos0 neutro=$posN saltato=$pos1 appena-sentito=$pos2")
        assertTrue(pos0 < posN - 3)
        assertTrue(pos1 > posN + 3)
        assertTrue(pos2 > posN + 3)
    }

    @Test fun spreadsArtistsWhenPossible() {
        val items = listOf("A1", "A2", "A3", "B1", "B2", "C1")
        val out = SmartShuffle.spreadArtists(items) { it.take(1) }
        val adjacent = out.zipWithNext().count { (x, y) -> x[0] == y[0] }
        assertEquals("$out", 0, adjacent)
        assertEquals(items.sorted(), out.sorted())
        // con un solo artista non si può fare nulla, ma non deve rompersi
        assertEquals(listOf("A1", "A2"), SmartShuffle.spreadArtists(listOf("A1", "A2")) { "A" })
        assertEquals(emptyList<String>(), SmartShuffle.spreadArtists(emptyList<String>()) { it })
    }

    @Test fun interleaveOneEveryThreeAndLeftoversAtEnd() {
        assertEquals(
            listOf("1", "2", "3", "r1", "4", "5", "6", "r2", "7"),
            SmartShuffle.interleave(listOf("1", "2", "3", "4", "5", "6", "7"), listOf("r1", "r2"))
        )
        assertEquals(listOf("1", "r1", "r2", "r3"), SmartShuffle.interleave(listOf("1"), listOf("r1", "r2", "r3")))
        assertEquals(listOf("r1"), SmartShuffle.interleave(emptyList(), listOf("r1")))
        assertEquals(listOf("1", "2"), SmartShuffle.interleave(listOf("1", "2"), emptyList()))
    }

    @Test fun recommendationCountBounds() {
        assertEquals(3, SmartShuffle.recommendationCount(0))
        assertEquals(3, SmartShuffle.recommendationCount(5))
        assertEquals(10, SmartShuffle.recommendationCount(30))
        assertEquals(25, SmartShuffle.recommendationCount(500))
    }

    @Test fun seedsStartFromCurrentAndPreferLoved() {
        val aff = mapOf("b" to TrackAffinity(5, 5, 0, 0), "c" to TrackAffinity(5, 0, 5, 0))
        assertEquals(listOf("x", "b", "a"), SmartShuffle.seeds(listOf("a", "b", "c", "x"), aff, "x"))
        assertEquals(listOf("b"), SmartShuffle.seeds(listOf("b"), aff, null))
    }

    @Test fun weightNeverZeroOrHuge() {
        val w1 = SmartShuffle.weight(TrackAffinity(1000, 0, 1000, now), now)
        val w2 = SmartShuffle.weight(TrackAffinity(1000, 1000, 0, 0), now)
        assertTrue(w1 > 0.0 && w1 <= 3.0)
        assertTrue(w2 > 0.0 && w2 <= 3.0)
        assertEquals(1.0, SmartShuffle.weight(null, now), 0.0)
    }

    @Test fun primaryArtistKeepsBandNames() {
        assertEquals("Ricchi e Poveri", StatsRepository.primaryArtist("Ricchi e Poveri"))
        assertEquals("Simon & Garfunkel", StatsRepository.primaryArtist("Simon & Garfunkel"))
        assertEquals("Mahmood", StatsRepository.primaryArtist("Mahmood, Blanco"))
        assertEquals("Anna", StatsRepository.primaryArtist("Anna feat. Guè"))
        assertEquals("Artista sconosciuto", StatsRepository.primaryArtist("   "))
    }

    @Test fun bestStreak() {
        val d = LocalDate.of(2026, 1, 1)
        assertEquals(0, StatsRepository.bestStreak(emptySet()))
        assertEquals(1, StatsRepository.bestStreak(setOf(d)))
        assertEquals(3, StatsRepository.bestStreak(setOf(d, d.plusDays(1), d.plusDays(2), d.plusDays(5))))
        assertEquals(2, StatsRepository.bestStreak(setOf(LocalDate.of(2025, 12, 31), d))) // a cavallo dell'anno
    }
}
