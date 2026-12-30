package com.hybris.app.ui.components

import com.hybris.app.ui.theme.barVeil
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.R
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.LocalHybrisPalette
import com.hybris.app.ui.theme.TextPrimary

/**
 * Simbolo di Hybris, tinto col colore del tema: nel tema Adattivo segue la copertina come il
 * resto dell'app (Home in alto a sinistra, intestazioni in alto a destra; 1.24).
 * [chromaInAdattivo]: nel tema Adattivo resta cromatico (avvio, scheda della versione in Impostazioni).
 */
@Composable
fun HybrisLogo(size: Dp, modifier: Modifier = Modifier, chromaInAdattivo: Boolean = false) {
    if (chromaInAdattivo && HybrisThemeState.choice.adaptive) {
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
        modifier.fillMaxWidth().padding(top = 8.dp).height(HeaderHeight).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (title != null) {
            Text(
                title, color = TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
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

/**
 * Luce morbida dietro la parte alta delle pagine, col colore della copertina del brano in ascolto:
 * senza colore dietro il vetro sembra grigio. Senza brano non c'è luce.
 */
internal class PageGlow(val color: State<Color>) {
    val bounds = mutableStateOf<Rect?>(null)
}

internal val LocalPageGlow = compositionLocalOf<PageGlow?> { null }

@Composable
internal fun rememberPageGlow(coverUrl: String?): PageGlow? {
    if (coverUrl.isNullOrBlank()) return null
    val cover = rememberCoverAverage(coverUrl, settleMs = com.hybris.app.ui.MINI_PLAYER_SETTLE_MS)
    val target = cover?.let {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(it.toArgb(), hsv)
        // La media è spesso spenta: la si ravviva, ma una copertina grigia resta grigia.
        if (hsv[1] > 0.12f) hsv[1] = hsv[1].coerceAtLeast(0.60f)
        hsv[2] = hsv[2].coerceAtLeast(0.85f)
        Color(android.graphics.Color.HSVToColor(hsv)).copy(alpha = 0.34f)
    } ?: Color.Transparent
    val color = animateColorAsState(target, tween(600), label = "glow")
    return remember(color) { PageGlow(color) }
}

private fun DrawScope.drawPageGlow(color: Color, pageSize: Size, origin: Offset) {
    if (pageSize.width <= 0f || color.alpha == 0f) return
    fun glow(c: Color, x: Float, y: Float, r: Float) {
        val center = origin + Offset(x, y)
        drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), center, r), r, center)
    }
    glow(color, pageSize.width * 0.1f, pageSize.height * 0.08f, pageSize.width * 0.9f)
    glow(color.copy(alpha = color.alpha * 0.7f), pageSize.width * 0.95f, pageSize.height * 0.2f, pageSize.width * 0.75f)
}

internal fun Modifier.glassGlow(glow: PageGlow?): Modifier {
    if (glow == null) return this
    return onGloballyPositioned { glow.bounds.value = Rect(it.positionInRoot(), it.size.toSize()) }
        .drawBehind { drawPageGlow(glow.color.value, size, Offset.Zero) }
}

/** Ridisegna la stessa luce sopra il fondo opaco di una barra sticky. */
@Composable
internal fun Modifier.glassGlowHere(): Modifier {
    val glow = LocalPageGlow.current ?: return this
    val position = remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { position.value = it.positionInRoot() }
        .drawBehind {
            val page = glow.bounds.value ?: return@drawBehind
            clipRect { drawPageGlow(glow.color.value, page.size, page.topLeft - position.value) }
        }
}

/** Vetro per i controlli dentro la sorgente Haze. Il riflesso si attenua appena sotto il bordo. */
@Composable
internal fun Modifier.lightGlass(shape: Shape = CircleShape): Modifier {
    val fill = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.34f),
            0.16f to Color.White.copy(alpha = 0.18f),
            1f to Color.White.copy(alpha = 0.13f)
        )
    }
    val rim = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.75f),
            0.45f to Color.White.copy(alpha = 0.24f),
            1f to Color.White.copy(alpha = 0.32f)
        )
    }
    return clip(shape).background(fill).border(1.2.dp, rim, shape)
}

/** Vetro delle barre in basso. [veil]: colore steso sulla sfocatura (di base quello delle card). */
@Composable
fun Modifier.appleGlass(
    state: dev.chrisbanes.haze.HazeState,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
    veil: Color? = null,
    elevation: androidx.compose.ui.unit.Dp = 18.dp,
    blur: androidx.compose.ui.unit.Dp = 26.dp
): Modifier {
    val p = LocalHybrisPalette.current
    val cover = veil ?: p.cardSurface.copy(alpha = p.barVeil)
    val shadow = Color.Black.copy(alpha = if (p.light) 0.16f else 0.45f)
    val shine = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (p.light) 0.45f else 0.09f),
        0.55f to Color.Transparent
    )
    return this
        .shadow(elevation, shape, ambientColor = shadow, spotColor = shadow)
        .clip(shape)
        .hazeChild(
            state = state,
            style = dev.chrisbanes.haze.HazeStyle(
                backgroundColor = p.background,
                tint = dev.chrisbanes.haze.HazeTint(cover),
                blurRadius = blur,
                noiseFactor = 0f,
                fallbackTint = dev.chrisbanes.haze.HazeTint(cover.copy(alpha = 0.98f))
            )
        ) {
            inputScale = dev.chrisbanes.haze.HazeInputScale.Fixed(0.5f)
        }
        .background(shine)
        .border(0.8.dp, Glass.edge, shape)
}
