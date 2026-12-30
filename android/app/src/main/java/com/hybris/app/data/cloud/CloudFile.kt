package com.hybris.app.data.cloud

import com.hybris.app.data.backup.BackupSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Cosa si può scegliere di ripristinare da una copia del backup. */
enum class Part { PLAYLISTS, FAVORITES, HISTORY, SETTINGS }

/**
 * File del backup in cartella, identico a cloud/file.rs di Windows (docs/folder-backup.md): il
 * formato del backup manuale ("hybris-backup" v1) con playlist (e ordine dei brani), preferiti e
 * ascolti, più `kind: "onedrive"` (nome rimasto dalla prima versione, che usava OneDrive: serve ai file già scritti), `device` e `settings`, che i lettori del backup manuale ignorano.
 * Un file per dispositivo e una copia al giorno in versions/.
 */
object CloudFile {
    const val KIND = "onedrive"
    const val PREFIX = "hybris-"
    const val PLATFORM = "android"
    /** Ascolti tenuti nel file: i più recenti. */
    const val MAX_PLAYS = 10_000
    /** Giorni di copie tenuti (oggi compreso). */
    const val KEEP_DAYS = 30

    @Serializable
    data class Device(val platform: String = "", val id: String = "", val name: String = "")

    @Serializable
    data class Settings(
        val theme: String? = null,
        val audioQuality: String? = null,
        // Assente nei vecchi backup. Un elenco vuoto riattiva tutte le sezioni.
        val hiddenHomeSections: Set<String>? = null
    )

