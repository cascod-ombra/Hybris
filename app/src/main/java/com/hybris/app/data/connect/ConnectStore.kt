package com.hybris.app.data.connect

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** PC abbinato. [tok] è il token cifrato con la chiave del Keystore (mai in chiaro su disco). */
@Serializable
data class PairedPc(
    val pc: String,
    val name: String,
    /** Impronta SHA-256 del certificato del PC (esadecimale): l'unico certificato accettato. */
    val fp: String,
    val tok: String,
    val host: String = "",
    val port: Int = 0,
    /** ID dell'ultima unione applicata davvero ("" = mai). */
    val bid: String = "",
    val gen: Long = -1,
    val pairedAt: Long = 0,
    val lastSync: Long = 0
)

@Serializable
/** [out] = PC scelto per l'audio ("" = questo telefono). */
private data class StoreFile(val dev: String, val pcs: List<PairedPc> = emptyList(), val out: String = "")

/** Cifra e decifra il token; su Android con una chiave AES del Keystore. */
interface TokenCipher {
    fun seal(plain: ByteArray): String
    fun open(sealed: String): ByteArray?
}

class KeystoreTokenCipher(private val alias: String = "hybris_connect_v1") : TokenCipher {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    override fun seal(plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.getEncoder().encodeToString(c.iv + c.doFinal(plain))
    }

    override fun open(sealed: String): ByteArray? = runCatching {
        val raw = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        c.doFinal(raw, 12, raw.size - 12)
    }.getOrNull()
}

/** connect/pcs.json nella cartella privata dell'app. */
class ConnectStore(private val file: File, private val cipher: TokenCipher) {
    private val lock = Any()
    private var data: StoreFile = load()

    private fun load(): StoreFile {
        val s = runCatching { ConnectProtocol.json.decodeFromString(StoreFile.serializer(), file.readText()) }.getOrNull()
        if (s != null && Hex.isHex(s.dev, 32)) {
            return s.copy(pcs = s.pcs.filter { Hex.isHex(it.pc, 32) && Hex.isHex(it.fp, 64) })
        }
        val fresh = StoreFile(dev = Hex.encode(ByteArray(16).also { SecureRandom().nextBytes(it) }))
        save(fresh)
        return fresh
    }

    private fun save(s: StoreFile) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(ConnectProtocol.json.encodeToString(StoreFile.serializer(), s))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    val deviceId: String get() = synchronized(lock) { data.dev }

    fun pcs(): List<PairedPc> = synchronized(lock) { data.pcs }

    fun pc(id: String): PairedPc? = synchronized(lock) { data.pcs.firstOrNull { it.pc == id } }

    fun add(pc: String, name: String, fp: ByteArray, token: ByteArray, host: String, port: Int, now: Long) = synchronized(lock) {
        val p = PairedPc(pc = pc, name = name, fp = Hex.encode(fp), tok = cipher.seal(token), host = host, port = port, pairedAt = now)
        data = data.copy(pcs = data.pcs.filter { it.pc != pc } + p)
        save(data)
        p
    }

    fun update(pc: String, f: (PairedPc) -> PairedPc) = synchronized(lock) {
        data = data.copy(pcs = data.pcs.map { if (it.pc == pc) f(it) else it })
        save(data)
    }

    /** PC su cui suona l'audio, o null per questo telefono. */
    fun output(): String? = synchronized(lock) { data.out.takeIf { o -> o.isNotEmpty() && data.pcs.any { it.pc == o } } }

    fun setOutput(pc: String?) = synchronized(lock) {
        val v = pc.orEmpty()
        if (data.out != v) {
            data = data.copy(out = v)
            save(data)
        }
    }

    fun remove(pc: String) = synchronized(lock) {
        data = data.copy(pcs = data.pcs.filter { it.pc != pc }, out = if (data.out == pc) "" else data.out)
        save(data)
    }

    fun token(p: PairedPc): ByteArray? = cipher.open(p.tok)?.takeIf { it.size == 32 }
}
