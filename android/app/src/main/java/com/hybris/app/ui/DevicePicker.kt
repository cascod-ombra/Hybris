package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.MusicApp
import com.hybris.app.data.connect.ConnectLink
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.i18n.tr

/**
 * "Dove ascolti", dal mini player e dal player: questo telefono o un PC abbinato, con lo stato di
 * ognuno. La scelta resta finché non la cambi: con un PC scelto, ogni brano che avvii dal telefono
 * suona lì e il telefono fa da telecomando. Abbinare un PC si fa nelle impostazioni.
 */
@Composable
internal fun DevicePicker(
    phonePlaying: String?,
    onChoose: (String?) -> Unit,
    onSettings: () -> Unit
) {
    val connect = (LocalContext.current.applicationContext as MusicApp).connect
    // Mentre è aperta cerca i PC anche senza aspettare l'avvio automatico.
    DisposableEffect(Unit) {
        connect.setPanelOpen(true)
        onDispose { connect.setPanelOpen(false) }
    }
    val link by connect.link.collectAsStateWithLifecycle()
    val remote by connect.remote.collectAsStateWithLifecycle()
    val paired by connect.paired.collectAsStateWithLifecycle()
    val found by connect.found.collectAsStateWithLifecycle()
    val output by connect.output.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(tr("Dove ascolti"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        DeviceRow(
            icon = Icons.Outlined.Smartphone,
            title = tr("Questo dispositivo"),
            subtitle = when {
                output != null -> tr("Tocca per ascoltare qui")
                phonePlaying != null -> tr("In riproduzione: {0}", phonePlaying)
                else -> tr("Stai ascoltando qui")
            },
            selected = output == null,
            busy = false,
            onClick = { onChoose(null) }
        )
        for (p in paired) {
            val l = link
            val online = l is ConnectLink.Online && l.pc == p.pc
            val connecting = l is ConnectLink.Connecting && l.name == p.name
            val st = remote?.st?.takeIf { online }
            val sub = when {
                online && st != null && st.playing -> tr("In riproduzione: {0}", st.title.ifBlank { tr("brano") })
                online -> if (output == p.pc) tr("Collegato · la musica che avvii suona qui") else tr("Collegato · in pausa")
                connecting -> tr("Collegamento…")
                p.pc in found -> tr("In rete · tocca per collegarti")
                l is ConnectLink.Failed && l.name == p.name -> tr("Non collegato: {0}", l.reason)
                else -> tr("Non trovato: apri Hybris sul PC nella stessa Wi-Fi")
            }
            DeviceRow(
                icon = Icons.Outlined.Computer,
                title = p.name,
                subtitle = sub,
                selected = output == p.pc,
                busy = connecting,
                onClick = { onChoose(p.pc) }
            )
        }
        if (paired.isEmpty()) {
            Text(tr("Nessun PC abbinato. Abbinane uno dalle impostazioni di Connect."), color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
        DeviceRow(
            icon = Icons.Outlined.Settings,
            title = tr("Impostazioni Connect"),
            subtitle = tr("Abbina o rimuovi PC"),
            selected = false,
            busy = false,
            onClick = onSettings
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun DeviceRow(icon: ImageVector, title: String, subtitle: String, selected: Boolean, busy: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Accent.copy(alpha = 0.14f) else ElevatedSurface)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) Accent else Color.White)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (selected) Accent else Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(subtitle, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
            selected -> Icon(Icons.Filled.Check, contentDescription = tr("Scelto"), tint = Accent)
        }
    }
}
