package com.hybris.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary

/** Stato della lista nel player: suona proprio questa lista? È in casuale? */
internal data class ListPlayback(val mine: Boolean, val playing: Boolean, val shuffled: Boolean)

@Composable
internal fun rememberListPlayback(viewModel: MainViewModel, sourceLabel: String): ListPlayback {
    val player by viewModel.player.collectAsStateWithLifecycle()
    val mine = player.currentTrack != null && player.sourceLabel == sourceLabel
    return ListPlayback(mine, mine && (player.isPlaying || player.isBuffering), mine && player.shuffleEnabled)
}

/**
 * Pulsante verde Riproduci di una lista: se la lista sta suonando diventa Pausa (come nel player)
 * e il tocco mette in pausa o riprende invece di ripartire dal primo brano.
 */
@Composable
internal fun ListPlayButton(
    viewModel: MainViewModel,
    state: ListPlayback,
    description: String,
    size: Dp = 56.dp,
    onPlay: () -> Unit
) {
    val scale by animateFloatAsState(
        if (state.playing) 1.06f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "play-scale"
    )
    Box(
        Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape).background(Accent)
            .clickable { if (state.mine) viewModel.togglePlayPause() else onPlay() },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            state.playing,
            transitionSpec = { (fadeIn(tween(160)) + scaleIn(tween(160), 0.7f)) togetherWith (fadeOut(tween(120)) + scaleOut(tween(120), 0.7f)) },
            label = "play-icon"
        ) { playing ->
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playing) tr("Pausa") else description,
                tint = com.hybris.app.ui.theme.OnAccent,
                modifier = Modifier.size(size * 0.55f)
            )
        }
    }
}

/** Casuale di una lista: verde quando la lista suona in casuale; lì il tocco lo spegne o riaccende. */
@Composable
internal fun ListShuffleButton(viewModel: MainViewModel, state: ListPlayback, enabled: Boolean = true, onShuffle: () -> Unit) {
    val tint by androidx.compose.animation.animateColorAsState(
        if (state.shuffled) Accent else Color.White, tween(200), label = "shuffle-tint"
    )
    IconButton(
        onClick = { if (state.mine) viewModel.setNormalShuffle(!state.shuffled) else onShuffle() },
        enabled = enabled
    ) {
        Icon(
            com.hybris.app.ui.components.ShuffleGlyph,
            if (state.shuffled) tr("Casuale attivo") else tr("Riproduzione casuale"),
            tint = tint, modifier = Modifier.size(28.dp)
        )
    }
}

/** Salva nella libreria: diventa una spunta verde con un piccolo rimbalzo quando è salvata. */
@Composable
internal fun ListSaveButton(saved: Boolean, enabled: Boolean, onSave: () -> Unit) {
    IconButton(onClick = onSave, enabled = enabled && !saved) {
        AnimatedContent(
            saved,
            transitionSpec = {
                (fadeIn(tween(180)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy), 0.4f)) togetherWith fadeOut(tween(100))
            },
            label = "save-icon"
        ) { isSaved ->
            Icon(
                if (isSaved) Icons.Filled.CheckCircle else Icons.Outlined.AddCircleOutline,
                if (isSaved) tr("Salvata nella libreria") else tr("Salva nella libreria"),
                tint = if (isSaved) Accent else TextSecondary,
                modifier = Modifier.size(28.dp)
            )
        }
    }
}
