package com.hybris.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.data.lyrics.Lrc
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.i18n.I18n
import com.hybris.app.i18n.tr
import com.hybris.app.ui.LyricsUi
import com.hybris.app.ui.theme.CoverPalettes
import kotlinx.coroutines.delay

/** Pannello testo del player: righe sincronizzate che seguono la musica, o testo semplice. */
@Composable
fun LyricsPanel(
    state: LyricsUi,
    positionMs: State<Long>,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onShift: (Long) -> Unit = {}
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        when (state) {
            LyricsUi.Hidden, LyricsUi.Loading -> Message(tr("Cerco il testo…"), loading = true)
            is LyricsUi.Failed -> Message(tr("Testo non caricato: {0}", state.message), HybrisIcons.Refresh, retry = onRetry)
            is LyricsUi.Ready -> when (val r = state.result) {
                is LyricsResult.Synced -> SyncedLyrics(r, positionMs.value, isPlaying, onSeek, onShift)
                is LyricsResult.Plain -> Column(Modifier.fillMaxSize()) {
                    Text(
                        tr("Testo non sincronizzato"),
                        color = CoverPalettes.PLAYER_SECONDARY, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        r.text, color = Color.White, fontSize = 18.sp, lineHeight = 28.sp,
                        modifier = Modifier.weight(1f).fadedEdges().verticalScroll(rememberScrollState()).padding(vertical = 24.dp)
                    )
                    Source()
                }
                LyricsResult.Instrumental -> Message(tr("Brano strumentale"), HybrisIcons.Note)
                LyricsResult.NotFound -> Message(tr("Testo non disponibile per questo brano"))
            }
        }
    }
}

@Composable
private fun Message(text: String, icon: ImageVector = HybrisIcons.Lyrics, loading: Boolean = false, retry: (() -> Unit)? = null) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (loading) CircularProgressIndicator(Modifier.size(32.dp), color = Color.White)
        else Icon(icon, null, tint = Color.White, modifier = Modifier.size(36.dp))
        Text(text, color = CoverPalettes.PLAYER_SECONDARY, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp))
        if (retry != null) TextButton(onClick = retry) { Text(tr("Riprova"), color = Color.White) }
    }
}

private fun Modifier.fadedEdges(): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val edge = minOf(24.dp.toPx(), size.height * 0.12f).coerceAtLeast(1f)
    val top = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), endY = edge)
    val bottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = size.height - edge)
    onDrawWithContent {
        drawContent()
        drawRect(top, blendMode = BlendMode.DstOut)
        drawRect(bottom, blendMode = BlendMode.DstOut)
    }
}

