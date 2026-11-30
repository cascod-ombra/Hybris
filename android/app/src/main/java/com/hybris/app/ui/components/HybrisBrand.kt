package com.hybris.app.ui.components

import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import dev.chrisbanes.haze.hazeChild
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.R
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.HybrisThemeChoice
import com.hybris.app.ui.theme.HybrisThemeState

/**
 * Simbolo di Hybris, tinto col colore del tema: nel tema Adattivo segue la copertina come il
 * resto dell'app (Home in alto a sinistra, intestazioni in alto a destra; 1.24).
 * [chromaInAdattivo]: nel tema Adattivo resta cromatico (avvio, scheda della versione in Impostazioni).
 */
@Composable
fun HybrisLogo(size: Dp, modifier: Modifier = Modifier, chromaInAdattivo: Boolean = false) {
    if (chromaInAdattivo && HybrisThemeState.effective == HybrisThemeChoice.ADATTIVO) {
        Image(painterResource(R.drawable.logo_mark_chroma), contentDescription = "Hybris", modifier = modifier.size(size))
    } else {
        Image(
            painterResource(R.drawable.logo_mark), contentDescription = "Hybris",
            colorFilter = ColorFilter.tint(Accent), modifier = modifier.size(size)
        )
    }
}

/**
 * Intestazione delle schede principali (Home, Cerca, Libreria, Impostazioni): titolo grande a
 * sinistra, azioni e il logo in alto a destra. Uguale in tutte le schede.
 */
@Composable
fun ScreenHeader(title: String?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (title != null) {
            Text(
                title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp, modifier = Modifier.weight(1f)
            )
        } else {
            Box(Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            actions()
            HybrisLogo(28.dp, Modifier.padding(start = 6.dp, end = 4.dp))
        }
    }
}

/**
 * Logo per circa un secondo all'apertura dell'app, come le app musicali: compare con un leggero
 * ingrandimento e poi sfuma. [onDone] lo toglie dalla composizione.
 */
@Composable
fun LaunchSplash(onDone: () -> Unit) {
    val alpha = remember { Animatable(1f) }
    val scale = remember { Animatable(0.86f) }
    LaunchedEffect(Unit) {
        // Nei primi ~0,4 s l'app compone la Home sotto il logo e i fotogrammi durano 100-150 ms:
        // un'animazione partita subito lì scatta. Il logo resta fermo finché arrivano 3 fotogrammi
        // regolari di fila (al massimo 0,7 s), poi batte.
        val start = withFrameNanos { it }
        var last = start
        var regular = 0
        while (regular < 3 && last - start < 700_000_000L) {
            val now = withFrameNanos { it }
            regular = if (now - last < 20_000_000L) regular + 1 else 0
            last = now
        }
        // Battito in due tempi come un cuore vero: uno forte e uno più lieve subito dopo, salita
        // rapida e rilascio morbido. La dissolvenza parte mentre il secondo battito si rilassa,
        // così non c'è una pausa ferma prima di entrare nell'app.
        val rise = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)
        val relax = CubicBezierEasing(0.33f, 0f, 0.15f, 1f)
        coroutineScope {
            launch {
                scale.animateTo(1.02f, keyframes {
                    durationMillis = SPLASH_MS
                    0.86f at 0 using relax
                    1f at 240 using rise
                    1.085f at 350 using relax
                    0.985f at 510 using rise
                    1.05f at 615 using relax
                    1f at 860 using LinearEasing
                })
            }
            launch {
                alpha.animateTo(0f, keyframes {
                    durationMillis = SPLASH_MS
                    1f at 740 using FastOutLinearInEasing
                })
            }
        }
        onDone()
    }
    // Valori letti solo nel livello grafico: l'animazione ridisegna senza ricomporre.
    Box(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(AppBackground),
        contentAlignment = Alignment.Center
    ) {
        HybrisLogo(112.dp, Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }, chromaInAdattivo = true)
    }
}

private const val SPLASH_MS = 1040

/**
 * Spazio occupato in basso dalla barra di vetro (mini player + schede + barra di sistema).
 * Le liste lo aggiungono al loro padding finale: così scorrono SOTTO il vetro, come in Apple
 * Music, ma l'ultimo elemento resta raggiungibile.
 */
val LocalBarInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

/*
 * Icone delle schede disegnate sulla barra di Apple Music (screenshot del 28/11/2026),
 * su una griglia 24×24: a contorno, oppure piene quando la scheda è aperta.
 */

