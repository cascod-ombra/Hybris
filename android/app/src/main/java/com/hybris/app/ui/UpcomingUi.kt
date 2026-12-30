package com.hybris.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hybris.app.data.releases.Release
import com.hybris.app.data.releases.ReleaseKind
import com.hybris.app.data.releases.Releases
import com.hybris.app.data.releases.Upcoming
import com.hybris.app.data.releases.localDay
import com.hybris.app.data.releases.midnight
import com.hybris.app.data.ytmusic.AlbumItem
import com.hybris.app.i18n.I18n
import com.hybris.app.i18n.tr
import com.hybris.app.ui.components.appleGlass
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val LocalBrowseVisible = compositionLocalOf { true }

@Composable
internal fun VisibleEffect(vararg keys: Any?, block: suspend () -> Unit) {
    if (!LocalBrowseVisible.current) return
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, *keys) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { block() }
    }
}

internal data class ReleaseRows(val coming: List<Release>, val latest: List<Release>, val now: Long)

/** Si riattiva a mezzanotte, all'uscita o quando si torna nell'app. */
@Composable
internal fun releaseRows(all: List<Release>, home: Boolean): ReleaseRows {
    var now by remember(all) { mutableLongStateOf(System.currentTimeMillis()) }
    if (all.any { it.upcoming != null }) VisibleEffect(all) {
        while (true) {
            now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val next = all.mapNotNull { it.upcoming?.at }.filter { it > now }.minOrNull()
            val midnight = now.localDay(zone).plusDays(1).midnight(zone)
            delay(minOf(next ?: midnight, midnight) - now)
        }
    }
    return remember(all, now, home) {
        val zone = ZoneId.systemDefault()
        val year = now.localDay(zone).year
        val current = all.map { it.at(now, zone) }
        val latest = if (home) Releases.forHome(current, now, year) else Releases.forArtist(current, now, year)
        ReleaseRows(Releases.coming(current), latest, now)
    }
}

internal fun LazyListScope.upcomingRow(rows: ReleaseRows, withArtist: Boolean, open: (AlbumItem) -> Unit) {
    if (rows.coming.isEmpty()) return
    item { SectionTitle(tr("In arrivo")) }
    item {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(rows.coming, key = { it.id }) { r ->
                val single = r.kind == ReleaseKind.SINGLE
                val kind = when {
                    !single -> tr("Album")
                    r.subtitle.startsWith("EP") -> "EP"
                    else -> tr("Singolo")
                }
                CoverCard(
                    r.thumbUrl, r.title, if (withArtist) r.artistName else kind,
                    badge = r.upcoming?.badge(rows.now, ZoneId.systemDefault())
                ) { open(AlbumItem(r.id, r.title, r.subtitle, r.thumbUrl, single)) }
            }
        }
    }
}

@Composable
internal fun ReleaseCapsule(release: Upcoming, glass: HazeState) {
    var now by remember(release) { mutableLongStateOf(System.currentTimeMillis()) }
    VisibleEffect(release) {
        while (true) {
            now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            if (!release.active(now, zone)) break
            if (release.exact) delay((release.at - now - 1) % 1000 + 1)
            else delay(now.localDay(zone).plusDays(1).midnight(zone) - now)
        }
    }
    val zone = ZoneId.systemDefault()
    if (!release.active(now, zone)) return
    val formatter = remember(I18n.locale) { DateTimeFormatter.ofPattern("d MMM", I18n.locale) }
    val date = release.at.localDay(zone).format(formatter)
    val day = release.dayLabel(now, zone)
    val value = release.value(now, zone)
    val label = if (value == null) day else tr("Esce tra {0}", value)
    val emphasis = SpanStyle(color = Accent, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val text = buildAnnotatedString {
        append(label)
        val part = value ?: label
        val start = label.indexOf(part)
        if (start >= 0) addStyle(emphasis, start, start + part.length)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 50.dp)
            .appleGlass(glass, elevation = 0.dp, blur = 14.dp)
            .clearAndSetSemantics { contentDescription = "$day, $date" }
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, Modifier.weight(1f), color = TextPrimary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(date, Modifier.widthIn(max = 100.dp), color = TextSecondary, fontSize = 14.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
