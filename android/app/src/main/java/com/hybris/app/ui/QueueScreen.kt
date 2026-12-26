package com.hybris.app.ui

import androidx.compose.foundation.layout.height
import com.hybris.app.ui.components.HeaderHeight
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.components.NowPlayingRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.i18n.tr

/**
 * Coda: il brano in riproduzione e i prossimi, nell'ordine in cui suoneranno.
 * Trascina la maniglia (o tieni premuto un brano) per spostarlo; la × lo toglie; il tocco lo fa partire.
 */
@Composable
fun QueueScreen(
    queue: QueueUi,
    coverFor: (Track) -> String?,
    onClose: () -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (QueueEntry) -> Unit,
    onPlay: (QueueEntry) -> Unit
) {
    // Copia locale: durante il trascinamento la lista si riordina subito, il player solo a dito alzato.
    val items = remember(queue.upcoming) { queue.upcoming.toMutableStateList() }
    val listState = rememberLazyListState()
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    // All'apertura (e a ogni cambio brano) si parte dall'alto: la lista arriva dopo il primo disegno
    // e senza questo resterebbe ancorata a "Prossimi", nascondendo il brano in riproduzione.
    androidx.compose.runtime.LaunchedEffect(queue.current?.id) { listState.scrollToItem(0) }

    fun onDrag(dy: Float) {
        val key = draggingKey ?: return
        dragOffset += dy
        val visible = listState.layoutInfo.visibleItemsInfo
        val me = visible.firstOrNull { it.key == key } ?: return
        val middle = me.offset + dragOffset + me.size / 2f
        val target = visible.firstOrNull { info ->
            info.key != key && info.key is String && items.any { it.key == info.key } &&
                middle > info.offset && middle < info.offset + info.size
        } ?: return
        val from = items.indexOfFirst { it.key == key }
        val to = items.indexOfFirst { it.key == target.key }
        if (from < 0 || to < 0) return
        items.add(to, items.removeAt(from))
        // Il brano ora occupa il posto del vicino: il dito resta sullo stesso punto.
        dragOffset += (me.offset - target.offset).toFloat()
    }

    fun endDrag() {
        val key = draggingKey ?: return
        val to = items.indexOfFirst { it.key == key }
        if (dragFrom >= 0 && to >= 0 && dragFrom != to) onMove(dragFrom, to)
        draggingKey = null
        dragOffset = 0f
        dragFrom = -1
    }

    fun startDrag(key: String) {
        draggingKey = key
        dragOffset = 0f
        dragFrom = items.indexOfFirst { it.key == key }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(HeaderHeight).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(HybrisIcons.Down, contentDescription = tr("Chiudi coda"), tint = TextPrimary)
            }
            Text(tr("Coda"), color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp).weight(1f))
        }
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
            queue.current?.let { now ->
                item(key = "now_title") { Header(tr("In riproduzione")) }
                item(key = "now") {
                    QueueRow(now, coverFor(now), highlighted = true, trailing = {})
                }
            }
            item(key = "next_title") {
                Header(if (items.isEmpty()) tr("Nessun brano dopo questo") else tr("Prossimi · {0}", countLabel(items.size)))
            }
            itemsIndexed(items, key = { _, e -> e.key }) { _, entry ->
                val dragging = entry.key == draggingKey
                QueueRow(
                    track = entry.track,
                    cover = coverFor(entry.track),
                    highlighted = false,
                    modifier = Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else 0f
                            shadowElevation = if (dragging) 12f else 0f
                        }
                        .background(if (dragging) CardSurface else Color.Transparent)
                        .pointerInput(entry.key) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { startDrag(entry.key) },
                                onDrag = { change, amount -> change.consume(); onDrag(amount.y) },
                                onDragEnd = { endDrag() },
                                onDragCancel = { endDrag() }
                            )
                        }
                        .clickable(enabled = draggingKey == null) { onPlay(entry) },
                    trailing = {
                        IconButton(onClick = { onRemove(entry) }, enabled = draggingKey == null) {
                            Icon(HybrisIcons.Close, contentDescription = tr("Togli dalla coda"), tint = TextSecondary)
                        }
                        Box(
                            Modifier
                                .size(44.dp)
                                .pointerInput(entry.key) {
                                    detectVerticalDragGestures(
                                        onDragStart = { startDrag(entry.key) },
                                        onVerticalDrag = { change, dy -> change.consume(); onDrag(dy) },
                                        onDragEnd = { endDrag() },
                                        onDragCancel = { endDrag() }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(HybrisIcons.Drag, contentDescription = tr("Sposta"), tint = TextPrimary)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
    )
}

@Composable
private fun QueueRow(
    track: Track,
    cover: String?,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(cover, Modifier.size(48.dp), cornerRadius = 10.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            NowPlayingRow(highlighted) {
                Text(
                    track.title, color = if (highlighted) Accent else TextPrimary, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                if (track.recommended) tr("{0} · consigliato", track.artist) else track.artist,
                color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}
