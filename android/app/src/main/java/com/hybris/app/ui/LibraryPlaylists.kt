package com.hybris.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.hybris.app.data.local.PlaylistSummary
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.TextSecondary
import kotlin.math.abs
import com.hybris.app.i18n.tr

/** Larghezza della maniglia a destra di ogni riga: lì il trascinamento parte subito. */
private val HandleWidth = 52.dp

/**
 * Playlist della libreria, riordinabili col dito: pressione lunga sulla riga, oppure trascinando
 * subito la maniglia a destra. Durante il trascinamento la lista si riordina sul posto e scorre da
 * sola vicino ai bordi; il nuovo ordine si salva una volta sola, a dito alzato ([onReorder]).
 *
 * Il gesto è ascoltato dalla lista intera, non dalle singole righe: una riga che durante lo
 * scorrimento automatico viene riciclata dalla LazyColumn annullerebbe il proprio gesto a metà
 * (succedeva nella prima versione, col dito ancora appoggiato).
 */
@Composable
internal fun ReorderablePlaylists(
    playlists: List<PlaylistSummary>,
    onOpen: (Long) -> Unit,
    onReorder: (List<Long>) -> Unit,
    /** Righe fisse sopra le playlist (Brani preferiti, Download): chiavi String, non si trascinano. */
    header: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {}
) {
    // Copia locale, sempre la stessa lista: si riordina subito; il database (e quindi [playlists])
    // solo a dito alzato. Le novità dal database arrivano qui quando non si sta trascinando.
    val items = remember { playlists.toMutableStateList() }
    val latest by rememberUpdatedState(playlists)
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 14.dp.toPx() }
    val save by rememberUpdatedState(onReorder)

    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var startOrder by remember { mutableStateOf<List<Long>>(emptyList()) }

    LaunchedEffect(playlists) {
        if (draggingId != null) return@LaunchedEffect
        val newFirst = playlists.firstOrNull()?.playlist?.id
        val isNew = newFirst != null && items.none { it.playlist.id == newFirst }
        items.replaceWith(playlists)
        // Playlist appena creata o importata (compare in cima): la mostra, invece di restare sulla
        // riga che prima era la prima e lasciarla nascosta sopra.
        if (isNew) listState.scrollToItem(0)
    }

    /** Sposta la riga trascinata al posto della riga sotto il suo centro, se ce n'è una. */
    fun follow(dy: Float) {
        val id = draggingId ?: return
        dragOffset += dy
        val visible = listState.layoutInfo.visibleItemsInfo
        val me = visible.firstOrNull { it.key == id } ?: return
        val middle = me.offset + dragOffset + me.size / 2f
        val target = visible.firstOrNull { info ->
            info.key != id && middle > info.offset && middle < info.offset + info.size
        } ?: return
        val from = items.indexOfFirst { it.playlist.id == id }
        val to = items.indexOfFirst { it.playlist.id == target.key }
        if (from < 0 || to < 0) return
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        items.add(to, items.removeAt(from))
        // La LazyColumn segue la chiave della prima riga visibile: se è quella spostata, la lista
        // salterebbe con lei. Resta invece ferma dov'era.
        if (from == firstIndex || to == firstIndex) listState.requestScrollToItem(firstIndex, firstOffset)
        // La riga ora occupa il posto del vicino: resta sotto il dito.
        dragOffset += (me.offset - target.offset).toFloat()
    }

    fun start(id: Long) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        startOrder = items.map { it.playlist.id }
        draggingId = id
        dragOffset = 0f
    }

    fun end() {
        if (draggingId == null) return
        draggingId = null
        dragOffset = 0f
        val order = items.map { it.playlist.id }
        if (order != startOrder) save(order)
        // Ordine invariato: nessun salvataggio, quindi nessun nuovo elenco dal database; si
        // riallinea qui, nel caso sia cambiato qualcosa durante il trascinamento.
        else items.replaceWith(latest)
    }

    fun move(id: Long, by: Int) {
        val from = items.indexOfFirst { it.playlist.id == id }
        val to = from + by
        if (from < 0 || to !in items.indices) return
        items.add(to, items.removeAt(from))
        save(items.map { it.playlist.id })
    }

    // Scorrimento automatico: più il dito è vicino al bordo, più la lista corre.
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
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
            if (moved != 0f) {
                // La lista è scorsa sotto il dito: la riga trascinata resta ferma sullo schermo.
                follow(moved)
            }
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current),
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                val handlePx = HandleWidth.toPx()
                awaitEachGesture {
                    // Passaggio Initial: la lista vede il tocco prima delle righe e del proprio
                    // scorrimento, così durante il trascinamento nessuno dei due lo usa.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val id = rowAt(listState, down.position.y) ?: return@awaitEachGesture
                    val onHandle = down.position.x >= size.width - handlePx
                    val slop = viewConfiguration.touchSlop
                    val begun = if (onHandle) {
                        // Maniglia: parte appena il dito si muove in verticale oltre la soglia.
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
                        // Riga: pressione lunga e ferma. Se il dito si sposta prima, è uno scorrimento.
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
                            // Lo spostamento si legge prima di consumare (dopo varrebbe zero). Anche il
                            // dito alzato si consuma: niente clic sulla riga a fine trascinamento.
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
    ) {
        header()
        items(items, key = { it.playlist.id }) { summary ->
            val id = summary.playlist.id
            val dragging = id == draggingId
            Row(
                Modifier
                    .fillMaxWidth()
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (dragging) dragOffset else 0f
                        shadowElevation = if (dragging) 16f else 0f
                        scaleX = if (dragging) 1.02f else 1f
                        scaleY = if (dragging) 1.02f else 1f
                    }
                    .background(if (dragging) CardSurface else Color.Transparent)
                    .clickable(enabled = draggingId == null) { onOpen(id) }
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(tr("Sposta su")) { move(id, -1); true },
                            CustomAccessibilityAction(tr("Sposta giù")) { move(id, 1); true }
                        )
                    }
                    .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverImage(summary.coverUrl, Modifier.size(56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        summary.playlist.name, color = Color.White, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${sourceName(summary.playlist.source)} • ${countLabel(summary.trackCount)}",
                        color = TextSecondary, fontSize = 13.sp
                    )
                }
                Box(Modifier.size(HandleWidth), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.DragHandle, contentDescription = tr("Trascina per spostare"), tint = TextSecondary)
                }
            }
        }
    }
}

/** Chiave (id playlist) della riga visibile all'altezza [y], in coordinate della lista. */
private fun rowAt(state: LazyListState, y: Float): Long? =
    state.layoutInfo.visibleItemsInfo
        .firstOrNull { y >= it.offset && y < it.offset + it.size }
        ?.key as? Long

private fun <T> SnapshotStateList<T>.replaceWith(source: List<T>) {
    if (this == source) return
    clear()
    addAll(source)
}
