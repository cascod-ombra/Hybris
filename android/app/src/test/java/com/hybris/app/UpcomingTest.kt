package com.hybris.app

import com.hybris.app.data.local.AppleLookupEntity
import com.hybris.app.data.local.FollowDao
import com.hybris.app.data.local.FollowedArtistEntity
import com.hybris.app.data.local.ReleaseDateEntity
import com.hybris.app.data.local.ReleaseEntity
import com.hybris.app.data.releases.Release
import com.hybris.app.data.releases.ReleaseKind
import com.hybris.app.data.releases.Releases
import com.hybris.app.data.releases.ReleasesRepository
import com.hybris.app.data.releases.Upcoming
import com.hybris.app.data.releases.PAGE_CACHE_MS
import com.hybris.app.data.releases.justOut
import com.hybris.app.data.releases.pageExpiry
import com.hybris.app.data.releases.albumDate
import com.hybris.app.data.releases.appleDay
import com.hybris.app.data.releases.exactRelease
import com.hybris.app.data.releases.needsApple
import com.hybris.app.data.releases.nextCheck
import com.hybris.app.data.releases.playable
import com.hybris.app.data.ytmusic.AlbumPage
import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.model.Track
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Album non ancora usciti: date, etichette, abbinamento Apple, filtri e dati salvati. */
class UpcomingTest {
    private val rome = ZoneId.of("Europe/Rome")
    private val hour = 3_600_000L
    private val day = 24 * hour

    private fun at(text: String) = LocalDateTime.parse(text).atZone(rome).toInstant().toEpochMilli()
    private fun midnight(text: String) = LocalDate.parse(text).atStartOfDay(rome).toInstant().toEpochMilli()

    private val now = at("2026-12-30T12:00:00")

    private fun track(id: String) = Track(id, id, "Band", 180, "", "")

    private fun page(
        title: String = "Dischi", artist: String = "Hot Chip", subtitle: String = "Album • 2027",
        greyed: Set<String> = setOf("b"), countdown: Long? = null, tracks: List<String> = listOf("a", "b"),
        artists: List<String> = emptyList(), id: String = "MP1"
    ) = AlbumPage(
        id = id, title = title, typeAndYear = subtitle, artist = artist, artistId = null, info = "", thumbUrl = null,
        tracks = tracks.map(::track), artists = artists.map { ArtistItem("UC$it", it, "", null) },
        countdownEnd = countdown, greyed = greyed
    )

    private fun apple(vararg rows: Triple<String, String, String>): JsonObject = buildJsonObject {
        put("results", buildJsonArray {
            rows.forEach { (artist, name, date) ->
                add(buildJsonObject { put("artistName", artist); put("collectionName", name); put("releaseDate", date) })
            }
        })
    }

    private fun rel(
        id: String, year: Int? = 2026, subtitle: String = "", kind: ReleaseKind = ReleaseKind.ALBUM,
        releasedAt: Long? = null, upcoming: Upcoming? = null, verified: Boolean = true,
        seen: Long = now, baseline: Boolean = true, albumId: String? = null, pos: Int = 0
    ) = Release(
        artistId = "A", artistName = "Artista", id = id, kind = kind, title = id, subtitle = subtitle, thumbUrl = null,
        year = year, firstSeenAt = seen, baseline = baseline, position = pos, releasedAt = releasedAt,
        upcoming = upcoming, verified = verified, albumId = albumId
    )

    // ------------------------------------------------------------ Etichette

    @Test fun zeroOneAndManyDays() {
        val today = Upcoming(midnight("2026-12-30"), false)
        val tomorrow = Upcoming(midnight("2026-12-31"), false)
        val many = Upcoming(midnight("2027-01-08"), false)
        assertEquals(listOf("Oggi", "Domani", "Tra 9 giorni"), listOf(today, tomorrow, many).map { it.badge(now, rome) })
        assertEquals(listOf("Esce oggi", "Esce domani", "Esce tra 9 giorni"), listOf(today, tomorrow, many).map { it.dayLabel(now, rome) })
        assertNull(today.value(now, rome))
        assertNull(tomorrow.value(now, rome))
        assertEquals("9 giorni", many.value(now, rome))
        assertTrue(today.active(now, rome))
        assertFalse(today.active(at("2026-12-31T00:00:00"), rome))
    }

