package com.hybris.app

import com.hybris.app.data.backup.BPlaylist
import com.hybris.app.data.backup.BTrack
import com.hybris.app.data.backup.BackupImport
import com.hybris.app.data.backup.BackupRepository
import com.hybris.app.data.backup.BackupSnapshot
import com.hybris.app.data.backup.ImportPlan
import com.hybris.app.data.cloud.Backup
import com.hybris.app.data.cloud.CloudCopy
import com.hybris.app.data.cloud.CloudFile
import com.hybris.app.data.cloud.CloudItem
import com.hybris.app.data.cloud.CloudManager
import com.hybris.app.data.cloud.CloudStore
import com.hybris.app.data.cloud.CloudTarget
import com.hybris.app.data.cloud.FolderError
import com.hybris.app.data.cloud.FolderException
import com.hybris.app.data.cloud.Part
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/** Backup in una cartella con una cartella in memoria al posto di quella vera del telefono. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudBackupTest {
    /** Cartella in memoria: chiave "nome" o "cartella/nome". */
    private class MemTarget : CloudTarget {
        val files = linkedMapOf<String, ByteArray>()
        val modified = hashMapOf<String, Long>()
        var failWith: FolderException? = null
        var failListFolder: FolderException? = null
        val puts = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        var listFolderCalls = 0

        private fun key(name: String, folder: String?) = if (folder == null) name else "$folder/$name"

        fun put(name: String, body: ByteArray, folder: String? = null, at: Long = 0) {
            files[key(name, folder)] = body
            modified[key(name, folder)] = at
        }

        override suspend fun upload(name: String, body: ByteArray, folder: String?) {
            failWith?.let { throw it }
            files[key(name, folder)] = body
            puts += key(name, folder)
        }

        override suspend fun list(): List<CloudItem> {
            failWith?.let { throw it }
            return files.filterKeys { '/' !in it }.map { (k, v) -> CloudItem(k, v.size.toLong(), modified[k] ?: 0) }
        }

        override suspend fun listFolder(folder: String): List<CloudItem> {
            listFolderCalls++
            failListFolder?.let { throw it }
            failWith?.let { throw it }
            return files.filterKeys { it.startsWith("$folder/") }.map { (k, v) -> CloudItem(k.removePrefix("$folder/"), v.size.toLong(), modified[k] ?: 0) }
        }

        override suspend fun download(name: String, folder: String?): ByteArray {
            failWith?.let { throw it }
            return files[key(name, folder)] ?: throw FolderException(FolderError.Io("non trovato"))
        }

        override suspend fun delete(name: String, folder: String?) {
            failWith?.let { throw it }
            files.remove(key(name, folder))
            deleted += key(name, folder)
        }
    }


    // ------------------------------------------------------------ file

    private fun play(id: String, at: Long) = com.hybris.app.data.backup.BPlay(id, "T $id", "A", "A", startedAt = at, listenedMs = 1000, durationMs = 2000, completed = true, skipped = false)

    private fun track(id: String, fav: Boolean = false) = BTrack(id, "T $id", "A", 200, favorite = fav, favoriteAt = if (fav) 5 else 0, lastPlayedAt = 999)

    private fun library() = BackupSnapshot(
        tracks = listOf(track("a"), track("b", true), track("c"), track("d")),
        playlists = listOf(BPlaylist("p1", "Viaggio", trackIds = listOf("c", "a"), createdAt = 1, updatedAt = 2))
    )

    @Test fun reducedFileKeepsPlaylistsFavouritesAndHistory() {
        val r = CloudFile.reduce(library().copy(tags = listOf(com.hybris.app.data.backup.BTag("a", "x")), plays = listOf(play("d", 7), play("a", 3))))
        assertEquals(listOf("a", "b", "c"), r.tracks.map { it.id })
        assertTrue("ultimo ascolto tenuto", r.tracks.all { it.lastPlayedAt == 999L })
        assertEquals("ascolti dal più vecchio, anche di brani non in libreria", listOf(3L, 7L), r.plays.map { it.startedAt })
        assertTrue(r.tags.isEmpty() && r.lyrics.isEmpty() && r.followed.isEmpty())
        val bytes = CloudFile.encode(r, CloudFile.Device("android", "abc", "Telefono"))
        val back = BackupRepository.decodeBytes(bytes)
        assertEquals(r.playlists, back.playlists)
        assertEquals("android", CloudFile.device(bytes).platform)
        assertEquals("hybris-android-0123456789ab.json", CloudFile.fileName("android", "0123456789ABCDEF"))
        val h = CloudFile.contentHash(r)
        assertEquals(h, CloudFile.contentHash(r.copy(exportedAt = 77)))
        assertFalse(h == CloudFile.contentHash(r.copy(playlists = listOf(r.playlists[0].copy(trackIds = listOf("a", "c"))))))
        // Ascoltare non cambia l'impronta: niente invii solo per gli ascolti.
        assertEquals(h, CloudFile.contentHash(r.copy(plays = r.plays + play("b", 50), tracks = r.tracks.map { it.copy(lastPlayedAt = 12345) })))
        assertFalse(h == CloudFile.contentHash(r.copy(tracks = r.tracks.map { it.copy(favorite = true) })))
    }

    // ------------------------------------------------------------ Windows → telefono, PC spento


    private fun fixture(): ByteArray = javaClass.classLoader!!.getResourceAsStream("cloud/hybris-windows-3900d6859f54.json")!!.readBytes()

    private val folderUri = "content://prova/tree/Hybris"

    private fun TestScope.manager(
        dir: File, target: MemTarget, local: () -> BackupSnapshot, imported: MutableList<BackupSnapshot>, changes: MutableSharedFlow<Long> = MutableSharedFlow(),
        settings: CloudFile.Settings? = null,
        applied: MutableList<CloudFile.Settings> = mutableListOf(),
        linked: Boolean = true,
        versionDay: String = ""
    ): Pair<CloudManager, CloudStore> {
        val store = CloudStore(File(dir, "state.json"))
        if (linked) store.update { it.copy(folderUri = folderUri, folderName = "Hybris", linkedAt = 1, versionDay = versionDay) }
        val m = CloudManager(
            scope = this.backgroundScope, store = store, open = { target },
            snapshot = { local() }, decode = BackupRepository::decodeBytes,
            importSnapshot = { s -> imported += s; BackupImport.plan(local(), s) },
            changes = changes, deviceName = "Telefono di prova", log = {}, now = { testScheduler.currentTime + 1_000_000_000L },
            settings = { settings },
            applySettings = { applied += it; true },
            zone = ZoneOffset.UTC
        )
        return m to store
    }

    /** Giorno locale (UTC nei test) dell'orologio del manager. */
    private fun TestScope.day(): String = Instant.ofEpochMilli(testScheduler.currentTime + 1_000_000_000L).atZone(ZoneOffset.UTC).toLocalDate().toString()

    /** Fa girare anche il lavoro lanciato nel backgroundScope (advanceUntilIdle lo ignora). */
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    private fun tmp(): File = kotlin.io.path.createTempDirectory("cloudtest").toFile()

    @Test fun windowsPlaylistIsRestoredOnThePhoneFromTheFolderOnly() = runTest(StandardTestDispatcher()) {
        val target = MemTarget().apply { put("hybris-windows-3900d6859f54.json", fixture(), at = 5); put("foto.jpg", ByteArray(1)) }
        val phone = BackupSnapshot(tracks = listOf(track("z", true)), playlists = listOf(BPlaylist("q", "Mia", trackIds = listOf("z"))))
        val imported = mutableListOf<BackupSnapshot>()
        val (m, _) = manager(tmp(), target, { phone }, imported)
        m.restore()
        settle()
        assertEquals(1, imported.size)
        val plan: ImportPlan = BackupImport.plan(phone, imported[0])
        assertEquals(listOf("Viaggio", "Creata sul PC"), plan.newPlaylists.map { it.name })
        assertEquals(listOf("c", "a"), plan.newPlaylists[0].trackIds)
        assertEquals(listOf("d", "b"), plan.newPlaylists[1].trackIds)
        assertTrue(plan.newTracks.any { it.id == "b" && it.favorite })
        assertTrue("la playlist del telefono resta", plan.newPlaylists.none { it.name == "Mia" })
        assertTrue("ripristinare non scrive niente nella cartella", target.puts.isEmpty() && target.deleted.isEmpty())
    }

    @Test fun restoreWithAnEmptyFolderSaysSoAndImportsNothing() = runTest(StandardTestDispatcher()) {
        val imported = mutableListOf<BackupSnapshot>()
        val (m, _) = manager(tmp(), MemTarget(), { library() }, imported)
        val events = mutableListOf<String>()
        backgroundScope.launch { m.events.collect { events += it } }
        runCurrent()
        m.restore()
        settle()
        assertTrue(imported.isEmpty())
        assertEquals(1, events.size)
    }

    @Test fun autoSaveRuns30sAfterTheLastChangeAndSkipsUnchangedContent() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        var lib = library()
        val changes = MutableSharedFlow<Long>()
        // La copia di oggi c'è già: conta solo il conto alla rovescia dopo le modifiche.
        val (m, store) = manager(tmp(), target, { lib }, mutableListOf(), changes, versionDay = day())
        val latest = store.state.fileName
        m.start()
        runCurrent()
        changes.emit(1)
        advanceTimeBy(20_000)
        changes.emit(2) // il conto alla rovescia riparte
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue("non ancora", target.puts.isEmpty())
        advanceTimeBy(11_000)
        advanceUntilIdle()
        assertEquals(1, target.puts.count { it == latest })
        assertEquals("anche la copia del giorno", 1, target.puts.count { it.startsWith("versions/") })
        assertTrue(store.state.lastBackupAt > 0)
        // Stesso contenuto: nessun nuovo caricamento.
        changes.emit(3)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(1, target.puts.count { it == latest })
        // Contenuto cambiato: si ricarica.
        lib = lib.copy(playlists = lib.playlists + BPlaylist("p9", "Nuova", trackIds = listOf("d")))
        changes.emit(4)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(2, target.puts.count { it == latest })
        assertEquals("stesso giorno: niente pulizia", 0, target.listFolderCalls)
    }

    @Test fun ioErrorKeepsTheFolderAndShowsTheError() = runTest(StandardTestDispatcher()) {
        val target = MemTarget().apply { failWith = FolderException(FolderError.Io("cloud offline")) }
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf())
        m.backupNow()
        settle()
        assertTrue(store.linked)
        assertTrue(store.state.lastError.contains("Non riesco a scrivere"))
        assertEquals(0L, store.state.lastBackupAt)
        // Passati 5 minuti riprova da solo e, se la cartella torna, salva.
        target.failWith = null
        advanceTimeBy(5 * 60_000L + 1_000)
        runCurrent()
        assertTrue(store.state.lastBackupAt > 0)
        assertTrue(store.state.lastError.isEmpty())
    }

    @Test fun lostFolderUnlinksAndUnlinkForgetsIt() = runTest(StandardTestDispatcher()) {
        val target = MemTarget().apply { failWith = FolderException(FolderError.Gone("permesso tolto")) }
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf())
        m.backupNow()
        settle()
        assertFalse("cartella sparita = da scegliere di nuovo", store.linked)
        assertTrue(store.state.lastError.contains("sceglila di nuovo"))
        store.update { it.copy(folderUri = folderUri, folderName = "Hybris", linkedAt = 1) }
        assertTrue(store.linked)
        m.unlink()
        assertFalse(store.linked)
        assertEquals("", store.state.folderName)
    }

    // ------------------------------------------------------------ copie del giorno

    @Test fun backupWritesLatestAndDailyCopyAndPrunesOncePerDay() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf(), settings = CloudFile.Settings("indigo", "HIGH"))
        val me = store.state.deviceId.take(12)
        val today = java.time.LocalDate.parse(day())
        fun v(d: java.time.LocalDate, id: String = me, platform: String = "android") = "hybris-$platform-$id-$d.json"
        val todayName = v(today)
        val old1 = v(today.minusDays(30))
        val old2 = v(today.minusDays(45))
        // Le 29 copie prima di oggi restano: con quella di oggi sono le 30 più recenti.
        (1L..29L).forEach { target.put(v(today.minusDays(it)), "{}".toByteArray(), Backup.VERSIONS) }
        target.put(old1, "{}".toByteArray(), Backup.VERSIONS)
        target.put(old2, "{}".toByteArray(), Backup.VERSIONS)
        target.put(v(today.minusDays(100), id = "ffffffffffff"), "{}".toByteArray(), Backup.VERSIONS)
        target.put(v(today.minusDays(100), platform = "windows"), "{}".toByteArray(), Backup.VERSIONS)
        target.put("leggimi.txt", "x".toByteArray(), Backup.VERSIONS)
        m.backupNow()
        settle()
        assertEquals(listOf(store.state.fileName, "versions/$todayName"), target.puts)
        assertTrue("stessi byte per l'ultima copia e quella del giorno", target.files[store.state.fileName]!!.contentEquals(target.files["versions/$todayName"]!!))
        assertTrue(target.files[store.state.fileName]!!.toString(Charsets.UTF_8).contains("\"theme\": \"indigo\""))
        assertEquals("solo le copie di questo dispositivo oltre i 30 giorni", listOf("versions/$old1", "versions/$old2").sorted(), target.deleted.sorted())
        assertEquals(today.toString(), store.state.versionDay)
        assertTrue(store.state.lastError.isEmpty())

        // Secondo salvataggio dello stesso giorno: le due copie, ma niente elenco né cancellazioni.
        val calls = target.listFolderCalls
        val dels = target.deleted.size
        m.backupNow()
        settle()
        assertEquals(4, target.puts.size)
        assertEquals(calls, target.listFolderCalls)
        assertEquals(dels, target.deleted.size)
    }

    @Test fun failedPruneOnlyLogsAndRetriesTomorrow() = runTest(StandardTestDispatcher()) {
        val target = MemTarget().apply { failListFolder = FolderException(FolderError.Io("lento")) }
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf())
        m.backupNow()
        settle()
        assertTrue(store.state.lastBackupAt > 0)
        assertTrue("la pulizia fallita non è un errore", store.state.lastError.isEmpty())
        assertEquals(day(), store.state.versionDay)
    }

    @Test fun firstRunOfDayUploadsEvenIfNothingChanged() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        val lib = library()
        val (m, store) = manager(tmp(), target, { lib }, mutableListOf(), versionDay = day())
        store.update { it.copy(lastHash = CloudFile.contentHash(CloudFile.reduce(lib))) }
        m.start()
        runCurrent()
        advanceTimeBy(5 * 3600_000L)
        runCurrent()
        assertTrue("stesso giorno e niente di nuovo: nessun invio", target.puts.isEmpty())
        val firstDay = day()
        advanceTimeBy(24 * 3600_000L)
        runCurrent()
        val newDay = day()
        assertFalse(newDay == firstDay)
        assertEquals(2, target.puts.size)
        assertTrue(target.puts.any { it.startsWith("versions/") && it.endsWith("-$newDay.json") })
        assertEquals(newDay, store.state.versionDay)
        // Nelle ore dopo, lo stesso giorno: niente altro.
        val n = target.puts.size
        advanceTimeBy(3 * 3600_000L)
        runCurrent()
        assertEquals(n, target.puts.size)
    }

    @Test fun dailyTriggerNeedsAutoAndAFolder() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf())
        store.update { it.copy(auto = false) }
        m.start()
        advanceTimeBy(3 * 3600_000L)
        runCurrent()
        assertTrue(target.puts.isEmpty())
        val (m2, _) = manager(tmp(), target, { library() }, mutableListOf(), linked = false)
        m2.start()
        advanceTimeBy(3 * 3600_000L)
        runCurrent()
        assertTrue("senza cartella non si salva", target.puts.isEmpty())
    }

    // ------------------------------------------------------------ prima scelta della cartella

    @Test fun firstChoiceOffersTheNewestBackupOfAnotherDeviceOnce() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf(), linked = false)
        target.put(store.state.fileName, ByteArray(10), at = 300)
        target.put("hybris-windows-3900d6859f54.json", ByteArray(10), at = 200)
        target.put("hybris-android-aaaaaaaaaaaa.json", ByteArray(10), at = 100)
        target.put("hybris-android-aaaaaaaaaaaa-2026-11-28.json", ByteArray(10), Backup.VERSIONS, at = 400)
        m.linkFolder(folderUri, "Hybris")
        settle()
        assertTrue(store.linked)
        assertEquals("Hybris", store.state.folderName)
        assertTrue(store.state.restoreOffered)
        val offer = m.ui.value.firstRestore
        assertNotNull(offer)
        assertEquals("hybris-windows-3900d6859f54.json", offer!!.name)
        assertEquals("windows", offer.platform)
        assertNull(offer.folder)
        m.dismissFirstRestore()
        assertNull(m.ui.value.firstRestore)
        // Dimenticata e riscelta: la proposta non torna.
        m.unlink()
        m.linkFolder(folderUri, "Hybris")
        settle()
        assertTrue(store.linked)
        assertNull(m.ui.value.firstRestore)
    }

    @Test fun firstChoiceWithOnlyOwnFileOffersNothingAndUnreadableFolderIsNotLinked() = runTest(StandardTestDispatcher()) {
        val target = MemTarget()
        val (m, store) = manager(tmp(), target, { library() }, mutableListOf(), linked = false)
        target.put(store.state.fileName, ByteArray(10), at = 1)
        m.linkFolder(folderUri, "Hybris")
        settle()
        assertTrue(store.linked)
        assertTrue(store.state.restoreOffered)
        assertNull(m.ui.value.firstRestore)

        val broken = MemTarget().apply { failWith = FolderException(FolderError.Gone("permesso")) }
        val (m2, store2) = manager(tmp(), broken, { library() }, mutableListOf(), linked = false)
        m2.linkFolder(folderUri, "Hybris")
        settle()
        assertFalse("una cartella che non si legge non si ricorda", store2.linked)
        assertFalse(store2.state.restoreOffered)
    }

    @Test fun acceptingTheOfferRestoresEverythingFromThatCopy() = runTest(StandardTestDispatcher()) {
        val target = MemTarget().apply { put("hybris-windows-3900d6859f54.json", fixture(), at = 5) }
        val imported = mutableListOf<BackupSnapshot>()
        val phone = BackupSnapshot(tracks = listOf(track("z", true)))
        val (m, _) = manager(tmp(), target, { phone }, imported, linked = false)
        m.linkFolder(folderUri, "Hybris")
        settle()
        m.acceptFirstRestore()
        settle()
        assertNull(m.ui.value.firstRestore)
        assertEquals(1, imported.size)
        assertEquals(listOf("Viaggio", "Creata sul PC"), BackupImport.plan(phone, imported[0]).newPlaylists.map { it.name })
    }

    // ------------------------------------------------------------ ripristino dal manager

    @Test fun restoreOfADailyCopyWithOnlySomeParts() = runTest(StandardTestDispatcher()) {
        val imported = mutableListOf<BackupSnapshot>()
        val applied = mutableListOf<CloudFile.Settings>()
        val target = MemTarget()
        val (m, _) = manager(tmp(), target, { phoneLib }, imported, applied = applied)
        val name = "hybris-windows-3900d6859f54-2026-11-20.json"
        val bytes = CloudFile.encode(richCopy(), CloudFile.Device("windows", "3900d6859f54", "PC"), CloudFile.Settings("corallo", "DATA_SAVER"))
        target.put("hybris-windows-3900d6859f54.json", ByteArray(10), at = 50)
        target.put(name, bytes, Backup.VERSIONS, at = 20)
        target.put("hybris-android-aaaaaaaaaaaa-2026-11-25.json", ByteArray(10), Backup.VERSIONS, at = 25)
        target.put("strano.json", ByteArray(3), Backup.VERSIONS)
        var copies: List<CloudCopy>? = null
        backgroundScope.launch { copies = m.listCopies() }
        settle()
        assertNotNull(copies)
        assertEquals(listOf(null, "versions", "versions"), copies!!.map { it.folder })
        assertEquals(listOf("", "2026-11-25", "2026-11-20"), copies!!.map { it.day })
        m.restore(copies!!.last(), setOf(Part.PLAYLISTS, Part.HISTORY))
        settle()
        assertEquals(1, imported.size)
        assertTrue("niente cuori", imported[0].tracks.none { it.favorite })
        assertEquals(setOf("p", "h"), imported[0].tracks.map { it.id }.toSet())
        assertEquals(2, imported[0].plays.size)
        assertTrue("impostazioni non scelte", applied.isEmpty())
    }

    @Test fun settingsComeOnlyFromTheNewestFileThatHasThem() = runTest(StandardTestDispatcher()) {
        val imported = mutableListOf<BackupSnapshot>()
        val applied = mutableListOf<CloudFile.Settings>()
        val target = MemTarget()
        val (m, _) = manager(tmp(), target, { phoneLib }, imported, applied = applied)
        val settings = CloudFile.Settings("lavanda", "DATA_SAVER", setOf("recent", "mixes"))
        val newest = CloudFile.encode(CloudFile.reduce(library()), CloudFile.Device("android", "aaaaaaaaaaaa"), settings)
        val older = CloudFile.encode(CloudFile.reduce(library()), CloudFile.Device("android", "bbbbbbbbbbbb"), CloudFile.Settings("verde", "HIGH"))
        target.put("hybris-android-bbbbbbbbbbbb.json", older, at = 20)
        target.put("hybris-windows-3900d6859f54.json", fixture(), at = 30)
        target.put("hybris-android-aaaaaaaaaaaa.json", newest, at = 25)
        m.restore()
        settle()
        assertEquals("tutti e tre i file, il Windows senza impostazioni compreso", 3, imported.size)
        assertEquals(listOf(settings), applied)
    }

    @Test fun restoreWithoutAFolderDoesNothing() = runTest(StandardTestDispatcher()) {
        val imported = mutableListOf<BackupSnapshot>()
        val target = MemTarget().apply { put("hybris-windows-3900d6859f54.json", fixture(), at = 1) }
        val (m, _) = manager(tmp(), target, { phoneLib }, imported, linked = false)
        m.restore()
        settle()
        var copies: List<CloudCopy>? = listOf()
        backgroundScope.launch { copies = m.listCopies() }
        settle()
        assertTrue(imported.isEmpty())
        assertNull(copies)
    }

    @Test fun versionNamesRoundTrip() {
        val n = CloudFile.versionName("android", "0123456789ABCDEFfff", "2026-11-30")
        assertEquals("hybris-android-0123456789ab-2026-11-30.json", n)
        assertEquals(CloudFile.Version("android", "0123456789ab", "2026-11-30"), CloudFile.parseVersionName(n))
        assertEquals(CloudFile.Version("windows", "3900d6859f54", "2027-01-01"), CloudFile.parseVersionName("hybris-windows-3900d6859f54-2027-01-01.json"))
        for (bad in listOf(
            "hybris-android-0123456789ab.json", "hybris-android-0123456789ab-2026-13-01.json", "hybris-android-0123456789ab-2026-02-30.json",
            "hybris-android-0123456789AB-2026-11-30.json", "hybris-android-0123456789a-2026-11-30.json", "hybris-android-0123456789ab-2026-11-30.json.bak",
            "foto.jpg", "", "hybris--0123456789ab-2026-11-30.json"
        )) assertNull(bad, CloudFile.parseVersionName(bad))
        // Le copie del giorno non sono "copie più recenti" di un dispositivo.
        assertEquals("hybris-android-0123456789ab.json", CloudFile.fileName("android", "0123456789ab"))
    }

    @Test fun rotationKeepsThirtyDaysOfOwnCopiesOnly() {
        val me = "0123456789ab"
        fun v(day: String, platform: String = "android", id: String = me) = "hybris-$platform-$id-$day.json"
        val today = java.time.LocalDate.parse("2026-11-30")
        fun back(n: Long, from: java.time.LocalDate = today) = v(from.minusDays(n).toString())
        // 40 copie di fila: restano le 30 più recenti (la futura conta tra queste) più quella di 29 giorni fa, ancora nei 30 giorni: via le 10 più vecchie.
        val names = (0L until 40L).map { back(it) } + listOf(
            v("2027-03-01"), // nel futuro (orologio sbagliato): resta
            v("2020-01-01", id = "ffffffffffff"), // altro telefono
            v("2020-01-01", platform = "windows"), // stesso id ma altra piattaforma
            "hybris-android-$me-2020-13-01.json", "hybris-android-$me.json", "hybris-android-$me-2020-01-01.txt", "note.json"
        )
        val gone = CloudFile.toPrune(names, "android", me, today)
        assertEquals((30L until 40L).map { back(it) }.sorted(), gone.sorted())
        assertTrue("seconda pulizia: niente altro", CloudFile.toPrune(names - gone.toSet(), "android", me, today).isEmpty())
        // Pochi file vecchi restano: si tengono sempre le 30 copie più recenti.
        assertTrue(CloudFile.toPrune(listOf(v("2000-01-01"), back(0)), "android", me, today).isEmpty())
        // Orologio avanti di mesi: la copia "del futuro" non fa sparire le 29 vere più recenti.
        val ahead = java.time.LocalDate.parse("2027-06-01")
        val real = (0L until 35L).map { back(it) } + v(ahead.toString())
        assertEquals((29L until 35L).map { back(it) }.sorted(), CloudFile.toPrune(real, "android", me, ahead).sorted())
        // Confine di anno e di mese (anno bisestile).
        val jan = java.time.LocalDate.parse("2027-01-15")
        assertEquals(listOf(v("2026-12-16")), CloudFile.toPrune((0L until 31L).map { back(it, jan) }, "android", me, jan))
        val mar = java.time.LocalDate.parse("2028-03-01")
        assertEquals(listOf(v("2028-01-31")), CloudFile.toPrune((0L until 31L).map { back(it, mar) }, "android", me, mar))
        assertTrue(CloudFile.toPrune(emptyList(), "android", me, today).isEmpty())
    }

    @Test fun historyKeepsTheLatestTenThousandPlaysOldestFirst() {
        val plays = (1L..10_005L).shuffled(java.util.Random(1)).map { play("a", it) }
        val r = CloudFile.reduce(library().copy(plays = plays))
        assertEquals(10_000, r.plays.size)
        assertEquals(6L, r.plays.first().startedAt)
        assertEquals(10_005L, r.plays.last().startedAt)
        assertEquals(r.plays.sortedBy { it.startedAt }, r.plays)
    }

    @Test fun settingsRoundTripAndOldFilesHaveNone() {
        val r = CloudFile.reduce(library())
        val bytes = CloudFile.encode(r, CloudFile.Device("android", "abc", "Telefono"), CloudFile.Settings("lavanda", "DATA_SAVER"))
        assertEquals(CloudFile.Settings("lavanda", "DATA_SAVER"), CloudFile.settings(bytes))
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("\"settings\"") && text.contains("\"theme\": \"lavanda\"") && text.contains("\"audioQuality\": \"DATA_SAVER\""))
        assertEquals("onedrive", Regex("\"kind\": \"(\\w+)\"").find(text)?.groupValues?.get(1))
        assertEquals(r.playlists, BackupRepository.decodeBytes(bytes).playlists)
        assertNull("file Windows di prima: niente impostazioni", CloudFile.settings(fixture()))
        assertNull(CloudFile.settings(CloudFile.encode(r, CloudFile.Device())))
        assertNull(CloudFile.settings("non json".toByteArray()))
        val visible = CloudFile.Settings(hiddenHomeSections = emptySet())
        assertEquals(visible, CloudFile.settings(CloudFile.encode(r, CloudFile.Device(), visible)))
        val win = """{"settings":{"hiddenHomeSections":["mixes","recent","recent"]}}"""
        assertEquals(setOf("mixes", "recent"), CloudFile.settings(win.toByteArray())?.hiddenHomeSections)
        // Chiavi in più (scritte da versioni future) si ignorano.
        assertEquals(CloudFile.Settings("verde", null), CloudFile.settings("""{"settings":{"theme":"verde","nuovo":1}}""".toByteArray()))
    }

    // ------------------------------------------------------------ ripristino a scelta

    private fun richCopy() = BackupSnapshot(
        tracks = listOf(
            BTrack("p", "Solo playlist", "A", favorite = false, lastPlayedAt = 50),
            BTrack("h", "Preferito e in playlist", "A", favorite = true, favoriteAt = 9, lastPlayedAt = 60),
            BTrack("f", "Solo preferito", "A", favorite = true, favoriteAt = 8, lastPlayedAt = 70),
            BTrack("old", "Già qui", "A", favorite = true, favoriteAt = 7, lastPlayedAt = 80)
        ),
        playlists = listOf(BPlaylist("pl", "Dal PC", trackIds = listOf("p", "h"))),
        plays = listOf(play("x", 1), play("p", 2))
    )

    private val phoneLib = BackupSnapshot(tracks = listOf(BTrack("old", "Già qui", "A")))

    @Test fun selectiveRestoreReducesTheCopyBeforeThePlan() {
        val all = Part.entries.toSet()
        val full = BackupImport.plan(phoneLib, CloudFile.select(richCopy(), all))
        assertEquals(setOf("p", "h", "f"), full.newTracks.map { it.id }.toSet())
        assertEquals(listOf("old"), full.hearts.map { it.id })
        assertEquals(2, full.plays.size)
        assertEquals(mapOf("old" to 80L), full.lastPlayed)

        // Senza preferiti: nessun cuore, i brani nuovi non sono preferiti, il solo-preferito non entra.
        val noFav = BackupImport.plan(phoneLib, CloudFile.select(richCopy(), all - Part.FAVORITES))
        assertTrue(noFav.hearts.isEmpty())
        assertEquals(setOf("p", "h"), noFav.newTracks.map { it.id }.toSet())
        assertTrue(noFav.newTracks.none { it.favorite || it.favoriteAt != 0L })
        assertEquals(1, noFav.newPlaylists.size)

        // Senza cronologia: niente ascolti né ultimo ascolto.
        val noHist = BackupImport.plan(phoneLib, CloudFile.select(richCopy(), all - Part.HISTORY))
        assertTrue(noHist.plays.isEmpty())
        assertTrue(noHist.lastPlayed.isEmpty())
        assertTrue(noHist.newTracks.all { it.lastPlayedAt == 0L })
        assertEquals(listOf("old"), noHist.hearts.map { it.id })

        // Senza playlist: nessuna playlist nuova e nessun brano che era solo in playlist.
        val noPl = BackupImport.plan(phoneLib, CloudFile.select(richCopy(), all - Part.PLAYLISTS))
        assertTrue(noPl.newPlaylists.isEmpty() && noPl.appends.isEmpty())
        assertEquals(setOf("h", "f"), noPl.newTracks.map { it.id }.toSet())

        // Solo cronologia: gli ascolti sì, ma nessun brano entra in libreria solo perché ascoltato.
        val onlyHist = BackupImport.plan(phoneLib, CloudFile.select(richCopy(), setOf(Part.HISTORY)))
        assertTrue(onlyHist.newTracks.isEmpty() && onlyHist.newPlaylists.isEmpty() && onlyHist.hearts.isEmpty())
        assertEquals(2, onlyHist.plays.size)

        // Solo impostazioni: niente da importare.
        assertTrue(BackupImport.plan(phoneLib, CloudFile.select(richCopy(), setOf(Part.SETTINGS))).isEmpty)
    }

    private val windowsDayName = "hybris-windows-3900d6859f54-2026-11-30.json"

    private fun windowsDayCopy(): ByteArray = javaClass.classLoader!!.getResourceAsStream("cloud/versions/$windowsDayName")!!.readBytes()

    @Test fun dailyCopyWrittenByWindowsIsReadWithHistoryAndSettings() {
        assertEquals(CloudFile.Version("windows", "3900d6859f54", "2026-11-30"), CloudFile.parseVersionName(windowsDayName))
        val bytes = windowsDayCopy()
        assertEquals("PC di prova", CloudFile.device(bytes).name)
        val st = CloudFile.settings(bytes)!!
        assertEquals("lavanda", st.theme)
        assertEquals("DATA_SAVER", st.audioQuality)
        assertEquals(com.hybris.app.ui.theme.HybrisThemeChoice.PRUGNA, com.hybris.app.ui.theme.HybrisThemeChoice.fromRestoreKey(st.theme))
        val snap = BackupRepository.decodeBytes(bytes)
        assertEquals("ascolti dal più vecchio", listOf("a", "d"), snap.plays.map { it.trackId })
        assertEquals(listOf("Viaggio", "Creata sul PC"), snap.playlists.map { it.name })

        val phone = BackupSnapshot()
        val all = BackupImport.plan(phone, CloudFile.select(snap, Part.entries.toSet()))
        assertEquals(2, all.newPlaylists.size)
        assertEquals(2, all.plays.size)
        assertTrue(all.newTracks.any { it.id == "b" && it.favorite })

        val noFavNoHistory = BackupImport.plan(phone, CloudFile.select(snap, setOf(Part.PLAYLISTS, Part.SETTINGS)))
        assertEquals(listOf(listOf("c", "a"), listOf("d", "b")), noFavNoHistory.newPlaylists.map { it.trackIds })
        assertTrue(noFavNoHistory.newTracks.none { it.favorite || it.lastPlayedAt != 0L })
        assertTrue(noFavNoHistory.plays.isEmpty())

        val onlyHistory = BackupImport.plan(phone, CloudFile.select(snap, setOf(Part.HISTORY)))
        assertTrue("un brano non entra solo perché è stato ascoltato", onlyHistory.newTracks.isEmpty())
        assertTrue(onlyHistory.newPlaylists.isEmpty())
        assertEquals(2, onlyHistory.plays.size)
    }
}
