package com.hybris.app.data.releases

import com.hybris.app.data.local.AppleLookupEntity
import com.hybris.app.data.local.FollowDao
import com.hybris.app.data.ytmusic.AlbumPage
import com.hybris.app.i18n.I18n
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import java.time.ZoneId

/**
 * Il giorno annunciato secondo il catalogo pubblico di Apple (nessuna chiave): parte solo artista e
 * titolo. Al massimo una richiesta per album ogni 6 ore, anche se non trova niente, e due insieme.
 */
internal class AppleDates(
    private val dao: FollowDao,
    private val clock: () -> Long,
    private val engine: HttpClientEngine? = null
) {
    private val permits = Semaphore(2)
    private val locks = Array(32) { Mutex() }
    private val http by lazy {
        val setup: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
            expectSuccess = true
            followRedirects = false
            install(HttpTimeout) { requestTimeoutMillis = 8_000 }
        }
        if (engine == null) HttpClient(OkHttp, setup) else HttpClient(engine, setup)
    }

    suspend fun lookup(page: AlbumPage, zone: ZoneId): AppleLookupEntity =
        locks[page.id.hashCode() and 31].withLock {
            val cached = dao.appleLookup(page.id)
            if (cached != null && clock() - cached.checkedAt in 0 until ReleasesRepository.STALE_MS) return cached
            permits.withPermit {
                // Se intanto si chiude la pagina, la richiesta (8 s al massimo) finisce e si salva lo stesso.
                withContext(NonCancellable) { request(page, zone).also { dao.saveAppleLookup(it) } }
            }
        }

    private suspend fun request(page: AlbumPage, zone: ZoneId): AppleLookupEntity = try {
        val response = http.get("https://itunes.apple.com/search") {
            header(HttpHeaders.UserAgent, "Music/1.0")
            parameter("term", "${page.artists.firstOrNull()?.name ?: page.artist} ${page.title}")
            parameter("entity", "album")
            parameter("country", I18n.trendsCountry.ifBlank { "IT" })
            parameter("limit", 10)
        }
        val json = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        check(json["results"] is JsonArray)
        AppleLookupEntity(page.id, clock(), appleDay(json, page, clock().localDay(zone))?.toString(), failed = false)
    } catch (_: Exception) {
        AppleLookupEntity(page.id, clock(), null, failed = true)
    }
}
