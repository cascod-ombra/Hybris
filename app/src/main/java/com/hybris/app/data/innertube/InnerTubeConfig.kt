package com.hybris.app.data.innertube

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hybris.app.player.PlaybackDiagnostics
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Parametri testuali di un client InnerTube. Sono gli unici valori che possono arrivare
 * da remoto: nessun codice, solo stringhe e numeri validati da [InnerTubeConfigValidator].
 *
 * [clientId] è il numero dell'header X-YouTube-Client-Name; [context] sono i campi extra
 * del contesto (dispositivo, sistema operativo…): così un client nuovo si aggiunge
 * pubblicando un file, senza aggiornare l'app.
 */
@Serializable
data class InnerTubeClientConfig(
    val clientName: String,
    val clientVersion: String,
    val apiKey: String = "",
    val userAgent: String,
    val baseUrl: String,
    val clientId: String = "",
    val context: Map<String, JsonPrimitive> = emptyMap()
)

/**
 * Contenuto di config.json: `players` è la catena di client che estraggono i flussi audio
 * (provati in ordine), `player` il primo (lo leggono le app fino alla 1.03), `music` fa
 * ricerca e pagine di YouTube Music. Un campo mancante o non valido ricade sul valore integrato.
 */
@Serializable
data class InnerTubeConfig(
    val player: InnerTubeClientConfig = InnerTubeDefaults.PLAYER,
    val music: InnerTubeClientConfig = InnerTubeDefaults.MUSIC,
    val players: List<InnerTubeClientConfig> = emptyList()
) {
    /**
     * Client da provare per l'audio: quelli pubblicati e, in coda come riserva, quelli
     * integrati che il file non nomina. Un solo client per nome.
     */
    val playerChain: List<InnerTubeClientConfig>
        get() = InnerTubeDefaults.opusFirst((players.ifEmpty { listOf(player) } + InnerTubeDefaults.PLAYERS).distinctBy { it.clientName })
}

object InnerTubeDefaults {
    /**
     * visionOS restituisce URL audio diretti, senza firma cifrata né parametro "n":
     * per riprodurli non serve eseguire il JavaScript del player di YouTube.
     */
    val PLAYER = InnerTubeClientConfig(
        clientName = "VISIONOS",
        clientVersion = "1.04",
        apiKey = "",
        userAgent = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; IT)",
        baseUrl = "https://youtubei.googleapis.com/youtubei/v1/",
        clientId = "101",
        context = ctx(
            "clientScreen" to "WATCH", "platform" to "MOBILE", "deviceMake" to "Apple",
            "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.6.0.23O770"
        )
    )

    /** Riserve provate il 26/11/2026 scaricando davvero l'audio; valori presi da yt-dlp 2026.11.23. */
    internal val IOS_PRODUCER = InnerTubeClientConfig(
        clientName = "IOS_PRODUCER",
        clientVersion = "0.147.945",
        userAgent = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        baseUrl = "https://www.youtube.com/youtubei/v1/",
        clientId = "92",
        context = ctx(
            "deviceMake" to "Apple", "deviceModel" to "iPhone16,2",
            "userAgent" to "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "osName" to "iPhone", "osVersion" to "18.3.2.22D82"
        )
    )

    internal val ANDROID_VR = InnerTubeClientConfig(
        clientName = "ANDROID_VR",
        clientVersion = "1.65.10",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        baseUrl = "https://www.youtube.com/youtubei/v1/",
        clientId = "28",
        context = ctx(
            "deviceMake" to "Oculus", "deviceModel" to "Quest 3", "androidSdkVersion" to 32,
            "userAgent" to "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            "osName" to "Android", "osVersion" to "12L"
        )
    )

    /** Catena integrata, usata quando il file remoto non c'è o non nomina un client. */
    val PLAYERS by lazy { listOf(PLAYER, ANDROID_VR, IOS_PRODUCER) }

    /**
     * Client che danno solo AAC (misurato il 2026-11-28: IOS_PRODUCER non offre l'Opus 251,
     * VISIONOS e ANDROID_VR sì). Vanno in fondo alla catena, qualunque ordine pubblichi il
     * file remoto: si chiedono solo se gli altri non rispondono.
     */
    val AAC_ONLY = setOf("IOS_PRODUCER")

    /** Stesso ordine, ma i client [AAC_ONLY] in coda (ordinamento stabile). */
    fun opusFirst(chain: List<InnerTubeClientConfig>): List<InnerTubeClientConfig> =
        chain.sortedBy { it.clientName in AAC_ONLY }

    private fun ctx(vararg pairs: Pair<String, Any>): Map<String, JsonPrimitive> =
        pairs.associate { (k, v) -> k to if (v is Int) JsonPrimitive(v) else JsonPrimitive(v.toString()) }

    val MUSIC = InnerTubeClientConfig(
        clientName = "WEB_REMIX",
        clientVersion = "1.20260804.16.00",
        apiKey = "",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
        baseUrl = "https://music.youtube.com/youtubei/v1/"
    )

    val CONFIG = InnerTubeConfig(PLAYER, MUSIC)
}

