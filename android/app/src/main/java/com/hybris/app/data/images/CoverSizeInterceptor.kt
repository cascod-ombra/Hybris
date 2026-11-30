package com.hybris.app.data.images

import coil.intercept.Interceptor
import coil.request.ImageResult
import coil.size.Dimension

/**
 * Copertine alla risoluzione dello schermo (1.23): le copertine di YouTube Music si possono
 * chiedere alla dimensione voluta, e qui l'URL si adatta ai pixel che il componente occupa
 * davvero. Il player a tutto schermo arriva a 1080×1080; le righe delle liste restano piccole.
 * Si ingrandisce soltanto: un URL già abbastanza grande non cambia, così il colore della
 * copertina (letto a 24 px) riusa il file già in cache.
 *
 * [allowLarge] è falso su rete cellulare con "Copertine grandi solo su Wi-Fi" attivo: allora
 * l'URL resta quello di partenza, come prima. La copertina del player fa eccezione ([FULL_COVER]):
 * lì serve sempre a piena risoluzione, anche fuori dal Wi-Fi.
 */
class CoverSizeInterceptor(private val allowLarge: () -> Boolean) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = chain.request.data as? String ?: return chain.proceed(chain.request)
        val need = maxOf(chain.size.width.px(), chain.size.height.px())
        val full = chain.request.parameters.value<Boolean>(FULL_COVER) == true
        val sized = CoverSize.urlFor(url, need, full || allowLarge())
        if (sized == url) return chain.proceed(chain.request)
        val big = chain.proceed(chain.request.newBuilder().data(sized).build())
        // maxresdefault non esiste per tutti i video (404): allora resta la miniatura di partenza.
        return if (big is coil.request.ErrorResult) chain.proceed(chain.request) else big
    }

    private fun Dimension.px(): Int = (this as? Dimension.Pixels)?.px ?: 0

    companion object {
        /** Parametro della richiesta Coil: copertina del player, sempre grande. */
        const val FULL_COVER = "hybris.fullCover"
    }
}

object CoverSize {
    /** Gradini serviti da YouTube Music; 1080 è il massimo chiesto. */
    private val STEPS = intArrayOf(226, 544, 1080)
    private val sizeRegex = Regex("=w(\\d+)-h(\\d+)[^/]*$")

    /**
     * Miniature dei video: mq 320x180, hq 480x360, sd 640x480 (4:3 con bande), maxres 1280x720.
     * Anche le varianti webp e quelle con parametri firmati (`?sqp=…`) che arrivano da InnerTube:
     * prima restavano a 480x360 e nel player si vedevano sgranate.
     */
    private val ytimgRegex = Regex("""^https://i\.ytimg\.com/vi(?:_webp)?/([^/]+)/(?:mq|hq|sd)default\.(?:jpg|webp)(?:\?.*)?$""")

    fun urlFor(url: String, needPx: Int, allowLarge: Boolean): String {
        if (!allowLarge || needPx <= 0) return url
        // Fotogramma del video (brani senza copertina di YouTube Music): sopra i ~300 px del
        // ritaglio quadrato di hqdefault si chiede maxresdefault, che ne dà 720.
        ytimgRegex.find(url)?.let { m ->
            return if (needPx > 300) "https://i.ytimg.com/vi/${m.groupValues[1]}/maxresdefault.jpg" else url
        }
        if (!url.contains("googleusercontent.com") && !url.contains("ggpht.com")) return url
        val m = sizeRegex.find(url) ?: return url
        val have = maxOf(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        if (needPx <= have) return url
        val target = STEPS.firstOrNull { it >= needPx } ?: STEPS.last()
        if (target <= have) return url
        return url.replace(sizeRegex, "=w$target-h$target-l90-rj")
    }
}
