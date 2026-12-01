package com.hybris.app

import com.hybris.app.data.backup.BPlaylist
import com.hybris.app.data.backup.BTrack
import com.hybris.app.data.backup.BackupImport
import com.hybris.app.data.backup.BackupRepository
import com.hybris.app.data.backup.BackupSnapshot
import com.hybris.app.data.backup.ImportPlan
import com.hybris.app.data.cloud.CloudFile
import com.hybris.app.data.cloud.CloudHttp
import com.hybris.app.data.cloud.CloudIds
import com.hybris.app.data.cloud.CloudManager
import com.hybris.app.data.cloud.CloudNetException
import com.hybris.app.data.cloud.CloudStore
import com.hybris.app.data.cloud.DriveError
import com.hybris.app.data.cloud.DriveException
import com.hybris.app.data.cloud.Lic
import com.hybris.app.data.cloud.LicError
import com.hybris.app.data.cloud.LicResult
import com.hybris.app.data.cloud.License
import com.hybris.app.data.cloud.Method
import com.hybris.app.data.cloud.OneDrive
import com.hybris.app.data.cloud.Part
import com.hybris.app.data.cloud.Resp
import com.hybris.app.data.connect.TokenCipher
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
import java.util.Base64

/** Backup OneDrive con risposte simulate di Lemon Squeezy, Microsoft e Graph (nessun account vero). */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudBackupTest {

    /** Trasporto finto: per ogni chiamata la prima regola con l'URL che contiene il pezzo indicato. */
    private class Mock : CloudHttp {
        val rules = mutableListOf<Pair<String, () -> Resp>>()
        val calls = mutableListOf<Triple<String, String, String?>>()
        /** Verbo di ogni chiamata, nello stesso ordine di [calls]. */
        val verbs = mutableListOf<String>()
        fun on(part: String, status: Int, body: String) = apply { rules += part to { Resp(status, body.toByteArray()) } }
        fun onBytes(part: String, status: Int, body: ByteArray) = apply { rules += part to { Resp(status, body) } }
        fun offline(part: String) = apply { rules += part to { throw CloudNetException("dns") } }
        override suspend fun send(url: String, method: Method, bearer: String?): Resp {
            val body = when (method) {
                Method.Get -> ""
                is Method.PostForm -> method.form.joinToString("&") { "${it.first}=${it.second}" }
                is Method.Put -> method.body.toString(Charsets.UTF_8)
                is Method.PostJson -> method.body.toString(Charsets.UTF_8)
                Method.Delete -> ""
            }
            calls += Triple(url, body, bearer)
            verbs += when (method) {
                Method.Get -> "GET"
                is Method.PostForm, is Method.PostJson -> "POST"
                is Method.Put -> "PUT"
                Method.Delete -> "DELETE"
            }
            val i = rules.indexOfFirst { url.contains(it.first) }
            check(i >= 0) { "nessuna risposta per $url" }
            return rules.removeAt(i).second()
        }
    }

    /** Cifratura finta (Base64 rovesciato): basta a vedere che su disco non c'è il testo in chiaro. */
    private object FakeCipher : TokenCipher {
        override fun seal(plain: ByteArray): String = Base64.getEncoder().encodeToString(plain.reversedArray())
        override fun open(sealed: String): ByteArray? = runCatching { Base64.getDecoder().decode(sealed).reversedArray() }.getOrNull()
    }

    private val ids = CloudIds("client-123", 11, 22, 33)

    private fun lsOk(op: String, store: Long = 11, product: Long = 22, variant: Long = 33): String {
        val flag = when (op) {
            "activate" -> "\"activated\": true"
            "validate" -> "\"valid\": true"
            else -> "\"deactivated\": true"
        }
        return """{ $flag, "error": null, "license_key": {"id": 1, "status": "active", "activation_limit": 2, "activation_usage": 1},
            "instance": {"id": "inst-1", "name": "Hybris Android"},
            "meta": {"store_id": $store, "order_id": 9, "product_id": $product, "variant_id": $variant, "customer_email": "x@example.com"} }"""
    }

    private fun tokenOk(access: String, refresh: String) =
        """{"token_type":"Bearer","scope":"Files.ReadWrite.AppFolder","expires_in":3600,"access_token":"$access","refresh_token":"$refresh"}"""

    // ------------------------------------------------------------ licenza

    @Test fun validCodeActivates() = runTest {
        val m = Mock().on("/activate", 200, lsOk("activate"))
        val r = License.activate(m, ids, "  ABCD-1234 ", "Hybris Android")
        assertEquals(LicResult.Ok("inst-1"), r)
        assertEquals("https://api.lemonsqueezy.com/v1/licenses/activate", m.calls[0].first)
        assertEquals("license_key=ABCD-1234&instance_name=Hybris Android", m.calls[0].second)
    }

    @Test fun wrongCodeIsInvalidNotNetwork() = runTest {
        val m = Mock().on("/activate", 404, """{"activated": false, "error": "license_key not found.", "license_key": null, "meta": null}""")
        val e = (License.activate(m, ids, "WRONG", "x") as LicResult.Err).error
        assertTrue(e is LicError.Invalid)
        assertFalse(e.transient)
    }

    @Test fun networkLossIsNetworkError() = runTest {
        val e = (License.activate(Mock().offline("/activate"), ids, "ABCD", "x") as LicResult.Err).error
        assertTrue(e is LicError.Network)
        assertTrue(e.transient)
        assertFalse(e.message.contains("non valido"))
    }

    @Test fun serverErrorsAreNotInvalidCodes() = runTest {
        for ((status, body) in listOf(500 to "oops", 429 to """{"error":"Too many"}""", 502 to "<html>", 200 to "non json")) {
            val e = (License.activate(Mock().on("/activate", status, body), ids, "ABCD", "x") as LicResult.Err).error
            assertTrue("HTTP $status: $e", e is LicError.Service)
        }
    }

    @Test fun limitAndWrongProduct() = runTest {
        val m = Mock().on("/activate", 400, """{"activated": false, "error": "This license key has reached the activation limit."}""")
        assertEquals(LicError.Limit, (License.activate(m, ids, "ABCD", "x") as LicResult.Err).error)
        for ((s, p, v) in listOf(Triple(99L, 22L, 33L), Triple(11L, 99L, 33L), Triple(11L, 22L, 99L))) {
            val w = Mock().on("/activate", 200, lsOk("activate", s, p, v)).on("/deactivate", 200, lsOk("deactivate", s, p, v))
            assertEquals(LicError.WrongProduct, (License.activate(w, ids, "ABCD", "x") as LicResult.Err).error)
            assertTrue("posto liberato", w.calls[1].first.endsWith("/deactivate") && w.calls[1].second.contains("instance_id=inst-1"))
        }
    }

    @Test fun malformedOrUnconfiguredNeverCallsTheNetwork() = runTest {
        val m = Mock()
        for (k in listOf("", "  ", "AB CD", "x".repeat(300))) assertTrue((License.activate(m, ids, k, "x") as LicResult.Err).error is LicError.Invalid)
        assertEquals(LicError.NotConfigured, (License.activate(m, CloudIds("", 0, 0, 0), "ABCD", "x") as LicResult.Err).error)
        assertTrue(m.calls.isEmpty())
    }

    @Test fun validateAndDeactivate() = runTest {
        assertEquals(LicResult.Ok(Unit), License.validate(Mock().on("/validate", 200, lsOk("validate")), ids, "K", "inst-1"))
        assertTrue((License.validate(Mock().on("/validate", 200, lsOk("validate")), ids, "K", "other") as LicResult.Err).error is LicError.Invalid)
        assertTrue((License.validate(Mock().offline("/validate"), ids, "K", "inst-1") as LicResult.Err).error.transient)
        assertEquals(LicResult.Ok(Unit), License.deactivate(Mock().on("/deactivate", 200, lsOk("deactivate")), ids, "K", "inst-1"))
        assertEquals(LicResult.Ok(Unit), License.deactivate(Mock().on("/deactivate", 404, """{"deactivated": false, "error": "license_key instance not found."}"""), ids, "K", "inst-1"))
    }

    @Test fun licenceStatesFollowTheLastSuccessfulCheck() {
        val store = CloudStore(File(tmp(), "state.json"), FakeCipher, free = false)
        val day = 24L * 3600 * 1000
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = 0) }
        assertEquals(Lic.ACTIVE, store.lic(45 * day))
        assertEquals(Lic.STALE, store.lic(45 * day + 1))
        assertEquals(Lic.STALE, store.lic(90 * day))
        assertEquals(Lic.EXPIRED, store.lic(90 * day + 1))
        assertEquals(Lic.EXPIRED, store.lic(5000 * day))
        assertTrue(Lic.ACTIVE.usable && Lic.STALE.usable)
        assertFalse(Lic.EXPIRED.usable || Lic.NONE.usable)
        assertEquals("scaduta ma il codice resta", "KEY", store.licenseKey())
    }

    @Test fun personalVersionStaysProAfterUpdatesButNotOnOtherPhones() {
        val dir = tmp()
        val store = CloudStore(File(dir, "state.json"), FakeCipher, free = false)
        assertEquals(Lic.NONE, store.lic(0))
        store.markOwner()
        val enc = store.state.ownerEnc
        store.markOwner()
        assertEquals("segnato una volta sola", enc, store.state.ownerEnc)
        // L'APK pubblico installato sopra rilegge lo stesso file: resta Pro, senza scadenza.
        val updated = CloudStore(File(dir, "state.json"), FakeCipher, free = false)
        assertTrue(updated.owner)
        assertEquals(Lic.ACTIVE, updated.lic(5000L * 24 * 3600 * 1000))
        assertFalse("niente controlli della licenza da fare", updated.validationDue(5000L * 24 * 3600 * 1000))
        // Il segno copiato in un altro telefono (altro deviceId) non vale.
        val other = CloudStore(File(tmp(), "state.json"), FakeCipher, free = false)
        other.update { it.copy(ownerEnc = enc) }
        assertFalse(other.owner)
        assertEquals(Lic.NONE, other.lic(0))
        // Scritto a mano in chiaro non vale.
        other.update { it.copy(ownerEnc = "hybris-owner-pro:${other.state.deviceId}") }
        assertFalse(other.owner)
    }

    @Test fun freeProUnlocksWithoutACode() {
        val store = CloudStore(File(tmp(), "state.json"), FakeCipher, free = true)
        assertEquals(Lic.NONE, store.codeLic(0))
        assertEquals(Lic.ACTIVE, store.lic(5000L * 24 * 3600 * 1000))
        assertFalse("niente controlli della licenza da fare", store.validationDue(5000L * 24 * 3600 * 1000))
    }

    @Test fun expiredLicenceBlocksOneDriveUntilARecheckSucceeds() = runTest(StandardTestDispatcher()) {
        val http = Mock().offline("/validate").on("/token", 200, tokenOk("AT", "RT1"))
        val licensed = mutableListOf<Boolean>()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf(), licensed = licensed)
        val now = testScheduler.currentTime + 1_000_000_000L
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = now - 91L * 24 * 3600 * 1000, refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.backupNow()
        settle()
        assertTrue("niente salvataggio con la licenza scaduta", http.calls.none { it.first.contains("/content") })
        assertNull(m.listCopies())
        // Ricontrollo senza rete: resta scaduta, il codice resta.
        m.recheck()
        settle()
        assertEquals(Lic.EXPIRED, m.ui.value.lic)
        assertEquals(false, licensed.lastOrNull())
        assertEquals("KEY", store.licenseKey())
        // Ricontrollo riuscito: torna attiva senza reinserire il codice.
        http.rules.clear()
        http.on("/validate", 200, lsOk("validate"))
        m.recheck()
        settle()
        assertEquals(Lic.ACTIVE, m.ui.value.lic)
        assertEquals(true, licensed.lastOrNull())
    }

    // ------------------------------------------------------------ Microsoft

    @Test fun pkceMatchesRfc7636() {
        val bytes = intArrayOf(116, 24, 223, 180, 151, 153, 224, 37, 79, 250, 96, 125, 216, 173, 187, 186, 22, 212, 37, 77, 105, 214, 191, 240, 91, 88, 5, 88, 83, 132, 141, 121)
            .map { it.toByte() }.toByteArray()
        val p = OneDrive.Pkce.fromBytes(bytes)
        assertEquals("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", p.verifier)
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", p.challenge)
    }

    @Test fun authUrlAsksOnlyTheAppFolder() {
        val u = OneDrive.authUrl("client-123", OneDrive.REDIRECT, "CH", "ST")
        assertTrue(u.startsWith("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize?"))
        assertTrue(u.contains("scope=Files.ReadWrite.AppFolder%20offline_access"))
        assertTrue(u.contains("redirect_uri=com.hybris.app%3A%2F%2Fonedrive-auth"))
        assertTrue(u.contains("code_challenge_method=S256") && u.contains("state=ST"))
        assertFalse(u.contains("secret"))
    }

    @Test fun redirectParsing() {
        assertEquals("abc", OneDrive.parseRedirect("S1", "abc", null, "S1")?.getOrNull())
        assertTrue(OneDrive.parseRedirect("EVIL", "abc", null, "S1")!!.isFailure)
        assertEquals(DriveError.Cancelled, (OneDrive.parseRedirect("S1", null, "access_denied", "S1")!!.exceptionOrNull() as DriveException).error)
        assertNull(OneDrive.parseRedirect(null, null, null, "S1"))
    }

    @Test fun tokensAndRenewal() = runTest {
        val m = Mock().on("/token", 200, tokenOk("AT", "RT"))
        val t = OneDrive.exchangeCode(m, "c", "CODE", "VER", OneDrive.REDIRECT)
        assertEquals("AT", t.access)
        assertTrue(m.calls[0].second.contains("code_verifier=VER") && !m.calls[0].second.contains("client_secret"))
        val revoked = Mock().on("/token", 400, """{"error":"invalid_grant"}""")
        assertTrue(runCatching { OneDrive.refresh(revoked, "c", "RT") }.exceptionOrNull().let { it is DriveException && it.error is DriveError.Unlinked })
        val s = Mock().on("/token", 200, tokenOk("AT1", "RT1")).on(":/content", 401, "{}").on("/token", 200, tokenOk("AT2", "RT9")).on(":/content", 201, "{}")
        val session = OneDrive.Session.resume(s, "c", "RT1")
        session.upload("hybris-android-aa.json", "{}".toByteArray())
        assertEquals("AT2", s.calls[3].third)
        assertTrue("token ruotato da salvare", session.rotated)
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

    private fun TestScope.manager(
        dir: File, http: Mock, local: () -> BackupSnapshot, imported: MutableList<BackupSnapshot>, changes: MutableSharedFlow<Long> = MutableSharedFlow(),
        settings: CloudFile.Settings? = null,
        applied: MutableList<Pair<String?, String?>> = mutableListOf(),
        licensed: MutableList<Boolean> = mutableListOf()
    ): Pair<CloudManager, CloudStore> {
        val store = CloudStore(File(dir, "state.json"), FakeCipher, free = false)
        val m = CloudManager(
            scope = this.backgroundScope, ids = ids, store = store, http = http,
            snapshot = { local() }, decode = BackupRepository::decodeBytes,
            importSnapshot = { s -> imported += s; BackupImport.plan(local(), s) },
            changes = changes, deviceName = "Telefono di prova", log = {}, now = { testScheduler.currentTime + 1_000_000_000L },
            settings = { settings },
            applySettings = { t, q -> applied += t to q; true },
            onLicensed = { licensed += it },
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

    @Test fun windowsPlaylistIsRestoredOnThePhoneFromOneDriveOnly() = runTest(StandardTestDispatcher()) {
        // Il PC è spento: il telefono parla solo con (la simulazione di) Microsoft.
        val list = """{"value":[{"name":"hybris-windows-3900d6859f54.json","size":2000,"lastModifiedDateTime":"2026-11-29T10:00:00Z"},{"name":"foto.jpg","size":1}]}"""
        val http = Mock().on("/token", 200, tokenOk("AT", "RT2")).on("/children", 200, list).onBytes("hybris-windows-3900d6859f54.json:/content", 200, fixture())
        val phone = BackupSnapshot(tracks = listOf(track("z", true)), playlists = listOf(BPlaylist("q", "Mia", trackIds = listOf("z"))))
        val imported = mutableListOf<BackupSnapshot>()
        val dir = tmp()
        val (m, store) = manager(dir, http, { phone }, imported)
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L, refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.restore()
        settle()
        assertEquals(1, imported.size)
        val plan: ImportPlan = BackupImport.plan(phone, imported[0])
        assertEquals(listOf("Viaggio", "Creata sul PC"), plan.newPlaylists.map { it.name })
        assertEquals(listOf("c", "a"), plan.newPlaylists[0].trackIds)
        assertEquals(listOf("d", "b"), plan.newPlaylists[1].trackIds)
        assertTrue(plan.newTracks.any { it.id == "b" && it.favorite })
        assertTrue("la playlist del telefono resta", plan.newPlaylists.none { it.name == "Mia" })
        assertTrue("nessuna chiamata al PC", http.calls.all { it.first.startsWith("https://login.microsoftonline.com/") || it.first.startsWith("https://graph.microsoft.com/") })
        assertEquals("RT2", store.refreshToken())
        assertFalse("niente in chiaro su disco", File(dir, "state.json").readText().contains("RT2"))
    }

    @Test fun autoSaveRuns30sAfterTheLastChangeAndSkipsUnchangedContent() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        repeat(3) { http.on("/token", 200, tokenOk("AT", "RT1")) }
        repeat(4) { http.on(":/content", 201, "{}") }
        var lib = library()
        val changes = MutableSharedFlow<Long>()
        val (m, store) = manager(tmp(), http, { lib }, mutableListOf(), changes)
        // La copia di oggi c'è già: conta solo il conto alla rovescia dopo le modifiche.
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L, refreshEnc = store.seal("RT1"), linkedAt = 1, versionDay = day()) }
        val latest = "/approot:/${store.state.fileName}:/content"
        m.start()
        runCurrent()
        changes.emit(1)
        advanceTimeBy(20_000)
        changes.emit(2) // il conto alla rovescia riparte
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue("non ancora", http.calls.isEmpty())
        advanceTimeBy(11_000)
        advanceUntilIdle()
        assertEquals(1, http.calls.count { it.first.endsWith(latest) })
        assertEquals("anche la copia del giorno", 1, http.calls.count { it.first.contains("/approot:/versions/") })
        assertTrue(store.state.lastBackupAt > 0)
        // Stesso contenuto: nessun nuovo caricamento.
        changes.emit(3)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(1, http.calls.count { it.first.endsWith(latest) })
        // Contenuto cambiato: si ricarica.
        lib = lib.copy(playlists = lib.playlists + BPlaylist("p9", "Nuova", trackIds = listOf("d")))
        changes.emit(4)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(2, http.calls.count { it.first.endsWith(latest) })
        assertTrue("stesso giorno: niente pulizia", http.calls.none { it.first.contains("versions:/children") })
    }

    @Test fun networkLossDuringBackupKeepsLinkAndShowsError() = runTest(StandardTestDispatcher()) {
        val http = Mock().on("/token", 200, tokenOk("AT", "RT1")).offline(":/content")
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L, refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.backupNow()
        runCurrent()
        advanceTimeBy(1_000)
        assertTrue(store.linked)
        assertTrue(store.state.lastError.contains("Nessuna connessione"))
        assertEquals(0L, store.state.lastBackupAt)
    }

    @Test fun unlinkForgetsTheTokenAndRevokedAccessUnlinks() = runTest(StandardTestDispatcher()) {
        val http = Mock().on("/token", 400, """{"error":"invalid_grant"}""")
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L, refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.backupNow()
        settle()
        assertFalse("accesso revocato = scollegato", store.linked)
        assertTrue(store.state.lastError.contains("collegalo di nuovo"))
        store.update { it.copy(refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.unlink()
        assertFalse(store.linked)
        assertNull(store.refreshToken())
        assertEquals(Lic.ACTIVE, store.lic(testScheduler.currentTime + 1_000_000_000L))
    }

    @Test fun activationThroughTheManagerStoresTheKeyEncrypted() = runTest(StandardTestDispatcher()) {
        val dir = tmp()
        val (m, store) = manager(dir, Mock().on("/activate", 200, lsOk("activate")), { library() }, mutableListOf())
        m.activate("ABCD-1234")
        settle()
        assertEquals("ABCD-1234", store.licenseKey())
        assertEquals("inst-1", store.state.instanceId)
        assertFalse(File(dir, "state.json").readText().contains("ABCD-1234"))
        assertNull(m.ui.value.codeError)
        val (m2, _) = manager(tmp(), Mock().on("/activate", 404, """{"activated":false,"error":"license_key not found."}"""), { library() }, mutableListOf())
        m2.activate("WRONG")
        settle()
        assertNotNull(m2.ui.value.codeError)
        assertTrue(m2.ui.value.codeError!!.startsWith("Codice non valido"))
    }

    // ------------------------------------------------------------ copie del giorno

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

    private fun CloudStore.licensedAndLinked(now: Long, versionDay: String = "") = update {
        it.copy(licenseEnc = seal("KEY"), instanceId = "inst-1", validatedAt = now, refreshEnc = seal("RT1"), linkedAt = 1, versionDay = versionDay)
    }

    @Test fun backupWritesLatestAndDailyCopyCreatesTheFolderAndPrunesOncePerDay() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf(), settings = CloudFile.Settings("indigo", "HIGH"))
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L)
        val me = store.state.deviceId.take(12)
        val today = java.time.LocalDate.parse(day())
        fun v(d: java.time.LocalDate, id: String = me, platform: String = "android") = "hybris-$platform-$id-$d.json"
        val todayName = v(today)
        val old1 = v(today.minusDays(30))
        val old2 = v(today.minusDays(45))
        // Le 29 copie prima di oggi restano: con quella di oggi sono le 30 più recenti.
        val keptJson = (1L..29L).joinToString(",") { """{"name":"${v(today.minusDays(it))}"}""" }
        val other = v(today.minusDays(100), id = "ffffffffffff")
        val pc = v(today.minusDays(100), platform = "windows")
        http.on("/token", 200, tokenOk("AT", "RT1"))
            .on("/approot:/${store.state.fileName}:/content", 201, "{}")
            .on("/approot:/versions/$todayName:/content", 404, """{"error":{"code":"itemNotFound"}}""")
            .on("/approot/children", 201, """{"name":"versions","folder":{}}""")
            .on("/approot:/versions/$todayName:/content", 201, "{}")
            .on("/approot:/versions:/children", 200, """{"value":[{"name":"$old1"},$keptJson,{"name":"$other"}],"@odata.nextLink":"https://graph.microsoft.com/v1.0/next-2"}""")
            .on("/next-2", 200, """{"value":[{"name":"$old2"},{"name":"$pc"},{"name":"$todayName"},{"name":"leggimi.txt"}]}""")
            .on("/versions/$old1:", 204, "")
            .on("/versions/$old2:", 404, """{"error":{"code":"itemNotFound"}}""")
        m.backupNow()
        settle()
        val puts = http.calls.indices.filter { http.verbs[it] == "PUT" }.map { http.calls[it] }
        assertEquals(3, puts.size)
        assertEquals("stessi byte per l'ultima copia e quella del giorno", puts[0].second, puts[2].second)
        assertTrue(puts[0].second.contains("\"theme\": \"indigo\""))
        val post = http.calls.indices.single { http.verbs[it] == "POST" && http.calls[it].first.contains("graph.microsoft.com") }
        assertEquals("""{"name":"versions","folder":{},"@microsoft.graph.conflictBehavior":"fail"}""", http.calls[post].second)
        val deleted = http.calls.indices.filter { http.verbs[it] == "DELETE" }.map { http.calls[it].first }
        assertEquals(listOf(
            "https://graph.microsoft.com/v1.0/me/drive/special/approot:/versions/$old1:",
            "https://graph.microsoft.com/v1.0/me/drive/special/approot:/versions/$old2:"
        ), deleted)
        assertEquals(today.toString(), store.state.versionDay)
        assertTrue(store.state.lastError.isEmpty())
        assertTrue("regole usate tutte", http.rules.isEmpty())

        // Secondo salvataggio dello stesso giorno: le due copie, ma niente elenco né cancellazioni.
        val before = http.calls.size
        http.on("/token", 200, tokenOk("AT", "RT1")).on(":/content", 201, "{}").on(":/content", 201, "{}")
        m.backupNow()
        settle()
        val again = http.calls.drop(before)
        assertEquals(3, again.size)
        assertTrue(again.none { it.first.contains("children") })
    }

    @Test fun existingVersionsFolderAnswer409IsFineAndFailedPruneOnlyLogs() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L)
        http.on("/token", 200, tokenOk("AT", "RT1"))
            .on("/approot:/hybris-", 201, "{}")
            .on("/versions/", 404, "{}")
            .on("/approot/children", 409, """{"error":{"code":"nameAlreadyExists"}}""")
            .on("/versions/", 200, "{}")
            .on("versions:/children", 503, "{}")
        m.backupNow()
        settle()
        assertTrue(store.state.lastBackupAt > 0)
        assertTrue("la pulizia fallita non è un errore", store.state.lastError.isEmpty())
        assertEquals("si riprova domani, non a ogni salvataggio", day(), store.state.versionDay)
    }

    @Test fun missingVersionsFolderListsAsEmpty() = runTest {
        val http = Mock().on("/token", 200, tokenOk("AT", "RT1")).on("versions:/children", 404, """{"error":{"code":"itemNotFound"}}""")
        val s = OneDrive.Session.resume(http, "c", "RT1")
        assertTrue(s.listFolder(OneDrive.VERSIONS).isEmpty())
        // Un nextLink che non è di Graph non si segue (il token andrebbe altrove).
        val h2 = Mock().on("/token", 200, tokenOk("AT", "RT1")).on("versions:/children", 200, """{"value":[{"name":"a.json"}],"@odata.nextLink":"https://evil.example/next"}""")
        assertEquals(listOf("a.json"), OneDrive.Session.resume(h2, "c", "RT1").listFolder(OneDrive.VERSIONS).map { it.name })
        assertEquals(2, h2.calls.size)
    }

    @Test fun firstRunOfDayUploadsEvenIfNothingChanged() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val lib = library()
        val (m, store) = manager(tmp(), http, { lib }, mutableListOf())
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L, versionDay = day())
        store.update { it.copy(lastHash = CloudFile.contentHash(CloudFile.reduce(lib))) }
        m.start()
        runCurrent()
        advanceTimeBy(5 * 3600_000L)
        runCurrent()
        assertTrue("stesso giorno e niente di nuovo: nessun invio", http.calls.isEmpty())
        val firstDay = day()
        http.on("/token", 200, tokenOk("AT", "RT1")).on(":/content", 201, "{}").on(":/content", 201, "{}").on("versions:/children", 200, """{"value":[]}""")
        advanceTimeBy(24 * 3600_000L)
        runCurrent()
        val newDay = day()
        assertFalse(newDay == firstDay)
        assertEquals(2, http.calls.count { it.first.contains(":/content") })
        assertTrue(http.calls.any { it.first.contains("/approot:/versions/") && it.first.endsWith("-$newDay.json:/content") })
        assertEquals(newDay, store.state.versionDay)
        // Nelle ore dopo, lo stesso giorno: niente altro.
        val n = http.calls.size
        advanceTimeBy(3 * 3600_000L)
        runCurrent()
        assertEquals(n, http.calls.size)
    }

    @Test fun dailyTriggerNeedsAutoAndAnActiveLicence() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L)
        store.update { it.copy(auto = false) }
        m.start()
        advanceTimeBy(3 * 3600_000L)
        runCurrent()
        assertTrue(http.calls.isEmpty())
    }

    // ------------------------------------------------------------ primo collegamento

    private fun TestScope.link(m: CloudManager, store: CloudStore, http: Mock, list: String) {
        store.update { it.copy(pendingState = "S1", pendingVerifier = "VER", pendingAt = testScheduler.currentTime + 1_000_000_000L) }
        http.on("/token", 200, tokenOk("AT", "RT1")).on("/children", 200, list)
        m.finishLink("S1", "CODE", null)
        settle()
    }

    @Test fun firstLinkOffersTheNewestBackupOfAnotherDeviceOnce() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L) }
        val own = store.state.fileName
        val list = """{"value":[
            {"name":"$own","size":10,"lastModifiedDateTime":"2026-11-30T10:00:00Z"},
            {"name":"versions","size":0,"lastModifiedDateTime":"2026-11-30T11:00:00Z"},
            {"name":"hybris-windows-3900d6859f54.json","size":10,"lastModifiedDateTime":"2026-11-29T10:00:00Z"},
            {"name":"hybris-android-aaaaaaaaaaaa.json","size":10,"lastModifiedDateTime":"2026-11-28T10:00:00Z"}]}"""
        link(m, store, http, list)
        assertTrue(store.linked)
        assertTrue(store.state.restoreOffered)
        val offer = m.ui.value.firstRestore
        assertNotNull(offer)
        assertEquals("hybris-windows-3900d6859f54.json", offer!!.name)
        assertEquals("windows", offer.platform)
        assertNull(offer.folder)
        m.dismissFirstRestore()
        assertNull(m.ui.value.firstRestore)
        // Scollegato e ricollegato: la proposta non torna.
        m.unlink()
        link(m, store, http, list)
        assertTrue(store.linked)
        assertNull(m.ui.value.firstRestore)
    }

    @Test fun firstLinkWithOnlyOwnFileOffersNothing() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val (m, store) = manager(tmp(), http, { library() }, mutableListOf())
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L) }
        link(m, store, http, """{"value":[{"name":"${store.state.fileName}","size":10,"lastModifiedDateTime":"2026-11-30T10:00:00Z"}]}""")
        assertTrue(store.linked)
        assertTrue(store.state.restoreOffered)
        assertNull(m.ui.value.firstRestore)
    }

    @Test fun acceptingTheOfferRestoresEverythingFromThatCopy() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val imported = mutableListOf<BackupSnapshot>()
        val phone = BackupSnapshot(tracks = listOf(track("z", true)))
        val (m, store) = manager(tmp(), http, { phone }, imported)
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L) }
        link(m, store, http, """{"value":[{"name":"hybris-windows-3900d6859f54.json","size":2000,"lastModifiedDateTime":"2026-11-29T10:00:00Z"}]}""")
        http.on("/token", 200, tokenOk("AT", "RT1")).onBytes("/approot:/hybris-windows-3900d6859f54.json:/content", 200, fixture())
        m.acceptFirstRestore()
        settle()
        assertNull(m.ui.value.firstRestore)
        assertEquals(1, imported.size)
        assertEquals(listOf("Viaggio", "Creata sul PC"), BackupImport.plan(phone, imported[0]).newPlaylists.map { it.name })
    }

    // ------------------------------------------------------------ ripristino dal manager

    @Test fun restoreOfADailyCopyWithOnlySomeParts() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val imported = mutableListOf<BackupSnapshot>()
        val applied = mutableListOf<Pair<String?, String?>>()
        val (m, store) = manager(tmp(), http, { phoneLib }, imported, applied = applied)
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L)
        val name = "hybris-windows-3900d6859f54-2026-11-20.json"
        val bytes = CloudFile.encode(richCopy(), CloudFile.Device("windows", "3900d6859f54", "PC"), CloudFile.Settings("corallo", "DATA_SAVER"))
        http.on("/token", 200, tokenOk("AT", "RT1"))
            .on("/children", 200, """{"value":[{"name":"hybris-windows-3900d6859f54.json","size":10,"lastModifiedDateTime":"2026-11-29T10:00:00Z"}]}""")
            .on("versions:/children", 200, """{"value":[{"name":"$name","size":10,"lastModifiedDateTime":"2026-11-20T10:00:00Z"},{"name":"hybris-android-aaaaaaaaaaaa-2026-11-25.json","size":10,"lastModifiedDateTime":"2026-11-25T10:00:00Z"},{"name":"strano.json"}]}""")
        val copies = run {
            var out: List<com.hybris.app.data.cloud.CloudCopy>? = null
            backgroundScope.launch { out = m.listCopies() }
            settle()
            out
        }
        assertNotNull(copies)
        assertEquals(listOf(null, "versions", "versions"), copies!!.map { it.folder })
        assertEquals(listOf("", "2026-11-25", "2026-11-20"), copies.map { it.day })
        val copy = copies.last()
        http.on("/token", 200, tokenOk("AT", "RT1")).onBytes("/approot:/versions/$name:/content", 200, bytes)
        m.restore(copy, setOf(Part.PLAYLISTS, Part.HISTORY))
        settle()
        assertEquals(1, imported.size)
        assertTrue("niente cuori", imported[0].tracks.none { it.favorite })
        assertEquals(setOf("p", "h"), imported[0].tracks.map { it.id }.toSet())
        assertEquals(2, imported[0].plays.size)
        assertTrue("impostazioni non scelte", applied.isEmpty())
    }

    @Test fun settingsComeOnlyFromTheNewestFileThatHasThem() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val imported = mutableListOf<BackupSnapshot>()
        val applied = mutableListOf<Pair<String?, String?>>()
        val (m, store) = manager(tmp(), http, { phoneLib }, imported, applied = applied)
        store.licensedAndLinked(testScheduler.currentTime + 1_000_000_000L)
        val newest = CloudFile.encode(CloudFile.reduce(library()), CloudFile.Device("android", "aaaaaaaaaaaa"), CloudFile.Settings("lavanda", "DATA_SAVER"))
        val older = CloudFile.encode(CloudFile.reduce(library()), CloudFile.Device("android", "bbbbbbbbbbbb"), CloudFile.Settings("verde", "HIGH"))
        http.on("/token", 200, tokenOk("AT", "RT1"))
            .on("/children", 200, """{"value":[
                {"name":"hybris-android-bbbbbbbbbbbb.json","size":10,"lastModifiedDateTime":"2026-11-20T10:00:00Z"},
                {"name":"hybris-windows-3900d6859f54.json","size":10,"lastModifiedDateTime":"2026-11-30T10:00:00Z"},
                {"name":"hybris-android-aaaaaaaaaaaa.json","size":10,"lastModifiedDateTime":"2026-11-25T10:00:00Z"}]}""")
            .onBytes("hybris-windows-3900d6859f54.json:/content", 200, fixture())
            .onBytes("hybris-android-aaaaaaaaaaaa.json:/content", 200, newest)
            .onBytes("hybris-android-bbbbbbbbbbbb.json:/content", 200, older)
        m.restore()
        settle()
        assertEquals("tutti e tre i file, il Windows senza impostazioni compreso", 3, imported.size)
        assertEquals(listOf<Pair<String?, String?>>("lavanda" to "DATA_SAVER"), applied)
    }

    @Test fun restoreNeedsALicence() = runTest(StandardTestDispatcher()) {
        val http = Mock()
        val imported = mutableListOf<BackupSnapshot>()
        val (m, store) = manager(tmp(), http, { phoneLib }, imported)
        store.update { it.copy(refreshEnc = store.seal("RT1"), linkedAt = 1) }
        m.restore()
        settle()
        var copies: List<com.hybris.app.data.cloud.CloudCopy>? = listOf()
        backgroundScope.launch { copies = m.listCopies() }
        settle()
        assertTrue(http.calls.isEmpty())
        assertTrue(imported.isEmpty())
        assertNull(copies)
    }

    @Test fun licenceStateDrivesTheSupporterColours() = runTest(StandardTestDispatcher()) {
        val licensed = mutableListOf<Boolean>()
        val http = Mock().on("/activate", 200, lsOk("activate")).on("/deactivate", 200, lsOk("deactivate"))
        val (m, _) = manager(tmp(), http, { library() }, mutableListOf(), licensed = licensed)
        assertEquals("all'avvio, senza licenza", listOf(false), licensed)
        m.activate("ABCD-1234")
        settle()
        assertEquals(listOf(false, true), licensed)
        m.deactivate()
        settle()
        assertEquals(listOf(false, true, false), licensed)
        // Licenza già salvata: sbloccati subito all'avvio.
        val dir = tmp()
        val s0 = CloudStore(File(dir, "state.json"), FakeCipher, free = false)
        s0.update { it.copy(licenseEnc = s0.seal("KEY"), instanceId = "inst-1", validatedAt = 1) }
        fun startAfter(days: Long): List<Boolean> {
            val seen = mutableListOf<Boolean>()
            CloudManager(
                scope = backgroundScope, ids = ids, store = CloudStore(File(dir, "state.json"), FakeCipher, free = false), http = Mock(),
                snapshot = { library() }, decode = BackupRepository::decodeBytes, importSnapshot = { BackupImport.plan(library(), it) },
                changes = MutableSharedFlow(), deviceName = "x", log = {}, now = { 1L + days * 24 * 3600 * 1000 }, onLicensed = { seen += it }
            )
            return seen
        }
        assertEquals("anche da ricontrollare", listOf(true), startAfter(60))
        assertEquals("scaduta: colori riservati spenti", listOf(false), startAfter(100))
    }

    // ------------------------------------------------------------ copia del giorno scritta da Windows

    /** File scritto dal codice Windows (`cargo test write_android_fixture_v2 -- --ignored`). */
    private val windowsDayName = "hybris-windows-3900d6859f54-2026-11-30.json"

    private fun windowsDayCopy(): ByteArray = javaClass.classLoader!!.getResourceAsStream("cloud/versions/$windowsDayName")!!.readBytes()

    @Test fun dailyCopyWrittenByWindowsIsReadWithHistoryAndSettings() {
        assertEquals(CloudFile.Version("windows", "3900d6859f54", "2026-11-30"), CloudFile.parseVersionName(windowsDayName))
        val bytes = windowsDayCopy()
        assertEquals("PC di prova", CloudFile.device(bytes).name)
        val st = CloudFile.settings(bytes)!!
        assertEquals("lavanda", st.theme)
        assertEquals("DATA_SAVER", st.audioQuality)
        assertEquals(com.hybris.app.ui.theme.HybrisThemeChoice.LAVANDA, com.hybris.app.ui.theme.HybrisThemeChoice.fromRestoreKey(st.theme))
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
