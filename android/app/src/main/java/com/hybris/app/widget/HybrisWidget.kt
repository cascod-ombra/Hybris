package com.hybris.app.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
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
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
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
import com.hybris.app.MusicApp
import com.hybris.app.R
import com.hybris.app.player.PlaybackStateStore
import com.hybris.app.ui.theme.HybrisThemeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.hybris.app.i18n.tr

/**
 * Widget "In ascolto", ispirato a quelli di Apple Music: fondo a sfumatura dal colore della
 * copertina, copertina grande, tasto Play rotondo e bianco. Quattro forme secondo lo spazio:
 *  - barra (4×1): copertina, titolo e i tre tasti;
 *  - piccolo (2×2): copertina in alto a sinistra, Play in alto a destra, titolo sotto;
 *  - medio (4×2): a sinistra il brano con i tasti, a destra i prossimi quattro in coda;
 *  - grande (4×4): il brano in alto e i prossimi otto in coda sotto.
 * Un brano in coda si tocca e la riproduzione salta a lui; i riquadri mostrano allora i successivi.
 */
class HybrisWidget : GlanceAppWidget() {

    // Misure intermedie: senza, a 4×3 il widget si disegna per 110 dp e resta mezzo vuoto.
    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(TINY, BAR, SMALL, SMALL_TALL, MEDIUM, MEDIUM_TALL, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val style = WidgetStyle.effective(WidgetStyle.saved(context), HybrisThemeState.premiumUnlocked)
        provideContent {
            val source by NowPlayingWidgetState.source.collectAsState()
            // Senza servizio si legge l'ultima coda salvata (file su disco: fuori dal main thread).
            val saved by produceState<NowPlaying?>(null, source) {
                value = if (source is NowPlayingWidgetState.Source.Offline) loadSaved(context) else null
            }
            val track = NowPlayingWidgetState.resolve(source) { saved }
            val art = track?.artworkUrl
            val cover by produceState(cachedCover(art), art) { value = loadCover(context, art) }
            // Prossimi in coda: si ricaricano solo le copertine che non c'erano già.
            val queue = track?.upNext.orEmpty()
            val upNext by produceState(cachedUpNext(queue), queue) { value = loadUpNext(context, queue) }
            Content(track, cover, upNext, style)
        }
    }

