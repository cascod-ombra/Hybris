package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.OutlinedButton
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hybris.app.data.local.TopArtistRow
import com.hybris.app.data.local.TopTrackRow
import com.hybris.app.data.stats.StatsPeriod
import com.hybris.app.data.stats.StatsRepository
import com.hybris.app.data.stats.StatsSummary
import com.hybris.app.data.stats.fixedLabel
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CtaColors
import com.hybris.app.ui.theme.CtaInk
import com.hybris.app.ui.theme.StoryColors
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.time.format.TextStyle
import java.util.Locale
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

private val IT: Locale get() = I18n.locale

internal fun num(n: Int): String = String.format(IT, "%,d", n)

/** "95 min", "3 h 10 min", "1.204 h". */
internal fun minutesLabel(minutes: Int): String = when {
    minutes < 120 -> "${num(minutes)} min"
    minutes < 6000 -> tr("{0} h {1} min", minutes / 60, minutes % 60)
    else -> "${num(minutes / 60)} h"
}

private fun comparisonLabel(s: StatsSummary): String? {
    val prev = s.previousMinutes ?: return null
    val what = when (s.range.period) {
        StatsPeriod.WEEK -> tr("alla settimana prima")
        StatsPeriod.MONTH -> tr("al mese prima")
        StatsPeriod.YEAR -> tr("all'anno prima")
        StatsPeriod.ALL -> return null
    }
    if (prev == 0) return if (s.minutes > 0) tr("Prima non avevi ascolti: si parte!") else null
    val pct = ((s.minutes - prev) * 100.0 / prev).toInt()
    return when {
        pct > 0 -> tr("+{0}% rispetto {1}", pct, what)
        pct < 0 -> tr("{0}% rispetto {1}", pct, what)
        else -> tr("Come {0}", what)
    }
}

/** Versione corta per la scheda KPI: "-62% vs sett. prima"; null se non c'è confronto. */
private fun comparisonShort(s: StatsSummary): Pair<String, Int>? {
    val prev = s.previousMinutes ?: return null
    val what = when (s.range.period) {
        StatsPeriod.WEEK -> tr("sett. prima")
        StatsPeriod.MONTH -> tr("mese prima")
        StatsPeriod.YEAR -> tr("anno prima")
        StatsPeriod.ALL -> return null
    }
    if (prev == 0) return if (s.minutes > 0) tr("prima: nessun ascolto") to 0 else null
    val pct = ((s.minutes - prev) * 100.0 / prev).toInt()
    return when {
        pct > 0 -> tr("+{0}% vs {1}", pct, what) to 1
        pct < 0 -> tr("{0}% vs {1}", pct, what) to -1
        else -> tr("come {0}", what) to 0
    }
}

// ================================================================== Schermata statistiche

