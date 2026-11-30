package com.hybris.app.data.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

/**
 * Prova dal vivo contro Hybris per Windows: abbinamento col PIN, accesso col token, tutti i
 * comandi del player, coda, sincronizzazione della libreria e passaggio della musica al telefono,
 * con lo stesso codice di Connect dell'app (ConnectSocket, Spake2, ConnectProtocol).
 *
 * Gira solo se HYBRIS_CONNECT_LIVE indica il file "PIN porta" scritto dalla build di debug del PC
 * avviata con HYBRIS_TEST_PIN_FILE (dati di prova, volume a zero, niente annunci in rete).
 */
class ConnectLiveTest {
    private val host = "127.0.0.1"
    private val tracks = listOf(
        WTrack("0X2YhO9bauE", "BELLA DAVVERO", "Ultimo", 179),
        WTrack("8QSDbZ00qsc", "Lisa", "Club Dogo", 205),
        WTrack("uPeznfsvDW8", "Dimmi Che C'è", "thasup", 228),
        WTrack("LZMDuDvP3r4", "Angelina Jolie", "Bresh", 170),
        WTrack("EwuZeuv0N5o", "Prova", "Artista", 177),
    )
    private val extra = WTrack("FPtikhp4EhY", "CASA", "Neima Ezza", 198)

    private fun log(s: String) = println("CONNECT-LIVE $s")

    /** Messaggio del PC letto come lo legge l'app: se la lettura rigida lo scarta, è un errore. */
    /** L'ultimo stato ricevuto: il PC lo rimanda solo quando cambia (la posizione la fa avanzare il telefono). */
    private var latest: State? = null

    private fun read(s: ConnectSocket, v: Int = ConnectProtocol.VERSION): ServerMsg {
        val text = s.readText() ?: fail("il PC ha chiuso la connessione").let { "" }
        val m = ConnectProtocol.parse(text, v) ?: fail("messaggio del PC scartato dall'app: ${text.take(300)}").let { ServerMsg.Pong }
        if (m is ServerMsg.StateMsg) latest = m.st
        return m
    }

    private val others = mutableListOf<ServerMsg>()

    private fun said(what: String, st: State) =
        log("ok $what: id=${st.id} cur=${st.cur} pos=${st.pos} playing=${st.playing} loading=${st.loading} vol=${st.vol} shuffle=${st.shuffle} repeat=${st.repeat} qlen=${st.qlen}")

