package com.hybris.app.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Ascolta il player del servizio e tiene aggiornato il widget. Non comanda nulla:
 * legge soltanto, così la logica di riproduzione resta quella del servizio.
 */
class WidgetUpdater(
    private val context: Context,
    private val player: Player,
    private val scope: CoroutineScope
) : Player.Listener {

    private var pending: Job? = null

    fun start() {
        player.addListener(this)
        publish()
    }

    /** Il servizio si chiude: il widget torna all'ultima coda salvata. */
    fun stop(appScope: CoroutineScope) {
        player.removeListener(this)
        pending?.cancel()
        NowPlayingWidgetState.clear()
        val app = context.applicationContext
        appScope.launch { runCatching { HybrisWidget().updateAll(app) } }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED
            )
        ) publish()
    }

    private fun publish() {
        val item = player.currentMediaItem
        NowPlayingWidgetState.publish(
            item?.let {
                val meta = player.mediaMetadata
                NowPlaying(
                    title = meta.title?.toString().orEmpty().ifBlank { it.mediaMetadata.title?.toString().orEmpty() },
                    artist = meta.artist?.toString().orEmpty().ifBlank { it.mediaMetadata.artist?.toString().orEmpty() },
                    artworkUrl = (meta.artworkUri ?: it.mediaMetadata.artworkUri)?.toString(),
                    isPlaying = player.playWhenReady,
                    hasPrevious = true, // "Precedente" riavvolge anche il primo brano
                    hasNext = player.hasNextMediaItem(),
                    live = true,
                    trackId = it.mediaId.takeIf { id -> id.isNotBlank() }
                )
            }
        )
        // Più eventi di fila (cambio brano + metadati): un solo aggiornamento dei RemoteViews.
        pending?.cancel()
        pending = scope.launch {
            delay(150)
            runCatching { HybrisWidget().updateAll(context) }
        }
    }
}
