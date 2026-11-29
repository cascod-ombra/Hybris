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
import com.hybris.app.data.cloud.Resp
import com.hybris.app.data.connect.TokenCipher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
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
import java.util.Base64

/** Backup OneDrive con risposte simulate di Lemon Squeezy, Microsoft e Graph (nessun account vero). */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudBackupTest {

    /** Trasporto finto: per ogni chiamata la prima regola con l'URL che contiene il pezzo indicato. */
    private class Mock : CloudHttp {
        val rules = mutableListOf<Pair<String, () -> Resp>>()
        val calls = mutableListOf<Triple<String, String, String?>>()
        fun on(part: String, status: Int, body: String) = apply { rules += part to { Resp(status, body.toByteArray()) } }
        fun onBytes(part: String, status: Int, body: ByteArray) = apply { rules += part to { Resp(status, body) } }
        fun offline(part: String) = apply { rules += part to { throw CloudNetException("dns") } }
        override suspend fun send(url: String, method: Method, bearer: String?): Resp {
            val body = when (method) {
                Method.Get -> ""
                is Method.PostForm -> method.form.joinToString("&") { "${it.first}=${it.second}" }
                is Method.Put -> method.body.toString(Charsets.UTF_8)
            }
            calls += Triple(url, body, bearer)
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

    private fun track(id: String, fav: Boolean = false) = BTrack(id, "T $id", "A", 200, favorite = fav, favoriteAt = if (fav) 5 else 0, lastPlayedAt = 999)

    private fun library() = BackupSnapshot(
        tracks = listOf(track("a"), track("b", true), track("c"), track("d")),
        playlists = listOf(BPlaylist("p1", "Viaggio", trackIds = listOf("c", "a"), createdAt = 1, updatedAt = 2))
    )

    @Test fun reducedFileKeepsOnlyPlaylistsAndFavourites() {
        val r = CloudFile.reduce(library().copy(tags = listOf(com.hybris.app.data.backup.BTag("a", "x"))))
        assertEquals(listOf("a", "b", "c"), r.tracks.map { it.id })
        assertTrue(r.tracks.all { it.lastPlayedAt == 0L })
        assertTrue(r.tags.isEmpty() && r.plays.isEmpty() && r.lyrics.isEmpty() && r.followed.isEmpty())
        val bytes = CloudFile.encode(r, CloudFile.Device("android", "abc", "Telefono"))
        val back = BackupRepository.decodeBytes(bytes)
        assertEquals(r.playlists, back.playlists)
        assertEquals("android", CloudFile.device(bytes).platform)
        assertEquals("hybris-android-0123456789ab.json", CloudFile.fileName("android", "0123456789ABCDEF"))
        val h = CloudFile.contentHash(r)
        assertEquals(h, CloudFile.contentHash(r.copy(exportedAt = 77)))
        assertFalse(h == CloudFile.contentHash(r.copy(playlists = listOf(r.playlists[0].copy(trackIds = listOf("a", "c"))))))
    }

    // ------------------------------------------------------------ Windows → telefono, PC spento

    private fun fixture(): ByteArray = javaClass.classLoader!!.getResourceAsStream("cloud/hybris-windows-3900d6859f54.json")!!.readBytes()

    private fun TestScope.manager(dir: File, http: Mock, local: () -> BackupSnapshot, imported: MutableList<BackupSnapshot>, changes: MutableSharedFlow<Long> = MutableSharedFlow()): Pair<CloudManager, CloudStore> {
        val store = CloudStore(File(dir, "state.json"), FakeCipher)
        val m = CloudManager(
            scope = this.backgroundScope, ids = ids, store = store, http = http,
            snapshot = { local() }, decode = BackupRepository::decodeBytes,
            importSnapshot = { s -> imported += s; BackupImport.plan(local(), s) },
            changes = changes, deviceName = "Telefono di prova", log = {}, now = { testScheduler.currentTime + 1_000_000_000L }
        )
        return m to store
    }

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
        repeat(2) { http.on(":/content", 201, "{}") }
        var lib = library()
        val changes = MutableSharedFlow<Long>()
        val (m, store) = manager(tmp(), http, { lib }, mutableListOf(), changes)
        store.update { it.copy(licenseEnc = store.seal("KEY"), instanceId = "inst-1", validatedAt = testScheduler.currentTime + 1_000_000_000L, refreshEnc = store.seal("RT1"), linkedAt = 1) }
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
        assertEquals(1, http.calls.count { it.first.contains(":/content") })
        assertTrue(http.calls.first { it.first.contains(":/content") }.first.endsWith("/approot:/${store.state.fileName}:/content"))
        assertTrue(store.state.lastBackupAt > 0)
        // Stesso contenuto: nessun nuovo caricamento.
        changes.emit(3)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(1, http.calls.count { it.first.contains(":/content") })
        // Contenuto cambiato: si ricarica.
        lib = lib.copy(playlists = lib.playlists + BPlaylist("p9", "Nuova", trackIds = listOf("d")))
        changes.emit(4)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(2, http.calls.count { it.first.contains(":/content") })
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
}