    @Test fun exactCountdownValue() {
        val release = Upcoming(now + 4 * hour + 12 * 60_000 + 33_000, true)
        assertEquals("04:12:33", release.value(now, rome))
        assertEquals("04:12:33", release.value(now + 500, rome))
        assertEquals("2 g 04:12:33", Upcoming(release.at + 2 * day, true).value(now, rome))
        assertEquals("1 g 00:00:00", Upcoming(now + day, true).value(now, rome))
    }

    @Test fun exactInstantPassed() {
        val release = Upcoming(now, true)
        assertTrue(release.active(now - 1, rome))
        assertFalse(release.active(now, rome))
        val out = rel("X", upcoming = release).at(now, rome)
        assertNull(out.upcoming)
        assertEquals(now, out.releasedAt)
    }

    @Test fun daylightSavingChange() {
        // In Italia il 28/03/2027 dura 23 ore: i giorni sono di calendario, il conto è di ore vere.
        val before = at("2027-03-27T00:00:00")
        val release = Upcoming(midnight("2027-03-29"), false)
        assertEquals("Tra 2 giorni", release.badge(before, rome))
        assertEquals("1 g 23:00:00", Upcoming(release.at, true).value(before, rome))
        assertEquals(midnight("2027-03-29"), Upcoming(midnight("2027-03-28"), false).nextCheck(at("2027-03-28T01:00:00"), rome))
    }

    @Test fun midnightBoundaryAndYearChange() {
        val newYear = Upcoming(midnight("2027-01-01"), false)
        assertEquals("Domani", newYear.badge(at("2026-12-31T23:59:59"), rome))
        assertEquals("Oggi", newYear.badge(at("2027-01-01T00:00:00"), rome))
        assertEquals("Tra 2 giorni", newYear.badge(at("2026-12-30T23:59:59"), rome))
    }

    @Test fun nextCheckIsAlwaysInTheFuture() {
        assertEquals(now + hour, Upcoming(now + hour, true).nextCheck(now, rome))
        // Il giorno stesso, senza orario: si ricontrolla a mezzanotte, non in continuazione.
        assertEquals(midnight("2026-12-31"), Upcoming(midnight("2026-12-30"), false).nextCheck(now, rome))
    }

    // ------------------------------------------------------------ Lettura della pagina

    private fun header(value: String?) = Json.parseToJsonElement(
        if (value == null) "{}" else """{"countdownTimer":{"countdownTimerViewModel":{"countdownEndTimestampMs":$value}}}"""
    ).jsonObject

    @Test fun countdownIsReadOrIgnored() {
        assertEquals(1_799_967_600_000L, YouTubeMusicClient.countdownEnd(header("\"1799967600000\"")))
        listOf(null, "\"\"", "\"presto\"", "\"-5\"", "\"12\"", "null", "{}", "\"99999999999999999999\"").forEach {
            assertNull("$it", YouTubeMusicClient.countdownEnd(header(it)))
        }
        val grey = Json.parseToJsonElement("""{"musicItemRendererDisplayPolicy":"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"}""").jsonObject
        assertTrue(YouTubeMusicClient.isGreyed(grey))
        assertFalse(YouTubeMusicClient.isGreyed(JsonObject(emptyMap())))
    }

    @Test fun onlySomePagesNeedApple() {
        assertTrue(page().needsApple(now, rome))
        assertTrue(page(subtitle = "Album").needsApple(now, rome))
        assertFalse(page(greyed = emptySet()).needsApple(now, rome))
        assertFalse(page(countdown = now + day).needsApple(now, rome))
        assertTrue(page(countdown = now - day).needsApple(now, rome))
        // Vecchio album bloccato nel paese: mai chiesto ad Apple.
        assertFalse(page(subtitle = "Album • 2019").needsApple(now, rome))
        assertNull(page().exactRelease(now))
        assertEquals(Upcoming(now + day, true), page(countdown = now + day).exactRelease(now))
    }

