package com.hybris.app.data.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Il telefono legge i messaggi del PC in modo rigido: tutto quello che è fuori forma si scarta. */
class ConnectProtocolTest {
    private val pc = "0123456789abcdef0123456789abcdef"
    private val bid = "fedcba9876543210fedcba9876543210"

    @Test
    fun goodMessagesAreRead() {
        val hello = ConnectProtocol.parse("""{"t":"hello","v":1,"pc":"$pc","name":"PC di casa","gen":5}""")
        assertEquals(ServerMsg.Hello(1, pc, "PC di casa", 5), hello)
        assertEquals(ServerMsg.Pong, ConnectProtocol.parse("""{"t":"pong"}"""))
        assertEquals(ServerMsg.Changed(9), ConnectProtocol.parse("""{"t":"changed","gen":9}"""))
        val st = ConnectProtocol.parse(
            """{"t":"state","st":{"id":"dQw4w9WgXcQ","title":"T","artists":"A","thumb":"https://i.ytimg.com/x.jpg","dur":1000,"pos":10,""" +
                """"playing":true,"loading":false,"vol":0.5,"shuffle":false,"repeat":"all","src":"Coda","queue":[{"id":"dQw4w9WgXcQ","title":"T","artists":"A","dur":1,"thumb":""}],"qoff":0,"qlen":1,"cur":0}}"""
        )
        assertTrue(st is ServerMsg.StateMsg)
        val synced = ConnectProtocol.parse("""{"t":"synced","snap":{"tracks":[],"playlists":[],"favs":["dQw4w9WgXcQ"]},"gen":3,"bid":"$bid"}""")
        assertEquals(listOf("dQw4w9WgXcQ"), (synced as ServerMsg.Synced).snap.favs)
        assertEquals(ServerMsg.Take, ConnectProtocol.parse("""{"t":"take"}"""))
        val h = ConnectProtocol.parse("""{"t":"handoff","tracks":[{"id":"dQw4w9WgXcQ","title":"T","artists":"A","dur":1,"thumb":""}],"start":0,"pos":1500,"src":"Coda","play":true}""")
        assertEquals(1500L, (h as ServerMsg.Handoff).pos)
    }

    @Test
    fun badHandoffsAreDropped() {
        val t = """{"id":"dQw4w9WgXcQ"}"""
        listOf(
            """{"t":"handoff","tracks":[],"start":0,"pos":0,"src":"","play":true}""",          // vuota
            """{"t":"handoff","tracks":[$t],"start":1,"pos":0,"src":"","play":true}""",        // indice fuori
            """{"t":"handoff","tracks":[$t],"start":0,"pos":-1,"src":"","play":true}""",
            """{"t":"handoff","tracks":[{"id":"short"}],"start":0,"pos":0,"src":"","play":true}""",
            """{"t":"handoff","tracks":[$t],"start":0,"pos":0,"src":"","play":"yes"}""",
            """{"t":"take","x":1}"""
        ).forEach { assertNull("doveva essere scartato: $it", ConnectProtocol.parse(it)) }
    }

    @Test
    fun malformedOrHostileMessagesAreDropped() {
        val bad = listOf(
            "",
            "null",
            "[]",
            "{",
            """{"t":"hello"}""",
            """{"t":"nope"}""",
            """{"t":"pong","x":1}""",                                                     // campo in più
            """{"t":"hello","v":1,"pc":"$pc","name":"x","gen":5,"admin":true}""",
            """{"t":"hello","v":2,"pc":"$pc","name":"x","gen":5}""",                     // altra versione
            """{"t":"hello","v":1,"pc":"0123","name":"x","gen":5}""",                    // ID corto
            """{"t":"hello","v":1,"pc":"${pc.uppercase()}","name":"x","gen":5}""",       // maiuscole
            """{"t":"hello","v":1,"pc":"$pc","name":"a\u0007b","gen":5}""",             // controllo
            """{"t":"hello","v":1,"pc":"$pc","name":"${"x".repeat(61)}","gen":5}""",    // nome lungo
            """{"t":"hello","v":"1","pc":"$pc","name":"x","gen":5}""",                   // tipo sbagliato
            """{"t":"hello","v":1,"pc":"$pc","name":"x","gen":-1}""",
            """{"t":"changed","gen":1.5}""",
            """{"t":"pair4","tok":"zz","name":"x"}""",
            """{"t":"pair2","pc":"$pc","name":"x","b":"00","c":"${"0".repeat(64)}"}""",  // elemento corto
            """{"t":"synced","snap":{"tracks":[],"playlists":[],"favs":["short"]},"gen":3,"bid":"$bid"}""",
            """{"t":"synced","snap":{"tracks":[],"playlists":[],"favs":[]},"gen":3,"bid":""}""",
            """{"t":"synced","snap":{"tracks":[{"id":"dQw4w9WgXcQ","thumb":"http://plain.example/x.jpg"}],"playlists":[],"favs":[]},"gen":3,"bid":"$bid"}""",
            """{"t":"synced","snap":{"tracks":[],"playlists":[{"uid":"$pc","name":"a","src":"local","ids":[],"upd":1},{"uid":"$pc","name":"b","src":"local","ids":[],"upd":1}],"favs":[]},"gen":3,"bid":"$bid"}""",
            """{"t":"synced","snap":{"tracks":[],"playlists":[{"uid":"$pc","name":"a","src":"evil","ids":[],"upd":1}],"favs":[]},"gen":3,"bid":"$bid"}""",
            """{"t":"state","st":{"repeat":"forever"}}""",
            """{"t":"state","st":{"vol":3.0}}""",
            """{"t":"state","st":{"qoff":5,"qlen":2}}""",
            """{"t":"state","st":{"id":"javascript:x"}}"""
        )
        bad.forEach { assertNull("doveva essere scartato: $it", ConnectProtocol.parse(it)) }
    }