    /** Nome di una copia del giorno, letto. [day] è "YYYY-MM-DD". */
    data class Version(val platform: String, val id: String, val day: String)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; prettyPrint = true }
    private val compact = Json { encodeDefaults = true; explicitNulls = false }

    private fun id12(deviceId: String) = deviceId.filter { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }.take(12).lowercase()

    fun fileName(platform: String, deviceId: String): String = PREFIX + platform + "-" + id12(deviceId) + ".json"

    /** hybris-<platform>-<id>-<YYYY-MM-DD>.json, nella cartella versions. */
    fun versionName(platform: String, deviceId: String, day: String): String = PREFIX + platform + "-" + id12(deviceId) + "-" + day + ".json"

    private val VERSION_RE = Regex("""^hybris-([a-z]+)-([0-9a-f]{12})-(\d{4}-\d{2}-\d{2})\.json$""")

    /** null se il nome non è quello di una copia del giorno (o la data non esiste). */
    fun parseVersionName(name: String): Version? {
        val m = VERSION_RE.matchEntire(name) ?: return null
        val (platform, id, day) = m.destructured
        return try {
            LocalDate.parse(day)
            Version(platform, id, day)
        } catch (e: DateTimeParseException) {
            null
        }
    }

    /**
     * Copie del giorno da cancellare: solo quelle di questo dispositivo ([platform], [id12]) con una
     * data prima di oggi − ([keepDays] − 1) che non sono tra le [keepDays] più recenti. Date future (orologio sbagliato), nomi che non si
     * leggono e copie di altri dispositivi non si toccano mai.
     */
    fun toPrune(names: List<String>, platform: String, id12: String, today: LocalDate, keepDays: Int = KEEP_DAYS): List<String> {
        // Si tengono sempre le [keepDays] copie più recenti: se l'orologio va avanti di mesi, la copia
        // con la data sbagliata non fa sparire quelle vere.
        val oldestKept = today.minusDays((keepDays - 1).toLong())
        val id = id12.lowercase()
        return names
            .mapNotNull { n -> parseVersionName(n)?.takeIf { it.platform == platform && it.id == id }?.let { LocalDate.parse(it.day) to n } }
            .sortedWith(compareByDescending<Pair<LocalDate, String>> { it.first }.thenBy { it.second })
            .drop(keepDays)
            .filter { it.first.isBefore(oldestKept) }
            .map { it.second }
    }

    fun isBackupName(name: String) = name.startsWith(PREFIX) && name.endsWith(".json") && Backup.safeName(name)

    /**
     * Playlist, preferiti (con i brani che servono, ultimo ascolto compreso) e gli ultimi
     * [MAX_PLAYS] ascolti, dal più vecchio. Niente tag, testi, artisti seguiti.
     */
    fun reduce(full: BackupSnapshot): BackupSnapshot {
        val keep = full.playlists.flatMap { it.trackIds }.toMutableSet()
        full.tracks.filter { it.favorite }.forEach { keep += it.id }
        return BackupSnapshot(
            appVersion = full.appVersion,
            exportedAt = full.exportedAt,
            tracks = full.tracks.filter { it.id in keep },
            playlists = full.playlists,
            plays = full.plays.sortedBy { it.startedAt }.takeLast(MAX_PLAYS)
        )
    }

    /**
     * Impronta del contenuto senza data, versione, ascolti e ultimo ascolto: se non cambia, il
     * salvataggio automatico non ricarica (ascoltare musica non fa partire invii).
     */
    fun contentHash(reduced: BackupSnapshot): String {
        val bare = reduced.copy(exportedAt = 0L, appVersion = "", plays = emptyList(), tracks = reduced.tracks.map { it.copy(lastPlayedAt = 0L) })
        val bytes = compact.encodeToString(BackupSnapshot.serializer(), bare).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun encode(reduced: BackupSnapshot, device: Device, settings: Settings? = null): ByteArray {
        val base = json.encodeToJsonElement(BackupSnapshot.serializer(), reduced).jsonObject
        val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("kind", JsonPrimitive(KIND))
            put("device", json.encodeToJsonElement(Device.serializer(), device))
            if (settings != null) put("settings", json.encodeToJsonElement(Settings.serializer(), settings))
        }
        return json.encodeToString(JsonObject.serializer(), JsonObject(base + extra)).toByteArray(Charsets.UTF_8)
    }

    private fun field(bytes: ByteArray, key: String) = runCatching {
        json.parseToJsonElement(bytes.toString(Charsets.UTF_8).trimStart('﻿')).jsonObject[key]
    }.getOrNull()

    /** Dispositivo indicato nel file (vuoto per un backup manuale messo a mano nella cartella). */
    fun device(bytes: ByteArray): Device = runCatching {
        field(bytes, "device")?.let { json.decodeFromJsonElement(Device.serializer(), it) } ?: Device()
    }.getOrDefault(Device())

    /** Impostazioni del file; null se il file non le ha (scritto prima delle copie del giorno). */
    fun settings(bytes: ByteArray): Settings? = runCatching {
        field(bytes, "settings")?.let { json.decodeFromJsonElement(Settings.serializer(), it) }
    }.getOrNull()

    /**
     * Riduce una copia alle parti scelte, prima del solito piano di importazione che aggiunge e basta:
     * senza playlist niente playlist; senza preferiti nessun brano è preferito; senza cronologia
     * niente ascolti né ultimo ascolto. Restano solo i brani delle playlist tenute e, se tenuti, i
     * preferiti: un brano non entra in libreria solo perché è stato ascoltato.
     * Le impostazioni ([Part.SETTINGS]) non sono nel BackupSnapshot: le applica chi ripristina.
     */
    fun select(s: BackupSnapshot, parts: Set<Part>): BackupSnapshot {
        val playlists = if (Part.PLAYLISTS in parts) s.playlists else emptyList()
        val favorites = Part.FAVORITES in parts
        val history = Part.HISTORY in parts
        val inPlaylists = playlists.flatMap { it.trackIds }.toSet()
        val tracks = s.tracks
            .map { t ->
                var x = t
                if (!favorites) x = x.copy(favorite = false, favoriteAt = 0L)
                if (!history) x = x.copy(lastPlayedAt = 0L)
                x
            }
            .filter { it.id in inPlaylists || (favorites && it.favorite) }
        return s.copy(tracks = tracks, playlists = playlists, plays = if (history) s.plays else emptyList())
    }
}
