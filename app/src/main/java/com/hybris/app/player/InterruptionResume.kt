package com.hybris.app.player

/**
 * Quando riprendere dopo che un'altra app si è presa l'audio per sempre (video, vocale,
 * chiamata via app). Regole pure, senza Android, per poterle provare nei test.
 *
 * - "Occupato" = un'altra app suona, registra o c'è una chiamata.
 * - Se l'altra app è stata vista suonare/registrare: si riprende [quietAfterOtherMs] dopo che ha finito.
 * - Se non si è mai vista (ha preso l'audio senza usarlo): si aspetta [quietIfNothingSeenMs],
 *   così un video che sta ancora caricando non viene interrotto.
 * - Dopo [windowMs] si rinuncia: la musica resta in pausa come prima.
 */
class InterruptionResume(
    private val windowMs: Long = WINDOW_MS,
    private val quietAfterOtherMs: Long = QUIET_AFTER_OTHER_MS,
    private val quietIfNothingSeenMs: Long = QUIET_IF_NOTHING_SEEN_MS
) {
    enum class Decision { WAIT, RESUME, GIVE_UP }

    private var sawOther = false
    private var quietSince = 0L

    /** [elapsedMs]: tempo dall'interruzione. [busy]: stato in questo momento. */
    fun step(elapsedMs: Long, busy: Boolean): Decision {
        if (elapsedMs >= windowMs) return Decision.GIVE_UP
        if (busy) {
            sawOther = true
            quietSince = -1L
            return Decision.WAIT
        }
        if (quietSince < 0L) quietSince = elapsedMs
        val needed = if (sawOther) quietAfterOtherMs else quietIfNothingSeenMs
        return if (elapsedMs - quietSince >= needed) Decision.RESUME else Decision.WAIT
    }

    companion object {
        const val WINDOW_MS = 30L * 60L * 1000L
        const val QUIET_AFTER_OTHER_MS = 4_000L
        const val QUIET_IF_NOTHING_SEEN_MS = 20_000L
        const val POLL_MS = 1_000L
    }
}
