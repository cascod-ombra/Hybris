package com.hybris.app.ui

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.i18n.tr
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.components.lightGlass
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.TextPrimary

/** Stato della lista nel player: suona proprio questa lista? È in casuale? */
internal data class ListPlayback(val mine: Boolean, val playing: Boolean, val shuffled: Boolean)

@Composable
internal fun rememberListPlayback(viewModel: MainViewModel, sourceLabel: String): ListPlayback {
    val player by viewModel.player.collectAsStateWithLifecycle()
    val mine = player.currentTrack != null && player.sourceLabel == sourceLabel
    return ListPlayback(mine, mine && (player.isPlaying || player.isBuffering), mine && player.shuffleEnabled)
}

internal data class ListAction(
    val icon: ImageVector,
    val label: String,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val danger: Boolean = false,
    val onClick: () -> Unit
)

@Composable
internal fun ListActions(
    primary: ListAction,
    buttons: List<ListAction> = emptyList(),
    description: String = primary.label
) {
    val glass = HybrisThemeState.choice.glass
    val shape = if (glass) CircleShape else RoundedCornerShape(18.dp)
    val labelStyle = LocalTextStyle.current.copy(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    @Composable fun MainButton(modifier: Modifier) {
        val enabled = !glass || primary.enabled
        val color = if (primary.active) TextPrimary else OnAccent
        Row(
            modifier.heightIn(min = 54.dp).alpha(if (enabled) 1f else 0.45f).clip(shape)
                .background(if (primary.active) TextPrimary.copy(alpha = 0.09f) else Accent)
                .clickable(enabled = enabled, role = Role.Button, onClick = primary.onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(primary.icon, null, tint = color, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                primary.label, color = color, style = labelStyle,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description }
            )
        }
    }
    @Composable fun IconButtons() {
        for (button in buttons) {
            val tint = when {
                button.active -> Accent
                glass || button.enabled -> TextPrimary
                else -> TextPrimary.copy(alpha = 0.45f)
            }
            val surface = when {
                button.active -> Modifier.clip(shape).background(Accent.copy(alpha = 0.24f)).border(1.5.dp, Accent, shape)
                glass -> Modifier.lightGlass()
                else -> Modifier.clip(shape).background(TextPrimary.copy(alpha = 0.09f))
            }
            Box(
                Modifier.size(54.dp).alpha(if (glass && !button.enabled) 0.45f else 1f).then(surface)
                    .clickable(enabled = button.enabled, role = Role.Button, onClick = button.onClick),
                contentAlignment = Alignment.Center
            ) { Icon(button.icon, button.label, tint = tint, modifier = Modifier.size(24.dp)) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val gap = Arrangement.spacedBy(10.dp)
        // Il cambio Riproduci/Pausa non deve far saltare i comandi su un'altra riga.
        val labels = if (primary.icon == HybrisIcons.Play || primary.icon == HybrisIcons.Pause) {
            listOf(tr("Riproduci"), tr("Pausa"))
        } else listOf(primary.label)
        val labelWidth = with(LocalDensity.current) {
            labels.maxOf { measurer.measure(it, labelStyle, maxLines = 1).size.width }.toDp()
        }
        if (buttons.isNotEmpty() && maxWidth < 56.dp + labelWidth + 64.dp * buttons.size) {
            Column(verticalArrangement = gap, horizontalAlignment = Alignment.CenterHorizontally) {
                MainButton(Modifier.fillMaxWidth())
                Row(horizontalArrangement = gap) { IconButtons() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
                MainButton(Modifier.weight(1f))
                IconButtons()
            }
        }
    }
}

@Composable
internal fun PlaybackActions(
    viewModel: MainViewModel,
    sourceLabel: String,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onSmartShuffle: (() -> Unit)? = null,
    smartActive: Boolean = false,
    onExport: (() -> Unit)? = null,
    playDescription: String? = null,
    shuffleEnabled: Boolean = true,
    save: ListAction? = null,
    releasedCount: Int? = null
) {
    val state = rememberListPlayback(viewModel, sourceLabel)
    val shuffled = state.shuffled && !smartActive
    val play = ListAction(
        if (state.playing) HybrisIcons.Pause else HybrisIcons.Play,
        when {
            state.playing -> tr("Pausa")
            releasedCount == null -> tr("Riproduci")
            releasedCount == 1 -> tr("Ascolta il brano uscito")
            else -> tr("Ascolta i {0} brani usciti", releasedCount)
        }
    ) { if (state.mine) viewModel.togglePlayPause() else onPlay() }
    // Album in arrivo: solo i brani già usciti, senza casuale né salvataggio.
    if (releasedCount != null) {
        ListActions(play)
        return
    }
    val shuffleLabel = when {
        playDescription == null -> tr("Casuale")
        shuffled -> tr("Casuale attivo")
        else -> tr("Riproduzione casuale")
    }
    ListActions(
        primary = play,
        description = if (state.playing) play.label else playDescription ?: play.label,
        buttons = buildList {
            add(ListAction(HybrisIcons.Shuffle, shuffleLabel, shuffled, shuffleEnabled) {
                if (state.mine && !smartActive) viewModel.setNormalShuffle(!state.shuffled) else onShuffle()
            })
            if (onSmartShuffle != null) add(ListAction(
                HybrisIcons.Smart, if (smartActive) tr("Shuffle intelligente attivo") else tr("Shuffle intelligente"),
                active = smartActive, onClick = onSmartShuffle
            ))
            if (save != null) add(save)
            if (onExport != null) add(ListAction(HybrisIcons.Upload, tr("Esporta i brani scaricati"), onClick = onExport))
        }
    )
}
