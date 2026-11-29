package com.hybris.app.data.extractor

import com.hybris.app.model.AudioQuality
import com.hybris.app.model.ResolvedAudioStream
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.IOException
import kotlin.math.abs

/**
 * Ultima riserva per l'audio: NewPipeExtractor, che quando serve esegue il JavaScript del
 * player di YouTube con Rhino (più lento e più pesante, per questo viene dopo tutti i client
 * InnerTube). Si inizializza solo la prima volta che serve.
 */
class NewPipeAudioFallback(private val okHttpClient: OkHttpClient) {

    @Volatile private var initialized = false

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(OkHttpDownloader(okHttpClient), Localization("it", "IT"), ContentCountry("IT"))
            initialized = true
        }
    }

    /** Bloccante: va chiamata da un thread di I/O. */
    fun extract(videoId: String, quality: AudioQuality): ResolvedAudioStream {
        ensureInit()
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        } catch (e: ContentNotAvailableException) {
            throw NewPipeUnavailableException(e.message ?: "Brano non disponibile", e)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("NewPipe: ${e.javaClass.simpleName} ${e.message.orEmpty()}".trim(), e)
        }
        val direct = info.audioStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.isNotBlank()
        }
        // Traccia originale, non doppiata né con audiodescrizione.
        val pool = direct.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { direct }
        if (pool.isEmpty()) throw IOException("NewPipe: nessun flusso audio diretto")
        // averageBitrate è già in kbps, bitrate in bit/s.
        fun rate(s: org.schabi.newpipe.extractor.stream.AudioStream) =
            (if (s.averageBitrate > 0) s.averageBitrate else s.bitrate / 1000).coerceAtLeast(1)
        // Come per InnerTube: sempre Opus quando c'è, poi il bitrate più vicino alla qualità.
        fun isOpus(s: org.schabi.newpipe.extractor.stream.AudioStream) =
            s.format == MediaFormat.WEBMA_OPUS || s.format == MediaFormat.WEBMA || s.format == MediaFormat.OPUS
        val opus = pool.filter(::isOpus)
        val candidates = opus.ifEmpty { pool }
        val target = if (opus.isNotEmpty()) quality.targetBitrateKbps else quality.aacTargetKbps
        val best = if (quality == AudioQuality.HIGH) candidates.maxBy { rate(it) }
        else candidates.minBy { s -> abs(rate(s) - target) }
        val isWebm = best.format == MediaFormat.WEBMA_OPUS || best.format == MediaFormat.WEBMA || best.format == MediaFormat.WEBM
        return ResolvedAudioStream(
            url = best.content,
            bitrateKbps = rate(best),
            extension = if (isWebm) "webm" else "m4a",
            mimeType = if (isWebm) "audio/webm" else "audio/mp4",
            expiresInSeconds = 0L,
            source = SOURCE
        )
    }

    companion object {
        const val SOURCE = "NewPipe"
    }
}

/** NewPipe dice che il brano non esiste o non è disponibile (stesso significato di UNPLAYABLE). */
class NewPipeUnavailableException(message: String, cause: Throwable) : IOException(message, cause)

/** Downloader di NewPipe sopra l'OkHttp dell'app (stessa cache DNS, stessi timeout). */
private class OkHttpDownloader(private val client: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val body = request.dataToSend()?.toRequestBody(null)
            ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody(null) else null
        val builder = okhttp3.Request.Builder().url(request.url()).method(method, body)
        builder.header("User-Agent", USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        client.newCall(builder.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("YouTube ha limitato le richieste (429)", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string().orEmpty(), r.request.url.toString())
        }
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}
