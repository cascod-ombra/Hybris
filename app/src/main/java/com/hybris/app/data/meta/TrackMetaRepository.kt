package com.hybris.app.data.meta

import com.hybris.app.data.local.TrackMetaDao
import com.hybris.app.data.local.TrackMetaEntity
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.model.Track
import com.hybris.app.player.PlaybackDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * Legge album, anno e durata dei brani da YouTube Music (una richiesta per brano, poche in
 * parallelo) e li conserva: ogni brano si chiede una volta sola. Se la rete manca il brano
 * non viene segnato, così si riprova la volta dopo.
 */
class TrackMetaRepository(
    private val dao: TrackMetaDao,
    private val music: YouTubeMusicClient
) {
    /** Una lettura alla volta: aprire due volte la stessa playlist non raddoppia le richieste. */
    private val running = Mutex()

    fun observeForPlaylist(playlistId: Long) = dao.observeForPlaylist(playlistId)

    /**
     * Legge i dati dei brani di [tracks] che non li hanno ancora. [onProgress] riceve
     * (fatti, totale). Restituisce quanti brani non è stato possibile leggere.
     */
    suspend fun fetchMissing(tracks: List<Track>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Int =
        withContext(Dispatchers.IO) {
            running.withLock {
                val ids = tracks.map { it.id }.distinct()
                val known = ids.chunked(500).flatMap { dao.knownIds(it) }.toSet()
                val todo = tracks.distinctBy { it.id }.filter { it.id !in known }
                if (todo.isEmpty()) return@withLock 0
                val done = AtomicInteger(0)
                val failed = AtomicInteger(0)
                onProgress(0, todo.size)
                val gate = Semaphore(PARALLEL)
                coroutineScope {
                    todo.chunked(BATCH).forEach { batch ->
                        val rows = batch.map { track ->
                            async {
                                gate.withPermit {
                                    val row = try {
                                        val meta = music.trackMeta(track.id)
                                        if (meta != null && meta.durationSec > 0 && track.durationSec <= 0) {
                                            dao.fillDuration(track.id, meta.durationSec)
                                        }
                                        TrackMetaEntity(track.id, meta?.album, meta?.year, System.currentTimeMillis())
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        if (failed.incrementAndGet() == 1) PlaybackDiagnostics.error("Dati brano ${track.id}", e)
                                        null
                                    }
                                    onProgress(done.incrementAndGet(), todo.size)
                                    row
                                }
                            }
                        }.awaitAll().filterNotNull()
                        // Salvati a gruppi: l'ordinamento si aggiorna mentre la lettura procede.
                        if (rows.isNotEmpty()) dao.upsert(rows)
                    }
                }
                if (failed.get() > 0) PlaybackDiagnostics.log("Dati brani: ${failed.get()} su ${todo.size} non letti")
                failed.get()
            }
        }

    private companion object {
        const val PARALLEL = 4
        const val BATCH = 12
    }
}
