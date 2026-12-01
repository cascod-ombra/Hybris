package com.hybris.app.widget

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.hybris.app.player.MusicPlaybackService

/**
 * Pausa, precedente e successivo dal widget. Passano da un MediaController come l'app:
 * il servizio è già attivo (il widget mostra questi tasti solo allora), quindi non serve
 * avviarlo in primo piano. Il Play invece avvia il servizio (vedi [WidgetActions]).
 */
class WidgetControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == WidgetActions.ACTION_PLAY_RECENT) {
            playRecent(context, intent.getStringExtra(WidgetActions.EXTRA_TRACK_ID) ?: return)
            return
        }
        if (action !in WidgetActions.CONTROLLER_ACTIONS) return
        if (NowPlayingWidgetState.source.value !is NowPlayingWidgetState.Source.Live) return
        val app = context.applicationContext
        val result = goAsync()
        val token = SessionToken(app, ComponentName(app, MusicPlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val controller = runCatching { future.get() }.getOrNull()
            if (controller == null) {
                result.finish()
                return@addListener
            }
            when (action) {
                WidgetActions.ACTION_PAUSE -> controller.pause()
                WidgetActions.ACTION_NEXT -> controller.seekToNext()
                WidgetActions.ACTION_PREVIOUS -> controller.seekToPrevious()
            }
            // Si lascia al comando il tempo di arrivare alla sessione prima di staccarsi.
            Handler(Looper.getMainLooper()).postDelayed({
                controller.release()
                result.finish()
            }, 500)
        }, ContextCompat.getMainExecutor(app))
    }

    /**
     * Fa partire un ascoltato di recente: lo chiede alla sessione come fa Android Auto
     * ("item/recent/<id>"), che mette in coda tutti i recenti partendo da lui. Funziona anche ad
     * app chiusa: il controller avvia il servizio (il tocco sul widget permette il primo piano).
     */
    private fun playRecent(context: Context, trackId: String) {
        val app = context.applicationContext
        val result = goAsync()
        val token = SessionToken(app, ComponentName(app, MusicPlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val controller = runCatching { future.get() }.getOrNull()
            if (controller == null) {
                result.finish()
                return@addListener
            }
            val id = com.hybris.app.player.LibraryIds.item(com.hybris.app.player.LibraryIds.TrackList.Recent, trackId)
            controller.setMediaItem(androidx.media3.common.MediaItem.Builder().setMediaId(id).build())
            controller.prepare()
            controller.play()
            Handler(Looper.getMainLooper()).postDelayed({
                controller.release()
                result.finish()
            }, 1500)
        }, ContextCompat.getMainExecutor(app))
    }
}