/**
 * Validazione rigorosa: host nella whitelist dei domini ufficiali YouTube/Google, solo
 * HTTPS, e ogni stringa deve rispettare un'espressione regolare con caratteri ammessi.
 */
object InnerTubeConfigValidator {

    val ALLOWED_HOSTS = setOf(
        "youtubei.googleapis.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtube.com"
    )

    private val clientNameRegex = Regex("^[A-Z][A-Z0-9_]{1,39}$")
    private val clientVersionRegex = Regex("^[0-9]{1,4}(\\.[0-9]{1,10}){1,4}$")
    private val apiKeyRegex = Regex("^([A-Za-z0-9_-]{20,64})?$")
    private val userAgentRegex = Regex("^[A-Za-z0-9 ._,;:/()+-]{8,256}$")
    private val basePathRegex = Regex("^/youtubei/v1/?$")
    private val clientIdRegex = Regex("^([0-9]{1,4})?$")
    private val contextKeyRegex = Regex("^[a-zA-Z][a-zA-Z0-9]{1,39}$")
    private val contextValueRegex = Regex("^[A-Za-z0-9 ._,;:/()+-]{0,256}$")
    private val contextIntRegex = Regex("^[0-9]{1,10}$")

    /** Campi del contesto che decide l'app: da remoto non si possono sovrascrivere. */
    private val RESERVED_CONTEXT_KEYS = setOf("clientName", "clientVersion", "hl", "gl", "visitorData")
    private const val MAX_CONTEXT_FIELDS = 16
    const val MAX_PLAYERS = 6

    /** Elenco degli errori; vuoto se la configurazione è valida. */
    fun errors(c: InnerTubeClientConfig): List<String> = buildList {
        if (!clientNameRegex.matches(c.clientName)) add("clientName non valido")
        if (!clientVersionRegex.matches(c.clientVersion)) add("clientVersion non valida")
        if (!apiKeyRegex.matches(c.apiKey)) add("apiKey non valida")
        if (!userAgentRegex.matches(c.userAgent)) add("userAgent non valido")
        if (!clientIdRegex.matches(c.clientId)) add("clientId non valido")
        if (c.context.size > MAX_CONTEXT_FIELDS) add("troppi campi nel contesto")
        c.context.forEach { (k, v) ->
            if (!contextKeyRegex.matches(k) || k in RESERVED_CONTEXT_KEYS) add("campo del contesto $k non ammesso")
            else if (!contextValueOk(v)) add("valore del campo $k non ammesso")
        }
        val uri = runCatching { URI(c.baseUrl) }.getOrNull()
        when {
            uri == null -> add("baseUrl non valido")
            uri.scheme != "https" -> add("baseUrl non HTTPS")
            uri.host?.lowercase() !in ALLOWED_HOSTS -> add("host ${uri.host} non ammesso")
            uri.port != -1 && uri.port != 443 -> add("porta non ammessa")
            uri.userInfo != null || uri.query != null || uri.fragment != null -> add("baseUrl con parti non ammesse")
            !basePathRegex.matches(uri.path.orEmpty()) -> add("percorso baseUrl non ammesso")
        }
    }

    /** Solo testo "sicuro" o interi da 0 a un miliardo: niente booleani, null o decimali. */
    private fun contextValueOk(v: JsonPrimitive): Boolean = when {
        v.isString -> contextValueRegex.matches(v.content)
        v.booleanOrNull != null -> false
        else -> contextIntRegex.matches(v.content) && (v.longOrNull ?: -1L) in 0L..1_000_000_000L
    }

    fun isValid(c: InnerTubeClientConfig) = errors(c).isEmpty()