    // ------------------------------------------------------------ Apple

    private val today = LocalDate.parse("2026-12-30")
    private val date = "2027-01-08T08:00:00Z"

    @Test fun appleNeedsSameArtistAndTitle() {
        val p = page(title = "Una Città!", artist = "Beyoncé e Altro", artists = listOf("Beyoncé", "Altro"))
        assertEquals(LocalDate.parse("2027-01-08"), appleDay(apple(Triple("BEYONCE", "una citta", date)), p, today))
        assertEquals(LocalDate.parse("2027-01-08"), appleDay(apple(Triple("Altro", "Una città - Single", date)), p.copy(typeAndYear = "Singolo in uscita"), today))
        assertNull(appleDay(apple(Triple("Qualcun altro", "Una Città!", date)), p, today))
        assertNull(appleDay(apple(Triple("Beyoncé", "Un'altra città", date)), p, today))
    }

    @Test fun futureSingleWithTheSameTitleDoesNotDateTheAlbum() {
        val single = Triple("Hot Chip", "Disco - Single", "2027-01-15T08:00:00Z")
        val album = Triple("Hot Chip", "Disco", "2027-03-05T08:00:00Z")
        val p = page(title = "Disco")
        assertEquals(LocalDate.parse("2027-03-05"), appleDay(apple(single, album), p, today))
        assertNull(appleDay(apple(single), p, today))
    }

    @Test fun deluxeIsNotTheStandardAlbum() {
        val standard = page(title = "Disco")
        val deluxe = page(title = "Disco (Deluxe)")
        val both = apple(Triple("Hot Chip", "Disco (Deluxe)", date), Triple("Hot Chip", "Disco", "2027-02-01T08:00:00Z"))
        assertEquals(LocalDate.parse("2027-02-01"), appleDay(both, standard, today))
        assertEquals(LocalDate.parse("2027-01-08"), appleDay(both, deluxe, today))
    }

    @Test fun appleRefusesPastAndBrokenDates() {
        val p = page(title = "Disco")
        assertNull(appleDay(apple(Triple("Hot Chip", "Disco", "2020-01-01T08:00:00Z")), p, today))
        assertNull(appleDay(apple(Triple("Hot Chip", "Disco", "presto")), p, today))
        assertNull(appleDay(JsonObject(emptyMap()), p, today))
        assertEquals(today, appleDay(apple(Triple("Hot Chip", "Disco", "2026-12-30T08:00:00Z")), p, today))
    }

    // ------------------------------------------------------------ La data da tenere

    private fun keep(
        previous: ReleaseDateEntity?, p: AlbumPage?, appleDate: String? = null, failed: Boolean = false, time: Long = now
    ) = albumDate("MP1", previous, p, appleDate?.let(LocalDate::parse), failed, time, rome)

    private fun coming(dayText: String) = ReleaseDateEntity("MP1", midnight(dayText), false)

    @Test fun countdownBeatsEverythingAndCanMove() {
        val first = keep(null, page(countdown = now + day))
        assertEquals(ReleaseDateEntity("MP1", now + day, true), first)
        assertEquals(ReleaseDateEntity("MP1", now + 3 * day, true), keep(first, page(countdown = now + 3 * day)))
        // Finito il conto: uscito in quell'istante, anche se i brani sono ancora grigi.
        assertEquals(ReleaseDateEntity("MP1", now + day), keep(first, page(), time = now + 2 * day))
    }

    @Test fun appleDateMovesAndIsWithdrawn() {
        val first = keep(null, page(), "2027-01-08")
        assertEquals(coming("2027-01-08"), first)
        assertEquals(coming("2027-02-05"), keep(first, page(), "2027-02-05"))
        assertNull(keep(first, page()))
    }

