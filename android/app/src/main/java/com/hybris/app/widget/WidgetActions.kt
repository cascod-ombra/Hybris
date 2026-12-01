package com.hybris.app.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import com.hybris.app.player.MusicPlaybackService

/** Gli intent dei tasti del widget. */
object WidgetActions {
    const val ACTION_PAUSE = "com.hybris.app.widget.PAUSE"
    const val ACTION_NEXT = "com.hybris.app.widget.NEXT"
    const val ACTION_PREVIOUS = "com.hybris.app.widget.PREVIOUS"
    const val ACTION_PLAY_RECENT = "com.hybris.app.widget.PLAY_RECENT"
    const val EXTRA_TRACK_ID = "trackId"
    val CONTROLLER_ACTIONS = setOf(ACTION_PAUSE, ACTION_NEXT, ACTION_PREVIOUS)

    /**
     * Play: un tasto multimediale mandato direttamente al servizio, avviato in primo piano come
     * fa la notifica di Media3. Funziona anche ad app chiusa: il servizio riprende l'ultima coda
     * salvata e la fa partire.
     */
    fun playIntent(context: Context): Intent =
        Intent(Intent.ACTION_MEDIA_BUTTON)
            .setComponent(ComponentName(context, MusicPlaybackService::class.java))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))

    /** Un ascoltato di recente toccato nel widget: parte lui, con gli altri recenti dopo. */
    fun playRecentIntent(context: Context, trackId: String): Intent =
        Intent(ACTION_PLAY_RECENT)
            .setComponent(ComponentName(context, WidgetControlReceiver::class.java))
            // Un intent diverso per brano: altrimenti Android riusa lo stesso PendingIntent.
            .setData(android.net.Uri.parse("hybris-widget://recent/" + android.net.Uri.encode(trackId)))
            .putExtra(EXTRA_TRACK_ID, trackId)

    fun controlIntent(context: Context, action: String): Intent =
        Intent(action).setComponent(ComponentName(context, WidgetControlReceiver::class.java))
}
