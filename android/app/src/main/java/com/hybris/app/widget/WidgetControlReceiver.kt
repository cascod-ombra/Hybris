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

    companion object {
        /** Dove sta [trackId] in coda: a [index] se è ancora lì, altrimenti la prima volta che compare. */
        internal fun queueIndex(index: Int, trackId: String, count: Int, idAt: (Int) -> String): Int? = when {
            index in 0 until count && idAt(index) == trackId -> index
            else -> (0 until count).firstOrNull { idAt(it) == trackId }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == WidgetActions.ACTION_PLAY_QUEUED) {
            playQueued(context, intent.getIntExtra(WidgetActions.EXTRA_INDEX, -1), intent.getStringExtra(WidgetActions.EXTRA_TRACK_ID) ?: return)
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
     * Salta a un brano della coda. Funziona anche ad app chiusa: il controller avvia il servizio,
     * che ripristina l'ultima coda salvata (il tocco sul widget permette il primo piano).
     */
    private fun playQueued(context: Context, index: Int, trackId: String) {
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
            // La coda può essere cambiata dopo l'ultimo aggiornamento del widget: conta l'id.
            val at = queueIndex(index, trackId, controller.mediaItemCount) { controller.getMediaItemAt(it).mediaId }
            if (at != null) {
                controller.seekTo(at, 0)
                controller.prepare()
                controller.play()
            }
            Handler(Looper.getMainLooper()).postDelayed({
                controller.release()
                result.finish()
            }, 1500)
        }, ContextCompat.getMainExecutor(app))
    }
}
