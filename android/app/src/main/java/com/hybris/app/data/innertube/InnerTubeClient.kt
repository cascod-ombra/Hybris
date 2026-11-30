package com.hybris.app.data.innertube

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URLEncoder

/** Formato audio diretto restituito dall'endpoint player (mai video). */
data class InnerTubeAudioFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val bitrate: Int,
    val averageBitrate: Int,
    val contentLength: Long,
    val isDefaultAudioTrack: Boolean,
    /** Versione a dinamica compressa (volume livellato): peggiore per la musica. */
    val isDrc: Boolean = false,
    /** Volume percepito rispetto al riferimento di YouTube (dB): serve alla normalizzazione. */
    val loudnessDb: Float? = null
) {
    val isOpus: Boolean get() = mimeType.startsWith("audio/webm")
    val extension: String get() = if (isOpus) "webm" else "m4a"
    val baseMimeType: String get() = mimeType.substringBefore(';').trim()
    val kbps: Int get() = ((if (averageBitrate > 0) averageBitrate else bitrate) / 1000).coerceAtLeast(1)
}

data class InnerTubePlayerResult(
    val status: String,
    val reason: String?,
    val audioFormats: List<InnerTubeAudioFormat>,
    val expiresInSeconds: Long,
    val lengthSeconds: Long
)

/** Il video esiste ma non si potrà mai riprodurre (privato, rimosso, bloccato per età o paese). */
class InnerTubeUnplayableException(message: String) : IOException(message)

/** Risposta HTTP non 2xx (diversa da 429) di un endpoint InnerTube. */
class InnerTubeHttpException(val code: Int, endpoint: String) : IOException("InnerTube $endpoint ha risposto $code")

/** YouTube chiede di dimostrare di non essere un bot (troppe richieste dallo stesso IP). */
class InnerTubeBotCheckException(message: String) : IOException(message)

/**
 * Client InnerTube scritto in Kotlin con Ktor e kotlinx.serialization.
 * Nessun motore JavaScript: il client "player" deve restituire URL audio diretti
 * (senza signatureCipher); se non lo fa il brano viene segnalato come non riproducibile.
 */
