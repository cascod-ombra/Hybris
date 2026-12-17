package com.hybris.app

import com.hybris.app.data.extractor.ChainOutcome
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.innertube.InnerTubeAudioFormat
import com.hybris.app.data.innertube.InnerTubeClient
import com.hybris.app.data.innertube.InnerTubeConfig
import com.hybris.app.data.innertube.InnerTubeConfigValidator
import com.hybris.app.data.innertube.InnerTubeDefaults
import com.hybris.app.data.innertube.InnerTubeHttpException
import com.hybris.app.data.innertube.InnerTubePlayerResult
import com.hybris.app.data.innertube.PlayerClientRotation
import com.hybris.app.model.AudioQuality
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlayerClientChainTest {
    private val json = InnerTubeClient.defaultJson()
    /** Client di prova con l'Opus, al posto che fu di ANDROID_VR (tolto dalla catena integrata). */
    private val second = InnerTubeDefaults.PLAYER.copy(clientName = "OPUS_TWO", clientVersion = "1.65.10", clientId = "28")
    private val chain = listOf(InnerTubeDefaults.PLAYER, second, InnerTubeDefaults.IOS_PRODUCER)
    private var clock = 1_000_000L
    private fun rotation() = PlayerClientRotation { clock }

    private fun ok(name: String) = InnerTubePlayerResult(
        "OK", null,
        listOf(InnerTubeAudioFormat(251, "https://rr1.googlevideo.com/videoplayback?id=x&c=$name&expire=1", "audio/webm; codecs=\"opus\"", 135000, 130000, 1000, true)),
        21540, 200
    )

    private fun status(s: String) = InnerTubePlayerResult(s, "motivo $s", emptyList(), 0, 0)
    private val noFormats = InnerTubePlayerResult("OK", null, emptyList(), 0, 0)

    // ------------------------------------------------------------ catena

    @Test fun builtInChainIsValidAndOrdered() {
        assertEquals(listOf("VISIONOS", "IOS_PRODUCER"), InnerTubeDefaults.PLAYERS.map { it.clientName })
        InnerTubeDefaults.PLAYERS.forEach { assertTrue(InnerTubeConfigValidator.errors(it).toString(), InnerTubeConfigValidator.isValid(it)) }
    }

    @Test fun firstWorkingClientWinsAndIsRemembered() = runTest {
        val r = rotation()
        val tried = mutableListOf<String>()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, r.order(chain), r, fetch = { c ->
            tried += c.clientName
            if (c.clientName == "VISIONOS") throw InnerTubeHttpException(403, "player") else ok(c.clientName)
        })
        assertTrue(out is ChainOutcome.Found)
        assertEquals("OPUS_TWO", (out as ChainOutcome.Found).stream.source)
        assertEquals(listOf("VISIONOS", "OPUS_TWO"), tried)
        // Il prossimo brano parte dal client che ha funzionato; quello bocciato va in fondo.
        assertEquals(listOf("OPUS_TWO", "IOS_PRODUCER", "VISIONOS"), r.order(chain).map { it.clientName })
    }

    @Test fun penaltyExpires() {
        val r = rotation()
        r.penalize("VISIONOS", PlayerClientRotation.PENALTY_REJECTED_MS)
        assertEquals("OPUS_TWO", r.order(chain).first().clientName)
        clock += PlayerClientRotation.PENALTY_REJECTED_MS + 1
        assertEquals("VISIONOS", r.order(chain).first().clientName)
    }

    @Test fun okWithoutFormatsAndLoginRequiredMoveOn() = runTest {
        val r = rotation()
        val renewed = mutableListOf<String>()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, r,
            fetch = { c -> when (c.clientName) { "VISIONOS" -> noFormats; "OPUS_TWO" -> status("LOGIN_REQUIRED"); else -> ok(c.clientName) } },
            renewVisitor = { renewed += it.clientName })
        assertEquals("IOS_PRODUCER", (out as ChainOutcome.Found).stream.source)
        assertEquals(listOf("OPUS_TWO"), renewed)
    }

    @Test fun loginRequiredRenewsTheSessionAndRetriesTheSameClient() = runTest {
        val r = rotation()
        var session = "vecchia"
        val tried = mutableListOf<String>()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, r,
            fetch = { c -> tried += c.clientName; if (session == "vecchia") status("LOGIN_REQUIRED") else ok(c.clientName) },
            renewVisitor = { session = "nuova" })
        assertEquals("VISIONOS", (out as ChainOutcome.Found).stream.source)
        assertEquals(listOf("VISIONOS", "VISIONOS"), tried)
        assertFalse(r.isPenalized("VISIONOS"))
    }

    @Test fun loginRequiredDoesNotRenewMoreThanOncePerWindow() = runTest {
        val r = rotation()
        var renewals = 0
        repeat(5) {
            YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, listOf(InnerTubeDefaults.PLAYER), r,
                fetch = { status("LOGIN_REQUIRED") }, renewVisitor = { renewals++ })
        }
        assertEquals(1, renewals)
    }

    @Test fun allUnplayableIsFinalButMixedIsNot() = runTest {
        val all = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, rotation(), fetch = { status("UNPLAYABLE") })
        assertEquals("motivo UNPLAYABLE", (all as ChainOutcome.Failed).unplayableReason)
        assertEquals(3, all.reasons.size)
        // Un client dice "non riproducibile", un altro è bloccato: può essere colpa dei client → NewPipe.
        val mixed = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, rotation(), fetch = { c ->
            if (c.clientName == "VISIONOS") status("UNPLAYABLE") else throw InnerTubeHttpException(400, "player")
        })
        assertNull((mixed as ChainOutcome.Failed).unplayableReason)
    }

    @Test(expected = IOException::class)
    fun networkErrorsStopTheChain() = runTest {
        val tried = mutableListOf<String>()
        try {
            YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, rotation(), fetch = { c ->
                tried += c.clientName
                throw IOException("rete assente")
            })
        } finally {
            assertEquals(listOf("VISIONOS"), tried)
        }
    }

    @Test fun serverErrorIsNotAClientProblem() = runTest {
        val r = rotation()
        val e = runCatching {
            YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, chain, r, fetch = { throw InnerTubeHttpException(503, "player") })
        }.exceptionOrNull()
        assertTrue(e is InnerTubeHttpException)
        assertEquals("VISIONOS", r.order(chain).first().clientName)
    }

    // ------------------------------------------------------------ Opus prima di AAC

    private fun aac(name: String) = InnerTubePlayerResult(
        "OK", null,
        listOf(InnerTubeAudioFormat(140, "https://rr1.googlevideo.com/videoplayback?id=x&c=$name&expire=1", "audio/mp4; codecs=\"mp4a.40.2\"", 130000, 129000, 1000, true)),
        21540, 200
    )
    private val iosFirst = listOf(InnerTubeDefaults.IOS_PRODUCER, InnerTubeDefaults.PLAYER, second)

    @Test fun aacOnlyClientWaitsWhileAnotherGivesOpus() = runTest {
        val r = rotation()
        val tried = mutableListOf<String>()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, iosFirst, r, fetch = { c ->
            tried += c.clientName
            if (c.clientName == "IOS_PRODUCER") aac(c.clientName) else ok(c.clientName)
        })
        val found = out as ChainOutcome.Found
        assertEquals("VISIONOS", found.stream.source)
        assertEquals("webm", found.stream.extension)
        assertEquals(listOf("IOS_PRODUCER", "VISIONOS"), tried)
        // Il client solo-AAC non viene promosso: il prossimo brano parte da quello con l'Opus.
        assertEquals("VISIONOS", r.order(iosFirst).first().clientName)
    }

    @Test fun aacIsUsedOnlyWhenNobodyHasOpus() = runTest {
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, iosFirst, rotation(), fetch = { c ->
            when (c.clientName) { "IOS_PRODUCER" -> aac(c.clientName); "VISIONOS" -> throw InnerTubeHttpException(403, "player"); else -> noFormats }
        })
        assertEquals("IOS_PRODUCER", (out as ChainOutcome.Found).stream.source)
        assertEquals("m4a", out.stream.extension)
    }

    @Test fun networkErrorAfterAacStillPlaysTheAac() = runTest {
        val tried = mutableListOf<String>()
        val r = rotation()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, iosFirst, r, fetch = { c ->
            tried += c.clientName
            if (c.clientName == "IOS_PRODUCER") aac(c.clientName) else throw IOException("rete assente")
        })
        assertEquals("IOS_PRODUCER", (out as ChainOutcome.Found).stream.source)
        assertEquals(listOf("IOS_PRODUCER", "VISIONOS"), tried)
        val e503 = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.DATA_SAVER, iosFirst, r, fetch = { c ->
            if (c.clientName == "IOS_PRODUCER") aac(c.clientName) else throw InnerTubeHttpException(503, "player")
        })
        assertEquals("IOS_PRODUCER", (e503 as ChainOutcome.Found).stream.source)
    }

    // ------------------------------------------------------------ audio rifiutato (403)

    @Test fun firstRejectionRenewsVisitorSecondPenalizes() {
        val r = rotation()
        assertEquals(PlayerClientRotation.RejectAction.RENEW_VISITOR, r.onStreamRejected("VISIONOS", clock - 5))
        assertFalse(r.isPenalized("VISIONOS"))
        // Un altro URL risolto prima del rinnovo (database, brano successivo) non conta.
        assertEquals(PlayerClientRotation.RejectAction.STALE_URL, r.onStreamRejected("VISIONOS", clock - 1))
        assertFalse(r.isPenalized("VISIONOS"))
        clock += 1_000
        assertEquals(PlayerClientRotation.RejectAction.PENALIZE, r.onStreamRejected("VISIONOS", clock))
        assertTrue(r.isPenalized("VISIONOS"))
    }

    @Test fun rejectionLongAfterRenewalRenewsAgain() {
        val r = rotation()
        r.onStreamRejected("VISIONOS", clock)
        clock += PlayerClientRotation.VISITOR_RENEW_WINDOW_MS + 1
        assertEquals(PlayerClientRotation.RejectAction.RENEW_VISITOR, r.onStreamRejected("VISIONOS", clock))
    }

    @Test fun rejectedOpusClientsDoNotBeatTheAacReserve() = runTest {
        val r = rotation()
        r.penalize("VISIONOS", PlayerClientRotation.PENALTY_STREAM_REJECTED_MS)
        r.penalize("OPUS_TWO", PlayerClientRotation.PENALTY_STREAM_REJECTED_MS)
        val tried = mutableListOf<String>()
        val out = YouTubeAudioExtractor.resolveWithChain("v", AudioQuality.HIGH, r.order(chain), r, fetch = { c ->
            tried += c.clientName
            if (c.clientName == "IOS_PRODUCER") aac(c.clientName) else ok(c.clientName)
        })
        assertEquals("IOS_PRODUCER", (out as ChainOutcome.Found).stream.source)
        assertEquals(listOf("IOS_PRODUCER"), tried)
    }

    @Test fun remoteFileCannotPutAacOnlyClientFirst() {
        val text = """{"issuedAt":5,"players":[${clientJson("IOS_PRODUCER")},${clientJson("ANDROID_VR")}]}"""
        val c = InnerTubeConfigValidator.parsePayload(text, json)!!.config
        assertEquals(listOf("ANDROID_VR", "VISIONOS", "IOS_PRODUCER"), c.playerChain.map { it.clientName })
        assertEquals("1.2.3", c.playerChain.last().clientVersion) // la versione remota resta, cambia solo il posto
    }

    @Test fun clientOfUrlReadsTheCParameter() {
        assertEquals("ANDROID_VR", YouTubeAudioExtractor.clientOfUrl("https://rr3---sn.googlevideo.com/videoplayback?expire=1&c=ANDROID_VR&txp=1"))
        assertEquals("IOS_PRODUCER", YouTubeAudioExtractor.clientOfUrl("https://x.googlevideo.com/videoplayback?id=1&c=IOS_PRODUCER"))
        assertNull(YouTubeAudioExtractor.clientOfUrl("https://x.googlevideo.com/videoplayback?id=1&cver=2"))
        assertNull(YouTubeAudioExtractor.clientOfUrl("https://x.googlevideo.com/videoplayback?c=evil%0d%0a"))
    }

    // ------------------------------------------------------------ config v2

    private fun clientJson(name: String, extra: String = "") =
        """{"clientName":"$name","clientVersion":"1.2.3","userAgent":"Agent/1.0 (Test)","baseUrl":"https://www.youtube.com/youtubei/v1/"$extra}"""

    @Test fun v2ChainIsParsedAndBuiltInsAppended() {
        val text = """{"issuedAt":5,"players":[${clientJson("ANDROID_VR", ""","clientId":"28","context":{"deviceModel":"Quest 3","androidSdkVersion":32}""")},${clientJson("NEW_CLIENT")}]}"""
        val c = InnerTubeConfigValidator.parsePayload(text, json)!!.config
        assertEquals(listOf("ANDROID_VR", "NEW_CLIENT", "VISIONOS", "IOS_PRODUCER"), c.playerChain.map { it.clientName })
        assertEquals("1.2.3", c.playerChain.first().clientVersion) // la versione remota vince su quella integrata
        assertEquals(JsonPrimitive(32), c.playerChain.first().context["androidSdkVersion"])
        assertEquals("ANDROID_VR", c.player.clientName) // senza "player" esplicito vale il primo della catena
    }

    @Test fun v1FileStillWorks() {
        val c = InnerTubeConfigValidator.parsePayload("""{"issuedAt":5,"player":${clientJson("VISIONOS")}}""", json)!!.config
        assertEquals(listOf("VISIONOS", "IOS_PRODUCER"), c.playerChain.map { it.clientName })
        assertTrue(c.playerChain.first().context.isEmpty()) // il client usa il contesto integrato
    }

    @Test fun badContextOrClientIdDropsOnlyThatClient() {
        fun valid(extra: String) = InnerTubeConfigValidator.parse("""{"players":[${clientJson("X_CLIENT", extra)}]}""", json)
            ?.players?.isNotEmpty() == true
        assertTrue(valid(""","context":{"osName":"Android","androidSdkVersion":32}"""))
        assertFalse(valid(""","context":{"clientName":"WEB"}""")) // campo riservato
        assertFalse(valid(""","context":{"visitorData":"abc"}"""))
        assertFalse(valid(""","context":{"hl":"en"}"""))
        assertFalse(valid(""","context":{"osName":"a\r\nX-Evil: 1"}"""))
        assertFalse(valid(""","context":{"flag":true}"""))
        assertFalse(valid(""","context":{"n":-1}"""))
        assertFalse(valid(""","context":{"n":1.5}"""))
        assertFalse(valid(""","context":{"n":99999999999}"""))
        assertFalse(valid(""","context":{"n":null}"""))
        assertFalse(valid(""","context":{"bad key":"x"}"""))
        assertFalse(valid(""","clientId":"12345""""))
        assertFalse(valid(""","clientId":"1a""""))
        val many = (1..17).joinToString(",") { "\"k$it\":\"v\"" }
        assertFalse(valid(""","context":{$many}"""))
        // Un contesto annidato non è un valore semplice: il file intero non si legge.
        assertNull(InnerTubeConfigValidator.parse("""{"players":[${clientJson("X_CLIENT", ""","context":{"o":{"a":1}}""")}]}""", json))
    }

    @Test fun chainIsCappedAndInvalidEntriesSkipped() {
        val entries = (1..9).joinToString(",") { clientJson("C_$it") } + "," + clientJson("lowercase")
        val c = InnerTubeConfigValidator.parse("""{"players":[$entries]}""", json)!!
        assertEquals(InnerTubeConfigValidator.MAX_PLAYERS, c.players.size)
        assertNotNull(c.players.firstOrNull { it.clientName == "C_1" })
    }

    @Test fun duplicateNamesKeepTheFirst() {
        val cfg = InnerTubeConfig(players = listOf(InnerTubeDefaults.PLAYER.copy(clientVersion = "9.9"), InnerTubeDefaults.PLAYER))
        assertEquals(listOf("9.9", "0.147.945"), cfg.playerChain.map { it.clientVersion })
    }
}
