package com.hybris.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Tutti i colori che cambiano con il tema. */
data class HybrisPalette(
    /** true = fondo chiaro e testi scuri. */
    val light: Boolean,
    val background: Color,
    val darkSurface: Color,
    val cardSurface: Color,
    val elevatedSurface: Color,
    val accent: Color,
    /** Testo e icone sopra un fondo [accent] pieno. */
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val outline: Color,
    /** Errori e azioni che cancellano. */
    val danger: Color,
    /** Testo sopra un fondo [danger] pieno. */
    val onDanger: Color,
    /** Adattivo sfumato: colore in cima alle pagine, che sfuma nel fondo. null negli altri temi. */
    val halo: Color? = null
) {
    val accentLight: Color get() = lerp(accent, if (light) Color.Black else Color.White, if (light) 0.12f else 0.25f)
    val accentDeep: Color get() = lerp(accent, Color.Black, if (light) 0.3f else 0.45f)
}

/** Palette scura: stessa costruzione e stessi valori di Sumika. */
internal fun darkPalette(bg: Color, card: Color, high: Color, text: Color, muted: Color, accent: Color, halo: Color? = null) = HybrisPalette(
    light = false,
    background = bg,
    darkSurface = lerp(bg, card, 0.5f),
    cardSurface = card,
    elevatedSurface = high,
    accent = accent,
    onAccent = bg,
    textPrimary = text,
    textSecondary = muted,
    outline = lerp(high, text, 0.12f),
    danger = Color(0xFFFF8F94),
    onDanger = Color(0xFF3A0509),
    halo = halo
)

internal fun lightPalette(bg: Color, card: Color, high: Color, text: Color, muted: Color, accent: Color) = HybrisPalette(
    light = true,
    background = bg,
    darkSurface = lerp(bg, card, 0.5f),
    cardSurface = card,
    elevatedSurface = high,
    accent = accent,
    onAccent = Color.White,
    textPrimary = text,
    textSecondary = muted,
    outline = lerp(high, text, 0.12f),
    danger = Color(0xFFA81B14),
    onDanger = Color.White
)

// Vetro: quanto coprono i veli sopra la pagina sfocata. Valori minimi perché le scritte restino
// leggibili anche con una copertina bianca o nera dietro (lo controlla ThemeTest).
/** Barra delle schede. */
val HybrisPalette.barVeil: Float get() = if (light) 0.78f else 0.82f
/** Pillola d'accento sotto la scheda aperta. */
val HybrisPalette.barPill: Float get() = if (light) 0.13f else 0.22f
/** Icona della scheda aperta; la scritta è sempre [HybrisPalette.textPrimary]. */
val HybrisPalette.barIcon: Color get() = if (light) accent else textPrimary
/** Fogli e finestre di dialogo, sopra la pagina scurita di [panelDim]. */
val HybrisPalette.panelVeil: Float get() = if (light) 0.90f else 0.82f
val HybrisPalette.panelDim: Float get() = if (light) 0.22f else 0.35f

/** Contrasto WCAG tra due colori pieni: da 1 (uguali) a 21 (nero su bianco). */
fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/** [color] spostato verso il nero o il bianco, lontano da [on], quanto basta per leggersi lì sopra. */
fun readableOn(color: Color, on: Color, min: Float = 4.5f): Color {
    val end = if (on.luminance() > 0.18f) Color.Black else Color.White
    for (step in 0..20) {
        val c = lerp(color, end, step / 20f)
        if (contrast(c, on) >= min) return c
    }
    return end
}

/** Nero o bianco, il più leggibile sopra [color]. */
fun onColorFor(color: Color): Color =
    if (contrast(Color.Black, color) >= contrast(Color.White, color)) Color.Black else Color.White

/**
 * Colori dei due temi Adattivi e del player, ricavati dal colore medio di una copertina.
 * Logica pura, senza android.graphics: è coperta dai test unitari su tutto il cerchio dei colori.
 */
object CoverPalettes {
    /** Tinta della copertina e quanto colore usarne: 0 su una copertina grigia, nera o bianca. */
    private class Tint(val hue: Double, val strength: Double)

    private fun tintOf(cover: Color): Tint {
        val (_, a, b) = toOklab(cover)
        val chroma = hypot(a, b)
        val hue = (Math.toDegrees(atan2(b, a)) + 360) % 360
        // Graduale: una copertina scura o quasi grigia, che nel mini player si vede tinta, tinge un
        // poco anche il tema. Una soglia netta la farebbe grigia. Sul quasi nero la tinta è solo rumore.
        val (_, saturation, value) = rgbToHsv(cover)
        val strength = if (value < 0.08f) 0.0 else min(1.0, 0.35 * min(1f, saturation / 0.10f) + chroma / 0.13)
        return Tint(hue, strength)
    }