    @Test fun networkFailureKeepsStoredData() {
        val stored = coming("2027-01-08")
        assertEquals(stored, keep(stored, page(), failed = true))
        assertEquals(stored, keep(stored, null))
        assertEquals(stored, keep(stored, page(greyed = emptySet(), tracks = emptyList())))
        val old = ReleaseDateEntity("MP1", 5L, verified = false)
        assertEquals(old, keep(old, page(), failed = true))
    }

    @Test fun dayOnlyReleaseDay() {
        val stored = coming("2026-12-30")
        // Il giorno stesso coi brani ancora grigi: "Esce oggi".
        assertEquals(stored, keep(stored, page()))
        assertEquals(stored, keep(stored, page(), "2026-12-30"))
        // Brani non più grigi: uscito, col giorno annunciato.
        assertEquals(ReleaseDateEntity("MP1", midnight("2026-12-30")), keep(stored, page(greyed = emptySet())))
        // Il giorno dopo, ancora grigi: non è più in arrivo.
        assertEquals(ReleaseDateEntity("MP1", midnight("2026-12-30")), keep(stored, page(), time = now + day))
    }

    @Test fun releasedEarlyIsDatedToday() {
        assertEquals(ReleaseDateEntity("MP1", midnight("2026-12-30")), keep(coming("2027-01-08"), page(greyed = emptySet())))
    }

    @Test fun oldSingleDateOfAnUpcomingAlbumIsCorrected() {
        val wrong = ReleaseDateEntity("MP1", now - 20 * day, verified = false)
        assertEquals(coming("2027-01-08"), keep(wrong, page(), "2027-01-08"))
        assertEquals(ReleaseDateEntity("MP1", now + day, true), keep(wrong, page(countdown = now + day)))
        // Apple non lo conosce: la data resta. Con un anno futuro sulla pagina resta da ricontrollare
        // (e quindi fuori dalle uscite), altrimenti vale come ricontrollata.
        assertEquals(wrong, keep(wrong, page()))
        assertEquals(wrong.copy(verified = true), keep(wrong, page(subtitle = "Album • 2026")))
    }

    // ------------------------------------------------------------ Uscito, coi brani ancora grigi

    private val locked2026 = page(subtitle = "Album • 2026")

    @Test fun pastAppleDayMeansReleased() {
        val single = apple(Triple("Hot Chip", "Dischi - Single", "2026-03-05T08:00:00Z"))
        val album = apple(Triple("Hot Chip", "Dischi", "2026-06-05T08:00:00Z"))
        assertEquals(LocalDate.parse("2026-06-05"), appleDay(album, locked2026, today))
        // Il singolo che anticipa l'album non dice che l'album è uscito; per la pagina di un singolo sì.
        assertNull(appleDay(single, locked2026, today))
        assertEquals(LocalDate.parse("2026-03-05"), appleDay(single, page(subtitle = "Singolo • 2026"), today))
        // Un disco vecchio con lo stesso nome di quello annunciato per il 2027.
        assertNull(appleDay(album, page(), today))
        // Se c'è anche un giorno futuro, vince quello.
        val both = apple(
            Triple("Hot Chip", "Dischi", "2026-06-05T08:00:00Z"), Triple("Hot Chip", "Dischi", "2027-01-08T08:00:00Z")
        )
        assertEquals(LocalDate.parse("2027-01-08"), appleDay(both, locked2026, today))
    }

    @Test fun regionLockedReleaseKeepsItsDate() {
        val good = ReleaseDateEntity("MP1", midnight("2026-06-05"))
        assertEquals(good, keep(good, locked2026, "2026-06-05"))
        assertEquals(good, keep(null, locked2026, "2026-06-05"))
        // La data mai ricontrollata (forse del singolo) prende il giorno di Apple.
        assertEquals(good, keep(ReleaseDateEntity("MP1", midnight("2026-03-05"), verified = false), locked2026, "2026-06-05"))
        assertEquals(good, keep(good, locked2026))
        // E con la data ricontrollata non è più da riaprire a ogni controllo.
        listOf(keep(good, locked2026), keep(null, locked2026, "2026-06-05")).forEach { date ->
            val stored = rel("MP1", year = 2026).dated(date)
            assertTrue(Releases.albumCandidates(listOf(stored), now, 2026).isEmpty())
        }
    }