    /** Normalizza baseUrl con la barra finale, così si può concatenare l'endpoint. */
    fun normalized(c: InnerTubeClientConfig) =
        if (c.baseUrl.endsWith("/")) c else c.copy(baseUrl = c.baseUrl + "/")

    /**
     * Interpreta config.json: accetta solo i client validi, gli altri restano quelli integrati.
     * Restituisce null se il file non è JSON o se nessun client è valido.
     */
    fun parse(text: String, json: Json): InnerTubeConfig? {
        if (text.length > MAX_CONFIG_CHARS) return null
        val parsed = runCatching { json.decodeFromString(RemoteFile.serializer(), text) }.getOrNull() ?: return null
        val players = parsed.players.orEmpty().take(MAX_PLAYERS).filter(::isValid).map(::normalized)
        val player = parsed.player?.takeIf(::isValid)?.let(::normalized) ?: players.firstOrNull()
        val music = parsed.music?.takeIf(::isValid)?.let(::normalized)
        if (player == null && music == null) return null
        return InnerTubeConfig(player ?: InnerTubeDefaults.PLAYER, music ?: InnerTubeDefaults.MUSIC, players)
    }

    /**
     * Contenuto firmato: come [parse] ma con `issuedAt` (secondi) obbligatorio e positivo,
     * che serve a rifiutare file vecchi riproposti al posto di quelli nuovi.
     */
    fun parsePayload(text: String, json: Json): SignedConfig? {
        if (text.length > MAX_CONFIG_CHARS) return null
        val issuedAt = runCatching { json.decodeFromString(RemoteFile.serializer(), text).issuedAt }.getOrNull() ?: return null
        if (issuedAt <= 0L) return null
        val config = parse(text, json) ?: return null
        return SignedConfig(issuedAt, config)
    }

    @Serializable
    private data class RemoteFile(
        val issuedAt: Long = 0L,
        val player: InnerTubeClientConfig? = null,
        val music: InnerTubeClientConfig? = null,
        val players: List<InnerTubeClientConfig>? = null
    )

    private const val MAX_CONFIG_CHARS = 32_768
}

/** Configurazione con la data di emissione (secondi) presa dal contenuto firmato. */
data class SignedConfig(val issuedAt: Long, val config: InnerTubeConfig)

/**
 * config.json è una busta `{"payload": base64(JSON), "signature": base64(DER)}` firmata con
 * ECDSA P-256 + SHA-256. La chiave privata resta sul PC di chi pubblica; nell'app c'è solo
 * quella pubblica. Un file modificato o firmato da altri viene scartato prima di leggerne
 * il contenuto.
 */
object InnerTubeConfigSignature {
    private const val MAX_ENVELOPE_CHARS = 65_536

    @Serializable
    private data class Envelope(val payload: String, val signature: String)

    /** Chiave pubblica X.509 in base64; null se manca o non è una chiave EC P-256. */
    fun decodePublicKey(base64: String): PublicKey? {
        if (base64.isBlank()) return null
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())))
            key.takeIf { (it as? ECPublicKey)?.params?.curve?.field?.fieldSize == 256 }
        }.getOrNull()
    }

    /** Testo del payload se la firma è valida, altrimenti null. */
    fun open(text: String, json: Json, key: PublicKey): String? {
        if (text.length > MAX_ENVELOPE_CHARS) return null
        val envelope = runCatching { json.decodeFromString(Envelope.serializer(), text) }.getOrNull() ?: return null
        val payload = runCatching { Base64.getDecoder().decode(envelope.payload) }.getOrNull() ?: return null
        val signature = runCatching { Base64.getDecoder().decode(envelope.signature) }.getOrNull() ?: return null
        val ok = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(payload)
                verify(signature)
            }
        }.getOrDefault(false)
        return if (ok) String(payload, Charsets.UTF_8) else null
    }
}

/** Quale client ha dato l'esito: "player" (flussi audio) o "music" (ricerca e pagine). */
enum class InnerTubeRole { PLAYER, MUSIC }

/**
 * Stato salvato della configurazione remota. Una configurazione nuova è "in prova" finché
 * player e music non hanno funzionato almeno una volta ciascuno; se in prova fallisce su
 * [ConfigHealth.FAILURES_FOR_ROLLBACK] brani diversi (o richieste music), si torna alla
 * precedente e quella nuova non viene più accettata.
 */