@Composable
private fun Source() {
    Text(tr("Testo: LRCLIB"), color = CoverPalettes.PLAYER_SECONDARY, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun SyncedLyrics(
    lyrics: LyricsResult.Synced,
    positionMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    onShift: (Long) -> Unit
) {
    val lines = lyrics.lines
    val offset = lyrics.offsetMs
    // La posizione arriva ogni 500 ms: in mezzo si stima col tempo trascorso, per cambiare riga puntuali.
    val smooth = produceState(positionMs, positionMs, isPlaying) {
        val base = positionMs
        val t0 = SystemClock.elapsedRealtime()
        value = base
        while (isPlaying) {
            delay(100)
            value = base + (SystemClock.elapsedRealtime() - t0)
        }
    }
    // Con lo spostamento > 0 il testo arriva dopo: si guarda un istante precedente.
    val current by remember(lines, offset, smooth) {
        derivedStateOf { Lrc.currentIndex(lines, smooth.value + LEAD_MS - offset) }
    }
    val listState = rememberLazyListState()
    var userScrollAt by remember { mutableLongStateOf(0L) }

    // Se scorri a mano, il testo non ti riporta alla riga corrente per qualche secondo.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start || it is DragInteraction.Stop) userScrollAt = SystemClock.elapsedRealtime()
        }
    }
    LaunchedEffect(current) {
        if (current >= 0 && SystemClock.elapsedRealtime() - userScrollAt > MANUAL_SCROLL_PAUSE_MS) {
            listState.animateScrollToItem(current)
        }
    }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // La riga corrente resta a circa un terzo dell'altezza.
            LazyColumn(
                state = listState, modifier = Modifier.fillMaxSize().fadedEdges(),
                contentPadding = PaddingValues(top = maxHeight * 0.3f, bottom = maxHeight * 0.6f),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(lines) { index, line ->
                    val color by animateColorAsState(
                        when {
                            index == current -> Color.White
                            index < current -> Color.White.copy(alpha = 0.66f)
                            else -> CoverPalettes.PLAYER_SECONDARY
                        },
                        label = "lyricColor"
                    )
                    Text(
                        line.text.ifBlank { "♪" },
                        color = color,
                        fontSize = if (index == current) 24.sp else 21.sp,
                        lineHeight = 30.sp,
                        fontWeight = if (index == current) FontWeight.Bold else FontWeight.SemiBold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSeek((line.timeMs + offset).coerceAtLeast(0L)) }
                    )
                }
            }
        }
        if (offset == 0L && lyrics.versionDiffSec >= VERSION_HINT_SEC) {
            Text(
                tr("La versione del testo dura {0} più o meno del brano: se è fuori tempo, usa − se arriva in ritardo, + se arriva in anticipo.", secondsLabel(lyrics.versionDiffSec)),
                color = CoverPalettes.PLAYER_SECONDARY, fontSize = 11.sp, modifier = Modifier.heightIn(max = 60.dp).verticalScroll(rememberScrollState()).padding(top = 4.dp)
            )
        }
        SyncControls(offset, onShift)
    }
}

/** Testo fuori tempo: − lo anticipa, + lo ritarda di mezzo secondo; il valore al centro lo azzera. */
@Composable
private fun SyncControls(offsetMs: Long, onShift: (Long) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inline = maxWidth >= 360.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
        val pillWidth = minOf(320.dp, if (inline) maxWidth * 0.68f else maxWidth)
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (inline) Text(tr("Testo: LRCLIB"), color = CoverPalettes.PLAYER_SECONDARY, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Row(
                    Modifier.widthIn(max = pillWidth).fillMaxWidth()
                        .clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) { onShift(-SHIFT_STEP_MS) }, contentAlignment = Alignment.Center) {
                        Text(tr("− 0,5 s"), color = Color.White, fontSize = 13.sp)
                    }
                    Row(
                        Modifier.weight(1.35f).heightIn(min = 48.dp)
                            .clickable(enabled = offsetMs != 0L, role = Role.Button, onClickLabel = tr("Azzera")) { onShift(0L) },
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (offsetMs == 0L) tr("Sincronia") else offsetLabel(offsetMs),
                            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                        )
                        if (offsetMs != 0L) Icon(HybrisIcons.Refresh, null, tint = Color.White, modifier = Modifier.padding(start = 4.dp).size(15.dp))
                    }
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) { onShift(SHIFT_STEP_MS) }, contentAlignment = Alignment.Center) {
                        Text(tr("+ 0,5 s"), color = Color.White, fontSize = 13.sp)
                    }
                }
            }
            if (!inline) Source()
        }
    }
}

private fun offsetLabel(ms: Long): String =
    String.format(I18n.locale, "%+.1f s", ms / 1000.0)

private fun secondsLabel(sec: Double): String =
    if (sec < 10) String.format(I18n.locale, "%.1f s", sec) else "${sec.toLong()} s"

private const val SHIFT_STEP_MS = 500L
/** Oltre questa differenza di durata si avvisa che il testo può non tornare. */
private const val VERSION_HINT_SEC = 1.5

/** Mostra la riga un attimo prima, come fa l'occhio che legge. */
private const val LEAD_MS = 150L
private const val MANUAL_SCROLL_PAUSE_MS = 3_000L
