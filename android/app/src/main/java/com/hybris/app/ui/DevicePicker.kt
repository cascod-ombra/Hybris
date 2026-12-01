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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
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
    onSettings: () -> Unit,
    onCast: (com.hybris.app.data.cast.CastDevice) -> Unit = {}
) {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        com.hybris.app.data.cast.CastHub.startDiscovery(context)
        onDispose { com.hybris.app.data.cast.CastHub.stopDiscovery() }
    }
    val castDevices by com.hybris.app.data.cast.CastHub.devices.collectAsStateWithLifecycle()
    val castTarget by com.hybris.app.data.cast.CastHub.target.collectAsStateWithLifecycle()
    val castStatus by com.hybris.app.data.cast.CastHub.status.collectAsStateWithLifecycle()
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
                output != null || castTarget != null -> tr("Tocca per ascoltare qui")
                phonePlaying != null -> tr("In riproduzione: {0}", phonePlaying)
                else -> tr("Stai ascoltando qui")
            },
            selected = output == null && castTarget == null,
            busy = false,
            onClick = { onChoose(null) }
        )
        CastSection(castDevices, castTarget, castStatus, onCast)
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

/** TV e casse con Chromecast (o Google TV): trovate in rete, o aggiunte con l'indirizzo IP. */
@Composable
private fun CastSection(
    devices: List<com.hybris.app.data.cast.CastDevice>,
    target: com.hybris.app.data.cast.CastDevice?,
    status: com.hybris.app.data.cast.CastStatus,
    onCast: (com.hybris.app.data.cast.CastDevice) -> Unit
) {
    val context = LocalContext.current
    for (d in devices) {
        val chosen = target?.id == d.id
        val sub = when {
            chosen && status is com.hybris.app.data.cast.CastStatus.Connecting -> tr("Collegamento…")
            chosen && status is com.hybris.app.data.cast.CastStatus.On -> when {
                status.buffering -> tr("Chromecast · carica il brano…")
                status.playing -> tr("Chromecast · suona qui")
                else -> tr("Chromecast · in pausa")
            }
            !chosen && status is com.hybris.app.data.cast.CastStatus.Failed && status.name == d.name -> tr("Non collegato: {0}", status.reason)
            d.manual -> tr("Chromecast · aggiunto a mano")
            else -> tr("Chromecast · tocca per ascoltare qui")
        }
        DeviceRow(
            icon = Icons.Outlined.Tv,
            title = d.name,
            subtitle = sub,
            selected = chosen,
            busy = chosen && status is com.hybris.app.data.cast.CastStatus.Connecting,
            onClick = { onCast(d) },
            onRemove = if (d.manual && !chosen) ({ com.hybris.app.data.cast.CastHub.removeManual(context, d) }) else null
        )
    }
    var adding by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    if (!adding) {
        Text(
            tr("TV non in elenco? Aggiungila con l'indirizzo IP"),
            color = Accent, fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 8.dp).clickable { adding = true }
        )
    } else {
        val parsed = com.hybris.app.data.cast.CastHub.parseAddress(text)
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text, onValueChange = { text = it.take(60) }, singleLine = true,
                label = { Text(tr("Indirizzo IP della TV")) },
                placeholder = { Text("192.168.1.20") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            TextButton(enabled = parsed != null, onClick = {
                parsed?.let {
                    com.hybris.app.data.cast.CastHub.addManual(context, it)
                    adding = false
                    text = ""
                }
            }) { Text(tr("Aggiungi"), color = if (parsed != null) Accent else TextSecondary) }
        }
        Text(tr("Lo trovi nelle impostazioni di rete della TV."), color = TextSecondary, fontSize = 12.sp)
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun DeviceRow(icon: ImageVector, title: String, subtitle: String, selected: Boolean, busy: Boolean, onClick: () -> Unit, onRemove: (() -> Unit)? = null) {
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
            onRemove != null -> IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = tr("Rimuovi"), tint = TextSecondary)
            }
        }
    }
}
