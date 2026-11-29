package com.hybris.app.player

import java.io.InterruptedIOException

/**
 * Impedisce a ExoPlayer di aprire in anticipo i brani successivi.
 *
 * Con un buffer ampio, appena il brano corrente è tutto scaricato ExoPlayer prepara il
 * successivo: estrae l'URL e scarica l'audio minuti prima che serva, anche se poi lo salti.
 * Qui il thread di caricamento di un brano che non è quello in riproduzione aspetta finché
 * il servizio non apre il cancello per quel brano preciso, negli ultimi 15 secondi.
 * Se ci passi tu (salto, tocco in coda) diventa il brano corrente e parte subito.
 */
object NextTrackGate {
    private val lock = Object()
    private var currentId: String? = null
    private var allowedNextId: String? = null

    /** Nuovo brano in riproduzione: il cancello per i successivi si richiude. */
    fun onCurrent(id: String?) = synchronized(lock) {
        currentId = id
        allowedNextId = null
        lock.notifyAll()
    }

    /** Negli ultimi 15 secondi: il brano [id] può essere aperto. */
    fun openNext(id: String) = synchronized(lock) {
        allowedNextId = id
        lock.notifyAll()
    }

    /**
     * Chiamata dal thread di caricamento prima di risolvere l'URL. Ritorna subito per il
     * brano corrente; per gli altri aspetta. Se ExoPlayer annulla il caricamento il thread
     * viene interrotto e l'attesa finisce con un'eccezione di I/O interrotto.
     */
    fun awaitTurn(videoId: String) {
        synchronized(lock) {
            var logged = false
            while (!mayLoad(videoId)) {
                if (!logged) {
                    PlaybackDiagnostics.log("Brano $videoId in attesa: si apre negli ultimi 15 s di quello corrente")
                    logged = true
                }
                try {
                    lock.wait(WAIT_SLICE_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Caricamento di $videoId annullato")
                }
            }
        }
    }

    /** Senza brano corrente noto (avvio) non si blocca nulla. */
    private fun mayLoad(videoId: String): Boolean {
        val current = currentId ?: return true
        return videoId == current || videoId == allowedNextId
    }

    private const val WAIT_SLICE_MS = 5_000L
}
