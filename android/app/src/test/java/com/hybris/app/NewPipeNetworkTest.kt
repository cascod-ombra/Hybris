package com.hybris.app

import com.hybris.app.data.extractor.NewPipeAudioFallback
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.model.AudioQuality
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Prova vera in rete di NewPipe (estrazione + primi 64 KB di audio). Gira solo se esiste
 * il file app/build/net-test, così i test normali restano senza rete.
 */
class NewPipeNetworkTest {
    @Test fun extractsAndDownloadsAudio() {
        assumeTrue(File("build/net-test").exists())
        val http = OkHttpClient()
        val s = NewPipeAudioFallback(http).extract("dQw4w9WgXcQ", AudioQuality.HIGH)
        println("NewPipe: ${s.bitrateKbps} kbps ${s.extension} client=${YouTubeAudioExtractor.clientOfUrl(s.url)}")
        http.newCall(Request.Builder().url(s.url).header("Range", "bytes=0-65535").build()).execute().use { r ->
            val n = r.body?.bytes()?.size ?: 0
            println("NewPipe audio: HTTP ${r.code}, $n byte")
            assertTrue("HTTP ${r.code}", r.code == 200 || r.code == 206)
            assertTrue(n > 1024)
        }
        // Come il player: intervallo aperto. Senza token alcuni client danno solo il primo MB.
        http.newCall(Request.Builder().url(s.url).header("Range", "bytes=0-").build()).execute().use { r ->
            println("NewPipe intero: HTTP ${r.code}")
            assertTrue("HTTP ${r.code}", r.isSuccessful)
        }
    }
}
