package com.hybris.app.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Colore di una copertina per il mini player e lo sfondo del player: l'immagine si legge a
 * 24×24 px (dalla cache di Coil, quasi sempre già scaricata), si prende la media dei pixel più
 * colorati e la si scurisce, così il testo bianco sopra resta leggibile e sugli OLED non abbaglia.
 */
object CoverColors {
    private val cache = LruCache<String, Int>(64)
    /** Accento per il tema Adattivo (neutro chiaro se la copertina è grigia). */
    private val accents = LruCache<String, Int>(64)

    fun cached(url: String): Color? = cache.get(url)?.let { Color(it) }

    /** null = non ancora calcolato. */
    fun cachedAccent(url: String): Color? = accents.get(url)?.let { Color(it) }

    suspend fun load(context: android.content.Context, url: String): Color? {
        cache.get(url)?.let { return Color(it) }
        if (!compute(context, url)) return null
        return cache.get(url)?.let { Color(it) }
    }

    suspend fun loadAccent(context: android.content.Context, url: String): Color? {
        cachedAccent(url)?.let { return it }
        if (!compute(context, url)) return null
        return cachedAccent(url)
    }

    /** Legge la copertina una volta e riempie entrambe le cache. */
    private suspend fun compute(context: android.content.Context, url: String): Boolean {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(24)
            .allowHardware(false)
            .build()
        val result = context.imageLoader.execute(request) as? SuccessResult ?: return false
        val (argb, accent) = withContext(Dispatchers.Default) {
            val avg = weightedAverage(result.drawable.toBitmap(24, 24, Bitmap.Config.ARGB_8888))
            toneOf(avg) to com.hybris.app.ui.theme.AdaptiveAccent.fromAverage(
                android.graphics.Color.red(avg), android.graphics.Color.green(avg), android.graphics.Color.blue(avg)
            )
        }
        cache.put(url, argb)
        accents.put(url, accent.toArgb())
        return true
    }

    /** Media dei pixel pesata sulla saturazione, poi luminosità e saturazione limitate. */
    internal fun tone(bitmap: Bitmap): Int = toneOf(weightedAverage(bitmap))

    private fun weightedAverage(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val hsv = FloatArray(3)
        var r = 0.0; var g = 0.0; var b = 0.0; var weight = 0.0
        for (p in px) {
            android.graphics.Color.colorToHSV(p, hsv)
            // I pixel quasi grigi o quasi neri pesano poco: altrimenti esce sempre un grigio fango.
            val wgt = 0.05 + hsv[1] * hsv[2]
            r += android.graphics.Color.red(p) * wgt
            g += android.graphics.Color.green(p) * wgt
            b += android.graphics.Color.blue(p) * wgt
            weight += wgt
        }
        return android.graphics.Color.rgb((r / weight).toInt(), (g / weight).toInt(), (b / weight).toInt())
    }

    private fun toneOf(avg: Int): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(avg, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.70f)
        hsv[2] = hsv[2].coerceIn(0.22f, 0.40f)
        return android.graphics.Color.HSVToColor(hsv)
    }
}

/**
 * Colore della copertina [url]. Mentre la nuova copertina si legge resta quello del brano
 * precedente: così sfondi e accenti passano da un colore all'altro senza fermarsi sul nero o sul
 * Verde a metà strada. null solo finché non c'è mai stato un colore.
 */
@Composable
fun rememberCoverColor(url: String?, settleMs: Long = 0): Color? {
    val context = LocalContext.current
    val state = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(url?.let(CoverColors::cached)) }
    androidx.compose.runtime.LaunchedEffect(url) {
        if (url == null) { state.value = null; return@LaunchedEffect }
        // Attesa prima di cambiare colore: la copertina spesso cambia di nuovo subito dopo
        // (miniatura del video, poi copertina del brano dopo lo scambio, o salto veloce di brano).
        // Se l'URL cambia nel frattempo questo effetto si annulla e si riparte dall'ultimo.
        if (settleMs > 0 && state.value != null) kotlinx.coroutines.delay(settleMs)
        val c = CoverColors.cached(url) ?: runCatching { CoverColors.load(context, url) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
        if (c != null) state.value = c
    }
    return state.value
}

/**
 * Accento del tema Adattivo per la copertina [url] (neutro chiaro se la copertina è grigia).
 * Come [rememberCoverColor], mentre si legge la nuova resta l'accento precedente.
 */
@Composable
fun rememberCoverAccent(url: String?, settleMs: Long = 0): Color? {
    val context = LocalContext.current
    val state = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(url?.let(CoverColors::cachedAccent)) }
    androidx.compose.runtime.LaunchedEffect(url) {
        if (url == null) { state.value = null; return@LaunchedEffect }
        // Attesa prima di cambiare colore: la copertina spesso cambia di nuovo subito dopo
        // (miniatura del video, poi copertina del brano dopo lo scambio, o salto veloce di brano).
        // Se l'URL cambia nel frattempo questo effetto si annulla e si riparte dall'ultimo.
        if (settleMs > 0 && state.value != null) kotlinx.coroutines.delay(settleMs)
        val c = CoverColors.cachedAccent(url) ?: runCatching { CoverColors.loadAccent(context, url) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
        if (c != null) state.value = c
    }
    return state.value
}