    /**
     * Aspetta uno stato che soddisfi [ok], a partire dall'ultimo già ricevuto (se il PC è già lì
     * non manda niente di nuovo); gli altri messaggi restano in [others].
     */
    private fun waitState(s: ConnectSocket, what: String, timeoutMs: Long = 25_000, ok: (State) -> Boolean): State {
        latest?.let { if (ok(it)) return it.also { st -> said(what, st) } }
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val m = try {
                read(s)
            } catch (e: java.net.SocketTimeoutException) {
                fail("$what: nessun messaggio dal PC per ${s.readTimeoutMs} ms (ultimo stato: $latest)")
                throw e
            }
            when (m) {
                is ServerMsg.StateMsg -> if (ok(m.st)) return m.st.also { said(what, it) }
                else -> others += m
            }
        }
        fail("$what: stato non arrivato in $timeoutMs ms (ultimo: $latest)")
        throw IllegalStateException()
    }

    private inline fun <reified T : ServerMsg> waitMsg(s: ConnectSocket, what: String, timeoutMs: Long = 20_000): T {
        others.filterIsInstance<T>().firstOrNull()?.let { others.remove(it); return it }
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val m = read(s)
            if (m is T) {
                log("ok $what")
                return m
            }
            if (m is ServerMsg.Err) fail("$what: il PC risponde err ${m.e}")
        }
        fail("$what: nessuna risposta in $timeoutMs ms")
        throw IllegalStateException()
    }

    private fun pin(file: File): Pair<String, Int> {
        val (pin, port) = file.readText().trim().split(" ")
        return pin to port.toInt()
    }

    private data class Paired(val fp: ByteArray, val token: ByteArray, val pc: String)

    /** Come ConnectManager.pair. */
    private fun pair(port: Int, pin: String, dev: String): Paired = ConnectSocket.open(host, port, pin = null).use { s ->
        val w = Spake2.passwordScalar(pin)
        val x = Spake2.randomScalar()
        val t = Spake2.blind(x, w, Spake2.m)
        s.sendText(ConnectProtocol.pair1(dev, "Telefono di prova", Hex.encode(Spake2.toFixed(t))))
        val p2 = when (val m = read(s)) {
            is ServerMsg.Pair2 -> m
            else -> throw IllegalStateException("pair2 atteso, arrivato $m")
        }
        val sElem = Spake2.parseElement(Hex.decode(p2.b)) ?: throw IllegalStateException("elemento del PC non valido")
        val k = Spake2.shared(sElem, Spake2.n, w, x)
        val key = Spake2.transcriptKey(dev, p2.pc, t, sElem, k, w, s.fingerprint)
        check(Spake2.ctEq(Hex.decode(p2.c) ?: ByteArray(0), Spake2.confirmServer(key))) { "conferma del PC sbagliata" }
        s.sendText(ConnectProtocol.pair3(Hex.encode(Spake2.confirmClient(key))))
        val p4 = read(s) as? ServerMsg.Pair4 ?: throw IllegalStateException("pair4 atteso")
        val masked = Hex.decode(p4.tok)!!
        val pad = Spake2.tokenPad(key)
        Paired(s.fingerprint, ByteArray(32) { (masked[it].toInt() xor pad[it].toInt()).toByte() }, p2.pc)
    }

    private fun session(port: Int, p: Paired, dev: String, token: ByteArray = p.token, v: Int = ConnectProtocol.VERSION): Pair<ConnectSocket, ServerMsg> {
        val s = ConnectSocket.open(host, port, p.fp)
        s.sendText(ConnectProtocol.auth(dev, Hex.encode(token), v))
        val first = read(s, v)
        s.maxMessage = ConnectProtocol.MAX_MESSAGE
        s.readTimeoutMs = 20_000
        return s to first
    }

    private fun hex(n: Int) = Hex.encode(ByteArray(n).also { SecureRandom().nextBytes(it) })

    @Test
    fun liveAgainstWindowsPc() {
        val path = System.getenv("HYBRIS_CONNECT_LIVE")
        assumeTrue("HYBRIS_CONNECT_LIVE non impostato: prova dal vivo saltata", path != null)
        val file = File(path!!)
        val dev = hex(16)

        // 1. PIN sbagliato: rifiutato senza abbinare (il PC conta il tentativo).
        val (goodPin, port) = pin(file)
        val wrong = ((goodPin.toInt() + 1) % 1_000_000).toString().padStart(6, '0')
        val bad = runCatching { pair(port, wrong, dev) }
        assertTrue("con il PIN sbagliato non deve abbinare", bad.isFailure)
        log("ok PIN sbagliato rifiutato (${bad.exceptionOrNull()?.message})")

        // 2. Abbinamento col PIN giusto (riletto: dura 60 s e il PC lo rinnova).
        val paired = pair(port, pin(file).first, dev)
        log("ok abbinato al PC ${paired.pc}")

        // 3. Un altro certificato (qualcuno in mezzo) non passa l'impronta fissata.
        val mitm = runCatching { ConnectSocket.open(host, port, ByteArray(32)) }
        assertTrue("impronta diversa: connessione rifiutata", mitm.isFailure)
        log("ok impronta sbagliata rifiutata")

        // 4. Token sbagliato: "auth".
        val (badS, badFirst) = session(port, paired, dev, token = ByteArray(32))
        badS.close()
        assertTrue("token falso: err auth, arrivato $badFirst", badFirst is ServerMsg.Err && badFirst.e == "auth")
        log("ok token falso rifiutato")

        // 5. Accesso vero.
        val (s, first) = session(port, paired, dev)
        val hello = first as? ServerMsg.Hello ?: fail("hello atteso, arrivato $first").let { return }
        assertEquals(paired.pc, hello.pc)
        log("ok hello da \"${hello.name}\", gen ${hello.gen}")
        s.use {
            s.sendText(ConnectProtocol.volume(0f))
            s.sendText(ConnectProtocol.route(true, false, ""))
            s.sendText(ConnectProtocol.ping())
            waitMsg<ServerMsg.Pong>(s, "pong")

            // Play di una coda dal telefono.
            s.sendText(ConnectProtocol.play(tracks, 0, 0, "Prova Connect"))
            val st = waitState(s, "play", 30_000) { it.id == tracks[0].id && it.playing && !it.loading }
            assertEquals(5, st.qlen)
            assertEquals(0L, st.cur)
            assertEquals("Prova Connect", st.src)
            assertEquals(tracks.map { it.id }, st.queue.map { it.id })
            assertTrue("volume a zero", st.vol == 0f)
            assertTrue("durata dal PC", st.dur > 100_000)

            // Pausa e ripresa.
            s.sendText(ConnectProtocol.toggle())
            waitState(s, "pausa") { !it.playing && it.id == tracks[0].id }
            // Volume in pausa (così non si sente niente), poi di nuovo a zero.
            s.sendText(ConnectProtocol.volume(0.37f))
            waitState(s, "volume 0.37") { kotlin.math.abs(it.vol - 0.37f) < 0.01f }
            s.sendText(ConnectProtocol.volume(0f))
            waitState(s, "volume 0") { it.vol == 0f }
            s.sendText(ConnectProtocol.toggle())
            waitState(s, "ripresa") { it.playing }

            // Salto a un punto.
            s.sendText(ConnectProtocol.seek(60_000))
            waitState(s, "seek 60 s") { it.pos in 59_000..75_000 }

            // Avanti e indietro.
            s.sendText(ConnectProtocol.next())
            waitState(s, "avanti") { it.cur == 1L && it.id == tracks[1].id && it.playing }
            s.sendText(ConnectProtocol.prev())
            waitState(s, "indietro") { it.cur == 0L && it.id == tracks[0].id }

            // Salto a un brano della coda; con un ID che non torna non succede niente.
            s.sendText(ConnectProtocol.jump(3, tracks[3].id))
            waitState(s, "salto al 4°") { it.cur == 3L && it.id == tracks[3].id }
            s.sendText(ConnectProtocol.jump(1, tracks[4].id))
            Thread.sleep(1500)
            s.sendText(ConnectProtocol.ping())
            waitMsg<ServerMsg.Pong>(s, "pong dopo il salto con ID sbagliato")
            assertTrue("salto con ID sbagliato ignorato (stato: $latest)", latest?.cur == 3L && latest?.id == tracks[3].id)
            log("ok salto con ID sbagliato ignorato")

            // Casuale e ripeti.
            s.sendText(ConnectProtocol.shuffle(true))
            waitState(s, "casuale acceso") { it.shuffle && it.id == tracks[3].id }
            s.sendText(ConnectProtocol.shuffle(false))
            waitState(s, "casuale spento") { !it.shuffle && it.id == tracks[3].id }
            for (m in listOf("all", "one", "off")) {
                s.sendText(ConnectProtocol.repeat(m))
                waitState(s, "ripeti $m") { it.repeat == m }
            }

            // Aggiungi subito dopo il corrente.
            s.sendText(ConnectProtocol.add(listOf(extra), true))
            waitState(s, "aggiungi dopo") { st2 ->
                st2.qlen == 6 && st2.queue.getOrNull((st2.cur - st2.qoff + 1).toInt())?.id == extra.id
            }

            // Sincronizzazione della libreria: una playlist e un preferito dal telefono.
            val uid = hex(16)
            val now = System.currentTimeMillis()
            val mine = SPlaylist(uid, "Prova Connect", "local", "", listOf(tracks[0].id, tracks[1].id), now)
            s.sendText(ConnectProtocol.sync(Snapshot(tracks.take(3), listOf(mine), listOf(tracks[2].id)), ""))
            val synced = waitMsg<ServerMsg.Synced>(s, "sync")
            val merged = synced.snap.playlists.find { it.uid == uid }
            assertNotNull("la playlist del telefono è nel PC", merged)
            assertEquals(mine.ids, merged!!.ids)
            assertTrue("il preferito del telefono è nel PC", tracks[2].id in synced.snap.favs)
            assertTrue("le playlist del PC arrivano al telefono", synced.snap.playlists.size > 1)
            log("ok sync: ${synced.snap.playlists.size} playlist, ${synced.snap.favs.size} preferiti, gen ${synced.gen}")
            // Seconda volta con la base: la playlist tolta dal telefono sparisce anche dal PC.
            val rest = synced.snap.playlists.filter { it.uid != uid }
            s.sendText(ConnectProtocol.sync(Snapshot(synced.snap.tracks, rest, synced.snap.favs), synced.bid))
            val again = waitMsg<ServerMsg.Synced>(s, "sync con base")
            assertTrue("playlist tolta dal telefono: tolta anche dal PC", again.snap.playlists.none { it.uid == uid })
            assertTrue("generazione cresciuta", again.gen > hello.gen)
            log("ok sync con base: ${again.snap.playlists.size} playlist, gen ${again.gen}")

            // Il telefono riprende la musica: il PC passa coda e punto, e si ferma.
            val before = waitState(s, "prima del passaggio") { it.playing }
            s.sendText(ConnectProtocol.route(false, false, ""))
            s.sendText(ConnectProtocol.pull())
            val h = waitMsg<ServerMsg.Handoff>(s, "passaggio al telefono")
            assertEquals(before.id, h.tracks[h.start].id)
            assertTrue("punto del brano", h.pos > 0)
            assertTrue(h.play)
            waitState(s, "PC fermo dopo il passaggio") { !it.playing }
        }

        // 6. Ricollegamento con lo stesso token: il PC ricorda il telefono.
        val (s2, first2) = session(port, paired, dev)
        s2.use { assertTrue("hello al ricollegamento, arrivato $first2", first2 is ServerMsg.Hello) }
        log("ok ricollegato")

        // 6b. Versione 2: i tuoi file (local-…) viaggiano in playlist e preferiti; con la 1 no.
        val local = "local-4f92bbe82ecdce41"
        val (s3, first3) = session(port, paired, dev, v = ConnectProtocol.VERSION_LOCAL)
        s3.use { s ->
            assertEquals("il PC risponde con la versione chiesta", ConnectProtocol.VERSION_LOCAL, (first3 as ServerMsg.Hello).v)
            val uid2 = hex(16)
            val mix = SPlaylist(uid2, "Mista", "local", "", listOf(tracks[0].id, local), System.currentTimeMillis())
            val lt = WTrack(local, "Onda di prova", "Banda Test", 20)
            s.sendText(ConnectProtocol.sync(Snapshot(listOf(tracks[0], lt), listOf(mix), listOf(local)), ""))
            var got: ServerMsg.Synced? = null
            val until = System.currentTimeMillis() + 20_000
            while (got == null && System.currentTimeMillis() < until) {
                val m = read(s, ConnectProtocol.VERSION_LOCAL)
                if (m is ServerMsg.Synced) got = m
            }
            val v2 = got ?: throw AssertionError("sync alla versione 2 non arrivato")
            assertEquals(listOf(tracks[0].id, local), v2.snap.playlists.first { it.uid == uid2 }.ids)
            assertTrue("il tuo file preferito torna al telefono", local in v2.snap.favs)
            assertEquals("Onda di prova", v2.snap.tracks.first { it.id == local }.title)
            log("ok sync versione 2 con un tuo file")
        }
        val (s4, _) = session(port, paired, dev)
        s4.use { s ->
            s.sendText(ConnectProtocol.sync(Snapshot(emptyList(), emptyList(), emptyList()), ""))
            var got: ServerMsg.Synced? = null
            val until = System.currentTimeMillis() + 20_000
            while (got == null && System.currentTimeMillis() < until) {
                val m = read(s)
                if (m is ServerMsg.Synced) got = m
            }
            val v1 = got ?: throw AssertionError("sync alla versione 1 non arrivato")
            assertTrue("alla versione 1 niente ID dei tuoi file", v1.snap.playlists.all { pl -> pl.ids.none { it.startsWith("local-") } } && local !in v1.snap.favs)
            log("ok versione 1 senza i tuoi file")
        }

        // 7. Il PIN non vale più dopo l'abbinamento.
        val late = runCatching { pair(port, pin(file).first, hex(16)) }
        assertFalse("un secondo abbinamento senza nuovo PIN non deve passare", late.isSuccess)
        log("ok PIN usato non vale più (${late.exceptionOrNull()?.message})")
        log("TUTTO OK")
    }
}
