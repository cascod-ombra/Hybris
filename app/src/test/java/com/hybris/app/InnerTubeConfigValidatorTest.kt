package com.hybris.app

import com.hybris.app.data.innertube.InnerTubeConfigValidator
import com.hybris.app.data.innertube.InnerTubeDefaults
import com.hybris.app.data.innertube.InnerTubeClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InnerTubeConfigValidatorTest {
    private val json = InnerTubeClient.defaultJson()
    private val ok = InnerTubeDefaults.PLAYER

    private fun bad(baseUrl: String) = !InnerTubeConfigValidator.isValid(ok.copy(baseUrl = baseUrl))

    @Test fun defaultsAreValid() {
        assertTrue(
            InnerTubeConfigValidator.errors(InnerTubeDefaults.PLAYER).toString(),
            InnerTubeConfigValidator.isValid(InnerTubeDefaults.PLAYER)
        )
        assertTrue(InnerTubeConfigValidator.isValid(InnerTubeDefaults.MUSIC))
    }

    @Test fun rejectsForeignOrTrickyHosts() {
        assertTrue(bad("https://evil.com/youtubei/v1/"))
        assertTrue(bad("https://youtube.com.evil.com/youtubei/v1/"))
        assertTrue(bad("https://evilyoutube.com/youtubei/v1/"))
        assertTrue(bad("http://youtubei.googleapis.com/youtubei/v1/"))
        assertTrue(bad("https://user@youtubei.googleapis.com/youtubei/v1/"))
        assertTrue(bad("https://youtubei.googleapis.com:8443/youtubei/v1/"))
        assertTrue(bad("https://youtubei.googleapis.com/youtubei/v1/?key=x"))
        assertTrue(bad("https://youtubei.googleapis.com/youtubei/v1/#x"))
        assertTrue(bad("https://youtubei.googleapis.com/youtubei/v1/../../x"))
        assertTrue(bad("https://youtubei.googleapis.com/other/"))
        assertTrue(bad("https://уoutube.com/youtubei/v1/")) // "у" cirillica
        assertTrue(bad("https://evil.com\\@youtube.com/youtubei/v1/"))
        assertTrue(bad("javascript:alert(1)"))
        assertTrue(bad(""))
    }

    @Test fun acceptsOfficialHostsCaseInsensitiveAndNormalizesSlash() {
        assertTrue(!bad("https://MUSIC.youtube.com/youtubei/v1"))
        assertTrue(!bad("https://youtubei.googleapis.com:443/youtubei/v1/"))
        val n = InnerTubeConfigValidator.normalized(ok.copy(baseUrl = "https://www.youtube.com/youtubei/v1"))
        assertEquals("https://www.youtube.com/youtubei/v1/", n.baseUrl)
    }

    @Test fun rejectsBadStrings() {
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(clientName = "visionos")))
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(clientName = "VISION\"OS")))
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(clientVersion = "1.0; rm -rf")))
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(apiKey = "short")))
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(apiKey = "AIza<script>aaaaaaaaaaaaaaaaaaaa")))
        assertTrue(!InnerTubeConfigValidator.isValid(ok.copy(userAgent = "Mozilla/5.0\r\nX-Evil: 1")))
        assertTrue(InnerTubeConfigValidator.isValid(ok.copy(apiKey = "AIzaSyA_abcdefghijklmnopqrstuvwxyz0123")))
    }

    @Test fun parseKeepsOnlyValidClientsAndFallsBack() {
        val text = """{"player":{"clientName":"VISIONOS","clientVersion":"1.05","userAgent":"${ok.userAgent}",
            "baseUrl":"https://youtubei.googleapis.com/youtubei/v1"},
            "music":{"clientName":"WEB_REMIX","clientVersion":"1.2","userAgent":"Mozilla/5.0 test",
            "baseUrl":"https://evil.com/youtubei/v1/"}, "extra": 1}"""
        val cfg = InnerTubeConfigValidator.parse(text, json)
        assertNotNull(cfg)
        assertEquals("1.05", cfg!!.player.clientVersion)
        assertEquals("https://youtubei.googleapis.com/youtubei/v1/", cfg.player.baseUrl)
        assertEquals(InnerTubeDefaults.MUSIC, cfg.music) // il client non valido resta quello integrato
    }

    @Test fun parseRejectsGarbageAndOversize() {
        assertNull(InnerTubeConfigValidator.parse("not json", json))
        assertNull(InnerTubeConfigValidator.parse("{}", json))
        assertNull(InnerTubeConfigValidator.parse("""{"player":{"clientName":"X"}}""", json))
        assertNull(InnerTubeConfigValidator.parse("{" + " ".repeat(9000) + "}", json))
    }
}