    /** Adattivo pieno: tutta l'app prende la tinta della copertina, come Indaco e Prugna. */
    fun full(cover: Color): HybrisPalette {
        val t = tintOf(cover)
        val high = oklch(0.325, 0.055 * t.strength, t.hue)
        return darkPalette(
            bg = oklch(0.19, 0.036 * t.strength, t.hue),
            card = oklch(0.245, 0.045 * t.strength, t.hue),
            high = high,
            text = oklch(0.962, 0.012 * t.strength, t.hue),
            muted = readableOn(oklch(0.75, 0.038 * t.strength, t.hue), high),
            accent = readableOn(oklch(0.80, 0.125 * t.strength, t.hue), high)
        )
    }

    /** Adattivo sfumato: il fondo di Scuro, un velo della copertina in cima alle pagine e l'accento. */
    fun halo(cover: Color): HybrisPalette {
        val t = tintOf(cover)
        val base = HybrisThemeChoice.SCURO.fixed!!
        val accent = readableOn(oklch(0.80, 0.125 * t.strength, t.hue), base.elevatedSurface)
        var l = 0.28
        var top = oklch(l, 0.042 * t.strength, t.hue)
        while (l > 0.20 && (contrast(base.textSecondary, top) < 4.6f || contrast(accent, top) < 4.6f)) {
            l -= 0.01
            top = oklch(l, 0.042 * t.strength, t.hue)
        }
        return darkPalette(
            bg = base.background,
            card = oklch(0.27, 0.012 * t.strength, t.hue),
            high = oklch(0.35, 0.018 * t.strength, t.hue),
            text = base.textPrimary,
            muted = base.textSecondary,
            accent = accent,
            halo = top
        )
    }

    /**
     * Fondo del player e del mini player: la tinta della copertina a luminosità limitata, scurita
     * ancora finché il testo secondario ([PLAYER_SECONDARY]) ci si legge sopra.
     */
    fun playerTone(cover: Color): Color {
        val hsv = rgbToHsv(cover)
        val s = hsv[1].coerceAtMost(0.70f)
        var v = hsv[2].coerceIn(0.22f, 0.40f)
        var tone = Color.hsv(hsv[0], s, v)
        while (v > 0.10f && contrast(PLAYER_SECONDARY.compositeOver(tone), tone) < 4.9f) {
            v -= 0.01f
            tone = Color.hsv(hsv[0], s, v)
        }
        return tone
    }

    /** Velo della copertina sulla card "Risultato principale": [tone] è il colore letto dalla copertina. */
    fun cardTint(p: HybrisPalette, tone: Color): Color = lerp(p.cardSurface, tone, if (p.light) 0.16f else 0.38f)

    /** Testo secondario su quella card, come opacità del testo principale. */
    const val CARD_SECONDARY = 0.85f

    /** Quanto il colore della copertina copre la pagina sfocata dietro il mini player. */
    const val MINI_VEIL = 0.82f

    /** Vetro del mini player: il fondo del player ([playerTone]) un po' scurito, così le scritte reggono anche su una pagina bianca. */
    fun miniTone(tone: Color): Color = lerp(tone, Color.Black, 0.22f)

    /** Testo secondario del mini player: più pieno di [PLAYER_SECONDARY], perché dietro il vetro passa di tutto. */
    val MINI_SECONDARY = Color.White.copy(alpha = 0.90f)

    /** Testo secondario sopra il colore della copertina (player). */
    val PLAYER_SECONDARY = Color.White.copy(alpha = 0.74f)

    private fun rgbToHsv(c: Color): FloatArray {
        val mx = maxOf(c.red, c.green, c.blue)
        val mn = minOf(c.red, c.green, c.blue)
        val d = mx - mn
        val h = when {
            d == 0f -> 0f
            mx == c.red -> 60f * ((c.green - c.blue) / d).mod(6f)
            mx == c.green -> 60f * ((c.blue - c.red) / d + 2f)
            else -> 60f * ((c.red - c.green) / d + 4f)
        }
        return floatArrayOf(h, if (mx == 0f) 0f else d / mx, mx)
    }

    // --- Oklab: a parità di luminosità i colori sembrano chiari uguale, in HSV no. ---

    private fun linear(v: Double) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    private fun gamma(v: Double) = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055

    private fun toOklab(c: Color): Triple<Double, Double, Double> {
        val r = linear(c.red.toDouble()); val g = linear(c.green.toDouble()); val b = linear(c.blue.toDouble())
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return Triple(
            0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
        )
    }

    /** Luminosità, colore e tinta; il colore si riduce finché esiste davvero sullo schermo. */
    private fun oklch(l: Double, chroma: Double, hue: Double): Color {
        val h = hue * PI / 180
        var c = chroma
        while (true) {
            val k = c.coerceAtLeast(0.0)
            val rgb = fromOklab(l, k * cos(h), k * sin(h))
            if (c <= 0 || rgb.all { it in -0.002..1.002 }) {
                return Color(rgb[0].toFloat().coerceIn(0f, 1f), rgb[1].toFloat().coerceIn(0f, 1f), rgb[2].toFloat().coerceIn(0f, 1f))
            }
            c -= 0.004
        }
    }

    private fun fromOklab(lab: Double, a: Double, b: Double): DoubleArray {
        val l = (lab + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lab - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lab - 0.0894841775 * a - 1.291485548 * b).pow(3)
        return doubleArrayOf(
            gamma(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
            gamma(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
            gamma(-0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s)
        )
    }
}