    @Test fun regionLockedReleaseIsSavedNotForgotten() = runBlocking {
        val dao = FakeDao()
        var asked = 0
        val repo = repo(dao, { now }, engine = MockEngine {
            asked++
            respond("""{"results":[{"artistName":"Hot Chip","collectionName":"Dischi","releaseDate":"2026-06-05T08:00:00Z"}]}""", HttpStatusCode.OK)
        })
        val day = LocalDate.parse("2026-06-05").atStartOfDay(zone).toInstant().toEpochMilli()
        assertNull(repo.resolveAlbum(locked2026))
        assertNull(repo.resolveAlbum(locked2026))
        assertEquals(ReleaseDateEntity("MP1", day), dao.dates["MP1"])
        assertEquals(1, asked)
    }

    @Test fun justReleasedStaysLockedForAnHour() {
        val stored = ReleaseDateEntity("MP1", now - 5 * 60_000, true)
        assertEquals(stored, keep(stored, page()))
        assertTrue(Upcoming(stored.releasedAt, true).justOut(now))
        // Brani non più grigi, o passata l'ora: uscito in quell'istante.
        val out = ReleaseDateEntity("MP1", stored.releasedAt)
        assertEquals(out, keep(stored, page(greyed = emptySet())))
        assertEquals(out, keep(stored, page(), time = now + hour))
        // Lo stesso con l'orario letto sulla pagina, mai salvato prima.
        assertEquals(stored, keep(null, page(countdown = stored.releasedAt)))
    }

    @Test fun openingJustAfterTheInstantKeepsGreyedSongsLocked() = runBlocking {
        val dao = FakeDao()
        var asked = 0
        var read = 0
        val repo = repo(dao, { now }, engine = MockEngine { asked++; respond("{}", HttpStatusCode.OK) }) { read++; page() }
        dao.dates["MP1"] = ReleaseDateEntity("MP1", now - 60_000, true)
        val date = repo.resolveAlbum(page())
        assertEquals(Upcoming(now - 60_000, true), date)
        assertEquals(listOf("a"), page().tracks.playable(if (date != null) page().greyed else emptySet()).map { it.id })
        assertEquals(0, asked + read)
    }

    // ------------------------------------------------------------ Conto alla rovescia omesso a caso

    @Test fun missingCountdownKeepsTheStoredInstant() = runBlocking {
        val dao = FakeDao()
        var asked = 0
        var read = 0
        val repo = repo(dao, { now }, engine = MockEngine { asked++; respond("{}", HttpStatusCode.OK) }) { read++; page() }
        val first = now + 3 * day
        assertEquals(Upcoming(first, true), repo.resolveAlbum(page(countdown = first)))
        assertEquals(Upcoming(first, true), repo.resolveAlbum(page()))
        assertEquals(ReleaseDateEntity("MP1", first, true), dao.dates["MP1"])
        assertEquals(0, asked + read)
        // Un conto alla rovescia nuovo sposta la data.
        assertEquals(Upcoming(first + day, true), repo.resolveAlbum(page(countdown = first + day)))
        assertEquals(Upcoming(first + day, true), repo.resolveAlbum(page()))
        assertEquals(0, asked + read)
    }