    @Test
    fun tooManyItemsAreRefused() {
        val many = (0 until ConnectProtocol.MAX_TRACKS + 1).joinToString(",") { "\"dQw4w9WgXcQ\"" }
        assertNull(ConnectProtocol.parse("""{"t":"synced","snap":{"tracks":[],"playlists":[],"favs":[$many]},"gen":3,"bid":"$bid"}"""))
        val queue = (0 until ConnectProtocol.MAX_QUEUE_WINDOW + 1).joinToString(",") { """{"id":"dQw4w9WgXcQ"}""" }
        assertNull(ConnectProtocol.parse("""{"t":"state","st":{"queue":[$queue],"qlen":1000}}"""))
    }

    @Test
    fun phoneMessagesHaveTheShapeThePcExpects() {
        assertEquals("""{"t":"toggle"}""", ConnectProtocol.toggle())
        assertEquals("""{"t":"route","on":true,"playing":false,"title":"a"}""", ConnectProtocol.route(true, false, "a\u0001"))
        assertEquals("""{"t":"pull"}""", ConnectProtocol.pull())
        assertEquals("""{"t":"add","tracks":[{"id":"dQw4w9WgXcQ","title":"","artists":"","dur":0,"thumb":""}],"next":false}""", ConnectProtocol.add(listOf(WTrack("dQw4w9WgXcQ")), false))
        assertEquals("""{"t":"seek","ms":0}""", ConnectProtocol.seek(-5))
        assertEquals("""{"t":"vol","v":1.0}""", ConnectProtocol.volume(7f))
        assertEquals("""{"t":"jump","i":3,"id":"dQw4w9WgXcQ"}""", ConnectProtocol.jump(3, "dQw4w9WgXcQ"))
        val sync = ConnectProtocol.sync(Snapshot(favs = listOf("dQw4w9WgXcQ")), "")
        assertEquals("""{"t":"sync","snap":{"tracks":[],"playlists":[],"favs":["dQw4w9WgXcQ"]},"bid":""}""", sync)
        assertNotNull(ConnectProtocol.play(listOf(WTrack("dQw4w9WgXcQ")), 0, 1000, "Coda\u0000"))
        assertTrue(!ConnectProtocol.play(listOf(WTrack("dQw4w9WgXcQ")), 0, 1000, "Coda\u0000").contains("\\u0000"))
    }

    @Test
    fun cleaningAndUrls() {
        assertEquals("ab", ConnectProtocol.clean("a\u0000b\n", 10))
        assertEquals("😀😀", ConnectProtocol.clean("😀😀😀", 2))
        assertEquals("", ConnectProtocol.safeUrl("http://x"))
        assertEquals("", ConnectProtocol.safeUrl("https://x y"))
        assertEquals("https://i.ytimg.com/a.jpg", ConnectProtocol.safeUrl("https://i.ytimg.com/a.jpg"))
        assertTrue(ConnectProtocol.isVideoId("dQw4w9WgXcQ"))
        assertTrue(!ConnectProtocol.isVideoId("dQw4w9WgXcè"))
        assertTrue(!ConnectProtocol.isVideoId("/storage/x"))
    }
    @Test
    fun localFilesOnlyFromVersion2() {
        val mine = "local-4f92bbe82ecdce41"
        val synced = """{"t":"synced","snap":{"tracks":[{"id":"$mine","title":"Onda"}],"playlists":[{"uid":"$pc","name":"Mia","src":"local","url":"","ids":["$mine","dQw4w9WgXcQ"],"upd":1}],"favs":["$mine"]},"gen":3,"bid":"$bid"}"""
        assertNull("un PC alla versione 1 non li manda mai", ConnectProtocol.parse(synced))
        assertNotNull(ConnectProtocol.parse(synced, ConnectProtocol.VERSION_LOCAL))
        assertNull(ConnectProtocol.parse(synced.replace(mine, "local-../../x00000000"), ConnectProtocol.VERSION_LOCAL))
        // Il saluto deve tornare con la versione chiesta.
        val hello2 = """{"t":"hello","v":2,"pc":"$pc","name":"PC","gen":0}"""
        assertNull(ConnectProtocol.parse(hello2))
        assertNotNull(ConnectProtocol.parse(hello2, 2))
        // Coda del PC con un tuo file: arriva col segnaposto, che è un ID valido.
        assertTrue(ConnectProtocol.isVideoId("-4f92bbe82e"))
        assertTrue(ConnectProtocol.isLocalId(mine))
        assertTrue(!ConnectProtocol.isLocalId("local-4F92BBE82ECDCE41"))
        assertTrue(ConnectProtocol.auth("d", "t", 2).contains("\"v\":2"))
    }

    @Test
    fun libraryKeepsOrSyncsLocalFilesByVersion() {
        val mine = "local-4f92bbe82ecdce41"
        val a = "aaaaaaaaaaa"
        val b = "bbbbbbbbbbb"
        // Versione 1: il tuo file non si sincronizza e resta dopo lo stesso brano.
        assertEquals(listOf(b, a, mine), ConnectLibraryLogic.keepLocalItems(listOf(a, mine, b), listOf(b, a)))
        // Versione 2: segue l'ordine dell'unione.
        assertEquals(listOf(mine, b, a), ConnectLibraryLogic.keepLocalItems(listOf(a, mine, b), listOf(mine, b, a), 2))
    }
}