@Serializable
data class ConfigState(
    val active: String? = null,
    val activeIssuedAt: Long = 0L,
    val fallback: String? = null,
    val fallbackIssuedAt: Long = 0L,
    val playerConfirmed: Boolean = true,
    val musicConfirmed: Boolean = true,
    val playerFailures: List<String> = emptyList(),
    val musicFailures: Int = 0,
    val rejected: List<Long> = emptyList()
) {
    val onTrial: Boolean get() = active != null && !(playerConfirmed && musicConfirmed)
}

/** Regole pure (senza Android) per accettare, confermare o scartare una configurazione. */
object ConfigHealth {
    const val FAILURES_FOR_ROLLBACK = 3
    private const val MAX_REJECTED = 20

    /** Una configurazione è accettata solo se più recente dell'attiva e di quelle scartate. */
    fun accept(s: ConfigState, issuedAt: Long, payload: String): ConfigState? {
        val floor = maxOf(s.activeIssuedAt, s.rejected.maxOrNull() ?: 0L)
        if (issuedAt <= floor) return null
        // Se l'attiva era ancora in prova non è mai stata confermata: il ritorno resta alla precedente.
        val keepOld = s.onTrial
        return ConfigState(
            active = payload,
            activeIssuedAt = issuedAt,
            fallback = if (keepOld) s.fallback else s.active,
            fallbackIssuedAt = if (keepOld) s.fallbackIssuedAt else s.activeIssuedAt,
            playerConfirmed = false,
            musicConfirmed = false,
            rejected = s.rejected
        )
    }

    fun success(s: ConfigState, role: InnerTubeRole): ConfigState = when (role) {
        InnerTubeRole.PLAYER ->
            if (s.playerConfirmed) s else s.copy(playerConfirmed = true, playerFailures = emptyList())
        InnerTubeRole.MUSIC ->
            if (s.musicConfirmed) s else s.copy(musicConfirmed = true, musicFailures = 0)
    }

    /**
     * Conta un fallimento "di configurazione" (brano rifiutato, HTTP 4xx), mai gli errori di
     * rete. Restituisce il nuovo stato e true se ha fatto tornare alla configurazione precedente.
     */
    fun failure(s: ConfigState, role: InnerTubeRole, key: String): Pair<ConfigState, Boolean> {
        if (s.active == null) return s to false
        val next = when (role) {
            InnerTubeRole.PLAYER -> {
                if (s.playerConfirmed || key in s.playerFailures) return s to false
                s.copy(playerFailures = s.playerFailures + key)
            }
            InnerTubeRole.MUSIC -> {
                if (s.musicConfirmed) return s to false
                s.copy(musicFailures = s.musicFailures + 1)
            }
        }
        if (next.playerFailures.size < FAILURES_FOR_ROLLBACK && next.musicFailures < FAILURES_FOR_ROLLBACK) return next to false
        return ConfigState(
            active = s.fallback,
            activeIssuedAt = s.fallbackIssuedAt,
            rejected = (s.rejected + s.activeIssuedAt).takeLast(MAX_REJECTED)
        ) to true
    }
}

private val Context.innerTubeStore by preferencesDataStore(name = "innertube_config")

/**
 * Configurazione attiva: integrata → salvata (se valida) → aggiornata da remoto in background.
 * Da remoto arriva solo un file firmato con la chiave di [publicKeyBase64]; ogni valore letto
 * dal disco viene validato di nuovo prima dell'uso.
 */
