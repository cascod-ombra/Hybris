package com.hybris.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.data.lyrics.Lrc
import com.hybris.app.data.lyrics.LrcLine
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.ui.LyricsUi
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

/** Pannello testo del player: righe sincronizzate che seguono la musica, o testo semplice. */
@Composable
fun LyricsPanel(
    state: LyricsUi,
    positionMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onShift: (Long) -> Unit = {}
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        when (state) {
            LyricsUi.Hidden, LyricsUi.Loading -> CircularProgressIndicator(Modifier.size(32.dp), color = Accent)
            is LyricsUi.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Message(tr("Testo non caricato: {0}", state.message))
                TextButton(onClick = onRetry) { Text(tr("Riprova"), color = Accent) }
            }
            is LyricsUi.Ready -> when (val r = state.result) {
                is LyricsResult.Synced -> SyncedLyrics(r, positionMs, isPlaying, onSeek, onShift)
                is LyricsResult.Plain -> Column(Modifier.fillMaxSize()) {
                    Text(
                        tr("Testo non sincronizzato"),
                        color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        r.text, color = Color.White, fontSize = 18.sp, lineHeight = 28.sp,
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())
                    )
                    Source()
                }
                LyricsResult.Instrumental -> Message(tr("Brano strumentale"))
                LyricsResult.NotFound -> Message(tr("Testo non disponibile per questo brano"))
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, color = TextSecondary, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
}

@Composable
private fun Source() {
    Text(tr("Testo: LRCLIB"), color = TextSecondary.copy(alpha = 0.6f), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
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
    val smooth by produceState(positionMs, positionMs, isPlaying) {
        val base = positionMs
        val t0 = SystemClock.elapsedRealtime()
        value = base
        while (isPlaying) {
            delay(100)
            value = base + (SystemClock.elapsedRealtime() - t0)
        }
    }
    // Con lo spostamento > 0 il testo arriva dopo: si guarda un istante precedente.
    val current = Lrc.currentIndex(lines, smooth + LEAD_MS - offset)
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
                state = listState,
                contentPadding = PaddingValues(top = maxHeight * 0.3f, bottom = maxHeight * 0.6f),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(lines) { index, line ->
                    val color by animateColorAsState(
                        when {
                            index == current -> Color.White
                            index < current -> Color.White.copy(alpha = 0.45f)
                            else -> TextSecondary.copy(alpha = 0.75f)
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
                color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)
            )
        }
        SyncControls(offset, onShift)
    }
}

/** Testo fuori tempo: − lo anticipa, + lo ritarda di mezzo secondo; il valore al centro lo azzera. */
@Composable
private fun SyncControls(offsetMs: Long, onShift: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            tr("Testo: LRCLIB"), color = TextSecondary.copy(alpha = 0.6f), fontSize = 11.sp,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = { onShift(-SHIFT_STEP_MS) }) { Text("− 0,5 s", color = Color.White, fontSize = 13.sp) }
        Row(
            Modifier
                .clickable(enabled = offsetMs != 0L, onClickLabel = tr("Azzera")) { onShift(0L) }
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (offsetMs == 0L) tr("Sincronia") else offsetLabel(offsetMs),
                color = if (offsetMs == 0L) TextSecondary else Accent,
                fontSize = 13.sp
            )
            if (offsetMs != 0L) Icon(HybrisIcons.Refresh, contentDescription = null, tint = Accent, modifier = Modifier.padding(start = 6.dp).size(15.dp))
        }
        TextButton(onClick = { onShift(SHIFT_STEP_MS) }) { Text("+ 0,5 s", color = Color.White, fontSize = 13.sp) }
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
