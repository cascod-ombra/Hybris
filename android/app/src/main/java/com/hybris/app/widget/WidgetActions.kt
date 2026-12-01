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
    const val ACTION_PLAY_QUEUED = "com.hybris.app.widget.PLAY_QUEUED"
    const val EXTRA_TRACK_ID = "trackId"
    const val EXTRA_INDEX = "index"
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

    /** Un brano in coda toccato nel widget: la riproduzione salta a lui (quello attuale lascia il posto). */
    fun playQueuedIntent(context: Context, index: Int, trackId: String): Intent =
        Intent(ACTION_PLAY_QUEUED)
            .setComponent(ComponentName(context, WidgetControlReceiver::class.java))
            // Un intent diverso per brano: altrimenti Android riusa lo stesso PendingIntent.
            .setData(android.net.Uri.parse("hybris-widget://queue/" + index + "/" + android.net.Uri.encode(trackId)))
            .putExtra(EXTRA_INDEX, index)
            .putExtra(EXTRA_TRACK_ID, trackId)

    fun controlIntent(context: Context, action: String): Intent =
        Intent(action).setComponent(ComponentName(context, WidgetControlReceiver::class.java))
}