/** Casa di Apple Music: pentagono arrotondato con la porta ricavata in basso al centro. */
private fun androidx.compose.ui.graphics.vector.PathBuilder.houseOutline() {
    moveTo(10.6f, 3.9f)
    quadTo(12f, 2.8f, 13.4f, 3.9f)
    lineTo(19.2f, 8.9f)
    quadTo(20f, 9.6f, 20f, 10.7f)
    lineTo(20f, 19f)
    quadTo(20f, 21f, 18f, 21f)
    lineTo(15.3f, 21f)
    lineTo(15.3f, 16f)
    quadTo(15.3f, 14.5f, 13.8f, 14.5f)
    lineTo(10.2f, 14.5f)
    quadTo(8.7f, 14.5f, 8.7f, 16f)
    lineTo(8.7f, 21f)
    lineTo(6f, 21f)
    quadTo(4f, 21f, 4f, 19f)
    lineTo(4f, 10.7f)
    quadTo(4f, 9.6f, 4.8f, 8.9f)
    close()
}

val HomeGlyph: ImageVector by lazy {
    ImageVector.Builder("HomeGlyph", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) { houseOutline() }
    }.build()
}

val HomeGlyphFilled: ImageVector by lazy {
    ImageVector.Builder("HomeGlyphFilled", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) { houseOutline() }
    }.build()
}

/** Lente di Apple Music: cerchio ampio e manico corto; più spessa quando la scheda è aperta. */
private fun searchGlyph(name: String, stroke: Float): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round) {
            moveTo(17.2f, 10.4f)
            arcToRelative(6.8f, 6.8f, 0f, true, true, -13.6f, 0f)
            arcToRelative(6.8f, 6.8f, 0f, true, true, 13.6f, 0f)
            moveTo(15.4f, 15.4f); lineTo(20.6f, 20.6f)
        }
    }.build()

val SearchGlyph: ImageVector by lazy { searchGlyph("SearchGlyph", 2f) }
val SearchGlyphBold: ImageVector by lazy { searchGlyph("SearchGlyphBold", 2.8f) }

/**
 * Libreria di Apple Music: riquadro arrotondato con la croma (♪) e due dorsi impilati
 * sopra. Piena, la nota è ritagliata dal riquadro con un'operazione sui tracciati: le sue parti si
 * sovrappongono, e con un'ImageVector "pari/dispari" le sovrapposizioni tornerebbero piene.
 */
class LibraryGlyphPainter(private val filled: Boolean) : androidx.compose.ui.graphics.painter.Painter() {
    private var filter: androidx.compose.ui.graphics.ColorFilter? = null
    override val intrinsicSize = androidx.compose.ui.geometry.Size.Unspecified
    override fun applyColorFilter(colorFilter: androidx.compose.ui.graphics.ColorFilter?): Boolean {
        filter = colorFilter
        return true
    }

    override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
        val k = size.minDimension / 24f
        scale(k, k, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            val stack = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.7f, cap = StrokeCap.Round)
            drawLine(Color.White, androidx.compose.ui.geometry.Offset(8.2f, 2.6f), androidx.compose.ui.geometry.Offset(15.8f, 2.6f), 1.7f, StrokeCap.Round, colorFilter = filter)
            drawLine(Color.White, androidx.compose.ui.geometry.Offset(6f, 5f), androidx.compose.ui.geometry.Offset(18f, 5f), 1.7f, StrokeCap.Round, colorFilter = filter)
            val box = androidx.compose.ui.geometry.RoundRect(3.6f, 7.4f, 20.4f, 21.6f, androidx.compose.ui.geometry.CornerRadius(3.4f))
            val note = libraryNote()
            if (filled) {
                val square = androidx.compose.ui.graphics.Path().apply { addRoundRect(box) }
                val cut = androidx.compose.ui.graphics.Path().apply {
                    op(square, note, androidx.compose.ui.graphics.PathOperation.Difference)
                }
                drawPath(cut, Color.White, colorFilter = filter)
            } else {
                drawPath(androidx.compose.ui.graphics.Path().apply { addRoundRect(box.copyInset(0.85f)) }, Color.White, style = stack.copyWidth(1.7f), colorFilter = filter)
                drawPath(note, Color.White, colorFilter = filter)
            }
        }
    }

    private fun androidx.compose.ui.geometry.RoundRect.copyInset(d: Float) =
        androidx.compose.ui.geometry.RoundRect(left + d, top + d, right - d, bottom - d, androidx.compose.ui.geometry.CornerRadius(topLeftCornerRadius.x - d))

    private fun androidx.compose.ui.graphics.drawscope.Stroke.copyWidth(w: Float) =
        androidx.compose.ui.graphics.drawscope.Stroke(width = w, cap = cap, join = StrokeJoin.Round)
}

