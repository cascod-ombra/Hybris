package com.hybris.app.data.cloud

import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * OneDrive personale (come cloud/onedrive.rs su Windows): login Microsoft con codice + PKCE (client
 * pubblico, senza segreto) e file nella cartella dell'app. Il login si apre nel browser; Microsoft
 * rimanda a [REDIRECT], che apre [com.hybris.app.OneDriveAuthActivity].
 */
sealed class DriveError(val message: String) {
    class Network(val detail: String) : DriveError("Nessuna connessione con OneDrive. Riprova quando sei online.")
    class Unlinked(val detail: String) : DriveError("OneDrive non è più collegato (accesso scaduto o revocato): collegalo di nuovo.")
    data object Cancelled : DriveError("Accesso a OneDrive annullato.")
    data object Full : DriveError("Lo spazio di OneDrive è pieno.")
    class Service(val detail: String) : DriveError("OneDrive ha risposto con un errore ($detail). Riprova più tardi.")

    override fun toString(): String = when (this) {
        is Network -> "Network($detail)"
        is Unlinked -> "Unlinked($detail)"
        is Service -> "Service($detail)"
        else -> javaClass.simpleName
    }
}

class DriveException(val error: DriveError) : Exception(error.toString())

object OneDrive {
    const val AUTHORITY = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    const val SCOPE = "Files.ReadWrite.AppFolder offline_access"
    const val APPROOT = "https://graph.microsoft.com/v1.0/me/drive/special/approot"
    const val REDIRECT = "com.hybris.app://onedrive-auth"

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    class Pkce(val verifier: String, val challenge: String) {
        companion object {
            fun create(): Pkce = fromBytes(ByteArray(32).also { SecureRandom().nextBytes(it) })
            fun fromBytes(b: ByteArray): Pkce {
                val enc = Base64.getUrlEncoder().withoutPadding()
                val verifier = enc.encodeToString(b)
                return Pkce(verifier, enc.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))))
            }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun authUrl(clientId: String, redirect: String, challenge: String, state: String): String =
        "$AUTHORITY/authorize?" + listOf(
            "client_id" to clientId, "response_type" to "code", "redirect_uri" to redirect, "response_mode" to "query",
            "scope" to SCOPE, "code_challenge" to challenge, "code_challenge_method" to "S256", "state" to state,
            "prompt" to "select_account"
        ).joinToString("&") { (k, v) -> "$k=${enc(v)}" }

    /** Legge il ritorno del browser. null = non è il ritorno del login. */
    fun parseRedirect(uri: Uri?, state: String): Result<String>? = parseRedirect(uri?.getQueryParameter("state"), uri?.getQueryParameter("code"), uri?.getQueryParameter("error"), state)

    fun parseRedirect(gotState: String?, code: String?, error: String?, state: String): Result<String>? {
        if (code == null && error == null) return null
        if (gotState != state) return Result.failure(DriveException(DriveError.Service("state diverso")))
        if (error != null) return Result.failure(DriveException(if (error == "access_denied") DriveError.Cancelled else DriveError.Service(error)))
        return if (code.isNullOrEmpty()) null else Result.success(code)
    }

    class Tokens(val access: String, val refresh: String, val expiresAt: Long)

    @Serializable
    private data class TokenAnswer(
        @kotlinx.serialization.SerialName("access_token") val accessToken: String = "",
        @kotlinx.serialization.SerialName("refresh_token") val refreshToken: String = "",
        @kotlinx.serialization.SerialName("expires_in") val expiresIn: Long = 0,
        val error: String = ""
    )

    private suspend fun tokenCall(http: CloudHttp, form: List<Pair<String, String>>, oldRefresh: String, now: () -> Long): Tokens {
        val r = try {
            http.send("$AUTHORITY/token", Method.PostForm(form), null)
        } catch (e: CloudNetException) {
            throw DriveException(DriveError.Network(e.message.orEmpty()))
        }
        if (r.status >= 500 || r.status == 429) throw DriveException(DriveError.Service("HTTP ${r.status}"))
        val a = runCatching { json.decodeFromString(TokenAnswer.serializer(), r.body.toString(Charsets.UTF_8)) }
            .getOrElse { throw DriveException(DriveError.Service("HTTP ${r.status}")) }
        if (!r.ok || a.accessToken.isEmpty()) throw DriveException(DriveError.Unlinked(a.error.ifEmpty { "HTTP ${r.status}" }))
        val refresh = a.refreshToken.ifEmpty { oldRefresh }
        if (refresh.isEmpty()) throw DriveException(DriveError.Service("token di rinnovo mancante"))
        return Tokens(a.accessToken, refresh, now() + (a.expiresIn.coerceIn(60, 24 * 3600) - 60) * 1000)
    }

    suspend fun exchangeCode(http: CloudHttp, clientId: String, code: String, verifier: String, redirect: String, now: () -> Long = System::currentTimeMillis): Tokens =
        tokenCall(http, listOf("client_id" to clientId, "grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier, "scope" to SCOPE), "", now)

    suspend fun refresh(http: CloudHttp, clientId: String, refreshToken: String, now: () -> Long = System::currentTimeMillis): Tokens =
        tokenCall(http, listOf("client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refreshToken, "scope" to SCOPE), refreshToken, now)

    @Serializable
    data class Item(val name: String, val size: Long = 0, val lastModifiedDateTime: String = "")

    @Serializable
    private data class Children(
        val value: List<Item> = emptyList(),
        @kotlinx.serialization.SerialName("@odata.nextLink") val next: String? = null
    )

    /** Cartella delle copie del giorno, dentro la cartella dell'app. */
    const val VERSIONS = "versions"

    private fun graphError(status: Int, body: ByteArray): DriveError {
        val code = runCatching {
            json.parseToJsonElement(body.toString(Charsets.UTF_8)).jsonObject["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content
        }.getOrNull().orEmpty()
        return when {
            status == 401 -> DriveError.Unlinked(code)
            status == 403 && code == "accessDenied" -> DriveError.Unlinked(code)
            status == 507 || code == "quotaLimitReached" || code == "insufficientStorage" -> DriveError.Full
            else -> DriveError.Service(if (code.isEmpty()) "HTTP $status" else "HTTP $status $code")
        }
    }

    fun safeName(name: String) = name.isNotEmpty() && name.length <= 100 && name.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '.' }

    /** Accesso con rinnovo automatico del token. [rotated] = token di rinnovo cambiato, da salvare. */
    class Session(private val http: CloudHttp, private val clientId: String, var tokens: Tokens, private val now: () -> Long = System::currentTimeMillis) {
        var rotated = false
            private set

        private suspend fun renew() {
            val t = refresh(http, clientId, tokens.refresh, now)
            rotated = rotated || t.refresh != tokens.refresh
            tokens = t
        }

        private suspend fun call(url: String, method: Method): Resp {
            if (now() >= tokens.expiresAt) renew()
            repeat(2) { attempt ->
                val r = try {
                    http.send(url, method, tokens.access)
                } catch (e: CloudNetException) {
                    throw DriveException(DriveError.Network(e.message.orEmpty()))
                }
                if (r.status == 401 && attempt == 0) renew() else return r
            }
            error("irraggiungibile")
        }

        /** Percorso dentro la cartella dell'app: "nome" oppure "cartella/nome". */
        private fun path(name: String, folder: String?): String {
            require(safeName(name) && (folder == null || safeName(folder)))
            return if (folder == null) name else "$folder/$name"
        }

        /**
         * Carica un file. In [VERSIONS], se OneDrive risponde 404 perché la cartella non c'è ancora,
         * la crea e riprova una volta.
         */
        suspend fun upload(name: String, body: ByteArray, folder: String? = null) {
            val url = "$APPROOT:/${path(name, folder)}:/content"
            var r = call(url, Method.Put(body))
            if (r.status == 404 && folder != null) {
                createFolder(folder)
                r = call(url, Method.Put(body))
            }
            if (!r.ok) throw DriveException(graphError(r.status, r.body))
        }

        /** Crea una cartella nella cartella dell'app; 409 = c'è già. */
        suspend fun createFolder(folder: String) {
            require(safeName(folder))
            val body = """{"name":"$folder","folder":{},"@microsoft.graph.conflictBehavior":"fail"}""".toByteArray(Charsets.UTF_8)
            val r = call("$APPROOT/children", Method.PostJson(body))
            if (!r.ok && r.status != 409) throw DriveException(graphError(r.status, r.body))
        }

        /** File della cartella dell'app. */
        suspend fun list(): List<Item> = listUrl("$APPROOT/children?\$select=name,size,lastModifiedDateTime&\$top=200", missingIsEmpty = false)

        /** File di una sottocartella, tutte le pagine; cartella che non c'è = nessun file. */
        suspend fun listFolder(folder: String): List<Item> {
            require(safeName(folder))
            return listUrl("$APPROOT:/$folder:/children?\$select=name,size,lastModifiedDateTime&\$top=200", missingIsEmpty = true)
        }

        private suspend fun listUrl(first: String, missingIsEmpty: Boolean): List<Item> {
            val out = ArrayList<Item>()
            var url: String? = first
            var pages = 0
            while (url != null && pages < 100) {
                pages++
                val r = call(url, Method.Get)
                if (r.status == 404 && missingIsEmpty) return emptyList()
                if (!r.ok) throw DriveException(graphError(r.status, r.body))
                val page = runCatching { json.decodeFromString(Children.serializer(), r.body.toString(Charsets.UTF_8)) }
                    .getOrElse { throw DriveException(DriveError.Service("elenco non leggibile")) }
                out += page.value
                // Il token va solo a Graph: un indirizzo diverso non si segue.
                url = page.next?.takeIf { it.startsWith("https://graph.microsoft.com/") }
            }
            return out
        }

        suspend fun download(name: String, folder: String? = null): ByteArray {
            val r = call("$APPROOT:/${path(name, folder)}:/content", Method.Get)
            if (!r.ok) throw DriveException(graphError(r.status, r.body))
            return r.body
        }

        /** Cancella un file; se non c'è già più va bene lo stesso. */
        suspend fun delete(name: String, folder: String? = null) {
            val r = call("$APPROOT:/${path(name, folder)}:", Method.Delete)
            if (!r.ok && r.status != 404) throw DriveException(graphError(r.status, r.body))
        }

        companion object {
            suspend fun resume(http: CloudHttp, clientId: String, refreshToken: String, now: () -> Long = System::currentTimeMillis): Session {
                val t = refresh(http, clientId, refreshToken, now)
                return Session(http, clientId, t, now).also { it.rotated = t.refresh != refreshToken }
            }
        }
    }
}