@Composable
fun StatsScreen(viewModel: MainViewModel, nav: BrowseNav) {
    var period by rememberSaveable { mutableStateOf(StatsPeriod.WEEK) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var wrapped by remember { mutableStateOf<StatsSummary?>(null) }
    val summary by produceState<StatsSummary?>(null, period, offset) {
        value = null
        value = runCatching { viewModel.statsSummary(period, offset) }.getOrNull()
    }

    LazyColumn(Modifier.fillMaxSize().background(AppBackground), contentPadding = PaddingValues(bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = nav.back) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Indietro"), tint = Color.White)
                }
                Text(tr("Le tue statistiche"), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(StatsPeriod.entries) { p ->
                    FilterChip(
                        selected = period == p,
                        onClick = { period = p; offset = 0 },
                        label = { Text(p.label) },
                        colors = chipColors()
                    )
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (period != StatsPeriod.ALL) {
                    IconButton(onClick = { offset-- }) {
                        Icon(Icons.Outlined.KeyboardArrowLeft, tr("Periodo precedente"), tint = Color.White)
                    }
                }
                Text(
                    summary?.range?.label ?: " ",
                    color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f)
                )
                if (period != StatsPeriod.ALL) {
                    IconButton(onClick = { offset++ }, enabled = offset < 0) {
                        Icon(
                            Icons.Outlined.KeyboardArrowRight, tr("Periodo successivo"),
                            tint = if (offset < 0) Color.White else ElevatedSurface
                        )
                    }
                }
            }
        }
        val s = summary
        when {
            s == null -> item {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Accent)
                }
            }
            s.isEmpty -> item {
                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(tr("Nessun ascolto in questo periodo"), color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tr("Come su Spotify conta un brano ascoltato per almeno 30 secondi. I dati restano solo sul telefono."),
                        color = TextSecondary, fontSize = 13.sp, textAlign = TextAlign.Center
                    )
                }
            }
            else -> {
                item { KpiGrid(s) }
                item { WrappedCta(s) { wrapped = s } }
                item { ListeningChart(s) }
                item { HourChart(s) }
                if (s.topTracks.isNotEmpty()) {
                    item { SectionTitle(tr("Brani più ascoltati")) }
                    itemsIndexed(s.topTracks, key = { _, t -> "t" + t.trackId }) { index, row ->
                        TopTrackLine(index + 1, row) {
                            viewModel.playTracks(viewModel.topTracksOf(s), index, viewModel.wrappedPlaylistName(s))
                        }
                    }
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = { viewModel.playWrapped(s) },
                                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = com.hybris.app.ui.theme.OnAccent)
                            ) {
                                Icon(Icons.Filled.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text(tr("Riproduci"), fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(onClick = { viewModel.saveWrapped(s) }) {
                                Icon(Icons.Outlined.LibraryAdd, null, tint = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text(tr("Salva playlist"), color = Color.White)
                            }
                        }
                    }
                }
                if (s.topArtists.isNotEmpty()) {
                    item { SectionTitle(tr("Artisti più ascoltati")) }
                    itemsIndexed(s.topArtists, key = { _, a -> "a" + a.name }) { index, row ->
                        TopArtistLine(index + 1, row)
                    }
                }
            }
        }
    }

    wrapped?.let { w -> WrappedStory(w, viewModel) { wrapped = null } }
}

