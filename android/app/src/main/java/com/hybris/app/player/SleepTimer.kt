package com.hybris.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.hybris.app.i18n.tr

/**
 * Timer di spegnimento. Lo stato vive nel processo e lo applica il servizio di riproduzione:
 * funziona anche con l'app chiusa (finché il servizio suona) e i tempi si misurano con
 * l'orologio di sistema monotono ([nowMs], elapsedRealtime), che non salta se cambia l'ora.
 */
object SleepTimer {
    sealed interface State {
        data object Off : State
        /** Pausa quando l'orologio monotono arriva a [endAtMs]. */
        data class At(val endAtMs: Long, val totalMs: Long) : State
        /** Pausa alla fine del brano in ascolto. */
        data object EndOfTrack : State
    }

    /** Durate offerte nel player, in minuti. */
    val PRESETS = listOf(5, 15, 30, 45, 60, 90)

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    var nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    fun startMinutes(minutes: Int) {
        require(minutes > 0) { tr("minuti > 0") }
        val total = minutes * 60_000L
        _state.value = State.At(nowMs() + total, total)
    }

    fun endOfTrack() {
        _state.value = State.EndOfTrack
    }

    fun cancel() {
        _state.value = State.Off
    }

    /** Millisecondi che mancano (0 se scaduto), null se il timer non è a tempo. */
    fun remainingMs(state: State = _state.value, now: Long = nowMs()): Long? =
        (state as? State.At)?.let { (it.endAtMs - now).coerceAtLeast(0L) }

    /** "5 minuti", "1 ora", "1 ora e 30 minuti", "2 ore". */
    fun presetLabel(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        val hours = if (h == 1) tr("1 ora") else tr("{0} ore", h)
        return when {
            h == 0 -> tr("{0} minuti", m)
            m == 0 -> hours
            else -> tr("{0} e {1} minuti", hours, m)
        }
    }

    /** "12:05" per l'etichetta del pulsante; arrotonda per eccesso così non mostra 0:00 prima della pausa. */
    fun label(remainingMs: Long): String {
        val totalSec = (remainingMs + 999) / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
