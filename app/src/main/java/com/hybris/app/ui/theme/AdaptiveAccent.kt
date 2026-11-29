package com.hybris.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Accento del tema Adattivo a partire dal colore medio (pesato sulla saturazione) di una copertina.
 * Logica pura, senza android.graphics: è coperta dai test unitari.
 *
 * - Copertine quasi grigie (saturazione sotto [MIN_SATURATION]), nere o bianche → accento neutro
 *   chiaro con appena la tinta della copertina, come il mini player. Dalla 1.23 non più il Verde
 *   l'accento non deve mai essere verde se il mini player non lo è.
 * - Saturazione e luminosità si portano in un intervallo in cui l'accento resta un colore vivo e
 *   leggibile come testo sul fondo quasi nero (contrasto ≥ 4,5:1).
 * - [onAccent] sceglie nero o bianco per il testo sopra l'accento pieno, sempre il più leggibile.
 */
object AdaptiveAccent {
    /**
     * 0,10 (era 0,18 fino alla 1.21): una copertina che nel mini player si vede colorata, anche
     * tenue, dà un accento colorato; sotto questa soglia l'accento è neutro ([neutral]).
     */
    const val MIN_SATURATION = 0.10f

    /** Luminosità dell'accento neutro: grigio chiaro, leggibile sul fondo quasi nero. */
    private const val NEUTRAL_VALUE = 0.86f

    fun fromAverage(r: Int, g: Int, b: Int): Color {
        val hsv = rgbToHsv(r, g, b)
        if (hsv[1] < MIN_SATURATION || hsv[2] < 0.08f) return neutral(hsv)
        var s = hsv[1].coerceIn(0.45f, 0.80f)
        var v = hsv[2].coerceIn(0.80f, 0.95f)
        var c = hsvToColor(hsv[0], s, v)
        // I blu e i viola puri sono scuri anche a luminosità piena: prima si alza la luminosità,
        // poi si toglie saturazione (verso il pastello) finché il contrasto col fondo basta.
        while (contrast(c, BaseDark) < 4.5f) {
            if (v < 1f) v = min(1f, v + 0.05f)
            else if (s > 0.05f) s = max(0.05f, s - 0.05f)
            else break
            c = hsvToColor(hsv[0], s, v)
        }
        return c
    }

    /**
     * Copertina grigia, nera o bianca: grigio chiaro con la stessa leggera tinta che ha il mini
     * player (caldo, freddo...). Su una copertina quasi nera la tinta non conta e si toglie.
     */
    private fun neutral(hsv: FloatArray): Color =
        hsvToColor(hsv[0], if (hsv[2] < 0.08f) 0f else hsv[1].coerceAtMost(MIN_SATURATION), NEUTRAL_VALUE)

    fun onAccent(accent: Color): Color =
        if (contrast(accent, Color.Black) >= contrast(accent, Color.White)) Color.Black else Color.White

    fun luminance(c: Color): Float {
        fun ch(x: Float) = if (x <= 0.03928f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
        return 0.2126f * ch(c.red) + 0.7152f * ch(c.green) + 0.0722f * ch(c.blue)
    }

    fun contrast(a: Color, b: Color): Float {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    internal fun rgbToHsv(r: Int, g: Int, b: Int): FloatArray {
        val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
        val mx = max(rf, max(gf, bf)); val mn = min(rf, min(gf, bf)); val d = mx - mn
        val h = when {
            d == 0f -> 0f
            mx == rf -> 60f * (((gf - bf) / d).mod(6f))
            mx == gf -> 60f * ((bf - rf) / d + 2f)
            else -> 60f * ((rf - gf) / d + 4f)
        }
        return floatArrayOf(h, if (mx == 0f) 0f else d / mx, mx)
    }

    internal fun hsvToColor(h: Float, s: Float, v: Float): Color {
        val c = v * s
        val x = c * (1 - kotlin.math.abs((h / 60f).mod(2f) - 1))
        val m = v - c
        val (r, g, b) = when {
            h < 60 -> Triple(c, x, 0f)
            h < 120 -> Triple(x, c, 0f)
            h < 180 -> Triple(0f, c, x)
            h < 240 -> Triple(0f, x, c)
            h < 300 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color((r + m).coerceIn(0f, 1f), (g + m).coerceIn(0f, 1f), (b + m).coerceIn(0f, 1f))
    }
}