class InnerTubeConfigRepository(
    private val context: Context,
    private val json: Json,
    private val configUrl: String,
    publicKeyBase64: String
) {
    private val keyState = stringPreferencesKey("state_json")
    private val keyFetchedAt = longPreferencesKey("fetched_at")
    private val publicKey = InnerTubeConfigSignature.decodePublicKey(publicKeyBase64)
    private val mutex = Mutex()
    @Volatile private var state = ConfigState()

    @Volatile
    var current: InnerTubeConfig = InnerTubeDefaults.CONFIG
        private set

    /** Data di emissione della configurazione in uso (0 = parametri integrati). */
    val activeIssuedAt: Long get() = state.activeIssuedAt

    private fun configOf(payload: String?): InnerTubeConfig =
        payload?.let { InnerTubeConfigValidator.parsePayload(it, json)?.config } ?: InnerTubeDefaults.CONFIG

    /** Carica la configurazione salvata. Va chiamata una volta, fuori dal thread UI. */
    suspend fun loadSaved() = mutex.withLock {
        val saved = context.innerTubeStore.data.first()[keyState] ?: return@withLock
        val s = runCatching { json.decodeFromString(ConfigState.serializer(), saved) }.getOrNull() ?: return@withLock
        state = s
        current = configOf(s.active)
    }

    private suspend fun save(s: ConfigState, fetched: Boolean = false) {
        state = s
        current = configOf(s.active)
        context.innerTubeStore.edit {
            it[keyState] = json.encodeToString(ConfigState.serializer(), s)
            if (fetched) it[keyFetchedAt] = System.currentTimeMillis()
        }
    }

    /**
     * Scarica config.json (solo HTTPS) e lo usa solo se la firma è valida, i campi passano la
     * validazione ed è più recente di quello in uso. Altrimenti resta la configurazione attuale.
     */
    suspend fun refresh(http: HttpClient): Boolean {
        if (configUrl.isBlank()) {
            PlaybackDiagnostics.log("Config InnerTube: nessun URL remoto, uso i parametri integrati")
            return false
        }
        if (!configUrl.startsWith("https://")) {
            PlaybackDiagnostics.log("Config InnerTube: URL remoto non HTTPS, ignorato")
            return false
        }
        val key = publicKey ?: run {
            PlaybackDiagnostics.log("Config InnerTube: chiave pubblica assente o non valida, file remoto ignorato")
            return false
        }
        return try {
            val response = http.get(configUrl)
            if (!response.status.isSuccess()) {
                PlaybackDiagnostics.log("Config InnerTube: HTTP ${response.status.value}, uso i parametri attuali")
                return false
            }
            apply(response.bodyAsText(), key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PlaybackDiagnostics.log("Config InnerTube non scaricata (${e.javaClass.simpleName}), uso i parametri attuali")
            false
        }
    }

    private suspend fun apply(text: String, key: PublicKey): Boolean = mutex.withLock {
        val payload = InnerTubeConfigSignature.open(text, json, key) ?: run {
            PlaybackDiagnostics.log("Config InnerTube: firma mancante o non valida, file ignorato")
            return@withLock false
        }
        val signed = InnerTubeConfigValidator.parsePayload(payload, json) ?: run {
            PlaybackDiagnostics.log("Config InnerTube: firma valida ma contenuto non valido, file ignorato")
            return@withLock false
        }
        if (signed.issuedAt == state.activeIssuedAt) return@withLock false
        val next = ConfigHealth.accept(state, signed.issuedAt, payload) ?: run {
            PlaybackDiagnostics.log("Config InnerTube: file del ${signed.issuedAt} più vecchio o già scartato, ignorato")
            return@withLock false
        }
        save(next, fetched = true)
        val c = signed.config
        val chain = c.playerChain.joinToString(" > ") { "${it.clientName} ${it.clientVersion}" }
        PlaybackDiagnostics.log("Config InnerTube aggiornata (${signed.issuedAt}, in prova): player $chain, music ${c.music.clientVersion}")
        true
    }

    /** Il client [role] ha funzionato con la configurazione attiva. */
    suspend fun reportSuccess(role: InnerTubeRole) {
        val s = state
        if (!s.onTrial || ConfigHealth.success(s, role) === s) return
        mutex.withLock {
            val before = state
            val next = ConfigHealth.success(before, role)
            if (next === before) return@withLock
            save(next)
            if (!next.onTrial) PlaybackDiagnostics.log("Config InnerTube ${next.activeIssuedAt} confermata: funziona")
        }
    }

    /** Il client [role] è stato rifiutato da YouTube ([key]: brano o richiesta). */
    suspend fun reportFailure(role: InnerTubeRole, key: String) {
        if (!state.onTrial) return
        mutex.withLock {
            val before = state
            val (next, rolledBack) = ConfigHealth.failure(before, role, key)
            if (next === before) return@withLock
            save(next)
            if (rolledBack) {
                val target = if (next.active == null) "parametri integrati" else "configurazione ${next.activeIssuedAt}"
                PlaybackDiagnostics.log("Config InnerTube ${before.activeIssuedAt} scartata dopo ${ConfigHealth.FAILURES_FOR_ROLLBACK} errori: torno a $target")
            }
        }
    }
}
