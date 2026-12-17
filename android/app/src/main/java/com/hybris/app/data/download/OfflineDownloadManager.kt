package com.hybris.app.data.download

import android.content.Context
import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.local.MusicDao
import com.hybris.app.data.local.toEntity
import com.hybris.app.model.AudioQuality
import com.hybris.app.model.ResolvedAudioStream
import com.hybris.app.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

class OfflineDownloadManager(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val extractor: YouTubeAudioExtractor,
    private val dao: MusicDao
) {

    private val offlineDir = File(context.filesDir, "offline_audio").apply { mkdirs() }

    /**
     * Scarica il solo audio del brano in file privati dell'app (file://) e lo registra in Room.
     * Il download avviene a blocchi con header Range: YouTube rallenta le richieste
     * "intere" sui file più grandi, mentre i blocchi da 1 MB arrivano a piena velocità.
     */
    suspend fun downloadTrack(track: Track, quality: AudioQuality): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tempFile = File(offlineDir, "${track.id}.tmp")
                val stream = downloadWithRenewal(track.id, quality, tempFile)
                // "{id}~{brano}" se l'audio è del brano che sostituisce il videoclip (vedi SongSwap.kt).
                val src = extractor.audioSource(track.id)
                val name = if (src == track.id) track.id else "${track.id}~$src"
                val targetFile = File(offlineDir, "$name.${stream.extension}")

                if (tempFile.length() == 0L) {
                    tempFile.delete()
                    throw IOException("Il file scaricato è vuoto")
                }
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }

                dao.insertTrackIfAbsent(track.toEntity())
                dao.updateLocalFilePath(track.id, targetFile.absolutePath)
                targetFile.absolutePath
            }
        }

    suspend fun deleteDownload(track: Track): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            track.localFilePath?.let { File(it).delete() }
            offlineDir.listFiles { f -> f.name.startsWith("${track.id}.") || f.name.startsWith("${track.id}~") }?.forEach { it.delete() }
            dao.updateLocalFilePath(track.id, null)
        }
    }

    /**
     * Il download offline di [id] ha l'audio del videoclip (scaricato prima dello scambio): si
     * toglie e si riscarica con l'audio del brano.
     */
    suspend fun redownloadSwapped(id: String, quality: AudioQuality) {
        val track = dao.getTrack(id)?.toDomain() ?: return
        deleteDownload(track)
        downloadTrack(track.copy(localFilePath = null), quality)
            .onSuccess { com.hybris.app.player.PlaybackDiagnostics.log("Offline: $id riscaricato con l'audio del brano") }
            .onFailure { com.hybris.app.player.PlaybackDiagnostics.error("Offline: $id non riscaricato", it) }
    }

    fun offlineBytes(): Long = offlineDir.listFiles()?.sumOf { it.length() } ?: 0L

    /**
     * Scarica in [target]; se il server audio rifiuta l'URL (403) rinnova la sessione o cambia
     * client, come la riproduzione, e ricomincia da capo (l'altro client può dare un altro formato).
     */
    private suspend fun downloadWithRenewal(id: String, quality: AudioQuality, target: File): ResolvedAudioStream {
        var attempt = 0
        while (true) {
            val resolvedAt = System.currentTimeMillis()
            val stream = extractor.extractBestAudioStreamBlocking(id, quality)
            target.delete()
            try {
                downloadInChunks(stream.url, target)
                return stream
            } catch (e: RejectedUrlException) {
                target.delete()
                if (++attempt >= MAX_REJECTIONS) throw e
                extractor.onStreamRejected(stream.url, resolvedAt)
            } catch (e: Throwable) {
                target.delete()
                throw e
            }
        }
    }

    private class RejectedUrlException : IOException("Download fallito: HTTP 403")

    private suspend fun downloadInChunks(url: String, target: File) {
        var position = 0L
        var totalLength = -1L
        RandomAccessFile(target, "rw").use { output ->
            while (totalLength < 0 || position < totalLength) {
                coroutineContext.ensureActive()
                val end = position + CHUNK_BYTES - 1
                val request = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$position-$end")
                    .build()
                okHttpClient.newCall(request).execute().use { response ->
                    if (response.code == 416) return // oltre la fine: file completo
                    if (response.code == 403) throw RejectedUrlException()
                    if (!response.isSuccessful) {
                        throw IOException("Download fallito: HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IOException("Risposta audio vuota")
                    if (response.code == 206) {
                        totalLength = response.header("Content-Range")
                            ?.substringAfterLast('/')
                            ?.toLongOrNull() ?: totalLength
                    } else {
                        // Il server ha ignorato il Range e manda il file intero.
                        position = 0L
                        output.setLength(0L)
                        totalLength = body.contentLength()
                    }
                    output.seek(position)
                    val buffer = ByteArray(32 * 1024)
                    var written = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                        }
                    }
                    position += written
                    if (written == 0L) {
                        if (totalLength < 0) totalLength = position
                        else throw IOException("Download interrotto a $position di $totalLength byte")
                    }
                    if (response.code == 200 && totalLength < 0) totalLength = position
                }
            }
        }
    }

    companion object {
        private const val CHUNK_BYTES = 1L * 1024L * 1024L
        /** Due rifiuti per ognuno dei due client, poi NewPipe: al quinto ci si arrende. */
        private const val MAX_REJECTIONS = 5
    }
}
