package com.hybris.app.data.extractor

import com.hybris.app.data.innertube.InnerTubeConfigRepository
import okhttp3.Interceptor
import okhttp3.Response

/**
 * I flussi audio "videoplayback" di YouTube possono essere rifiutati (HTTP 403) se lo
 * User-Agent non corrisponde al client InnerTube che li ha generati. Il client è scritto
 * nell'URL (parametro `c`): si usa lo User-Agent di quel client della catena, sia per lo
 * streaming Media3 sia per i download. Per i client sconosciuti (URL di NewPipe) si
 * lascia la richiesta com'è.
 */
class YouTubeStreamHeadersInterceptor(
    private val config: () -> InnerTubeConfigRepository
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.encodedPath.startsWith("/videoplayback")) {
            return chain.proceed(request)
        }
        val client = YouTubeAudioExtractor.clientOfUrl(request.url.toString())
        val ua = config().current.playerChain.firstOrNull { it.clientName == client }?.userAgent
            ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", ua).build())
    }
}