class InnerTubeClient(
    okHttpClient: OkHttpClient,
    private val configRepository: InnerTubeConfigRepository,
    val json: Json
) {
    val http: HttpClient = HttpClient(OkHttp) {
        engine { preconfigured = okHttpClient }
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 15_000
        }
        expectSuccess = false
    }

    val config: InnerTubeConfig get() = configRepository.current

    private val visitorMutex = Mutex()
    /** visitorData per client: ogni client lo chiede con il proprio contesto. */
    private val visitors = HashMap<String, Pair<String, Long>>()

    // ------------------------------------------------------------ Player (flussi audio)

    /**
     * Chiede a YouTube, con il client [c], i soli formati audio del video. Due richieste al
     * massimo: visitor_id (una volta ogni [VISITOR_TTL_MS]) e player.
     */
    suspend fun player(videoId: String, c: InnerTubeClientConfig): InnerTubePlayerResult {
        val visitor = visitorData(c)
        val body = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") { clientFields(c, visitor) }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val response = post(c, "player", body, extraQuery = "&t=${randomToken(12)}&id=$videoId")
        val playability = response.obj("playabilityStatus")
        val status = playability.str("status").ifBlank { "UNKNOWN" }
        val reason = playability.strOrNull("reason")
        val streaming = response.obj("streamingData")
        fun loud(e: kotlinx.serialization.json.JsonElement?): Float? =
            (e as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 60f }
        val playerLoudness = loud((response["playerConfig"] as? JsonObject)?.let { (it["audioConfig"] as? JsonObject)?.get("loudnessDb") })
        val formats = streaming.arr("adaptiveFormats").objects()
            .filter { it.str("mimeType").startsWith("audio/") }
            .mapNotNull { f ->
                // Senza URL diretto servirebbe decifrare la firma con il JavaScript del player.
                val url = f.strOrNull("url") ?: return@mapNotNull null
                InnerTubeAudioFormat(
                    itag = f.int("itag"),
                    url = url,
                    mimeType = f.str("mimeType"),
                    bitrate = f.int("bitrate"),
                    averageBitrate = f.int("averageBitrate"),
                    contentLength = f.long("contentLength"),
                    isDefaultAudioTrack = f.obj("audioTrack")?.bool("audioIsDefault") ?: true,
                    isDrc = f.bool("isDrc") == true,
                    loudnessDb = loud(f["loudnessDb"]) ?: playerLoudness
                )
            }
        return InnerTubePlayerResult(
            status = status,
            reason = reason,
            audioFormats = formats,
            expiresInSeconds = streaming.long("expiresInSeconds", 0L),
            lengthSeconds = response.obj("videoDetails").long("lengthSeconds", 0L)
        )
    }

    /** Il visitorData evita il "LOGIN_REQUIRED" dei client mobili; si rinnova ogni 12 ore. */
    private suspend fun visitorData(c: InnerTubeClientConfig): String? = visitorMutex.withLock {
        val now = System.currentTimeMillis()
        val cached = visitors[c.clientName]
        if (cached != null && now - cached.second < VISITOR_TTL_MS) return@withLock cached.first
        val body = buildJsonObject {
            putJsonObject("context") { putJsonObject("client") { clientFields(c, null) } }
        }
        val fresh = runCatching { post(c, "visitor_id", body).obj("responseContext").strOrNull("visitorData") }.getOrNull()
        if (fresh != null) visitors[c.clientName] = fresh to now
        fresh ?: cached?.first
    }

    /** Al prossimo uso il client [clientName] chiederà un visitorData nuovo. */
    suspend fun invalidateVisitor(clientName: String) = visitorMutex.withLock {
        visitors[clientName]?.let { visitors[clientName] = it.first to 0L }
    }

    // ------------------------------------------------------------ Richieste generiche

    /** POST {baseUrl}{endpoint} con il contesto del client indicato. */
    suspend fun post(
        c: InnerTubeClientConfig,
        endpoint: String,
        body: JsonObject,
        extraQuery: String = ""
    ): JsonObject {
        val key = if (c.apiKey.isNotBlank()) "&key=" + URLEncoder.encode(c.apiKey, "UTF-8") else ""
        val url = "${c.baseUrl}$endpoint?prettyPrint=false$key$extraQuery"
        val response = http.post(url) {
            contentType(ContentType.Application.Json)
            header("User-Agent", c.userAgent)
            header("X-Goog-Api-Format-Version", "2")
            (c.clientId.ifBlank { null } ?: CLIENT_IDS[c.clientName])?.let { header("X-YouTube-Client-Name", it) }
            header("X-YouTube-Client-Version", c.clientVersion)
            if (c.clientName == "WEB_REMIX") {
                header("Origin", "https://music.youtube.com")
                header("Referer", "https://music.youtube.com/")
            }
            setBody(body)
        }
        val code = response.status.value
        val text = response.bodyAsText()
        // Solo il client music si giudica qui; il player lo giudica l'estrattore dal contenuto.
        val isMusic = c == config.music
        when {
            code == 429 -> throw InnerTubeBotCheckException("YouTube ha limitato le richieste (429)")
            code !in 200..299 -> {
                if (isMusic && code in 400..499) reportFailure(InnerTubeRole.MUSIC, endpoint)
                throw InnerTubeHttpException(code, endpoint)
            }
        }
        val parsed = runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw IOException("Risposta InnerTube non leggibile", it) }
        if (isMusic) reportSuccess(InnerTubeRole.MUSIC)
        return parsed
    }

    /** Esiti usati per confermare o scartare una configurazione remota appena arrivata. */
    suspend fun reportSuccess(role: InnerTubeRole) = configRepository.reportSuccess(role)

    suspend fun reportFailure(role: InnerTubeRole, key: String) = configRepository.reportFailure(role, key)

    /** Body con il contesto del client music (WEB_REMIX), per ricerca e pagine. */
    /** [visitor]: il visitorData di una risposta precedente (pagine successive di una playlist). */
    fun musicBody(visitor: String? = null, block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        putJsonObject("context") { putJsonObject("client") { clientFields(config.music, visitor) } }
        block()
    }

    private fun JsonObjectBuilder.clientFields(c: InnerTubeClientConfig, visitor: String?) {
        put("clientName", c.clientName)
        put("clientVersion", c.clientVersion)
        put("hl", "it")
        put("gl", "IT")
        // Il contesto arriva dalla configurazione (già validato); i file della 1.03 non lo
        // avevano, quindi per i client noti resta quello integrato.
        if (c.context.isNotEmpty()) c.context.forEach { (k, v) -> put(k, v) }
        else DEVICES[c.clientName]?.forEach { (k, v) -> put(k, v) }
        visitor?.let { put("visitorData", it) }
    }

    companion object {
        private const val VISITOR_TTL_MS = 12L * 60L * 60L * 1000L

        /** Numero del client per l'header X-YouTube-Client-Name. */
        private val CLIENT_IDS = mapOf(
            "WEB" to "1", "ANDROID" to "3", "IOS" to "5", "WEB_REMIX" to "67",
            "ANDROID_VR" to "28", "VISIONOS" to "101"
        )

        /** Dati del dispositivo che i client mobili si aspettano nel contesto. */
        private val DEVICES = mapOf(
            "VISIONOS" to listOf(
                "clientScreen" to "WATCH", "platform" to "MOBILE", "deviceMake" to "Apple",
                "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.6.0.23O770"
            ),
            "IOS" to listOf(
                "deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"
            ),
            "ANDROID_VR" to listOf(
                "deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L"
            )
        )

        private const val TOKEN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun randomToken(length: Int) = buildString { repeat(length) { append(TOKEN_CHARS.random()) } }

        fun defaultJson() = Json {
            ignoreUnknownKeys = true
            isLenient = false
            explicitNulls = false
        }
    }
}
