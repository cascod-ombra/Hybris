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

    fun isPenalized(clientName: String): Boolean = (penalties[clientName] ?: 0L) > now()

    private val streamRejected = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun penalizeStream(clientName: String) {
        streamRejected[clientName] = now() + PENALTY_STREAM_REJECTED_MS
        penalize(clientName, PENALTY_STREAM_REJECTED_MS)
    }

    /** L'audio di [clientName] è stato rifiutato da poco, anche con la sessione nuova. */
    fun isStreamRejected(clientName: String): Boolean = isPenalized(clientName) && (streamRejected[clientName] ?: 0L) > now()

    private val visitorRenewals = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Il server audio ha rifiutato (403) un URL del client, risolto all'istante [urlResolvedAt].
     * YouTube limita alcune sessioni (visitorData) a caso: misurato il 2026-12-17, 3 su 8 ricevevano
     * solo il primo MB, sempre le stesse. Prima se ne chiede una nuova, una volta sola, e il client si mette in castigo solo se rifiuta anche quella.
     */
    @Synchronized
    fun onStreamRejected(clientName: String, urlResolvedAt: Long): RejectAction {
        val renewed = visitorRenewals[clientName]
        // URL nato prima del rinnovo: porta ancora il visitorData vecchio, non dice niente di nuovo.
        if (renewed != null && urlResolvedAt < renewed) return RejectAction.STALE_URL
        if (mayRenewVisitor(clientName)) return RejectAction.RENEW_VISITOR
        penalizeStream(clientName)
        return RejectAction.PENALIZE
    }

    /**
     * Vero (e segna il rinnovo) se la sessione del client si può rinnovare adesso: una volta ogni
     * [VISITOR_RENEW_WINDOW_MS], così un brano che dà sempre errore non tempesta YouTube.
     */
    @Synchronized
    fun mayRenewVisitor(clientName: String): Boolean {
        val t = now()
        val renewed = visitorRenewals[clientName]
        if (renewed != null && t - renewed <= VISITOR_RENEW_WINDOW_MS) return false
        visitorRenewals[clientName] = t
        return true
    }

    enum class RejectAction { RENEW_VISITOR, STALE_URL, PENALIZE }

    companion object {
        /** Un secondo rifiuto entro questo tempo dal rinnovo del visitorData incolpa il client. */
        const val VISITOR_RENEW_WINDOW_MS = 10L * 60L * 1000L
        /** HTTP 4xx o risposta senza audio: probabilmente il client è stato bloccato. */
        const val PENALTY_REJECTED_MS = 30L * 60L * 1000L
        /** LOGIN_REQUIRED: spesso passeggero, basta rinnovare il visitorData. */
        const val PENALTY_LOGIN_MS = 5L * 60L * 1000L
        /** URL dato dal client ma poi rifiutato dal server audio (403): serve un token anti-bot. */
        const val PENALTY_STREAM_REJECTED_MS = 60L * 60L * 1000L
    }
}
