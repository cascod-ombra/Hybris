package com.hybris.app.data.innertube

/**
 * Memoria dei client "player": quale ha funzionato per ultimo (si prova per primo) e quali
 * sono in castigo fino a un certo istante perché YouTube li ha rifiutati. Vive solo in
 * memoria: a ogni avvio dell'app si riparte dall'ordine della configurazione.
 */
class PlayerClientRotation(private val now: () -> Long = System::currentTimeMillis) {

    @Volatile private var preferred: String? = null
    private val penalties = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Ordine di prova: il preferito, poi gli altri disponibili, infine quelli in castigo. */
    fun order(chain: List<InnerTubeClientConfig>): List<InnerTubeClientConfig> {
        val t = now()
        val (penalized, available) = chain.partition { (penalties[it.clientName] ?: 0L) > t }
        val first = available.filter { it.clientName == preferred }
        // In castigo: prima quello che scade prima, così si riprova il più "vicino" a guarire.
        return first + (available - first.toSet()) + penalized.sortedBy { penalties[it.clientName] }
    }

    fun success(clientName: String) {
        preferred = clientName
        penalties.remove(clientName)
    }

    fun penalize(clientName: String, durationMs: Long) {
        penalties[clientName] = now() + durationMs
        if (preferred == clientName) preferred = null
    }

    /** Nome del client che ha funzionato per ultimo (per le impostazioni e la diagnostica). */
    val lastWorking: String? get() = preferred

    companion object {
        /** HTTP 4xx o risposta senza audio: probabilmente il client è stato bloccato. */
        const val PENALTY_REJECTED_MS = 30L * 60L * 1000L
        /** LOGIN_REQUIRED: spesso passeggero, basta rinnovare il visitorData. */
        const val PENALTY_LOGIN_MS = 5L * 60L * 1000L
        /** URL dato dal client ma poi rifiutato dal server audio (403): serve un token anti-bot. */
        const val PENALTY_STREAM_REJECTED_MS = 60L * 60L * 1000L
    }
}