    @Test fun pageIsReadOnceMoreBeforeAskingApple() = runBlocking {
        var asked = 0
        var read = 0
        var again: () -> AlbumPage = { page(countdown = now + day) }
        val engine = MockEngine { asked++; respond("""{"results":[]}""", HttpStatusCode.OK) }
        fun fresh(dao: FakeDao) = repo(dao, { now }, engine) { read++; again() }

        val dao = FakeDao()
        assertEquals(Upcoming(now + day, true), fresh(dao).resolveAlbum(page()))
        assertEquals(1 to 0, read to asked)
        assertEquals(ReleaseDateEntity("MP1", now + day, true), dao.dates["MP1"])

        // Anche la seconda lettura senza conto: una sola, poi Apple.
        again = { page() }
        assertNull(fresh(FakeDao()).resolveAlbum(page()))
        assertEquals(2 to 1, read to asked)
        // Lettura non riuscita: si ripiega su Apple.
        again = { throw IOException("rete assente") }
        assertNull(fresh(FakeDao()).resolveAlbum(page()))
        assertEquals(3 to 2, read to asked)
        // Limite del controllo finito: niente seconda lettura.
        assertNull(fresh(FakeDao()).resolveAlbum(page()) { false })
        assertEquals(3 to 3, read to asked)
        // Vecchio album bloccato nel paese: nessuna delle due.
        assertNull(fresh(FakeDao()).resolveAlbum(page(subtitle = "Album • 2019")))
        assertEquals(3 to 3, read to asked)
    }

    // ------------------------------------------------------------ Pagine in memoria e date tolte

    @Test fun cachedPageNeverOutlivesTheRelease() {
        assertNull(pageExpiry(page(greyed = emptySet()), now, rome))
        assertNull(pageExpiry(page(subtitle = "Album • 2019"), now, rome))
        assertEquals(now + PAGE_CACHE_MS, pageExpiry(page(), now, rome))
        assertEquals(now + PAGE_CACHE_MS, pageExpiry(page(countdown = now + day), now, rome))
        assertEquals(now + 1000, pageExpiry(page(countdown = now + 1000), now, rome))
        assertEquals(now, pageExpiry(page(countdown = now - 1000), now, rome))
        assertEquals(midnight("2026-12-31"), pageExpiry(page(), at("2026-12-30T23:59:00"), rome))
    }

    @Test fun onlyReleasesAnArtistHadLoseTheirDate() = runBlocking {
        val dao = FakeDao()
        fun row(id: String) = ReleaseEntity.of(rel(id))
        dao.stored = listOf(row("KEPT"), row("GONE"))
        dao.follow = FollowedArtistEntity("A", "Artista", null, followedAt = 0L)
        dao.replaceReleases("A", listOf(row("KEPT"), row("NEW")), now, "Artista", null)
        assertEquals(listOf("GONE"), dao.withdrawn)
        dao.withdrawn.clear()
        dao.unfollow("A")
        assertEquals(listOf("KEPT", "GONE"), dao.withdrawn)
    }

    @Test fun regionLockedAlbumIsUntouched() {
        val old = ReleaseDateEntity("MP1", 5L, verified = false)
        assertEquals(old, keep(old, page(subtitle = "Album • 2019")))
        val checked = ReleaseDateEntity("MP1", 5L)
        assertEquals(checked, keep(checked, page()))
        assertNull(keep(null, page(subtitle = "Album • 2019")))
        assertEquals(ReleaseDateEntity("MP1", 5L), keep(old, page(greyed = emptySet())))
    }

    // ------------------------------------------------------------ Elenchi

    @Test fun upcomingNeverCountsAsReleased() {
        val year = 2026
        val list = listOf(
            rel("SOON", year = 2026, upcoming = Upcoming(now + day, true), baseline = false),
            rel("v", kind = ReleaseKind.FEATURE, albumId = "SOON", releasedAt = now - day),
            rel("CARD", year = null, subtitle = "Album in uscita", baseline = false),
            rel("NEXT", year = 2027, baseline = false),
            // Data salvata prima dell'aggiornamento: era quella del singolo.
            rel("WRONG", year = null, subtitle = "Album in uscita", releasedAt = now - day, verified = false),
            rel("OK", releasedAt = now - day)
        )
        assertEquals(listOf("OK"), Releases.forHome(list, now, year).map { it.id })
        assertEquals(listOf("OK"), Releases.forArtist(list, now, year).map { it.id })
        assertEquals(listOf("SOON"), Releases.coming(list).map { it.id })
    }

