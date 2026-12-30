package com.hybris.app.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cambia la frequenza di campionamento (sinc con finestra di Kaiser, a fasi precalcolate). Serve al
 * crossfade: due brani a frequenze diverse (Opus 48 kHz, AAC 44,1 kHz) devono uscire dallo stesso
 * AudioTrack, che altrimenti Android riapre lasciando un buco. Puro, provato nei test JVM.
 */
class Resampler(inRate: Int, outRate: Int, private val ch: Int) {
    private val up: Int
    private val down: Int
    private val table: Array<FloatArray>
    private var hist = FloatArray(0)
    private var frames = 0
    private var phase = 0
    var out = FloatArray(0)
        private set

    init {
        var a = inRate
        var b = outRate
        while (b != 0) { val r = a % b; a = b; b = r }
        up = outRate / a
        down = inRate / a
        val cut = min(1.0, up.toDouble() / down) * 0.97
        table = Array(up) { p ->
            val h = DoubleArray(TAPS) { i ->
                val d = i - (HALF - 1) - p.toDouble() / up
                val x = PI * cut * d
                val w = d / HALF
                (if (abs(x) < 1e-9) 1.0 else sin(x) / x) * if (abs(w) >= 1) 0.0 else bessel(BETA * sqrt(1 - w * w))
            }
            val sum = h.sum()
            FloatArray(TAPS) { (h[it] / sum).toFloat() }
        }
        reset()
    }

    fun reset() {
        hist = FloatArray(4096 * ch)
        frames = HALF - 1
        phase = 0
    }

    /** Converte i primi [n] campioni di [buf]; il risultato è in [out], ritorna quanti campioni. */
    fun process(buf: FloatArray, n: Int): Int {
        if (frames * ch + n > hist.size) hist = hist.copyOf((frames * ch + n) * 3 / 2)
        System.arraycopy(buf, 0, hist, frames * ch, n)
        frames += n / ch
        val need = ((frames.toLong() * up / down) + 2).toInt() * ch
        if (out.size < need) out = FloatArray(need)
        var at = 0
        var o = 0
        while (at + TAPS <= frames) {
            val h = table[phase]
            for (c in 0 until ch) {
                var s = 0f
                var i = at * ch + c
                for (k in 0 until TAPS) { s += hist[i] * h[k]; i += ch }
                out[o++] = s
            }
            phase += down
            at += phase / up
            phase %= up
        }
        val left = frames - at
        System.arraycopy(hist, at * ch, hist, 0, left * ch)
        frames = left
        return o
    }

    /** Fine del brano: gli ultimi campioni che il filtro teneva ancora. */
    fun finish(): Int = process(FloatArray(HALF * ch), HALF * ch)

    private fun bessel(x: Double): Double {
        var s = 1.0
        var t = 1.0
        var k = 1
        while (t > 1e-12 * s) { t *= (x / 2 / k) * (x / 2 / k); s += t; k++ }
        return s
    }

    companion object {
        private const val TAPS = 48
        private const val HALF = TAPS / 2
        private const val BETA = 8.0
    }
}
