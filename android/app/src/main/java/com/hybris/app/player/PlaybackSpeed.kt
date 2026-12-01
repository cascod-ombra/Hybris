package com.hybris.app.player

import java.text.NumberFormat
import kotlin.math.abs

/** Velocità di riproduzione (gratis), uguale su Windows (windows/src/speed.rs). */
object PlaybackSpeed {
    val STEPS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

    /** Il passo più vicino: valori salvati strani tornano a uno valido. */
    fun clamp(x: Float): Float = if (!x.isFinite()) 1f else STEPS.minBy { abs(it - x) }

    /** "1,5×" (separatore decimale della lingua del telefono). */
    fun label(x: Float): String = NumberFormat.getInstance().apply { maximumFractionDigits = 2 }.format(x.toDouble()) + "×"
}
