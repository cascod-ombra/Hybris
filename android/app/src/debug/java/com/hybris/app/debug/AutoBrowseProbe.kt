package com.hybris.app.debug

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionToken
import com.hybris.app.player.MusicPlaybackService

/**
 * Solo debug. Sfoglia la libreria del servizio come farebbe Android Auto e scrive l'albero nel
 * logcat (tag HybrisAuto). Senza Desktop Head Unit è il modo di provare la parte per l'auto:
 *   adb shell am broadcast -n com.hybris.app/.debug.AutoBrowseProbe --es mode legacy
 *   adb shell am broadcast -n com.hybris.app/.debug.AutoBrowseProbe --es mode media3
 *   ... --es play "item/favorites/<id>"   (poi fa suonare quell'id, come un tocco in auto)
 *   ... --es search "sfera ebbasta"        (solo legacy: ricerca vocale, playFromSearch)
 * legacy = android.media.browse.MediaBrowser del sistema, la via usata da Android Auto;
 * media3 = MediaBrowser di Media3.
 */
class AutoBrowseProbe : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val play = intent.getStringExtra("play")
        val search = intent.getStringExtra("search")
        val result = goAsync()
        val done: () -> Unit = { Handler(Looper.getMainLooper()).postDelayed({ result.finish() }, 200) }
        when (intent.getStringExtra("mode") ?: "legacy") {
            "media3" -> media3(app, play, done)
            else -> legacy(app, play, search, done)
        }
    }

    private fun legacy(context: Context, play: String?, search: String?, done: () -> Unit) {
        val component = ComponentName(context, MusicPlaybackService::class.java)
        lateinit var browser: MediaBrowser
        val main = Handler(Looper.getMainLooper())
        browser = MediaBrowser(context, component, object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                Log.i(TAG, "legacy: connesso, radice=${browser.root}")
                var pending = 0
                fun walk(id: String, depth: Int) {
                    pending++
                    browser.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
                        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                            browser.unsubscribe(parentId)
                            Log.i(TAG, "legacy: ${"  ".repeat(depth)}[$parentId] ${children.size} figli")
                            children.take(MAX_SHOWN).forEach { c ->
                                val kind = listOfNotNull(
                                    "sfogliabile".takeIf { c.isBrowsable },
                                    "suonabile".takeIf { c.isPlayable }
                                ).joinToString("+")
                                Log.i(TAG, "legacy: ${"  ".repeat(depth + 1)}${c.mediaId} | ${c.description.title} | ${c.description.subtitle ?: ""} | $kind")
                                if (c.isBrowsable && depth < 2) walk(c.mediaId ?: return@forEach, depth + 1)
                            }
                            if (--pending == 0) finish()
                        }

                        override fun onError(parentId: String) {
                            Log.w(TAG, "legacy: errore su [$parentId]")
                            if (--pending == 0) finish()
                        }
                    })
                }

                fun finishInner() {
                    if (play == null && search == null) {
                        browser.disconnect(); done(); return
                    }
                    val controller = MediaController(context, browser.sessionToken)
                    if (search != null) {
                        Log.i(TAG, "legacy: playFromSearch($search)")
                        controller.transportControls.playFromSearch(search, null)
                    } else {
                        Log.i(TAG, "legacy: playFromMediaId($play)")
                        controller.transportControls.playFromMediaId(play, null)
                    }
                    main.postDelayed({
                        val meta = controller.metadata?.description
                        Log.i(TAG, "legacy: in riproduzione '${meta?.title}' di '${meta?.subtitle}', stato=${controller.playbackState?.state}, coda=${controller.queue?.size}")
                        browser.disconnect(); done()
                    }, 6000)
                }
                finishRef = ::finishInner
                walk(browser.root, 0)
            }

            override fun onConnectionFailed() {
                Log.w(TAG, "legacy: connessione rifiutata")
                done()
            }
        }, null)
        browser.connect()
    }

    private var finishRef: (() -> Unit)? = null
    private fun finish() = finishRef?.invoke()

    private fun media3(context: Context, play: String?, done: () -> Unit) {
        val token = SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))
        val future = androidx.media3.session.MediaBrowser.Builder(context, token).buildAsync()
        val main = ContextCompat.getMainExecutor(context)
        future.addListener({
            val browser = runCatching { future.get() }.getOrElse {
                Log.w(TAG, "media3: connessione fallita", it); done(); return@addListener
            }
            val rootFuture = browser.getLibraryRoot(null)
            rootFuture.addListener({
                val root = rootFuture.get()
                Log.i(TAG, "media3: radice=${root.value?.mediaId} esito=${root.resultCode}")
                val rootId = root.value?.mediaId ?: run { browser.release(); done(); return@addListener }
                val kids = browser.getChildren(rootId, 0, 100, null)
                kids.addListener({
                    val list = kids.get().value.orEmpty()
                    list.forEach { Log.i(TAG, "media3:   ${it.mediaId} | ${it.mediaMetadata.title}") }
                    // Una pagina di prova: pagina 1 da 1 elemento dei preferiti (= il secondo).
                    val paged = browser.getChildren("favorites", 1, 1, null)
                    paged.addListener({
                        val r = paged.get()
                        Log.i(TAG, "media3: preferiti pagina 1 (1 per pagina): ${r.value?.map { it.mediaId }} esito=${r.resultCode}")
                        val bad = browser.getChildren("playlist/999999", 0, 10, null)
                        bad.addListener({
                            Log.i(TAG, "media3: playlist inesistente → ${bad.get().value?.size} figli, esito=${bad.get().resultCode} (OK=${LibraryResult.RESULT_SUCCESS})")
                            if (play == null) { browser.release(); done(); return@addListener }
                            Log.i(TAG, "media3: setMediaItem($play)")
                            browser.setMediaItem(MediaItem.Builder().setMediaId(play).build())
                            browser.prepare()
                            browser.play()
                            Handler(Looper.getMainLooper()).postDelayed({
                                Log.i(TAG, "media3: in riproduzione '${browser.mediaMetadata.title}', indice=${browser.currentMediaItemIndex}/${browser.mediaItemCount}, playWhenReady=${browser.playWhenReady}")
                                browser.release(); done()
                            }, 6000)
                        }, main)
                    }, main)
                }, main)
            }, main)
        }, main)
    }

    private companion object {
        const val TAG = "HybrisAuto"
        const val MAX_SHOWN = 6
    }
}
