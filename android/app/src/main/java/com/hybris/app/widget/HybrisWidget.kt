package com.hybris.app.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.action.actionStartService
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.hybris.app.HybrisActivity
import com.hybris.app.R
import com.hybris.app.player.PlaybackStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.hybris.app.i18n.tr

/**
 * Widget "In ascolto" della schermata home: copertina, titolo, artista e i tre tasti.
 * Il fondo prende il colore della copertina (come il mini player), il simbolo di Hybris è in basso a destra.
 */
class HybrisWidget : GlanceAppWidget() {

    // Dimensione vera del widget: la copertina occupa tutta l'altezza disponibile.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val source by NowPlayingWidgetState.source.collectAsState()
            // Senza servizio si legge l'ultima coda salvata (file su disco: fuori dal main thread).
            val saved by produceState<NowPlaying?>(null, source) {
                value = if (source is NowPlayingWidgetState.Source.Offline) loadSaved(context) else null
            }
            val track = NowPlayingWidgetState.resolve(source) { saved }
            val art = track?.artworkUrl
            val cover by produceState(cachedCover(art), art) { value = loadCover(context, art) }
            Content(track, cover?.bitmap, cover?.tone)
        }
    }

    @Composable
    private fun Content(track: NowPlaying?, cover: Bitmap?, tone: Int?) {
        val context = LocalContext.current
        val openApp = actionStartActivity(
            Intent(context, HybrisActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        val size = LocalSize.current
        val side = coverSide(size.width, size.height)
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(if (tone != null) Color(tone) else BACKGROUND)
                .cornerRadius(20.dp)
        ) {
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    // A destra più spazio: lì sotto c'è il simbolo di Hybris.
                    .padding(start = COVER_INSET, end = 20.dp, top = COVER_INSET, bottom = COVER_INSET),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = GlanceModifier.size(side).cornerRadius(14.dp).clickable(openApp)) {
                    Image(
                        provider = if (cover != null) ImageProvider(cover) else ImageProvider(R.drawable.logo_mark),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = GlanceModifier.fillMaxSize().cornerRadius(14.dp)
                    )
                }
                Column(
                    modifier = GlanceModifier.defaultWeight().padding(horizontal = 10.dp).clickable(openApp)
                ) {
                    Text(
                        text = track?.title?.ifBlank { null } ?: tr("Niente in riproduzione"),
                        maxLines = 1,
                        style = TextStyle(color = ColorProvider(Color.White), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = when {
                            track == null -> tr("Tocca per aprire Hybris")
                            track.artist.isNotBlank() -> track.artist
                            else -> "Hybris"
                        },
                        maxLines = 1,
                        style = TextStyle(color = ColorProvider(SECONDARY), fontSize = 12.sp)
                    )
                }
                val live = track?.live == true
                ControlButton(
                    icon = R.drawable.widget_previous,
                    label = tr("Precedente"),
                    action = if (live && track?.hasPrevious == true) actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_PREVIOUS)) else null
                )
                Spacer(GlanceModifier.width(2.dp))
                val playing = track?.isPlaying == true
                ControlButton(
                    icon = if (playing) R.drawable.widget_pause else R.drawable.widget_play,
                    label = if (playing) tr("Pausa") else tr("Riproduci"),
                    large = true,
                    action = when {
                        track == null -> openApp // niente da riprendere: si sceglie un brano nell'app
                        playing -> actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_PAUSE))
                        else -> actionStartService(WidgetActions.playIntent(context), isForegroundService = true)
                    }
                )
                Spacer(GlanceModifier.width(2.dp))
                ControlButton(
                    icon = R.drawable.widget_next,
                    label = tr("Successivo"),
                    action = if (live && track?.hasNext == true) actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_NEXT)) else null
                )
            }
            // Simbolo di Hybris piccolo e nero in basso a destra (fuori dalla zona dei tasti).
            Box(
                modifier = GlanceModifier.fillMaxSize().padding(end = 7.dp, bottom = 6.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                Image(
                    provider = ImageProvider(R.drawable.logo_mark),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(ColorProvider(Color.Black)),
                    modifier = GlanceModifier.size(11.dp)
                )
            }
        }
    }

    @Composable
    private fun ControlButton(icon: Int, label: String, action: Action?, large: Boolean = false) {
        val size = if (large) 44.dp else 36.dp
        Box(
            modifier = GlanceModifier.size(size).let { if (action != null) it.clickable(action) else it },
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(icon),
                contentDescription = label,
                colorFilter = ColorFilter.tint(ColorProvider(if (action != null) Color.White else DISABLED)),
                modifier = GlanceModifier.size(if (large) 32.dp else 26.dp)
            )
        }
    }

    companion object {
        private val BACKGROUND = Color(0xF0121212)
        /** Testo secondario sul colore della copertina (come nel mini player). */
        private val SECONDARY = Color(0xB8FFFFFF)
        private val DISABLED = Color(0xFF5C5C5C)
        private const val COVER_PX = 288
        private val COVER_INSET = 6.dp
        /** Larghezza che resta sempre a titolo (110 dp) e tasti (116 dp) più i margini. */
        private val REST_OF_ROW = 252.dp

        /**
         * Copertina quadrata alta quanto il widget (meno il bordo), finché a destra restano
         * titolo e tasti leggibili; mai sotto i 40 dp.
         */
        internal fun coverSide(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp) =
            maxOf(40.dp, minOf(height - COVER_INSET * 2, width - REST_OF_ROW))

        /** Copertina e colore di fondo (lo stesso tono scurito del mini player). */
        class Cover(val bitmap: Bitmap, val tone: Int)

        @Volatile private var lastCover: Pair<String, Cover>? = null

        private fun cachedCover(url: String?): Cover? = lastCover?.takeIf { it.first == url }?.second

        /** Copertina piccola (i RemoteViews hanno un limite di memoria), dalla cache di Coil se c'è. */
        private suspend fun loadCover(context: Context, url: String?): Cover? {
            if (url.isNullOrBlank()) return null
            cachedCover(url)?.let { return it }
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(COVER_PX)
                .allowHardware(false)
                .build()
            val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
            val cover = withContext(Dispatchers.Default) {
                val bitmap = squareCover(result.drawable.toBitmap(), url)
                // Il colore si legge a 24×24 come per il mini player: stesso tono, poco lavoro.
                Cover(bitmap, com.hybris.app.ui.components.CoverColors.tone(Bitmap.createScaledBitmap(bitmap, 24, 24, true)))
            }
            lastCover = url to cover
            return cover
        }

        /**
         * Ritaglio quadrato centrale, come la copertina nell'app: hqdefault/sddefault sono 4:3
         * con bande nere sopra e sotto il 16:9, quindi il lato è l'altezza del 16:9.
         */
        internal fun squareCover(source: Bitmap, url: String): Bitmap {
            val w = source.width
            val h = source.height
            val letterboxed = "/hqdefault" in url || "/sddefault" in url
            val side = (if (letterboxed) minOf(h, w * 9 / 16) else minOf(w, h)).coerceAtLeast(1)
            val square = Bitmap.createBitmap(source, (w - side) / 2, (h - side) / 2, side, side)
            return Bitmap.createScaledBitmap(square, COVER_PX, COVER_PX, true)
        }

        private suspend fun loadSaved(context: Context): NowPlaying? = withContext(Dispatchers.IO) {
            val snapshot = runCatching { PlaybackStateStore(context).load() }.getOrNull() ?: return@withContext null
            val meta = snapshot.items.getOrNull(snapshot.index)?.mediaMetadata ?: return@withContext null
            NowPlaying(
                title = meta.title?.toString().orEmpty(),
                artist = meta.artist?.toString().orEmpty(),
                artworkUrl = meta.artworkUri?.toString(),
                isPlaying = false,
                hasPrevious = false,
                hasNext = false,
                live = false
            )
        }
    }
}

class HybrisWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HybrisWidget()
}
