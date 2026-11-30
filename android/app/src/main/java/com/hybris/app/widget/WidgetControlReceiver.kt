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
}
