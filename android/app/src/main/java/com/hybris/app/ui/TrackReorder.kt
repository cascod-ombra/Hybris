package com.hybris.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.hybris.app.model.Track
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Sposta [id] di [by] posti (negativo = su) senza uscire dalla lista; stessa lista se non si può. */
internal fun movedIds(ids: List<String>, id: String, by: Int): List<String> {
    val from = ids.indexOf(id)
    val to = from + by
    if (from < 0 || to !in ids.indices) return ids
    return ids.toMutableList().also { it.add(to, it.removeAt(from)) }
}

/**
 * Riordino dei brani di una playlist col dito, nella modalità modifica: pressione lunga sulla riga
 * oppure trascinando subito la maniglia a destra. Stesso funzionamento di [ReorderablePlaylists]:
 * il gesto è ascoltato dalla lista intera (le righe riciclate durante lo scorrimento automatico
 * annullerebbero il proprio), la lista si riordina sul posto e il nuovo ordine si salva una volta
 * sola, a dito alzato.
 */
@Stable
internal class TrackReorder(
    private val listState: LazyListState,
    private val haptics: HapticFeedback,
    private val handlePx: Float,
    private val save: (List<String>) -> Unit
) {
    val items: SnapshotStateList<Track> = mutableListOf<Track>().toMutableStateList()
    var draggingId by mutableStateOf<String?>(null)
        private set
    var dragOffset by mutableFloatStateOf(0f)
        private set
    private var startOrder: List<String> = emptyList()
    var latest: List<Track> = emptyList()

    private fun keyed(key: Any?): String? = (key as? String)?.takeIf { k -> items.any { it.id == k } }

    /** Sposta la riga trascinata al posto della riga sotto il suo centro, se ce n'è una. */
    fun follow(dy: Float) {
        val id = draggingId ?: return
        dragOffset += dy
        val visible = listState.layoutInfo.visibleItemsInfo
        val me = visible.firstOrNull { it.key == id } ?: return
        val middle = me.offset + dragOffset + me.size / 2f
        val target = visible.firstOrNull { info ->
            info.key != id && keyed(info.key) != null && middle > info.offset && middle < info.offset + info.size
        } ?: return
        val from = items.indexOfFirst { it.id == id }
        val to = items.indexOfFirst { it.id == target.key }
        if (from < 0 || to < 0) return
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        items.add(to, items.removeAt(from))
        // La LazyColumn segue la chiave della prima riga visibile: se è quella spostata resta ferma.
        if (me.index == firstIndex || target.index == firstIndex) listState.requestScrollToItem(firstIndex, firstOffset)
        dragOffset += (me.offset - target.offset).toFloat()
    }

    private fun start(id: String) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        startOrder = items.map { it.id }
        draggingId = id
        dragOffset = 0f
    }

    private fun end() {
        if (draggingId == null) return
        draggingId = null
        dragOffset = 0f
        val order = items.map { it.id }
        if (order != startOrder) save(order)
        else sync(latest)
    }

    /** Ordine del database: si copia solo quando non si sta trascinando. */
    fun sync(source: List<Track>) {
        latest = source
        if (draggingId != null) return
        if (items.map { it.id } != source.map { it.id } || items.toList() != source) {
            items.clear()
            items.addAll(source)
        }
    }

    /** Alternativa al trascinamento (accessibilità): un posto su o giù. */
    fun move(id: String, by: Int) {
        val ids = items.map { it.id }
        val next = movedIds(ids, id, by)
        if (next == ids) return
        val byId = items.associateBy { it.id }
        items.clear()
        items.addAll(next.mapNotNull { byId[it] })
        save(next)
    }

    /** Scorrimento automatico vicino ai bordi: più il dito è vicino, più la lista corre. */
    suspend fun autoScroll(edge: Float, maxStep: Float) {
        while (draggingId != null) {
            withFrameNanos { }
            val info = listState.layoutInfo
            val me = info.visibleItemsInfo.firstOrNull { it.key == draggingId } ?: continue
            val top = me.offset + dragOffset
            val bottom = top + me.size
            val step = when {
                top < info.viewportStartOffset + edge ->
                    -maxStep * ((info.viewportStartOffset + edge - top) / edge).coerceIn(0f, 1f)
                bottom > info.viewportEndOffset - edge ->
                    maxStep * ((bottom - (info.viewportEndOffset - edge)) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (step == 0f) continue
            val moved = listState.scrollBy(step)
            if (moved != 0f) follow(moved)
        }
    }

    val gestures: Modifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            // Passaggio Initial: la lista vede il tocco prima delle righe e del proprio scorrimento.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val id = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { down.position.y >= it.offset && down.position.y < it.offset + it.size }
                ?.let { keyed(it.key) } ?: return@awaitEachGesture
            // Il tocco sul tasto meno (a sinistra) non è mai un trascinamento.
            val onHandle = down.position.x >= size.width - handlePx
            val slop = viewConfiguration.touchSlop
            val begun = if (onHandle) {
                var total = 0f
                var ok = false
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    total += change.positionChange().y
                    change.consume()
                    if (abs(total) > slop) { ok = true; break }
                }
                ok
            } else {
                var moved = false
                val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var dist = 0f
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes
                            .firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        dist += change.positionChange().getDistance()
                        if (dist > slop || change.isConsumed) { moved = true; break }
                    }
                } == null
                timedOut && !moved
            }
            if (!begun) return@awaitEachGesture
            start(id)
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    val dy = change.positionChange().y
                    change.consume()
                    if (!change.pressed) break
                    follow(dy)
                }
            } finally {
                end()
            }
        }
    }
}

@Composable
internal fun rememberTrackReorder(
    tracks: List<Track>,
    listState: LazyListState,
    onReorder: (List<String>) -> Unit
): TrackReorder {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val save by rememberUpdatedState(onReorder)
    val handlePx = with(density) { 64.dp.toPx() }
    val edge = with(density) { 72.dp.toPx() }
    val maxStep = with(density) { 14.dp.toPx() }
    val state = remember(listState) { TrackReorder(listState, haptics, handlePx) { save(it) }.also { it.sync(tracks) } }
    LaunchedEffect(tracks) { state.sync(tracks) }
    LaunchedEffect(state.draggingId) {
        if (state.draggingId != null) state.autoScroll(edge, maxStep)
    }
    return state
}
