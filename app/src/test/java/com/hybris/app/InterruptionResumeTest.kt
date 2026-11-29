package com.hybris.app

import com.hybris.app.player.InterruptionResume
import com.hybris.app.player.InterruptionResume.Decision.GIVE_UP
import com.hybris.app.player.InterruptionResume.Decision.RESUME
import com.hybris.app.player.InterruptionResume.Decision.WAIT
import org.junit.Assert.assertEquals
import org.junit.Test

class InterruptionResumeTest {
    /** Esegue un controllo al secondo; [busyAt] dice se l'altra app è attiva al secondo s. */
    private fun firstResumeSecond(rule: InterruptionResume = InterruptionResume(), maxS: Int = 2000, busyAt: (Int) -> Boolean): Pair<Int, InterruptionResume.Decision> {
        for (s in 1..maxS) {
            val d = rule.step(s * 1000L, busyAt(s))
            if (d != WAIT) return s to d
        }
        return maxS to WAIT
    }

    @Test fun videoThenQuietResumesAfterFourSeconds() {
        // Video dal secondo 1 al 60, poi silenzio: si riprende 4 s dopo (61 + 4).
        assertEquals(65 to RESUME, firstResumeSecond { it <= 60 })
    }

    @Test fun nothingSeenWaitsTwentySeconds() {
        // Un'app prende il focus e non suona subito (video che carica): niente ripresa a 4 s.
        assertEquals(20 to RESUME, firstResumeSecond { false })
        // Se il video parte al secondo 10, si aspetta la sua fine.
        assertEquals(44 to RESUME, firstResumeSecond { it in 10..39 })
    }

    @Test fun shortGapsDoNotResume() {
        // Reel uno dopo l'altro con pause di 2 s: non si riparte in mezzo.
        val (s, d) = firstResumeSecond { it <= 120 && it % 10 != 0 && it % 10 != 9 }
        assertEquals(RESUME, d)
        assertEquals(123, s) // ultima pausa dal secondo 119
    }

    @Test fun givesUpAfterThirtyMinutes() {
        assertEquals(1800 to GIVE_UP, firstResumeSecond { true })
    }

    @Test fun callModeCountsAsBusy() {
        // Chiamata WhatsApp di 5 minuti (modalità chiamata, nessuna musica).
        assertEquals(305 to RESUME, firstResumeSecond { it <= 300 })
    }
}
