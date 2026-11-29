package com.hybris.app.data.cloud

import com.hybris.app.data.backup.BackupSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

/**
 * File del backup su OneDrive, identico a cloud/file.rs di Windows: il formato del backup manuale
 * ("hybris-backup" v1) con solo playlist (e ordine dei brani) e preferiti, più `kind: "onedrive"` e
 * `device`, che i lettori del backup manuale ignorano. Un file per dispositivo.
 */
object CloudFile {
    const val KIND = "onedrive"
    const val PREFIX = "hybris-"
    const val PLATFORM = "android"

    @Serializable
    data class Device(val platform: String = "", val id: String = "", val name: String = "")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; prettyPrint = true }
    private val compact = Json { encodeDefaults = true; explicitNulls = false }

    fun fileName(platform: String, deviceId: String): String =
        PREFIX + platform + "-" + deviceId.filter { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }.take(12).lowercase() + ".json"

    fun isBackupName(name: String) = name.startsWith(PREFIX) && name.endsWith(".json") && OneDrive.safeName(name)

    /** Solo playlist e preferiti, con i brani che servono (senza ultimo ascolto). */
    fun reduce(full: BackupSnapshot): BackupSnapshot {
        val keep = full.playlists.flatMap { it.trackIds }.toMutableSet()
        full.tracks.filter { it.favorite }.forEach { keep += it.id }
        return BackupSnapshot(
            appVersion = full.appVersion,
            exportedAt = full.exportedAt,
            tracks = full.tracks.filter { it.id in keep }.map { it.copy(lastPlayedAt = 0L) },
            playlists = full.playlists
        )
    }

    /** Impronta del contenuto senza data e versione: se non cambia, non si ricarica. */
    fun contentHash(reduced: BackupSnapshot): String {
        val bytes = compact.encodeToString(BackupSnapshot.serializer(), reduced.copy(exportedAt = 0L, appVersion = "")).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun encode(reduced: BackupSnapshot, device: Device): ByteArray {
        val base = json.encodeToJsonElement(BackupSnapshot.serializer(), reduced).jsonObject
        val out = JsonObject(base + mapOf("kind" to JsonPrimitive(KIND), "device" to json.encodeToJsonElement(Device.serializer(), device)))
        return json.encodeToString(JsonObject.serializer(), out).toByteArray(Charsets.UTF_8)
    }

    /** Dispositivo indicato nel file (vuoto per un backup manuale messo a mano nella cartella). */
    fun device(bytes: ByteArray): Device = runCatching {
        val o = json.parseToJsonElement(bytes.toString(Charsets.UTF_8).trimStart('\uFEFF')).jsonObject["device"]
        if (o == null) Device() else json.decodeFromJsonElement(Device.serializer(), o)
    }.getOrDefault(Device())
}