@Composable
private fun KpiGrid(s: StatsSummary) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val cmp = comparisonShort(s)
            Kpi(
                tr("Tempo di ascolto"), minutesLabel(s.minutes), cmp?.first, Modifier.weight(1f),
                noteColor = if ((cmp?.second ?: 1) < 0) TextSecondary else Accent
            )
            Kpi(tr("Ascolti"), num(s.plays), tr("brani da 30 s in su"), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Kpi(tr("Brani diversi"), num(s.distinctTracks), null, Modifier.weight(1f))
            val newNote = when {
                s.newArtists == 1 -> tr("1 nuovo")
                s.newArtists > 1 -> tr("{0} nuovi", num(s.newArtists))
                else -> null
            }
            Kpi(tr("Artisti"), num(s.distinctArtists), newNote, Modifier.weight(1f))
        }
        if (s.bestStreakDays > 1) {
            Kpi(tr("Serie migliore"), tr("{0} giorni di fila", s.bestStreakDays), tr("almeno un minuto al giorno"), Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Kpi(label: String, value: String, note: String?, modifier: Modifier, noteColor: Color = Accent) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(CardSurface).padding(12.dp)
    ) {
        Text(label, color = TextSecondary, fontSize = 12.sp)
        Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        if (note != null) Text(note, color = noteColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun WrappedCta(s: StatsSummary, onClick: () -> Unit) {
    val title = when (s.range.period) {
        StatsPeriod.WEEK -> tr("Wrapped della settimana")
        StatsPeriod.MONTH -> tr("Wrapped del mese")
        StatsPeriod.YEAR -> "Wrapped ${s.range.label}"
        StatsPeriod.ALL -> tr("Il tuo Wrapped di sempre")
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(CtaColors))
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = CtaInk, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = CtaInk, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(tr("Guarda la storia dei tuoi ascolti"), color = CtaInk.copy(alpha = 0.75f), fontSize = 13.sp)
        }
        Icon(Icons.Outlined.KeyboardArrowRight, null, tint = CtaInk)
    }
}

/** Barre per giorno (settimana, mese), per mese (anno) o per anno (sempre). */
@Composable
private fun ListeningChart(s: StatsSummary) {
    val bars: List<Pair<String, Int>> = when (s.range.period) {
        StatsPeriod.WEEK -> s.byDay.map {
            it.date.dayOfWeek.getDisplayName(TextStyle.NARROW, IT).uppercase(IT) to it.minutes
        }
        StatsPeriod.MONTH -> s.byDay.map { (if (it.date.dayOfMonth % 5 == 1) it.date.dayOfMonth.toString() else "") to it.minutes }
        StatsPeriod.YEAR -> (1..12).map { m ->
            java.time.Month.of(m).getDisplayName(TextStyle.NARROW, IT).uppercase(IT) to
                s.byDay.filter { it.date.monthValue == m }.sumOf { it.minutes }
        }
        StatsPeriod.ALL -> s.byDay.groupBy { it.date.year }.toSortedMap().map { (y, d) ->
            y.toString().takeLast(2) to d.sumOf { it.minutes }
        }
    }
    if (bars.isEmpty()) return
    SectionTitle(tr("Minuti di ascolto"))
    BarChart(bars, highlight = bars.indices.maxByOrNull { bars[it].second })
}

@Composable
private fun HourChart(s: StatsSummary) {
    val (type, line) = StatsRepository.listenerType(s.peakHour)
    SectionTitle(tr("Quando ascolti"))
    Text(
        buildString {
            append(type)
            s.peakHour?.let { append(tr(" · picco alle {0}:00", it)) }
        },
        color = Accent, fontWeight = FontWeight.Bold, fontSize = 14.sp,
        modifier = Modifier.padding(horizontal = 16.dp)
    )
    Text(line, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
    Spacer(Modifier.height(6.dp))
    BarChart(s.byHour.map { (if (it.hour % 6 == 0) "${it.hour}" else "") to it.minutes }, highlight = s.peakHour)
}

@Composable
private fun BarChart(bars: List<Pair<String, Int>>, highlight: Int?) {
    val max = bars.maxOf { it.second }.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().height(110.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            bars.forEachIndexed { i, (_, v) ->
                val fraction = (v.toFloat() / max).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(if (v > 0) fraction.coerceAtLeast(0.03f) else 0.01f)
                        .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                        .background(if (i == highlight) Accent else ElevatedSurface)
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            bars.forEach { (label, _) ->
                Text(
                    label, color = TextSecondary, fontSize = 10.sp, maxLines = 1,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TopTrackLine(rank: Int, row: TopTrackRow, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$rank", color = TextSecondary, fontSize = 14.sp, modifier = Modifier.width(26.dp))
        CoverImage(row.thumbUrl, Modifier.size(48.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, color = Color.White, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(row.artist, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
        }
        Text("${row.plays}×", color = TextSecondary, fontSize = 13.sp)
    }
}

@Composable
private fun TopArtistLine(rank: Int, row: TopArtistRow) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$rank", color = TextSecondary, fontSize = 14.sp, modifier = Modifier.width(26.dp))
        CoverImage(row.thumbUrl, Modifier.size(48.dp).clip(CircleShape), cornerRadius = 24.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.name, color = Color.White, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(
                tr("{0} · {1} brani", minutesLabel((row.listenedMs / 60_000L).toInt()), row.tracks),
                color = TextSecondary, fontSize = 13.sp
            )
        }
    }
}

// ================================================================== Banner in Home

/** Banner del Wrapped settimanale (e annuale a dicembre/gennaio), solo se ci sono dati. */
@Composable
fun WrappedBanners(viewModel: MainViewModel) {
    var open by remember { mutableStateOf<StatsSummary?>(null) }
    val weekly by produceState<StatsSummary?>(null) {
        value = runCatching { viewModel.suggestedWrapped() }.getOrNull()
    }
    val yearly by produceState<StatsSummary?>(null) {
        val today = java.time.LocalDate.now()
        val offset = when (today.monthValue) {
            12 -> 0
            1 -> -1
            else -> null
        }
        value = offset?.let { o ->
            runCatching { viewModel.statsSummary(StatsPeriod.YEAR, o, topLimit = 5) }.getOrNull()?.takeIf { !it.isEmpty }
        }
    }
    yearly?.let { y ->
        WrappedBannerCard(
            tr("Il tuo Wrapped {0}", y.range.label),
            tr("{0} di musica nel {1}", minutesLabel(y.minutes), y.range.label),
            listOf(Color(0xFFFF4632), Color(0xFFFFC864))
        ) { open = y }
    }
    weekly?.let { w ->
        WrappedBannerCard(
            if (w.range.offset == 0) tr("La tua settimana finora") else tr("Il tuo Wrapped settimanale"),
            "${w.range.label} · ${minutesLabel(w.minutes)}",
            CtaColors,
            ink = CtaInk
        ) { open = w }
    }
    open?.let { s -> WrappedStory(s, viewModel) { open = null } }
}

@Composable
private fun WrappedBannerCard(title: String, subtitle: String, colors: List<Color>, ink: Color = Color.White, onClick: () -> Unit) {
    // Striscia compatta (1.21): una riga sola, alta circa la metà di prima.
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.horizontalGradient(colors))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = ink, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, color = ink, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
        Text(
            "  ·  $subtitle", color = ink.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        Icon(Icons.Outlined.KeyboardArrowRight, null, tint = ink, modifier = Modifier.size(18.dp))
    }
}

// ================================================================== Wrapped a storie

private class WrappedCard(val colors: List<Color>, val content: @Composable () -> Unit)

@Composable
fun WrappedStory(s: StatsSummary, viewModel: MainViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shareMenu by remember { mutableStateOf(false) }
    var imageBusy by remember { mutableStateOf(false) }
    var pendingImage by remember { mutableStateOf<java.io.File?>(null) }
    val saveImage = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val f = pendingImage
        if (uri != null && f != null) scope.launch {
            val ok = runCatching { WrappedShare.saveTo(context, f, uri) }.isSuccess
            Toast.makeText(context, if (ok) tr("Immagine salvata") else tr("Immagine non salvata, riprova"), Toast.LENGTH_SHORT).show()
        }
    }
    // Disegna l'immagine (scarica le copertine) e poi la condivide o la salva.
    fun withImage(then: (java.io.File) -> Unit) {
        if (imageBusy) return
        imageBusy = true
        Toast.makeText(context, tr("Preparo l'immagine…"), Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                then(WrappedShare.createFile(context, s))
            } catch (e: Exception) {
                Toast.makeText(context, tr("Immagine non creata, riprova"), Toast.LENGTH_SHORT).show()
            } finally {
                imageBusy = false
            }
        }
    }
    val cards = remember(s) { buildCards(s) }
    var page by remember(s) { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }

    LaunchedEffect(page, paused) {
        if (paused || page >= cards.lastIndex) return@LaunchedEffect
        delay(STORY_MS)
        page++
    }

    // Dentro un Dialog gli insets arrivano a zero su alcune versioni (Android 15): si leggono
    // qui dall'Activity e si confrontano con la posizione reale della finestra del dialog.
    val density = LocalDensity.current
    val statusPx = WindowInsets.statusBars.getTop(density)
    val navPx = WindowInsets.navigationBars.getBottom(density)
    val activityView = LocalView.current.rootView

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val card = cards[page]
        val dialogView = LocalView.current
        var topPad by remember { mutableStateOf(0.dp) }
        var bottomPad by remember { mutableStateOf(0.dp) }
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { c ->
                    val dialogLoc = IntArray(2).also { dialogView.getLocationOnScreen(it) }
                    val actLoc = IntArray(2).also { activityView.getLocationOnScreen(it) }
                    val top = dialogLoc[1] + c.positionInRoot().y
                    val bottom = top + c.size.height
                    val safeTop = actLoc[1] + statusPx
                    val safeBottom = actLoc[1] + activityView.height - navPx
                    with(density) {
                        topPad = (safeTop - top).coerceAtLeast(0f).toDp()
                        bottomPad = (bottom - safeBottom).coerceAtLeast(0f).toDp()
                    }
                }
                .background(Brush.verticalGradient(card.colors))
                .pointerInput(cards.size) {
                    detectTapGestures(
                        onPress = {
                            paused = true
                            tryAwaitRelease()
                            paused = false
                        },
                        onTap = { offset ->
                            page = if (offset.x < size.width / 3f) (page - 1).coerceAtLeast(0)
                            else (page + 1).coerceAtMost(cards.lastIndex)
                        }
                    )
                }
                .padding(top = topPad, bottom = bottomPad)
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    cards.indices.forEach { i ->
                        Box(
                            Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (i <= page) Color.White else Color.White.copy(alpha = 0.3f))
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tr("Hybris Wrapped · {0}", s.range.label),
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, tr("Chiudi"), tint = Color.White) }
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    card.content()
                }
                if (page == cards.lastIndex && !s.isEmpty) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    ) {
                        Button(
                            onClick = { viewModel.playWrapped(s); onDismiss() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                        ) { Text(tr("Riproduci"), fontWeight = FontWeight.Bold) }
                        OutlinedButton(onClick = { viewModel.saveWrapped(s) }) { Text(tr("Salva"), color = Color.White) }
                        Box {
                            OutlinedButton(onClick = { shareMenu = true }) {
                                Icon(Icons.Outlined.Share, tr("Condividi"), tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                                DropdownMenuItem(text = { Text(tr("Condividi come immagine")) }, onClick = {
                                    shareMenu = false
                                    withImage { WrappedShare.share(context, it) }
                                })
                                DropdownMenuItem(text = { Text(tr("Salva l'immagine")) }, onClick = {
                                    shareMenu = false
                                    withImage { pendingImage = it; saveImage.launch("hybris-wrapped.png") }
                                })
                                DropdownMenuItem(text = { Text(tr("Condividi come testo")) }, onClick = {
                                    shareMenu = false
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, shareText(s))
                                    }
                                    context.startActivity(Intent.createChooser(send, tr("Condividi il tuo Wrapped")))
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val STORY_MS = 6_000L

private val PURPLE = listOf(Color(0xFF2D0B59), Color(0xFF7B2FF7))
private val PINK = listOf(Color(0xFF5B0632), Color(0xFFF107A3))
private val THEMED: List<Color> get() = StoryColors
private val ORANGE = listOf(Color(0xFF5A1A00), Color(0xFFFF6B1A))
private val BLUE = listOf(Color(0xFF041C4A), Color(0xFF2F6BFF))
private val DARK = listOf(Color(0xFF000000), Color(0xFF282828))

private fun buildCards(s: StatsSummary): List<WrappedCard> {
    if (s.isEmpty) {
        return listOf(WrappedCard(DARK) {
            BigText(tr("Ancora niente da raccontare"), tr("Ascolta qualche brano: il Wrapped si crea dai tuoi ascolti, solo sul telefono."))
        })
    }
    val cards = ArrayList<WrappedCard>()
    val periodWord = when (s.range.period) {
        StatsPeriod.WEEK -> tr("questa settimana")
        StatsPeriod.MONTH -> tr("questo mese")
        StatsPeriod.YEAR -> "quest'anno"
        StatsPeriod.ALL -> tr("finora")
    }
    cards += WrappedCard(PURPLE) {
        BigText(tr("Il tuo Wrapped"), tr("{0}. Ecco com'è andata, tocca per andare avanti.", s.range.label))
    }
    cards += WrappedCard(THEMED) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Hai ascoltato"), color = Color.White, fontSize = 20.sp)
            Text(num(s.minutes), color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Black)
            Text(tr("minuti di musica {0}", periodWord), color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
            comparisonLabel(s)?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, textAlign = TextAlign.Center)
            }
        }
    }
    s.topArtists.firstOrNull()?.let { a ->
        cards += WrappedCard(PINK) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tr("Il tuo artista n. 1"), color = Color.White, fontSize = 20.sp)
                Spacer(Modifier.height(16.dp))
                CoverImage(a.thumbUrl, Modifier.size(180.dp).clip(CircleShape), cornerRadius = 90.dp)
                Spacer(Modifier.height(16.dp))
                Text(a.name, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
                Text(
                    tr("{0} · {1} ascolti", minutesLabel((a.listenedMs / 60_000L).toInt()), a.plays),
                    color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp
                )
            }
        }
    }
    if (s.topArtists.size >= 3) {
        cards += WrappedCard(ORANGE) {
            RankList(tr("I tuoi artisti top"), s.topArtists.take(5).map { Triple(it.thumbUrl, it.name, minutesLabel((it.listenedMs / 60_000L).toInt())) }, round = true)
        }
    }
    s.topTracks.firstOrNull()?.let { t ->
        cards += WrappedCard(BLUE) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tr("La tua canzone"), color = Color.White, fontSize = 20.sp)
                Spacer(Modifier.height(16.dp))
                CoverImage(t.thumbUrl, Modifier.size(200.dp), cornerRadius = 22.dp)
                Spacer(Modifier.height(16.dp))
                Text(t.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(t.artist, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text(tr("L'hai ascoltata {0} volte", t.plays), color = Color.White, fontSize = 15.sp)
            }
        }
    }
    if (s.topTracks.size >= 3) {
        cards += WrappedCard(PURPLE) {
            RankList(tr("Le tue canzoni top"), s.topTracks.take(5).map { Triple(it.thumbUrl, it.title, it.artist) }, round = false)
        }
    }
    cards += WrappedCard(DARK) {
        val (type, line) = StatsRepository.listenerType(s.peakHour)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Che ascoltatore sei?"), color = Color.White, fontSize = 20.sp)
            Spacer(Modifier.height(12.dp))
            Text(type, color = Accent, fontSize = 44.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Text(line, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
            s.peakHour?.let {
                Spacer(Modifier.height(12.dp))
                Text(tr("Il tuo picco: alle {0}:00", it), color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp)
            }
            s.busiestDay?.let { d ->
                val day = d.date.dayOfWeek.getDisplayName(TextStyle.FULL, IT)
                Text(
                    tr("Il giorno più intenso: {0} {1} ({2})", day, d.date.dayOfMonth, minutesLabel(d.minutes)),
                    color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp, textAlign = TextAlign.Center
                )
            }
        }
    }
    cards += WrappedCard(THEMED) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Esploratore"), color = Color.White, fontSize = 20.sp)
            Spacer(Modifier.height(12.dp))
            StatLine(num(s.distinctTracks), tr("brani diversi"))
            StatLine(num(s.distinctArtists), tr("artisti"))
            if (s.newArtists > 0) StatLine(num(s.newArtists), tr("artisti scoperti per la prima volta"))
            if (s.bestStreakDays > 1) StatLine("${s.bestStreakDays}", tr("giorni di fila con la musica"))
        }
    }
    cards += WrappedCard(PINK) { SummaryCard(s) }
    return cards
}

