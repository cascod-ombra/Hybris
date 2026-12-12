package com.hybris.app.data.cloud

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

/** Stato del backup su cartella sul telefono: cloud/state.json nella cartella privata dell'app. */
@Serializable
data class CloudState(
    val deviceId: String = "",
    /** Cartella scelta (indirizzo SAF) e il suo nome; vuoti = nessuna cartella. */
    val folderUri: String = "",
    val folderName: String = "",
    val linkedAt: Long = 0,
    val lastBackupAt: Long = 0,
    val lastHash: String = "",
    val lastError: String = "",
    val lastErrorAt: Long = 0,
    val auto: Boolean = true,
    /** Ultimo giorno locale ("YYYY-MM-DD") con la copia del giorno salvata. */
    val versionDay: String = "",
    /** Proposta di ripristino alla prima scelta della cartella già fatta su questo dispositivo. */
    val restoreOffered: Boolean = false
) {
    val fileName: String get() = CloudFile.fileName(CloudFile.PLATFORM, deviceId)
}

class CloudStore(private val file: File) {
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

    val linked: Boolean get() = state.folderUri.isNotEmpty()
}
