package com.hybris.app.player

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.hybris.app.model.AudioQuality
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Ultima coda e posizione, per riprendere l'ascolto quando Android ha fermato il servizio
 * (limiti sui servizi in background, processo congelato o ucciso).
 *
 * La coda cambia di rado ed è scritta su file solo quando cambia; la posizione è un valore
 * piccolo e va nelle SharedPreferences, così salvarla spesso costa poco.
 */
class PlaybackStateStore(context: Context) {

    data class Snapshot(
        val items: List<MediaItem>,
        val index: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val repeatMode: Int
    )

    private val queueFile = File(context.filesDir, "last_queue.json")
    private val prefs = context.getSharedPreferences("playback_state", Context.MODE_PRIVATE)

    fun saveQueue(items: List<MediaItem>) {
        if (items.isEmpty()) {
            queueFile.delete()
            return
        }
        val array = JSONArray()
        items.forEach { item ->
            val meta = item.mediaMetadata
            array.put(
                JSONObject()
                    .put("id", item.mediaId)
                    .put("uri", item.localConfiguration?.uri?.toString() ?: "")
                    .put("title", meta.title?.toString() ?: "")
                    .put("artist", meta.artist?.toString() ?: "")
                    .put("art", meta.artworkUri?.toString() ?: "")
                    .put("source", meta.extras?.getString(EXTRA_SOURCE) ?: "")
                    .put("duration", meta.extras?.getLong(EXTRA_DURATION) ?: 0L)
                    .put("main", meta.extras?.getString(EXTRA_MAIN_ARTIST) ?: "")
                    .put("rec", meta.extras?.getBoolean(EXTRA_RECOMMENDED) ?: false)
                    .put("norec", meta.extras?.getBoolean(EXTRA_NO_RECOMMENDATIONS) ?: false)
                    .put("hist", meta.extras?.getBoolean(EXTRA_HISTORY) ?: false)
                    .put(
                        "orig",
                        meta.extras?.takeIf { it.containsKey(EXTRA_ORIGINAL_INDEX) }
                            ?.getInt(EXTRA_ORIGINAL_INDEX) ?: NO_ORIGINAL_INDEX
                    )
            )
        }
        val tmp = File(queueFile.parentFile, queueFile.name + ".tmp")
        tmp.writeText(array.toString())
        tmp.renameTo(queueFile)
    }

    fun savePosition(index: Int, positionMs: Long, shuffle: Boolean, repeatMode: Int) {
        prefs.edit()
            .putInt(KEY_INDEX, index)
            .putLong(KEY_POSITION, positionMs.coerceAtLeast(0L))
            .putBoolean(KEY_SHUFFLE, shuffle)
            .putInt(KEY_REPEAT, repeatMode)
            .apply()
    }

    fun load(): Snapshot? {
        val array = runCatching { JSONArray(queueFile.readText()) }.getOrNull() ?: return null
        val items = (0 until array.length()).mapNotNull { i ->
            runCatching { array.getJSONObject(i).toMediaItem() }.getOrNull()
        }
        if (items.isEmpty()) return null
        return Snapshot(
            items = items,
            index = prefs.getInt(KEY_INDEX, 0).coerceIn(0, items.lastIndex),
            positionMs = prefs.getLong(KEY_POSITION, 0L).coerceAtLeast(0L),
            shuffle = prefs.getBoolean(KEY_SHUFFLE, false),
            repeatMode = prefs.getInt(KEY_REPEAT, Player.REPEAT_MODE_OFF)
        )
    }

    private fun JSONObject.toMediaItem(): MediaItem {
        val id = getString("id")
        val stored = optString("uri").takeIf { it.isNotBlank() }?.let(Uri::parse)
        // Un file offline può essere stato cancellato nel frattempo: si torna allo streaming.
        val uri = when {
            stored == null -> AudioCacheProvider.buildUri(id, AudioQuality.HIGH)
            stored.scheme == "file" && File(stored.path ?: "").let { !it.exists() || it.length() == 0L } ->
                AudioCacheProvider.buildUri(id, AudioQuality.HIGH)
            else -> stored
        }
        val extras = Bundle().apply {
            putString(EXTRA_SOURCE, optString("source").ifBlank { "Hybris" })
            putLong(EXTRA_DURATION, optLong("duration"))
            putString(EXTRA_MAIN_ARTIST, optString("main"))
            putBoolean(EXTRA_RECOMMENDED, optBoolean("rec"))
            if (optBoolean("norec")) putBoolean(EXTRA_NO_RECOMMENDATIONS, true)
            if (optBoolean("hist")) putBoolean(EXTRA_HISTORY, true)
            val orig = optInt("orig", NO_ORIGINAL_INDEX)
            if (orig != NO_ORIGINAL_INDEX) putInt(EXTRA_ORIGINAL_INDEX, orig)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(optString("title"))
            .setArtist(optString("artist"))
            .setArtworkUri(optString("art").takeIf { it.isNotBlank() }?.let(Uri::parse))
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        const val EXTRA_SOURCE = "hybris_source"
        const val EXTRA_DURATION = "hybris_duration"
        const val EXTRA_MAIN_ARTIST = "hybris_main_artist"
        const val EXTRA_RECOMMENDED = "hybris_recommended"
        /** Coda nata da una lista filtrata per tag: lo shuffle intelligente non aggiunge consigli. */
        const val EXTRA_NO_RECOMMENDATIONS = "hybris_no_recommendations"
        /** Posizione nella coda originale; presente solo con lo shuffle intelligente attivo. */
        const val EXTRA_ORIGINAL_INDEX = "hybris_original_index"
        /**
         * Brano già sentito portato dalla coda precedente (1.23): sta prima del primo brano della
         * nuova coda, così "Precedente" ci torna. Si toglie quando la coda diventa casuale o ripetuta.
         */
        const val EXTRA_HISTORY = "hybris_history"
        private const val NO_ORIGINAL_INDEX = -2
        private const val KEY_INDEX = "index"
        private const val KEY_POSITION = "position"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "repeat"
    }
}