@Composable
private fun BigText(title: String, body: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, lineHeight = 44.sp)
        Spacer(Modifier.height(12.dp))
        Text(body, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StatLine(value: String, label: String) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(vertical = 6.dp)) {
        Text(value, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(bottom = 6.dp))
    }
}

@Composable
private fun RankList(title: String, rows: List<Triple<String, String, String>>, round: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(16.dp))
        rows.forEachIndexed { i, (thumb, name, sub) ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, modifier = Modifier.width(30.dp))
                val m = if (round) Modifier.size(56.dp).clip(CircleShape) else Modifier.size(56.dp)
                CoverImage(thumb, m, cornerRadius = if (round) 28.dp else 10.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(sub, color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(s: StatsSummary) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(16.dp)
    ) {
        Text(tr("Il tuo Wrapped"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(12.dp))
        Row {
            Column(Modifier.weight(1f)) {
                Text(tr("Artisti top"), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                s.topArtists.take(5).forEachIndexed { i, a ->
                    Text("${i + 1} ${a.name}", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("Canzoni top"), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                s.topTracks.take(5).forEachIndexed { i, t ->
                    Text("${i + 1} ${t.title}", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row {
            Column(Modifier.weight(1f)) {
                Text(tr("Minuti"), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                Text(num(s.minutes), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
            }
            Column(Modifier.weight(1f)) {
                Text(tr("Ascoltatore"), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                Text(StatsRepository.listenerType(s.peakHour).first, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
            }
        }
    }
}

private fun shareText(s: StatsSummary): String = buildString {
    append(tr("Il mio Hybris Wrapped · {0}\n", s.range.fixedLabel()))
    append(tr("{0} minuti di musica\n", num(s.minutes)))
    if (s.topArtists.isNotEmpty()) {
        append(tr("\nArtisti top:\n"))
        s.topArtists.take(5).forEachIndexed { i, a -> append("${i + 1}. ${a.name}\n") }
    }
    if (s.topTracks.isNotEmpty()) {
        append(tr("\nCanzoni top:\n"))
        s.topTracks.take(5).forEachIndexed { i, t -> append("${i + 1}. ${t.title} – ${t.artist}\n") }
    }
    append("\nAscoltatore: ${StatsRepository.listenerType(s.peakHour).first}")
}
