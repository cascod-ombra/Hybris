package com.hybris.app.player

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Il crossfade dentro un solo flusso audio, senza un secondo player.
 *
 * 1. Verso la fine del brano la catena chiede al decoder il triplo di quello che suona: l'audio in
 *    più si accumula in una coda ([fifo]), che così arriva a contenere tutto il finale.
 * 2. Quando il decoder ha finito il brano, dalla coda si suona fino a lasciarci la sola dissolvenza.
 * 3. Il brano nuovo entra nello stesso AudioTrack e il finale messo da parte gli si somma sopra.
 *
 * Il campione dopo l'ultimo suonato è sempre quello giusto: non c'è niente da allineare e nessun
 * passaggio fra due uscite audio che si possa sentire. Puro, provato nei test JVM.
 */
class TailCrossfade(rate: Int, channels: Int) {
    private val rate = rate.coerceAtLeast(8000)
    private val ch = channels.coerceAtLeast(1)
    private var fifo = FloatArray(0)
    private var head = 0
    /** Frame nella coda. */
    var size = 0
        private set
    private var tail: FloatArray? = null
    private var pos = 0
    private var len = 0
    private var env = 1.0
    private val release = 1 - exp(-1.0 / (0.15 * this.rate))
    private var power = 0.0
    private var heard = 0L
    /** Il punto più basso dell'ultima dissolvenza (blocchi da 50 ms), per i log. */
    var lowest = ""
        private set
    private var lowestPower = Double.MAX_VALUE
    private var blockPower = 0.0
    private var blockIn = 0.0
    private var blockOut = 0.0
    private var blockFrames = 0

    val mixing: Boolean get() = tail != null

    fun framesOf(ms: Long): Int = (ms * rate / 1000).toInt()

    fun clear() {
        fifo = FloatArray(0); head = 0; size = 0
        tail = null
        power = 0.0; heard = 0
        env = 1.0
    }

    /** Media del brano, per riconoscere il finale che sfuma: si alimenta con tutto ciò che entra. */
    fun listen(buf: FloatArray, from: Int, n: Int) {
        var e = 0.0
        for (i in from until n) e += buf[i].toDouble() * buf[i]
        power += e
        heard += n - from
    }

    fun push(buf: FloatArray, from: Int, n: Int) {
        val frames = (n - from) / ch
        if ((head + size + frames) * ch > fifo.size) {
            val need = (size + frames) * ch
            // Spazio per un po' di più: ricopiare a ogni blocco costerebbe.
            val dst = if (need * 5L / 4 > fifo.size) FloatArray(max(need * 3 / 2, rate * ch)) else fifo
            System.arraycopy(fifo, head * ch, dst, 0, size * ch)
            fifo = dst
            head = 0
        }
        System.arraycopy(buf, from, fifo, (head + size) * ch, frames * ch)
        size += frames
    }

    /** Toglie dalla coda al massimo [frames] frame e li dà a [write]. */
    inline fun pop(frames: Int, write: (FloatArray, Int, Int) -> Unit) {
        val n = min(frames, size)
        val at = take(n)
        write(buffer(), at, at + n * channels())
    }

    @PublishedApi internal fun take(n: Int): Int {
        val at = head * ch
        head += n
        size -= n
        return at
    }

    @PublishedApi internal fun buffer() = fifo
    @PublishedApi internal fun channels() = ch

    /**
     * Il brano è finito e la coda ne contiene il finale: quanti frame tenere per la dissolvenza (0 =
     * niente crossfade, si suona tutto). Il finale già spento si toglie, così il passaggio cade
     * dove la musica finisce davvero e non dove finisce il file.
     */
    fun planTail(fadeMs: Long): Int {
        if (fadeMs <= 0 || size < framesOf(MIN_TAIL_MS)) return 0
        val mean = if (heard > 0) power / heard else 0.0
        val loud = max(mean * 10.0.pow(-QUIET_BELOW_DB / 10), SILENT)
        val end = lastAbove(loud).takeIf { it > 0 } ?: lastAbove(SILENT)
        if (end == 0) {
            // Tutto silenzio: il brano nuovo entra subito.
            size = 0
            return 0
        }
        size = min(size, end + rate)
        return min(size, framesOf(fadeMs))
    }

    /** Fine dell'ultimo blocco da 50 ms sopra [threshold] (potenza), in frame dalla testa. */
    private fun lastAbove(threshold: Double): Int {
        val block = rate / 20
        var to = size
        while (to > 0) {
            val from = max(0, to - block)
            var e = 0.0
            for (i in (head + from) * ch until (head + to) * ch) e += fifo[i].toDouble() * fifo[i]
            if (e / ((to - from) * ch) > threshold) return to
            to = from
        }
        return 0
    }

    /** Comincia il brano nuovo: ciò che resta in coda è il finale da sommargli sopra. */
    fun startMix() {
        tail = fifo.copyOfRange(head * ch, (head + size) * ch)
        len = size
        pos = 0
        fifo = FloatArray(0); head = 0; size = 0
        power = 0.0; heard = 0
        env = 1.0
        lowest = ""; lowestPower = Double.MAX_VALUE
        blockPower = 0.0; blockIn = 0.0; blockOut = 0.0; blockFrames = 0
    }

    /**
     * Somma il finale al brano nuovo, a potenza costante (seno/coseno), con un limitatore sulla
     * somma: due brani forti insieme supererebbero il massimo. Vero quando la dissolvenza è finita.
     */
    fun mix(buf: FloatArray, from: Int, n: Int): Boolean {
        val t = tail ?: return false
        var i = from
        while (i + ch <= n && (pos < len || env < 0.9999)) {
            val over = pos >= len
            val x = if (over) 1f else (pos + 0.5f) / len
            val gin = if (over) 1f else AudioFx.fadeIn(x)
            val gout = if (over) 0f else AudioFx.fadeOut(x)
            var peak = 0f
            for (c in 0 until ch) {
                val old = if (over) 0f else t[pos * ch + c]
                blockIn += buf[i + c].toDouble() * buf[i + c]
                blockOut += old.toDouble() * old
                val v = buf[i + c] * gin + old * gout
                buf[i + c] = v
                peak = max(peak, abs(v))
            }
            val want = if (peak > LIMIT) LIMIT / peak else 1.0
            env = if (want < env) want else env + (want - env) * release
            for (c in 0 until ch) {
                val v = (buf[i + c] * env).toFloat()
                buf[i + c] = v
                blockPower += v.toDouble() * v
            }
            if (++blockFrames >= rate / 20) {
                if (blockPower < lowestPower) {
                    lowestPower = blockPower
                    lowest = "${db(blockPower)} dB a ${pos * 1000L / rate} ms (brani: esce ${db(blockOut)}, entra ${db(blockIn)})"
                }
                blockPower = 0.0; blockIn = 0.0; blockOut = 0.0; blockFrames = 0
            }
            pos++
            i += ch
        }
        if (pos < len || env < 0.9999) return false
        tail = null
        return true
    }

    private fun db(power: Double) = (10 * log10((power / (blockFrames * ch)).coerceAtLeast(1e-12))).toInt()

    companion object {
        /** Quanto audio si mette da parte oltre alla dissolvenza: il finale quieto che si può togliere. */
        const val EXTRA_MS = 6_000L
        const val MIN_TAIL_MS = 300L
        /** Finale "finito": 18 dB sotto la media del brano, o sotto -50 dBFS. */
        const val QUIET_BELOW_DB = 18.0
        private const val SILENT = 1e-5
        private const val LIMIT = 0.966
    }
}