/**
 * Croma (♪), scelta nella 1.22: una testa ovale inclinata, un gambo e la
 * bandierina che scende curva verso destra; al centro del riquadro.
 */
private fun libraryNote(): androidx.compose.ui.graphics.Path {
    val cx = 10.5f
    val cy = 17.7f
    val head = androidx.compose.ui.graphics.Path().apply {
        addOval(androidx.compose.ui.geometry.Rect(cx - 2.3f, cy - 1.75f, cx + 2.3f, cy + 1.75f))
        val m = androidx.compose.ui.graphics.Matrix()
        m.translate(cx, cy); m.rotateZ(-22f); m.translate(-cx, -cy)
        transform(m)
    }
    val stem = androidx.compose.ui.graphics.Path().apply {
        addRect(androidx.compose.ui.geometry.Rect(11.45f, 9.5f, 12.7f, 17.3f))
    }
    val flag = androidx.compose.ui.graphics.Path().apply {
        moveTo(11.9f, 9.5f)
        lineTo(12.7f, 9.5f)
        cubicTo(13.0f, 11.1f, 16.7f, 11.7f, 15.9f, 15.2f)
        cubicTo(15.6f, 13.2f, 14.0f, 12.5f, 12.7f, 12.4f)
        lineTo(11.9f, 12.4f)
        close()
    }
    return listOf(head, stem, flag).reduce { acc, p ->
        androidx.compose.ui.graphics.Path().apply { op(acc, p, androidx.compose.ui.graphics.PathOperation.Union) }
    }
}

/** Shuffle di Apple Music: due frecce che si incrociano con una curva morbida, punte aperte. */
val ShuffleGlyph: ImageVector by lazy {
    ImageVector.Builder("ShuffleGlyph", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White), strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 7.5f); lineTo(5.6f, 7.5f)
            curveTo(10.2f, 7.5f, 10.8f, 16.5f, 15.4f, 16.5f); lineTo(20f, 16.5f)
            moveTo(3f, 16.5f); lineTo(5.6f, 16.5f)
            curveTo(10.2f, 16.5f, 10.8f, 7.5f, 15.4f, 7.5f); lineTo(20f, 7.5f)
            moveTo(17.2f, 4.7f); lineTo(20f, 7.5f); lineTo(17.2f, 10.3f)
            moveTo(17.2f, 13.7f); lineTo(20f, 16.5f); lineTo(17.2f, 19.3f)
        }
    }.build()
}

/** "Aggiungi a una playlist" come il ⊕ del player di Apple Music: cerchio a tratto con il più. */
val AddCircleGlyph: ImageVector by lazy {
    ImageVector.Builder("AddCircleGlyph", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
            moveTo(21.2f, 12f)
            arcToRelative(9.2f, 9.2f, 0f, true, true, -18.4f, 0f)
            arcToRelative(9.2f, 9.2f, 0f, true, true, 18.4f, 0f)
            moveTo(12f, 7.6f); lineTo(12f, 16.4f)
            moveTo(7.6f, 12f); lineTo(16.4f, 12f)
        }
    }.build()
}

/**
 * Vetro di Apple Music (app iOS, misurato sugli screenshot): sfocatura dietro e un
 * velo chiaro, bianco al 15 % (sul nero da' il grigio #2A2A2C della barra), capsula, bordo
 * sottile chiaro e ombra morbida. La sfocatura vera c'e' da Android 12; prima resta il velo.
 */
fun Modifier.appleGlass(
    state: dev.chrisbanes.haze.HazeState,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
): Modifier = this
    .shadow(20.dp, shape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
    .clip(shape)
    .hazeChild(
        state = state,
        style = dev.chrisbanes.haze.HazeStyle(
            backgroundColor = AppBackground,
            tint = dev.chrisbanes.haze.HazeTint(GlassTint),
            blurRadius = 18.dp,
            noiseFactor = 0f,
            // Senza sfocatura (Android 11 e prima) il velo e' piu' coprente, per restare leggibile.
            fallbackTint = dev.chrisbanes.haze.HazeTint(Color(0xF02A2A2C))
        )
    ) {
        // La sfocatura si calcola a metà risoluzione (1.23): un quarto dei pixel per la GPU, e su
        // un'immagine già sfocata la differenza non si vede. A piena risoluzione era il costo
        // maggiore di ogni fotogramma mentre si scorre.
        inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)
    }
    .border(0.6.dp, Color.White.copy(alpha = 0.14f), shape)

/** Velo del vetro: bianco al 15 %, come la barra di Apple Music. */
val GlassTint = Color.White.copy(alpha = 0.15f)
