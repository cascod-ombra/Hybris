package com.hybris.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.data.podcast.PodcastShelf
import com.hybris.app.data.ytmusic.PlaylistPage
import com.hybris.app.data.ytmusic.PodcastItem
import com.hybris.app.i18n.tr
import com.hybris.app.model.Track
import com.hybris.app.ui.components.CoverImage
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary

/** Etichetta della coda per le puntate: le distingue dalle liste di brani. */
private fun podcastSource(name: String) = "Podcast: $name"

/** Risultati della ricerca in modalità Podcast: programmi in fila, poi le puntate. */
@Composable
internal fun PodcastSearchResults(
    shows: List<PodcastItem>,
    episodes: List<Track>,
    viewModel: MainViewModel,
    nav: BrowseNav,
    currentId: String?,
    sourceLabel: String
) {
    val shelf by viewModel.podcastLibrary.shelf.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        if (shows.isNotEmpty()) {
            item { SectionTitle(tr("Programmi")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(shows, key = { it.id }) { show ->
                        CoverCard(show.thumbUrl, show.title, show.author) { nav.open(Detail.Podcast(show.id, show.title, show.author, show.thumbUrl.orEmpty())) }
                    }
                }
            }
        }
        if (episodes.isNotEmpty()) {
            item { SectionTitle(tr("Puntate")) }
            itemsIndexed(episodes, key = { _, t -> "e-" + t.id }) { index, ep ->
                EpisodeRow(ep, ep.id == currentId, shelf, onToggleSave = { viewModel.podcastLibrary.toggleSaved(ep) }) {
                    viewModel.playTracks(listOf(ep), 0, sourceLabel)
                }
            }
        }
    }
}

/** Pagina di un programma: copertina, Segui, puntate dalla più recente. */
@Composable
internal fun PodcastShowScreen(detail: Detail.Podcast, viewModel: MainViewModel, nav: BrowseNav, currentId: String?) {
    val show = PodcastItem(detail.id, detail.title, detail.author, detail.thumbUrl.ifBlank { null })
    var attempt by remember(detail.id) { mutableIntStateOf(0) }
    val result by produceState<Result<PlaylistPage>?>(null, detail.id, attempt) { value = viewModel.loadPodcast(show) }
    val shelf by viewModel.podcastLibrary.shelf.collectAsStateWithLifecycle()
    val followed = shelf.shows.any { it.id == show.id }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        item {
            Row(Modifier.fillMaxWidth().padding(4.dp)) {
                IconButton(onClick = nav.back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Indietro"), tint = Color.White) }
            }
        }
        val page = result?.getOrNull()
        item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CoverImage(page?.thumbUrl ?: show.thumbUrl, Modifier.size(220.dp), cornerRadius = 18.dp)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(page?.title?.ifBlank { null } ?: show.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val author = show.author.ifBlank { page?.subtitle.orEmpty() }
                if (author.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(author, color = TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(12.dp))
                // Segui: il programma va in Libreria › Podcast.
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .border(1.dp, if (followed) Color.White else TextSecondary, RoundedCornerShape(50))
                        .clickable {
                            val title = page?.title?.ifBlank { null } ?: show.title
                            viewModel.podcastLibrary.toggleFollow(show.copy(title = title, thumbUrl = page?.thumbUrl ?: show.thumbUrl))
                        }
                        .padding(horizontal = 16.dp, vertical = 7.dp)
                ) {
                    Text(if (followed) tr("Seguito") else tr("Segui"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        when {
            result == null -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
            }
            page == null -> item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyState(tr("Impossibile caricare la pagina"), viewModel.error(result?.exceptionOrNull() ?: Exception()))
                    TextButton(onClick = { attempt++ }) { Text(tr("Riprova"), color = Accent) }
                }
            }
            page.tracks.isEmpty() -> item { EmptyState(tr("Nessuna puntata"), tr("Questo programma non ha puntate da ascoltare.")) }
            else -> {
                item { SectionTitle(tr("Puntate")) }
                itemsIndexed(page.tracks, key = { i, t -> "$i-${t.id}" }) { index, ep ->
                    EpisodeRow(ep, ep.id == currentId, shelf, onToggleSave = { viewModel.podcastLibrary.toggleSaved(ep) }) {
                        // Si ascolta una puntata alla volta: niente coda automatica di tutto il programma.
                        viewModel.playTracks(listOf(ep), 0, podcastSource(page.title.ifBlank { show.title }))
                    }
                }
            }
        }
    }
}

/** Libreria › Podcast: programmi seguiti in fila e puntate salvate. */
@Composable
internal fun PodcastLibrarySection(viewModel: MainViewModel, nav: BrowseNav, currentId: String?) {
    val shelf by viewModel.podcastLibrary.shelf.collectAsStateWithLifecycle()
    if (shelf.shows.isEmpty() && shelf.episodes.isEmpty()) {
        EmptyState(tr("Nessun podcast"), tr("Cerca un podcast (Cerca › Podcast) e tocca Segui, o salva una puntata col segnalibro."))
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        if (shelf.shows.isNotEmpty()) {
            item { SectionTitle(tr("Programmi seguiti")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(shelf.shows, key = { it.id }) { show ->
                        CoverCard(show.thumbUrl, show.title, show.author) { nav.open(Detail.Podcast(show.id, show.title, show.author, show.thumbUrl.orEmpty())) }
                    }
                }
            }
        }
        if (shelf.episodes.isNotEmpty()) {
            item { SectionTitle(tr("Puntate salvate")) }
            items(shelf.episodes, key = { "s-" + it.id }) { saved ->
                val ep = saved.toTrack()
                com.hybris.app.data.extractor.Podcasts.add(ep.id)
                EpisodeRow(ep, ep.id == currentId, shelf, onToggleSave = { viewModel.podcastLibrary.toggleSaved(ep) }) {
                    viewModel.playTracks(listOf(ep), 0, podcastSource(saved.show))
                }
            }
        }
    }
}

/** Riga di una puntata: copertina, titolo, programma e data, barra di quanto hai ascoltato, segnalibro. */
@Composable
private fun EpisodeRow(ep: Track, isCurrent: Boolean, shelf: PodcastShelf, onToggleSave: () -> Unit, onClick: () -> Unit) {
    val saved = shelf.episodes.any { it.id == ep.id }
    val position = shelf.positions[ep.id] ?: 0L
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(ep.lowResThumbUrl, Modifier.size(56.dp), cornerRadius = 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                ep.title, color = if (isCurrent) Accent else Color.White, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 19.sp
            )
            val meta = listOfNotNull(ep.artist.ifBlank { null }, ep.plays?.ifBlank { null }).joinToString(" • ")
            if (meta.isNotEmpty()) Text(meta, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (position > 0) {
                Spacer(Modifier.height(5.dp))
                val dur = ep.durationSec * 1000
                if (dur > 0) {
                    LinearProgressIndicator(
                        progress = { (position.toFloat() / dur).coerceIn(0f, 1f) },
                        modifier = Modifier.width(120.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = Accent, trackColor = Color.White.copy(alpha = 0.15f)
                    )
                } else {
                    Text(tr("Riprende da {0}", formatPosition(position)), color = Accent, fontSize = 11.sp)
                }
            }
        }
        IconButton(onClick = onToggleSave) {
            Icon(
                if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                contentDescription = if (saved) tr("Togli dalle puntate salvate") else tr("Salva la puntata"),
                tint = if (saved) Accent else TextSecondary
            )
        }
    }
}

private fun formatPosition(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
