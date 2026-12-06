package com.hybris.app

import com.hybris.app.data.update.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val sha = "759c98769f180e5a93006a4e4a3f8494df3978b9b83fa2f1e4ec79bc8b6cd472"

    private fun release(tag: String, body: String = "", draft: Boolean = false, assets: String = apk("Hybris-x.apk")) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"html_url":"https://github.com/cascod-ombra/Hybris/releases/tag/$tag",
           "body":${kotlinx.serialization.json.JsonPrimitive(body)},"assets":[$assets]}"""

    private fun apk(name: String, size: Long = 4641124, digest: String? = "sha256:$sha", url: String = "https://github.com/x/$name") =
        """{"name":"$name","size":$size,${if (digest != null) "\"digest\":\"$digest\"," else ""}"browser_download_url":"$url"}"""

    @Test
    fun versionKeyReadsNamesAndTags() {
        assertEquals(Triple(1, 25, 0), AppUpdate.versionKey("1.25(beta)"))
        assertEquals(Triple(1, 26, 0), AppUpdate.versionKey("android-1.26-beta"))
        assertEquals(Triple(1, 100, 0), AppUpdate.versionKey("1.100"))
        assertEquals(Triple(1, 32, 1), AppUpdate.versionKey("1.32.1(beta)"))
        assertEquals(Triple(1, 32, 1), AppUpdate.versionKey("android-1.32.1-beta"))
        assertNull(AppUpdate.versionKey("1.32.1.4"))
        assertNull(AppUpdate.versionKey("windows-0.05-alpha"))
        assertNull(AppUpdate.versionKey("beta"))
    }

    @Test
    fun picksNewestAndroidReleaseOnly() {
        val json = "[" + listOf(
            release("windows-9.99-alpha", assets = apk("Hybris.exe")),
            release("android-1.25-beta"),
            release("android-1.27-beta", draft = true),
            release("android-1.26-beta", body = "## Novità\n**Testi** più precisi\n<!-- hybris-update: importante -->\n"),
            release("android-1.24-beta")
        ).joinToString(",") + "]"
        val u = AppUpdate.pick(json, Triple(1, 25, 0))!!
        assertEquals("1.26(beta)", u.version)
        assertTrue(u.important)
        assertEquals("Novità\nTesti più precisi", u.notes)
        assertEquals(sha, u.apk!!.sha256)
        assertNull("già aggiornati", AppUpdate.pick(json, Triple(1, 26, 0)))
        assertNull("versione più nuova di GitHub", AppUpdate.pick(json, Triple(2, 0, 0)))
    }

    @Test
    fun patchReleaseIsNewerThanItsMinor() {
        val json = "[" + release("android-1.32-beta") + "," + release("android-1.32.1-beta") + "]"
        assertEquals("1.32.1(beta)", AppUpdate.pick(json, AppUpdate.versionKey("1.32(beta)")!!)!!.version)
        assertNull(AppUpdate.pick(json, AppUpdate.versionKey("1.32.1(beta)")!!))
        assertEquals("1.32.1(beta)", AppUpdate.pick(json, AppUpdate.versionKey("1.31(beta)")!!)!!.version)
    }

    @Test
    fun minorIsANumberNotText() {
        val json = "[" + release("android-1.9-beta") + "," + release("android-1.10-beta") + "]"
        assertEquals("1.10(beta)", AppUpdate.pick(json, Triple(1, 8, 0))!!.version)
    }

    @Test
    fun badAssetsAreNotInstallable() {
        for (bad in listOf(
            apk("Hybris.apk", digest = null),
            apk("Hybris.apk", digest = "md5:abc"),
            apk("Hybris.apk", digest = "sha256:zz"),
            apk("Hybris.apk", size = 0),
            apk("Hybris.apk", size = AppUpdate.MAX_APK + 1),
            apk("Hybris.apk", url = "http://example.com/Hybris.apk"),
            apk("Hybris.zip")
        )) {
            val u = AppUpdate.pick("[" + release("android-1.26-beta", assets = bad) + "]", Triple(1, 25, 0))!!
            assertNull(bad, u.apk)
        }
        val ok = AppUpdate.pick("[" + release("android-1.26-beta") + "]", Triple(1, 25, 0))!!
        assertFalse(ok.important)
        assertEquals(4641124L, ok.apk!!.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun notAListIsAnError() {
        AppUpdate.pick("""{"message":"API rate limit exceeded"}""", Triple(1, 25, 0))
    }

    /** Risposta vera di GitHub del 2026-12-01: dalla 1.26 si deve vedere la 1.27 con il suo APK. */
    @Test
    fun realGitHubResponseOffers127To126() {
        val body = javaClass.classLoader!!.getResourceAsStream("update/releases-2026-12-01.json")!!.readBytes().decodeToString()
        val info = AppUpdate.pick(body, AppUpdate.versionKey("1.26(beta)")!!)!!
        assertEquals("1.27(beta)", info.version)
        assertTrue(info.apk!!.url.endsWith(".apk"))
        assertFalse(info.important)
        assertNull(AppUpdate.pick(body, AppUpdate.versionKey("1.27(beta)")!!))
    }
}
