package com.hybris.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Pagina del carosello: il brano prima, quello in corso o il successivo. */
enum class SwipePage { PREVIOUS, CURRENT, NEXT }

/**
 * Cambio brano trascinando, come su Spotify: il brano in corso segue il dito e quello accanto
 * entra insieme dal lato opposto. Si cambia oltre [commitFraction] della larghezza o con un
 * colpo veloce; al rilascio il carosello finisce la corsa e resta lì finché non arriva il brano
 * nuovo ([currentKey] cambia), così non si vede la copertina vecchia tornare indietro. Se il
 * brano non cambia entro poco (errore, coda finita) torna al suo posto.
 *
 * Ogni pagina resta legata al suo brano ([pageKey]): la copertina accanto, già disegnata, diventa
 * quella in corso senza ricaricarsi, e lo spostamento torna a zero nello stesso fotogramma in cui
 * arriva il brano nuovo. Così non si vedono copertine sovrapposte o sbagliate per un attimo.
 *
 * Senza brano prima ([hasPrevious] false) il trascinamento verso destra fa resistenza e al
 * rilascio riavvolge il brano in corso. Solo i movimenti orizzontali: lo scorrimento verticale
 * del player resta libero.
 */
@Composable
fun TrackSwipe(
    currentKey: Any?,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    commitFraction: Float = 0.3f,
    gap: Dp = 20.dp,
    pageKey: (SwipePage) -> Any? = { it },
    page: @Composable (SwipePage) -> Unit
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val prev by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    val canPrev by rememberUpdatedState(hasPrevious)
    val canNext by rememberUpdatedState(hasNext)
    val keyNow by rememberUpdatedState(currentKey)
    // Brano per cui vale lo spostamento: con un brano diverso la posizione è subito zero.
    var heldFor by remember { mutableStateOf(currentKey) }
    val gapPx = with(density) { gap.toPx() }
    val flingPx = with(density) { FLING_DP_PER_S.dp.toPx() }

    // Arrivato il brano nuovo, la pagina accanto è diventata quella in corso: si torna a zero senza animare.
    LaunchedEffect(currentKey) {
        offset.snapTo(0f)
        heldFor = currentKey
    }
    fun shown(): Float = if (heldFor == keyNow) offset.value else 0f

    BoxWithConstraints(modifier.clipToBounds()) {
        val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val step = width + gapPx
        Box(
            Modifier.pointerInput(Unit) {
                val tracker = VelocityTracker()
                var armed = false
                detectHorizontalDragGestures(
                    onDragStart = { tracker.resetTracking(); armed = false; heldFor = keyNow },
                    onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } },
                    onDragEnd = {
                        val d = swipeDecision(offset.value, tracker.calculateVelocity().x, width, commitFraction, flingPx, canNext)
                        scope.launch {
                            when {
                                d == 1 -> commit(offset, -step) { next() }
                                d == -1 && canPrev -> commit(offset, step) { prev() }
                                d == -1 -> {
                                    // Nessun brano prima: riparte quello in corso, la copertina torna al suo posto.
                                    prev()
                                    offset.animateTo(0f, spring())
                                }
                                else -> offset.animateTo(0f, spring())
                            }
                        }
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val x = offset.value
                        // Senza un brano da quella parte il dito trova resistenza.
                        val resist = (delta > 0 && x >= 0f && !canPrev) || (delta < 0 && x <= 0f && !canNext)
                        val target = (x + if (resist) delta * 0.3f else delta).coerceIn(-step, step)
                        scope.launch { offset.snapTo(target) }
                        val nowArmed = (target <= -width * commitFraction && canNext) || target >= width * commitFraction
                        if (nowArmed && !armed) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        armed = nowArmed
                    }
                )
            }
        ) {
            val x = shown()
            val pages = buildList {
                add(SwipePage.CURRENT to 0f)
                if (x < 0f && hasNext) add(SwipePage.NEXT to step)
                if (x > 0f && hasPrevious) add(SwipePage.PREVIOUS to -step)
            }
            for ((p, shift) in pages) {
                key(pageKey(p) ?: p) {
                    Box(Modifier.graphicsLayer { translationX = shown() + shift }) { page(p) }
                }
            }
        }
    }
}

/** Porta il carosello sulla pagina accanto, cambia brano e aspetta che arrivi (poi lo rimette a zero). */
private suspend fun commit(offset: Animatable<Float, *>, to: Float, action: () -> Unit) {
    offset.animateTo(to, tween(COMMIT_MS, easing = FastOutSlowInEasing))
    action()
    // Il LaunchedEffect su currentKey lo rimette a zero; se il brano non cambia si torna indietro.
    delay(STUCK_MS)
    if (offset.value == to) offset.animateTo(0f, spring())
}

/** Velocità oltre la quale basta un colpo, anche corto (dp al secondo). */
private const val FLING_DP_PER_S = 900
private const val COMMIT_MS = 180
private const val STUCK_MS = 1500L

/** Al rilascio: 1 = successivo, -1 = precedente, 0 = resta. Basta la distanza o un colpo veloce nella stessa direzione. */
internal fun swipeDecision(x: Float, velocity: Float, width: Float, commitFraction: Float, fling: Float, hasNext: Boolean): Int {
    val toNext = hasNext && (x <= -width * commitFraction || (velocity <= -fling && x < 0f))
    if (toNext) return 1
    val toPrev = x >= width * commitFraction || (velocity >= fling && x > 0f)
    return if (toPrev) -1 else 0
}
