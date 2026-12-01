package com.hybris.app.data.cloud

import com.hybris.app.data.connect.TokenCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

/**
 * Stato del backup OneDrive sul telefono: cloud/state.json nella cartella privata dell'app.
 * Chiave di licenza e token di rinnovo Microsoft cifrati con una chiave AES del Keystore
 * ([com.hybris.app.data.connect.KeystoreTokenCipher] con un alias suo).
 */
@Serializable
data class CloudState(
    val deviceId: String = "",
    val licenseEnc: String = "",
    val instanceId: String = "",
    val activatedAt: Long = 0,
    val validatedAt: Long = 0,
    val refreshEnc: String = "",
    val linkedAt: Long = 0,
    val lastBackupAt: Long = 0,
    val lastHash: String = "",
    val lastError: String = "",
    val lastErrorAt: Long = 0,
    val auto: Boolean = true,
    /** Login in corso (il processo può essere chiuso mentre si è nel browser). */
    val pendingState: String = "",
    val pendingVerifier: String = "",
    val pendingAt: Long = 0,
    /** Ultimo giorno locale ("YYYY-MM-DD") con la copia del giorno salvata. */
    val versionDay: String = "",
    /** Proposta di ripristino al primo collegamento già fatta su questo dispositivo. */
    val restoreOffered: Boolean = false,
    /**
     * Telefono segnato Pro dalla versione personale (BuildConfig.OWNER_PRO): cifrato col Keystore
     * e legato a [deviceId], quindi non si copia su un altro telefono. Lo legge ogni versione.
     */
    val ownerEnc: String = ""
) {
    val fileName: String get() = CloudFile.fileName(CloudFile.PLATFORM, deviceId)

    companion object {
        const val VALIDATE_EVERY_MS = 7L * 24 * 3600 * 1000
        /** Senza un controllo riuscito da tanto: la licenza è "da ricontrollare" (salvataggio automatico in pausa). */
        const val GRACE_MS = 45L * 24 * 3600 * 1000
        /** Senza un controllo riuscito da tanto: la licenza è scaduta finché un controllo non riesce. */
        const val EXPIRE_MS = 90L * 24 * 3600 * 1000
    }
}

/**
 * Stato della licenza. EXPIRED: il codice resta salvato e si ricontrolla da solo, ma finché un
 * controllo non riesce le funzioni a pagamento sono sospese come senza licenza.
 */
enum class Lic {
    NONE, ACTIVE, STALE, EXPIRED;

    /** Funzioni a pagamento disponibili (backup, ripristino, colori riservati). */
    val usable: Boolean get() = this == ACTIVE || this == STALE
}

/** Offerta di Hybris Pro. */
object ProOffer {
    /** true: per ora tutte le funzioni Pro sono sbloccate per tutti, senza codice. */
    const val FREE = true
}

class CloudStore(
    private val file: File,
    private val cipher: TokenCipher,
    /** Pro gratis per tutti ([ProOffer.FREE]); i test della licenza lo spengono. */
    val free: Boolean = ProOffer.FREE,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    @Volatile var state: CloudState = load()
        private set

    private fun load(): CloudState {
        val s = runCatching { json.decodeFromString(CloudState.serializer(), file.readText()) }.getOrNull() ?: CloudState()
        if (s.deviceId.length == 32 && s.deviceId.all { it in '0'..'9' || it in 'a'..'f' }) return s
        val id = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return s.copy(deviceId = id).also { write(it) }
    }

    private fun write(s: CloudState) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(CloudState.serializer(), s))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    fun update(f: (CloudState) -> CloudState): CloudState = synchronized(lock) {
        val n = f(state)
        if (n != state) {
            state = n
            write(n)
        }
        n
    }

    fun seal(plain: String): String = runCatching { cipher.seal(plain.toByteArray(Charsets.UTF_8)) }.getOrDefault("")

    private fun open(sealed: String): String? =
        sealed.takeIf { it.isNotEmpty() }?.let { cipher.open(it) }?.toString(Charsets.UTF_8)?.takeIf { it.isNotEmpty() }

    fun licenseKey(): String? = open(state.licenseEnc)

    /** Pro senza licenza: segnato dalla versione personale su questo telefono. */
    val owner: Boolean get() = open(state.ownerEnc) == ownerMark()

    private fun ownerMark() = "hybris-owner-pro:${state.deviceId}"

    /** Chiamata dalla versione personale a ogni avvio: scrive solo la prima volta. */
    fun markOwner() {
        if (!owner) update { it.copy(ownerEnc = seal(ownerMark())) }
    }
    fun refreshToken(): String? = open(state.refreshEnc)
    val linked: Boolean get() = refreshToken() != null

    fun lic(now: Long): Lic = if (owner || free) Lic.ACTIVE else codeLic(now)

    /** Stato del solo codice di licenza, senza versione personale né Pro gratis. */
    fun codeLic(now: Long): Lic = when {
        state.instanceId.isEmpty() || licenseKey() == null -> Lic.NONE
        now - state.validatedAt > CloudState.EXPIRE_MS -> Lic.EXPIRED
        now - state.validatedAt > CloudState.GRACE_MS -> Lic.STALE
        else -> Lic.ACTIVE
    }

    fun validationDue(now: Long) = state.instanceId.isNotEmpty() && now - state.validatedAt > CloudState.VALIDATE_EVERY_MS
}