    @Composable
    private fun Content(track: NowPlaying?, cover: Cover?, recent: List<Queued>, style: WidgetStyle) {
        val context = LocalContext.current
        val openApp = actionStartActivity(
            Intent(context, HybrisActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        val size = LocalSize.current
        val tone = cover?.tone ?: DEFAULT_TONE
        Box(modifier = GlanceModifier.fillMaxSize().cornerRadius(RADIUS).background(baseColor(style, tone))) {
            Background(style, tone, cover)
            val buttons = Buttons(context, track, openApp)
            when (formOf(size.width, size.height)) {
                Form.LARGE -> Large(track, cover, recent, buttons, openApp, style)
                Form.MEDIUM -> Medium(track, cover, recent, buttons, openApp, style)
                Form.SMALL -> Small(track, cover, buttons, openApp, style)
                Form.BAR -> Bar(track, cover, buttons, openApp, style, withSkip = true)
                Form.TINY -> Bar(track, cover, buttons, openApp, style, withSkip = false)
            }
        }
    }

    /** Fondo dello stile: sfumatura, copertina con velo, nero o vetro. */
    @Composable
    private fun Background(style: WidgetStyle, tone: Int, cover: Cover?) {
        when (style) {
            WidgetStyle.ADATTIVO -> Image(
                ImageProvider(gradient(lighten(tone), darken(tone))), null,
                contentScale = ContentScale.FillBounds, modifier = GlanceModifier.fillMaxSize()
            )
            WidgetStyle.COPERTINA -> {
                if (cover != null) Image(ImageProvider(cover.bitmap), null, contentScale = ContentScale.Crop, modifier = GlanceModifier.fillMaxSize())
                Image(
                    ImageProvider(gradient(0x33000000, 0xD9000000.toInt())), null,
                    contentScale = ContentScale.FillBounds, modifier = GlanceModifier.fillMaxSize()
                )
            }
            WidgetStyle.NOTTE, WidgetStyle.VETRO -> Unit
        }
    }

    /** Azioni dei tasti (null = tasto spento). */
    private class Buttons(context: Context, track: NowPlaying?, openApp: Action) {
        val live = track?.live == true
        val playing = track?.isPlaying == true
        val previous: Action? = if (live && track?.hasPrevious == true) actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_PREVIOUS)) else null
        val next: Action? = if (live && track?.hasNext == true) actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_NEXT)) else null
        val play: Action = when {
            track == null -> openApp // niente da riprendere: si sceglie un brano nell'app
            playing -> actionSendBroadcast(WidgetActions.controlIntent(context, WidgetActions.ACTION_PAUSE))
            else -> actionStartService(WidgetActions.playIntent(context), isForegroundService = true)
        }
    }

    // ---- Forme ----

    @Composable
    private fun Bar(track: NowPlaying?, cover: Cover?, b: Buttons, openApp: Action, style: WidgetStyle, withSkip: Boolean) {
        Row(
            modifier = GlanceModifier.fillMaxSize().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val side = (LocalSize.current.height - 16.dp).coerceIn(40.dp, 72.dp)
            CoverImage(cover, side, 10.dp, openApp)
            Titles(track, GlanceModifier.defaultWeight().padding(horizontal = 10.dp).clickable(openApp), 14.sp)
            if (withSkip) SkipButton(R.drawable.widget_previous, tr("Precedente"), b.previous)
            PlayCircle(b, style, 40.dp)
            if (withSkip) SkipButton(R.drawable.widget_next, tr("Successivo"), b.next)
        }
    }

    @Composable
    private fun Small(track: NowPlaying?, cover: Cover?, b: Buttons, openApp: Action, style: WidgetStyle) {
        val size = LocalSize.current
        Column(modifier = GlanceModifier.fillMaxSize().padding(12.dp)) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                CoverImage(cover, (minOf(size.width, size.height) * 0.48f).coerceIn(48.dp, 96.dp), 10.dp, openApp)
                Spacer(GlanceModifier.defaultWeight())
                PlayCircle(b, style, 40.dp)
            }
            Spacer(GlanceModifier.defaultWeight())
            Titles(track, GlanceModifier.fillMaxWidth().clickable(openApp), 14.sp)
        }
    }

    @Composable
    private fun Medium(track: NowPlaying?, cover: Cover?, recent: List<Queued>, b: Buttons, openApp: Action, style: WidgetStyle) {
        val size = LocalSize.current
        Row(modifier = GlanceModifier.fillMaxSize().padding(12.dp)) {
            Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                CoverImage(cover, (size.height - 24.dp - 92.dp).coerceIn(44.dp, 120.dp), 10.dp, openApp)
                Spacer(GlanceModifier.defaultWeight())
                Titles(track, GlanceModifier.fillMaxWidth().clickable(openApp), 13.sp)
                Spacer(GlanceModifier.height(4.dp))
                Controls(b, style)
            }
            if (recent.isNotEmpty()) {
                Spacer(GlanceModifier.width(12.dp))
                // Quattro recenti in due righe, quadrati quanto metà dell'altezza.
                val cell = ((size.height - 24.dp - 8.dp) / 2).coerceIn(36.dp, 80.dp)
                Column(modifier = GlanceModifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    Grid(recent.take(4), columns = 2, cell = cell)
                }
            }
        }
    }

    @Composable
    private fun Large(track: NowPlaying?, cover: Cover?, recent: List<Queued>, b: Buttons, openApp: Action, style: WidgetStyle) {
        val size = LocalSize.current
        Column(modifier = GlanceModifier.fillMaxSize().padding(14.dp)) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(cover, 96.dp, 12.dp, openApp)
                Column(modifier = GlanceModifier.defaultWeight().padding(start = 12.dp)) {
                    Titles(track, GlanceModifier.fillMaxWidth().clickable(openApp), 16.sp)
                    Spacer(GlanceModifier.height(6.dp))
                    Controls(b, style)
                }
            }
            if (recent.isNotEmpty()) {
                Spacer(GlanceModifier.height(14.dp))
                Text(
                    tr("Prossimi in coda"), maxLines = 1,
                    style = TextStyle(color = ColorProvider(SECONDARY), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                )
                Spacer(GlanceModifier.height(8.dp))
                val cell = ((size.width - 28.dp - 8.dp * 3) / 4).coerceIn(40.dp, 84.dp)
                Grid(recent.take(8), columns = 4, cell = cell)
            }
        }
    }

    // ---- Pezzi ----

    @Composable
    private fun CoverImage(cover: Cover?, side: Dp, radius: Dp, onClick: Action) {
        Box(modifier = GlanceModifier.size(side).cornerRadius(radius).background(PLACEHOLDER).clickable(onClick), contentAlignment = Alignment.Center) {
            if (cover != null) Image(
                ImageProvider(cover.bitmap), null,
                contentScale = ContentScale.Crop, modifier = GlanceModifier.fillMaxSize().cornerRadius(radius)
            ) else Image(
                ImageProvider(R.drawable.logo_mark), null,
                colorFilter = ColorFilter.tint(ColorProvider(SECONDARY)), modifier = GlanceModifier.size(side * 0.45f)
            )
        }
    }

    @Composable
    private fun Titles(track: NowPlaying?, modifier: GlanceModifier, titleSize: androidx.compose.ui.unit.TextUnit) {
        Column(modifier = modifier) {
            Text(
                text = track?.title?.ifBlank { null } ?: tr("Niente in riproduzione"),
                maxLines = 1,
                style = TextStyle(color = ColorProvider(Color.White), fontSize = titleSize, fontWeight = FontWeight.Bold)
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
    }

    @Composable
    private fun Controls(b: Buttons, style: WidgetStyle) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SkipButton(R.drawable.widget_previous, tr("Precedente"), b.previous)
            Spacer(GlanceModifier.width(4.dp))
            PlayCircle(b, style, 36.dp)
            Spacer(GlanceModifier.width(4.dp))
            SkipButton(R.drawable.widget_next, tr("Successivo"), b.next)
        }
    }

    /** Play/Pausa in un cerchio pieno: bianco con icona nera (Notte: colore dell'app). */
    @Composable
    private fun PlayCircle(b: Buttons, style: WidgetStyle, side: Dp) {
        val fill = if (style == WidgetStyle.NOTTE) com.hybris.app.ui.theme.Accent else Color.White
        val ink = if (style == WidgetStyle.NOTTE) com.hybris.app.ui.theme.OnAccent else Color.Black
        Box(
            modifier = GlanceModifier.size(side).cornerRadius(side / 2).background(fill).clickable(b.play),
            contentAlignment = Alignment.Center
        ) {
            Image(
                ImageProvider(if (b.playing) R.drawable.widget_pause else R.drawable.widget_play),
                if (b.playing) tr("Pausa") else tr("Riproduci"),
                colorFilter = ColorFilter.tint(ColorProvider(ink)),
                modifier = GlanceModifier.size(side * 0.62f)
            )
        }
    }

    @Composable
    private fun SkipButton(icon: Int, label: String, action: Action?) {
        Box(
            modifier = GlanceModifier.size(36.dp).let { if (action != null) it.clickable(action) else it },
            contentAlignment = Alignment.Center
        ) {
            Image(
                ImageProvider(icon), label,
                colorFilter = ColorFilter.tint(ColorProvider(if (action != null) Color.White else DISABLED)),
                modifier = GlanceModifier.size(26.dp)
            )
        }
    }

    /** Copertine dei prossimi in coda; un tocco fa saltare la riproduzione a quel brano. */
    @Composable
    private fun Grid(items: List<Queued>, columns: Int, cell: Dp) {
        val context = LocalContext.current
        Column {
            items.chunked(columns).forEachIndexed { r, row ->
                if (r > 0) Spacer(GlanceModifier.height(8.dp))
                Row {
                    row.forEachIndexed { c, item ->
                        if (c > 0) Spacer(GlanceModifier.width(8.dp))
                        val play = actionSendBroadcast(WidgetActions.playQueuedIntent(context, item.index, item.trackId))
                        Box(modifier = GlanceModifier.size(cell).cornerRadius(8.dp).background(PLACEHOLDER).clickable(play)) {
                            if (item.bitmap != null) Image(
                                ImageProvider(item.bitmap), item.title,
                                contentScale = ContentScale.Crop, modifier = GlanceModifier.fillMaxSize().cornerRadius(8.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    /** Copertina e colore di fondo (lo stesso tono del mini player). */
    class Cover(val bitmap: Bitmap, val tone: Int)

    /** Un brano in coda: posizione, id, titolo (per TalkBack) e copertina piccola. */
    class Queued(val index: Int, val trackId: String, val title: String, val url: String?, val bitmap: Bitmap?)

    internal enum class Form { TINY, BAR, SMALL, MEDIUM, LARGE }

    companion object {
        /** Quale forma per uno spazio di [width]×[height] dp. */
        internal fun formOf(width: Dp, height: Dp): Form = when {
            height >= LARGE.height && width >= LARGE.width -> Form.LARGE
            height >= SMALL.height && width >= MEDIUM.width -> Form.MEDIUM
            height >= SMALL.height -> Form.SMALL
            width >= BAR.width -> Form.BAR
            else -> Form.TINY
        }

        // Forme: Android sceglie la più grande che sta nello spazio del widget.
        private val TINY = DpSize(110.dp, 56.dp)
        private val BAR = DpSize(220.dp, 56.dp)
        private val SMALL = DpSize(110.dp, 110.dp)
        private val SMALL_TALL = DpSize(110.dp, 180.dp)
        private val MEDIUM = DpSize(250.dp, 110.dp)
        private val MEDIUM_TALL = DpSize(250.dp, 180.dp)
        private val LARGE = DpSize(250.dp, 250.dp)

        private val RADIUS = 22.dp
        private val SECONDARY = Color(0xB8FFFFFF)
        private val DISABLED = Color(0x66FFFFFF)
        private val PLACEHOLDER = Color(0x33FFFFFF)
        private const val DEFAULT_TONE = 0xFF2A2A2A.toInt()
        private const val COVER_PX = 288
        private const val RECENT_PX = 144
        private const val GRADIENT_ROWS = 512

        /** Colore pieno sotto il fondo (si vede anche dove il launcher non arrotonda). */
        private fun baseColor(style: WidgetStyle, tone: Int): Color = when (style) {
            WidgetStyle.ADATTIVO -> Color(darken(tone))
            WidgetStyle.COPERTINA -> Color(0xFF000000)
            WidgetStyle.NOTTE -> Color(0xFF000000)
            WidgetStyle.VETRO -> Color(0x99101010)
        }

        /** Il tono della copertina un po' più chiaro (in alto) e più scuro (in basso). */
        internal fun lighten(c: Int): Int = ColorUtils.blendARGB(c or 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.08f)
        internal fun darken(c: Int): Int = ColorUtils.blendARGB(c or 0xFF000000.toInt(), 0xFF000000.toInt(), 0.45f)

        /**
         * Sfumatura verticale stretta (2×512) con dithering e un punto intermedio: Glance la stira
         * senza gradini visibili, e i RemoteViews restano leggeri (4 KB).
         */
        private val gradients = HashMap<Long, Bitmap>()
        internal fun gradient(top: Int, bottom: Int): Bitmap = synchronized(gradients) {
            gradients.getOrPut((top.toLong() shl 32) or (bottom.toLong() and 0xFFFFFFFFL)) {
                if (gradients.size > 8) gradients.clear()
                Bitmap.createBitmap(2, GRADIENT_ROWS, Bitmap.Config.ARGB_8888).also { bmp ->
                    val h = GRADIENT_ROWS.toFloat()
                    val mid = ColorUtils.blendARGB(top, bottom, 0.35f)
                    val paint = Paint().apply {
                        isDither = true
                        shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(top, mid, bottom), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                    }
                    Canvas(bmp).drawRect(0f, 0f, 2f, h, paint)
                }
            }
        }

        @Volatile private var lastCover: Pair<String, Cover>? = null
        @Volatile private var lastUpNext: List<Queued> = emptyList()

        private fun cachedCover(url: String?): Cover? = lastCover?.takeIf { it.first == url }?.second

        /** Copertina piccola (i RemoteViews hanno un limite di memoria), dalla cache di Coil se c'è. */
        private suspend fun loadCover(context: Context, url: String?): Cover? {
            if (url.isNullOrBlank()) return null
            cachedCover(url)?.let { return it }
            val bitmap = loadSquare(context, url, COVER_PX) ?: return null
            // Il colore si legge a 24×24 come per il mini player: stesso tono, poco lavoro.
            val cover = withContext(Dispatchers.Default) {
                Cover(bitmap, com.hybris.app.ui.components.CoverColors.tone(Bitmap.createScaledBitmap(bitmap, 24, 24, true)))
            }
            lastCover = url to cover
            return cover
        }

        private suspend fun loadSquare(context: Context, url: String, px: Int): Bitmap? {
            val request = ImageRequest.Builder(context).data(url).size(px).allowHardware(false).build()
            val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
            return withContext(Dispatchers.Default) { squareCover(result.drawable.toBitmap(), url, px) }
        }

        /** Copertine già caricate: il widget si ridisegna subito, senza riquadri vuoti. */
        private fun cachedUpNext(queue: List<UpNext>): List<Queued> {
            val old = lastUpNext.associateBy { it.url }
            return queue.map { q -> Queued(q.index, q.mediaId, q.title, q.artworkUrl, old[q.artworkUrl]?.bitmap) }
        }

        /** I prossimi in coda con la copertina piccola (riusa quelle già caricate). */
        private suspend fun loadUpNext(context: Context, queue: List<UpNext>): List<Queued> {
            val old = lastUpNext.associateBy { it.url }
            val out = queue.map { q ->
                val bmp = old[q.artworkUrl]?.bitmap
                    ?: q.artworkUrl?.takeIf { it.isNotBlank() }?.let { runCatching { loadSquare(context, it, RECENT_PX) }.getOrNull() }
                Queued(q.index, q.mediaId, q.title, q.artworkUrl, bmp)
            }
            lastUpNext = out
            return out
        }

        /**
         * Ritaglio quadrato centrale, come la copertina nell'app: hqdefault/sddefault sono 4:3
         * con bande nere sopra e sotto il 16:9, quindi il lato è l'altezza del 16:9.
         */
        internal fun squareCover(source: Bitmap, url: String, px: Int = COVER_PX): Bitmap {
            val w = source.width
            val h = source.height
            val letterboxed = "/hqdefault" in url || "/sddefault" in url
            val side = (if (letterboxed) minOf(h, w * 9 / 16) else minOf(w, h)).coerceAtLeast(1)
            val square = Bitmap.createBitmap(source, (w - side) / 2, (h - side) / 2, side, side)
            return Bitmap.createScaledBitmap(square, px, px, true)
        }

        private suspend fun loadSaved(context: Context): NowPlaying? = withContext(Dispatchers.IO) {
            val snapshot = runCatching { PlaybackStateStore(context).load() }.getOrNull() ?: return@withContext null
            val meta = snapshot.items.getOrNull(snapshot.index)?.mediaMetadata ?: return@withContext null
            // Ad app chiusa l'ordine casuale non è salvato: con lo shuffle acceso i prossimi non si sanno.
            val next = if (snapshot.shuffle) emptyList() else
                (snapshot.index + 1 until snapshot.items.size).take(8).map { i ->
                    val m = snapshot.items[i]
                    UpNext(i, m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artworkUri?.toString())
                }
            NowPlaying(
                title = meta.title?.toString().orEmpty(),
                artist = meta.artist?.toString().orEmpty(),
                artworkUrl = meta.artworkUri?.toString(),
                isPlaying = false,
                hasPrevious = false,
                hasNext = false,
                live = false,
                upNext = next
            )
        }
    }
}

class HybrisWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HybrisWidget()
}
