package com.hybris.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent

// In Scuro e Bianco l'accento è uguale al testo: il colore da solo non basta a dire che
// qualcosa è acceso o che è il brano in riproduzione.

/** Puntino sotto l'icona di un IconButton acceso (casuale, ripeti, Connect). */
@Composable
fun Modifier.activeDot(on: Boolean): Modifier {
    if (!on) return this
    val color = Accent
    return drawBehind { drawCircle(color, 2.dp.toPx(), Offset(size.width / 2, size.height - 5.dp.toPx())) }
}

/** Evidenzia l'icona lasciando intatta l'area di tocco di 48 dp. */
internal fun Modifier.playerActive(on: Boolean): Modifier =
    if (!on) this else drawBehind { drawCircle(Color.White.copy(alpha = 0.20f), 21.dp.toPx()) }

/** Titolo di un brano, con davanti l'icona "In riproduzione" se è quello che suona. */
@Composable
fun NowPlayingRow(current: Boolean, title: @Composable () -> Unit) {
    if (!current) {
        title()
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(HybrisIcons.Equalizer, contentDescription = tr("In riproduzione"), tint = Accent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        title()
    }
}