    @Test fun releasedAlbumAppearsEvenIfSeenLongAgo() {
        val album = rel("ALB", year = 2027, releasedAt = at("2027-01-08T00:00:00"), seen = now - 90 * day, baseline = false)
        val later = at("2027-01-09T12:00:00")
        assertEquals(listOf("ALB"), Releases.forHome(listOf(album), later, 2027).map { it.id })
        val justOut = rel("OUT", year = 2027, upcoming = Upcoming(later - hour, true), seen = now - 90 * day).at(later, rome)
        assertEquals(listOf("OUT"), Releases.forHome(listOf(justOut), later, 2027).map { it.id })
    }

    @Test fun comingIsSortedUniqueAndCapped() {
        val list = (30 downTo 1).map { rel("R$it", upcoming = Upcoming(now + it * day, true)) }
        val sorted = Releases.coming(list + list)
        assertEquals((1..20).map { "R$it" }, sorted.map { it.id })
    }

    @Test fun candidatesAreAtMostSixAndSkipCheckedReleases() {
        val done = rel("DONE", releasedAt = now - day)
        val older = rel("OLD", year = 2025, verified = false)
        val unchecked = rel("UNCHECKED", releasedAt = now - day, verified = false)
        val many = (1..8).map { rel("N$it", year = null, pos = it) }
        val card = rel("CARD", year = null, subtitle = "Album in uscita", pos = 9)
        val ids = Releases.albumCandidates(listOf(done, older, unchecked) + many + card, now, 2026).map { it.id }
        assertEquals(6, ids.size)
        assertEquals("CARD", ids.first())
        assertEquals(listOf("UNCHECKED"), Releases.albumCandidates(listOf(done, older, unchecked), now, 2026).map { it.id })
    }

    @Test fun greyedSongsAreNotPlayable() {
        val tracks = listOf(track("a"), track("b"), track("c"))
        assertEquals(listOf("a", "c"), tracks.playable(setOf("b")).map { it.id })
        assertEquals(tracks, tracks.playable(emptySet()))
        assertTrue(tracks.playable(setOf("a", "b", "c")).isEmpty())
    }

    // ------------------------------------------------------------ Richieste e salvataggio

    private class FakeDao : FollowDao() {
        val dates = HashMap<String, ReleaseDateEntity>()
        val lookups = HashMap<String, AppleLookupEntity>()
        var stored: List<ReleaseEntity> = emptyList()
        var follow: FollowedArtistEntity? = null
        val withdrawn = mutableListOf<String>()
        override suspend fun releaseDates(ids: List<String>) = ids.mapNotNull { dates[it] }
        override suspend fun upsertReleaseDates(items: List<ReleaseDateEntity>) { items.forEach { dates[it.id] = it } }
        override suspend fun forgetDate(id: String) { dates.remove(id) }
        override suspend fun appleLookup(id: String) = lookups[id]
        override suspend fun saveAppleLookup(item: AppleLookupEntity) { lookups[item.id] = item }
        override suspend fun forgetWithdrawn(ids: List<String>) { withdrawn += ids }
        override fun followedFlow(): Flow<List<FollowedArtistEntity>> = flowOf(emptyList())
        override fun releasesFlow(): Flow<List<ReleaseEntity>> = flowOf(emptyList())
        override fun releaseDatesFlow(): Flow<List<ReleaseDateEntity>> = flowOf(emptyList())
        override suspend fun followed(): List<FollowedArtistEntity> = emptyList()
        override suspend fun followedById(id: String): FollowedArtistEntity? = follow
        override suspend fun follow(artist: FollowedArtistEntity) = Unit
        override suspend fun followAll(artists: List<FollowedArtistEntity>) = Unit
        override suspend fun markChecked(id: String, at: Long, name: String, thumb: String?) = Unit
        override suspend fun deleteFollow(id: String) = Unit
        override suspend fun deleteReleases(artistId: String) = Unit
        override suspend fun followedReleases(): List<ReleaseEntity> = emptyList()
        override suspend fun releasesOf(artistId: String): List<ReleaseEntity> = stored
        override suspend fun upsertReleases(items: List<ReleaseEntity>) = Unit
    }

