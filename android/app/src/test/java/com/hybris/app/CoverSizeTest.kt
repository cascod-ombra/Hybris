package com.hybris.app

import com.hybris.app.data.images.CoverSize
import org.junit.Assert.assertEquals
import org.junit.Test

class CoverSizeTest {
    private val small = "https://lh3.googleusercontent.com/abc=w226-h226-l90-rj"
    private val medium = "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"

    @Test
    fun fullPlayerCoverGoesTo1080() {
        assertEquals("https://lh3.googleusercontent.com/abc=w1080-h1080-l90-rj", CoverSize.urlFor(medium, 940, true))
        // Oltre 1080 non si va: 1080 è il massimo chiesto.
        assertEquals("https://lh3.googleusercontent.com/abc=w1080-h1080-l90-rj", CoverSize.urlFor(small, 1400, true))
    }

    @Test
    fun midSizeTilesGetTheNextStep() {
        assertEquals(medium, CoverSize.urlFor(small, 390, true))
    }

    @Test
    fun neverShrinksAnUrl() {
        // Il colore della copertina si legge a 24 px: deve riusare lo stesso file in cache.
        assertEquals(small, CoverSize.urlFor(small, 24, true))
        assertEquals(medium, CoverSize.urlFor(medium, 146, true))
        assertEquals(small, CoverSize.urlFor(small, 0, true))
    }

    @Test
    fun keepsUrlOnMobileDataWithWifiOnlySetting() {
        assertEquals(medium, CoverSize.urlFor(medium, 940, false))
    }

    @Test
    fun videoFramesGoToMaxresOnlyWhenLarge() {
        val video = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg", CoverSize.urlFor(video, 940, true))
        assertEquals(video, CoverSize.urlFor(video, 150, true))
        assertEquals(video, CoverSize.urlFor(video, 940, false))
        val mq = "https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg"
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg", CoverSize.urlFor(mq, 1080, true))
    }

    @Test
    fun signedAndWebpVideoFramesAlsoGoToMaxres() {
        // Così arrivano da InnerTube: con parametri firmati, a volte in webp. Prima restavano a 480x360.
        val max = "https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg"
        assertEquals(max, CoverSize.urlFor("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg?sqp=-oay&rs=AOn4", 940, true))
        assertEquals(max, CoverSize.urlFor("https://i.ytimg.com/vi_webp/abcdefghijk/sddefault.webp", 940, true))
        val signedSmall = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg?sqp=-oay"
        assertEquals(signedSmall, CoverSize.urlFor(signedSmall, 120, true))
    }

    @Test
    fun leavesOtherUrlsAlone() {
        val other = "https://i.ytimg.com/vi/abcdefghijk/hq720.jpg?sqp=x"
        assertEquals(other, CoverSize.urlFor(other, 940, true))
        val avatar = "https://yt3.ggpht.com/xyz=s88-c-k-c0x00ffffff-no-rj"
        assertEquals(avatar, CoverSize.urlFor(avatar, 400, true))
    }
}
