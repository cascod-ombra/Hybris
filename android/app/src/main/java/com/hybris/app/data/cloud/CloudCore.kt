package com.hybris.app.data.cloud

import com.hybris.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/*
 * Backup su OneDrive (funzione a pagamento della build ufficiale), come su Windows (cloud/ in Rust):
 * - licenza Lemon Squeezy (License API pubblica, nessuna chiave segreta nell'app), 2 attivazioni;
 * - login Microsoft nel browser (OAuth 2 + PKCE, account personali), solo Files.ReadWrite.AppFolder;
 * - un file per dispositivo nella cartella App/Hybris, nel formato del backup manuale ridotto a
 *   playlist, preferiti, ascolti e impostazioni, più una copia al giorno in versions/ (30 giorni);
 *   il ripristino aggiunge e basta.
 * Gli identificativi arrivano dalla build (BuildConfig): senza, la funzione è "non configurata".
 */

/** Identificativi della build (vuoti/0 se non configurati). Non sono segreti. */
data class CloudIds(
    val msClientId: String,
    val lsStoreId: Long,
    val lsProductId: Long,
    /** 0 = qualsiasi variante del prodotto. */
    val lsVariantId: Long,
    val buyUrl: String = ""
) {
    val licenseReady: Boolean get() = lsStoreId != 0L && lsProductId != 0L
    val oneDriveReady: Boolean get() = msClientId.isNotBlank()

    companion object {
        fun build() = CloudIds(
            msClientId = BuildConfig.CLOUD_MS_CLIENT_ID.trim(),
            lsStoreId = BuildConfig.CLOUD_LS_STORE_ID.trim().toLongOrNull() ?: 0L,
            lsProductId = BuildConfig.CLOUD_LS_PRODUCT_ID.trim().toLongOrNull() ?: 0L,
            lsVariantId = BuildConfig.CLOUD_LS_VARIANT_ID.trim().toLongOrNull() ?: 0L,
            buyUrl = BuildConfig.CLOUD_BUY_URL.trim().takeIf { it.startsWith("https://") }.orEmpty()
        )
    }
}

class Resp(val status: Int, val body: ByteArray) {
    val ok: Boolean get() = status in 200..299
}

/** Errore di trasporto (rete assente, DNS, timeout, TLS): mai "codice non valido". */
class CloudNetException(message: String, cause: Throwable? = null) : IOException(message, cause)

sealed interface Method {
    data object Get : Method
    data class PostForm(val form: List<Pair<String, String>>) : Method
    class Put(val body: ByteArray) : Method
    /** POST con corpo JSON (creazione della cartella versions). */
    class PostJson(val body: ByteArray) : Method
    data object Delete : Method
}

/** Trasporto HTTP, sostituibile nei test con risposte simulate. */
fun interface CloudHttp {
    /** @throws CloudNetException se la richiesta non arriva o la risposta non torna. */
    suspend fun send(url: String, method: Method, bearer: String?): Resp
}

/** Limite delle risposte lette. */
private const val MAX_BODY = 32L * 1024 * 1024

class OkCloudHttp(base: OkHttpClient) : CloudHttp {
    private val client = base.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun send(url: String, method: Method, bearer: String?): Resp = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).header("Accept", "application/json")
        if (bearer != null) b.header("Authorization", "Bearer $bearer")
        when (method) {
            Method.Get -> b.get()
            is Method.PostForm -> b.post(FormBody.Builder().apply { method.form.forEach { (k, v) -> add(k, v) } }.build())
            is Method.Put -> b.put(method.body.toRequestBody("application/json".toMediaType()))
            is Method.PostJson -> b.post(method.body.toRequestBody("application/json".toMediaType()))
            Method.Delete -> b.delete()
        }
        try {
            client.newCall(b.build()).execute().use { r ->
                val body = r.body?.let { rb -> rb.byteStream().use { it.readNBytesCompat(MAX_BODY) } } ?: ByteArray(0)
                Resp(r.code, body)
            }
        } catch (e: IOException) {
            throw CloudNetException(e.message ?: e.javaClass.simpleName, e)
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (total < max) {
        val n = read(buf, 0, minOf(buf.size.toLong(), max - total).toInt())
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
    }
    return out.toByteArray()
}