    /** Il client YouTube non serve a resolveAlbum: se ne crea uno vuoto, senza Android. */
    private fun noClient(): YouTubeMusicClient {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val create = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return create.invoke(unsafe, YouTubeMusicClient::class.java) as YouTubeMusicClient
    }

    private val zone = ZoneId.systemDefault()

    private fun repo(
        dao: FakeDao, clock: () -> Long = System::currentTimeMillis, engine: MockEngine,
        reread: suspend (String) -> AlbumPage = { throw IOException("non riletta") }
    ) = ReleasesRepository(dao, noClient(), CoroutineScope(Dispatchers.Unconfined), clock, engine, reread)

    @Test fun appleIsAskedOncePerSixHoursAndOnlyArtistAndTitle() = runBlocking {
        var clock = System.currentTimeMillis()
        val release = java.time.Instant.ofEpochMilli(clock).atZone(zone).toLocalDate().plusDays(10)
        val asked = mutableListOf<io.ktor.client.request.HttpRequestData>()
        var broken = false
        var found = true
        val engine = MockEngine { request ->
            asked += request
            if (broken) throw IOException("rete assente")
            val rows = if (found) """{"artistName":"Hot Chip","collectionName":"Dischi","releaseDate":"${release}T08:00:00Z"}""" else ""
            respond("""{"results":[$rows]}""", HttpStatusCode.OK)
        }
        val dao = FakeDao()
        val repo = repo(dao, { clock }, engine)
        val p = page(subtitle = "Album")

        val first = repo.resolveAlbum(p)
        assertEquals(Upcoming(release.atStartOfDay(zone).toInstant().toEpochMilli(), false), first)
        assertEquals(first, repo.resolveAlbum(p))
        assertEquals(1, asked.size)
        assertEquals("itunes.apple.com", asked[0].url.host)
        assertEquals("Hot Chip Dischi", asked[0].url.parameters["term"])
        assertEquals(setOf("term", "entity", "country", "limit"), asked[0].url.parameters.names())
        assertEquals("Music/1.0", asked[0].headers[HttpHeaders.UserAgent])

        // Rete giù al controllo dopo: la data resta.
        clock += 7 * hour
        broken = true
        assertEquals(first, repo.resolveAlbum(p))
        assertEquals(2, asked.size)
        // Anche il fallimento vale sei ore.
        assertEquals(first, repo.resolveAlbum(p))
        assertEquals(2, asked.size)

        // Apple risponde e non lo ha più: ritirato. Anche il "niente" si ricorda.
        clock += 7 * hour
        broken = false
        found = false
        assertNull(repo.resolveAlbum(p))
        assertNull(repo.resolveAlbum(p))
        assertEquals(3, asked.size)
        assertTrue(dao.dates.isEmpty())
    }

    @Test fun badAppleAnswerNeverBreaksThePage() = runBlocking {
        listOf("non json", "{}", """{"results":3}""").forEach { body ->
            val repo = repo(FakeDao(), engine = MockEngine { respond(body, HttpStatusCode.OK) })
            assertNull(body, repo.resolveAlbum(page()))
        }
        val dao = FakeDao()
        val repo = repo(dao, engine = MockEngine { respond("", HttpStatusCode.InternalServerError) })
        assertNull(repo.resolveAlbum(page()))
        assertTrue(dao.lookups.getValue("MP1").failed)
    }

    @Test fun countdownNeedsNoRequest() = runBlocking {
        var asked = 0
        val dao = FakeDao()
        val repo = repo(dao, engine = MockEngine { asked++; respond("""{"results":[]}""", HttpStatusCode.OK) })
        val end = System.currentTimeMillis() + day
        assertEquals(Upcoming(end, true), repo.resolveAlbum(page(countdown = end)))
        assertNull(repo.resolveAlbum(page(greyed = emptySet(), id = "MP2")))
        assertEquals(0, asked)
        assertEquals(ReleaseDateEntity("MP1", end, true), dao.dates["MP1"])
    }
}
