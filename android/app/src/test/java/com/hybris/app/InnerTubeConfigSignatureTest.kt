package com.hybris.app

import com.hybris.app.data.innertube.ConfigHealth
import com.hybris.app.data.innertube.ConfigState
import com.hybris.app.data.innertube.InnerTubeClient
import com.hybris.app.data.innertube.InnerTubeConfigSignature
import com.hybris.app.data.innertube.InnerTubeConfigValidator
import com.hybris.app.data.innertube.InnerTubeDefaults
import com.hybris.app.data.innertube.InnerTubeRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class InnerTubeConfigSignatureTest {
    private val json = InnerTubeClient.defaultJson()
    private val b64 = Base64.getEncoder()

    private fun keys(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    private val pair = keys()
    private val publicB64 = b64.encodeToString(pair.public.encoded)
    private val key = InnerTubeConfigSignature.decodePublicKey(publicB64)!!

    private fun payload(issuedAt: Long, version: String = "1.05") =
        """{"issuedAt":$issuedAt,"player":{"clientName":"VISIONOS","clientVersion":"$version",
           "userAgent":"${InnerTubeDefaults.PLAYER.userAgent}","baseUrl":"https://youtubei.googleapis.com/youtubei/v1/"}}"""

    private fun sign(bytes: ByteArray, kp: KeyPair = pair): String =
        Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(bytes); b64.encodeToString(sign()) }

    private fun envelope(p: String, kp: KeyPair = pair, sig: String = sign(p.toByteArray(), kp)) =
        """{"payload":"${b64.encodeToString(p.toByteArray())}","signature":"$sig"}"""

    @Test fun validSignatureOpensAndParses() {
        val text = InnerTubeConfigSignature.open(envelope(payload(100)), json, key)
        assertNotNull(text)
        val signed = InnerTubeConfigValidator.parsePayload(text!!, json)!!
        assertEquals(100L, signed.issuedAt)
        assertEquals("1.05", signed.config.player.clientVersion)
        assertEquals(InnerTubeDefaults.MUSIC, signed.config.music)
    }

    @Test fun rejectsUnsignedTamperedOrForeignFiles() {
        // Vecchio formato non firmato
        assertNull(InnerTubeConfigSignature.open(payload(100), json, key))
        // Payload cambiato dopo la firma (versione diversa, stessa firma)
        val sig = sign(payload(100).toByteArray())
        assertNull(InnerTubeConfigSignature.open(envelope(payload(100, "9.99"), sig = sig), json, key))
        // Firmato con un'altra chiave
        assertNull(InnerTubeConfigSignature.open(envelope(payload(100), kp = keys()), json, key))
        // Firma vuota, base64 rotto, JSON rotto, file enorme
        assertNull(InnerTubeConfigSignature.open(envelope(payload(100), sig = ""), json, key))
        assertNull(InnerTubeConfigSignature.open("""{"payload":"%%%","signature":"%%%"}""", json, key))
        assertNull(InnerTubeConfigSignature.open("{", json, key))
        assertNull(InnerTubeConfigSignature.open("x".repeat(20_000), json, key))
    }

    @Test fun signedButInvalidContentIsRejected() {
        val evil = """{"issuedAt":200,"player":{"clientName":"VISIONOS","clientVersion":"1.05",
            "userAgent":"ua test 123","baseUrl":"https://evil.com/youtubei/v1/"}}"""
        val text = InnerTubeConfigSignature.open(envelope(evil), json, key)!!
        assertNull(InnerTubeConfigValidator.parsePayload(text, json))
        // Senza issuedAt non si accetta, anche se i campi sono buoni
        assertNull(InnerTubeConfigValidator.parsePayload(payload(100).replace("\"issuedAt\":100,", ""), json))
        assertNull(InnerTubeConfigValidator.parsePayload(payload(-5), json))
    }

    @Test fun publicKeyMustBeP256() {
        assertNull(InnerTubeConfigSignature.decodePublicKey(""))
        assertNull(InnerTubeConfigSignature.decodePublicKey("non base64 !!"))
        assertNull(InnerTubeConfigSignature.decodePublicKey(b64.encodeToString(keys("secp384r1").public.encoded)))
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertNull(InnerTubeConfigSignature.decodePublicKey(b64.encodeToString(rsa.public.encoded)))
    }

    // ------------------------------------------------------------ Prova e ritorno automatico

    @Test fun olderOrSameOrRejectedConfigsAreNotAccepted() {
        val s1 = ConfigHealth.accept(ConfigState(), 100, "A")!!
        assertNull(ConfigHealth.accept(s1, 100, "A"))
        assertNull(ConfigHealth.accept(s1, 99, "old"))
        val rejected = ConfigState(rejected = listOf(300))
        assertNull(ConfigHealth.accept(rejected, 250, "B"))
        assertNotNull(ConfigHealth.accept(rejected, 301, "C"))
    }

    @Test fun threeDifferentFailedTracksRollBackAndBlacklist() {
        var s = ConfigHealth.accept(ConfigState(), 100, "A")!!
        s = ConfigHealth.success(ConfigHealth.success(s, InnerTubeRole.PLAYER), InnerTubeRole.MUSIC)
        assertFalse(s.onTrial)
        s = ConfigHealth.accept(s, 200, "B")!!
        assertTrue(s.onTrial)
        var rolled: Boolean
        ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v1").let { s = it.first; rolled = it.second }
        assertFalse(rolled)
        // Lo stesso brano che riprova non conta due volte
        ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v1").let { s = it.first; rolled = it.second }
        assertEquals(1, s.playerFailures.size)
        ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v2").let { s = it.first; rolled = it.second }
        assertFalse(rolled)
        ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v3").let { s = it.first; rolled = it.second }
        assertTrue(rolled)
        assertEquals("A", s.active)
        assertEquals(100L, s.activeIssuedAt)
        assertFalse(s.onTrial)
        assertEquals(listOf(200L), s.rejected)
        // B non torna, nemmeno se lo si riscarica
        assertNull(ConfigHealth.accept(s, 200, "B"))
    }

    @Test fun successDuringTrialResetsCountAndConfirmedConfigIsNeverRolledBack() {
        var s = ConfigHealth.accept(ConfigState(), 100, "A")!!
        s = ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v1").first
        s = ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v2").first
        s = ConfigHealth.success(s, InnerTubeRole.PLAYER)
        assertTrue(s.playerFailures.isEmpty())
        repeat(5) { s = ConfigHealth.failure(s, InnerTubeRole.PLAYER, "x$it").first }
        assertEquals("A", s.active) // player confermato: brani non disponibili non contano più
        // music ancora in prova: tre rifiuti riportano ai parametri integrati
        var rolled = false
        repeat(3) { ConfigHealth.failure(s, InnerTubeRole.MUSIC, "search").let { r -> s = r.first; rolled = r.second } }
        assertTrue(rolled)
        assertNull(s.active)
        assertEquals(0L, s.activeIssuedAt)
    }

    @Test fun newConfigOverUnconfirmedOneKeepsLastConfirmedAsFallback() {
        var s = ConfigHealth.accept(ConfigState(), 100, "A")!!
        s = ConfigHealth.success(ConfigHealth.success(s, InnerTubeRole.PLAYER), InnerTubeRole.MUSIC)
        s = ConfigHealth.accept(s, 200, "B")!! // in prova
        s = ConfigHealth.accept(s, 300, "C")!! // arriva prima che B sia confermata
        assertEquals("A", s.fallback)
        repeat(3) { s = ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v$it").first }
        assertEquals("A", s.active)
    }

    @Test fun builtInDefaultsAreNeverOnTrial() {
        val s = ConfigState()
        assertFalse(s.onTrial)
        val (next, rolled) = ConfigHealth.failure(s, InnerTubeRole.PLAYER, "v1")
        assertFalse(rolled)
        assertTrue(next === s)
    }

    @Test fun stateSurvivesJsonRoundTrip() {
        val s = ConfigState(active = "A", activeIssuedAt = 1, playerConfirmed = false, playerFailures = listOf("v"), rejected = listOf(5))
        val back = json.decodeFromString(ConfigState.serializer(), json.encodeToString(ConfigState.serializer(), s))
        assertEquals(s, back)
        assertTrue(back.onTrial)
    }
}
