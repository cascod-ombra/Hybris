package com.hybris.app.data.cloud

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import com.hybris.app.i18n.tr

/**
 * Licenza del backup OneDrive: License API di Lemon Squeezy (come cloud/license.rs su Windows).
 * Ogni risposta riporta negozio, prodotto e variante: una chiave di un altro prodotto non vale e,
 * se si era attivata, si disattiva subito. Rete o servizio giù non sono mai "codice non valido".
 * La chiave non finisce mai nel registro.
 */
sealed class LicError(val message: String, val transient: Boolean) {
    class Network(val detail: String) : LicError("Nessuna connessione: il codice non è stato controllato. Riprova quando sei online.", true)
    class Service(val detail: String) : LicError("Il servizio delle licenze non risponde come dovrebbe. Riprova tra qualche minuto.", true)
    class Invalid(val detail: String) : LicError("Codice non valido: controlla di averlo copiato tutto, senza spazi.", false)
    data object WrongProduct : LicError("Questo codice non è del backup OneDrive di Hybris.", false)
    data object Limit : LicError("Il codice è già attivo su due dispositivi. Disattivalo su uno dei due (Impostazioni › Backup › Backup OneDrive) e riprova.", false)
    data object NotConfigured : LicError("Questa versione di Hybris non ha il backup OneDrive (manca la configurazione della build).", false)

    override fun toString(): String = when (this) {
        is Network -> "Network($detail)"
        is Service -> "Service($detail)"
        is Invalid -> "Invalid($detail)"
        else -> javaClass.simpleName
    }
}

sealed interface LicResult<out T> {
    data class Ok<T>(val value: T) : LicResult<T>
    data class Err(val error: LicError) : LicResult<Nothing>
}

object License {
    const val API = "https://api.lemonsqueezy.com/v1/licenses"
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    @Serializable
    private data class Meta(
        @SerialName("store_id") val storeId: Long = 0,
        @SerialName("product_id") val productId: Long = 0,
        @SerialName("variant_id") val variantId: Long = 0
    )

    @Serializable
    private data class Key(val status: String = "")

    @Serializable
    private data class Instance(val id: String = "")

    @Serializable
    private data class Answer(
        val activated: Boolean? = null,
        val valid: Boolean? = null,
        val deactivated: Boolean? = null,
        val error: String? = null,
        @SerialName("license_key") val licenseKey: Key? = null,
        val instance: Instance? = null,
        val meta: Meta? = null
    )

    private class Fail(val e: LicError) : Exception()

    private suspend fun call(http: CloudHttp, op: String, form: List<Pair<String, String>>): Answer {
        val r = try {
            http.send("$API/$op", Method.PostForm(form), null)
        } catch (e: CloudNetException) {
            throw Fail(LicError.Network(e.message.orEmpty()))
        }
        if (r.status == 429 || r.status >= 500) throw Fail(LicError.Service("HTTP ${r.status}"))
        return runCatching { json.decodeFromString(Answer.serializer(), r.body.toString(Charsets.UTF_8)) }
            .getOrElse { throw Fail(LicError.Service(tr("risposta non leggibile (HTTP {0})", r.status))) }
    }

    private fun matches(ids: CloudIds, m: Meta?): Boolean =
        m != null && m.storeId == ids.lsStoreId && m.productId == ids.lsProductId && (ids.lsVariantId == 0L || m.variantId == ids.lsVariantId)

    private fun refused(a: Answer): LicError {
        val e = a.error.orEmpty()
        return if (e.lowercase().contains("activation limit")) LicError.Limit else LicError.Invalid(e)
    }

    private fun usable(a: Answer) = a.licenseKey?.status !in setOf("disabled", "expired")

    private inline fun <T> guard(block: () -> T): LicResult<T> = try {
        LicResult.Ok(block())
    } catch (f: Fail) {
        LicResult.Err(f.e)
    }

    /** Attiva la chiave su questo dispositivo; restituisce l'id dell'istanza. */
    suspend fun activate(http: CloudHttp, ids: CloudIds, rawKey: String, instanceName: String): LicResult<String> {
        if (!ids.licenseReady) return LicResult.Err(LicError.NotConfigured)
        val key = rawKey.trim()
        if (key.isEmpty() || key.length > 200 || key.any { it.isWhitespace() }) return LicResult.Err(LicError.Invalid("formato"))
        return guard {
            val a = call(http, "activate", listOf("license_key" to key, "instance_name" to instanceName))
            if (a.activated != true) throw Fail(refused(a))
            val id = a.instance?.id.orEmpty()
            if (!matches(ids, a.meta)) {
                if (id.isNotEmpty()) runCatching { call(http, "deactivate", listOf("license_key" to key, "instance_id" to id)) }
                throw Fail(LicError.WrongProduct)
            }
            if (!usable(a)) throw Fail(LicError.Invalid("stato"))
            if (id.isEmpty()) throw Fail(LicError.Service(tr("istanza mancante")))
            id
        }
    }

    suspend fun validate(http: CloudHttp, ids: CloudIds, key: String, instanceId: String): LicResult<Unit> {
        if (!ids.licenseReady) return LicResult.Err(LicError.NotConfigured)
        return guard {
            val a = call(http, "validate", listOf("license_key" to key, "instance_id" to instanceId))
            if (a.valid != true) throw Fail(LicError.Invalid(a.error.orEmpty()))
            if (!matches(ids, a.meta)) throw Fail(LicError.WrongProduct)
            if (!usable(a)) throw Fail(LicError.Invalid("stato"))
            if (a.instance?.id != instanceId) throw Fail(LicError.Invalid("istanza"))
        }
    }

    suspend fun deactivate(http: CloudHttp, ids: CloudIds, key: String, instanceId: String): LicResult<Unit> {
        if (!ids.licenseReady) return LicResult.Err(LicError.NotConfigured)
        return guard {
            val a = call(http, "deactivate", listOf("license_key" to key, "instance_id" to instanceId))
            if (a.deactivated != true && !a.error.orEmpty().lowercase().contains("not found")) throw Fail(refused(a))
        }
    }
}
