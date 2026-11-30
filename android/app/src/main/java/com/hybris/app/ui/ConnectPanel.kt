package com.hybris.app.ui

import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.OutlinedButton
import com.hybris.app.ui.components.TextButton
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.hybris.app.MusicApp
import com.hybris.app.data.connect.ConnectLink
import com.hybris.app.data.connect.ConnectManager
import com.hybris.app.data.connect.FoundPc
import com.hybris.app.data.connect.PairedPc
import com.hybris.app.data.connect.RemoteState
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

/** Dove abbinare un telefono: lo si spiega una volta sola, uguale ovunque. */
private val PAIR_HINT: String get() = tr("Sul PC: Impostazioni › Connect › Abbina un telefono. Il PIN vale 60 secondi.")

/**
 * Connect & Sync: comandi del player del PC, PC trovati in rete, abbinamento con il PIN,
 * indirizzo a mano (se la rete blocca la ricerca) e PC abbinati. [onHandoff] passa al PC
 * la musica del telefono (null dove non ha senso, per esempio nelle impostazioni).
 */
@Composable
internal fun ConnectPanel(onHandoff: (() -> Boolean)? = null, showTitle: Boolean = true) {
    val app = LocalContext.current.applicationContext as MusicApp
    val connect = app.connect
    DisposableEffect(Unit) {
        connect.setPanelOpen(true)
        onDispose { connect.setPanelOpen(false) }
    }
    val link by connect.link.collectAsStateWithLifecycle()
    val remote by connect.remote.collectAsStateWithLifecycle()
    val paired by connect.paired.collectAsStateWithLifecycle()
    val found by connect.found.collectAsStateWithLifecycle()
    val note by connect.syncNote.collectAsStateWithLifecycle()
    var pairTarget by remember { mutableStateOf<Pair<String, Int>?>(null) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        if (showTitle) Text("Connect", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(tr("Comanda Hybris sul PC e tieni allineate playlist e preferiti, solo sulla rete di casa."), color = TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        LinkRow(link, onDisconnect = { connect.disconnect() }, onRetry = { pc -> connect.connect(pc) }, paired = paired)
        note?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, color = TextSecondary, fontSize = 12.sp)
        }
        if (link is ConnectLink.Online && onHandoff != null) {
            Spacer(Modifier.height(8.dp))
            var failed by remember { mutableStateOf(false) }
            Button(onClick = { failed = !onHandoff() }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)) {
                Text(tr("Continua sul PC quello che sto ascoltando"))
            }
            if (failed) Text(tr("Niente da passare al PC (i file del telefono non si passano)."), color = TextSecondary, fontSize = 12.sp)
        }
        val r = remote
        if (link is ConnectLink.Online && r != null) {
            Spacer(Modifier.height(12.dp))
            RemotePlayer(connect, r)
        }

        val pairedIds = paired.map { it.pc }.toSet()
        val others = found.values.filter { it.pc !in pairedIds }.sortedByDescending { it.pairingName != null }
        Spacer(Modifier.height(16.dp))
        ConnectTitle(tr("PC in rete"))
        if (others.isEmpty()) {
            Text(
                if (found.isEmpty()) tr("Nessun PC trovato. Apri Hybris sul PC nella stessa Wi-Fi, oppure scrivi l'indirizzo qui sotto.") else tr("Nessun PC nuovo da abbinare."),
                color = TextSecondary, fontSize = 13.sp
            )
        }
        others.forEach { f -> FoundRow(f) { pairTarget = f.host to f.port } }

        Spacer(Modifier.height(12.dp))
        ManualAddress(paired, onPair = { h, p -> pairTarget = h to p }, onConnect = { pc, h, p -> connect.connect(pc, h, p) })

        if (paired.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            ConnectTitle(tr("PC abbinati"))
            paired.forEach { p ->
                PairedRow(
                    p,
                    online = (link as? ConnectLink.Online)?.pc == p.pc,
                    visible = p.pc in found,
                    onConnect = { connect.connect(p.pc, found[p.pc]?.host, found[p.pc]?.port) },
                    onRemove = { connect.unpair(p.pc) }
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    pairTarget?.let { (host, port) ->
        PinDialog(connect, host, port, onDone = { pairTarget = null })
    }
}

@Composable
private fun ConnectTitle(text: String) {
    Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun LinkRow(link: ConnectLink, onDisconnect: () -> Unit, onRetry: (String) -> Unit, paired: List<PairedPc>) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(ElevatedSurface).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Computer, contentDescription = null, tint = if (link is ConnectLink.Online) Accent else TextSecondary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val (title, sub) = when (link) {
                is ConnectLink.Online -> tr("Collegato a {0}", link.name) to tr("Comandi e sincronizzazione attivi")
                is ConnectLink.Connecting -> tr("Collegamento a {0}…", link.name) to tr("Connessione cifrata con il certificato abbinato")
                is ConnectLink.Failed -> tr("Non collegato a {0}", link.name) to link.reason
                ConnectLink.Idle -> tr("Non collegato") to if (paired.isEmpty()) tr("Nessun PC abbinato") else tr("Si collega da solo quando vede il PC")
            }
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.scrollIfLong())
            Text(sub, color = TextSecondary, fontSize = 12.sp)
        }
        when (link) {
            is ConnectLink.Online -> TextButton(onClick = onDisconnect) { Text(tr("Scollega"), color = Accent) }
            is ConnectLink.Connecting -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
            is ConnectLink.Failed -> paired.firstOrNull { it.name == link.name }?.let { p -> TextButton(onClick = { onRetry(p.pc) }) { Text(tr("Riprova"), color = Accent) } }
            ConnectLink.Idle -> {}
        }
    }
}

private fun time(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun RemotePlayer(connect: ConnectManager, r: RemoteState) {
    val st = r.st
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(r) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var vol by remember { mutableStateOf<Float?>(null) }
    var lastVolSent by remember { mutableLongStateOf(0L) }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(ElevatedSurface).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = st.thumb.ifEmpty { null }, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF333333))
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (st.id.isEmpty()) tr("Niente in riproduzione sul PC") else st.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (st.artists.isNotEmpty()) Text(st.artists, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong(forever = true))
                if (st.loading) Text(tr("Caricamento sul PC…"), color = TextSecondary, fontSize = 12.sp)
            }
        }
        if (st.dur > 0) {
            val pos = dragging?.toLong() ?: r.positionNow(now)
            Slider(
                value = pos.coerceIn(0, st.dur).toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { connect.seek(it.toLong()) }
                    dragging = null
                },
                valueRange = 0f..st.dur.toFloat(),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(time(pos), color = TextSecondary, fontSize = 12.sp)
                Text("-" + time(st.dur - pos), color = TextSecondary, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { connect.shuffle(!st.shuffle) }) {
                Icon(com.hybris.app.ui.components.ShuffleGlyph, if (st.shuffle) tr("Casuale attivo sul PC") else tr("Casuale disattivato sul PC"), tint = if (st.shuffle) Accent else Color.White)
            }
            IconButton(onClick = connect::previous) { Icon(Icons.Filled.SkipPrevious, tr("Precedente sul PC"), tint = Color.White, modifier = Modifier.size(34.dp)) }
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(50)).background(Color.White).clickable(onClick = connect::toggle),
                contentAlignment = Alignment.Center
            ) {
                Icon(if (st.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (st.playing) tr("Pausa sul PC") else tr("Riproduci sul PC"), tint = Color.Black, modifier = Modifier.size(32.dp))
            }
            IconButton(onClick = connect::next) { Icon(Icons.Filled.SkipNext, tr("Successivo sul PC"), tint = Color.White, modifier = Modifier.size(34.dp)) }
            IconButton(onClick = {
                connect.repeat(when (st.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" })
            }) {
                Icon(
                    if (st.repeat == "one") Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    when (st.repeat) { "one" -> tr("Ripeti il brano sul PC"); "all" -> tr("Ripeti la coda sul PC"); else -> tr("Ripeti disattivato sul PC") },
                    tint = if (st.repeat == "off") Color.White else Accent
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = tr("Volume del PC"), tint = TextSecondary)
            Slider(
                value = vol ?: st.vol,
                onValueChange = {
                    vol = it
                    val t = SystemClock.elapsedRealtime()
                    if (t - lastVolSent > 150) {
                        lastVolSent = t
                        connect.volume(it)
                    }
                },
                onValueChangeFinished = {
                    vol?.let(connect::volume)
                    vol = null
                },
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
            )
        }
        if (st.queue.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color.White.copy(alpha = 0.08f))
            Text(tr("Coda sul PC ({0})", st.qlen), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            st.queue.forEachIndexed { i, t ->
                val abs = st.qoff + i
                val current = abs.toLong() == st.cur
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = !current) { connect.jump(abs, t.id) }.padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = t.thumb.ifEmpty { null }, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF333333))
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title.ifEmpty { t.id }, color = if (current) Accent else Color.White, maxLines = 1, modifier = Modifier.scrollIfLong(), fontSize = 14.sp)
                        if (t.artists.isNotEmpty()) Text(t.artists, color = TextSecondary, maxLines = 1, modifier = Modifier.scrollIfLong(), fontSize = 12.sp)
                    }
                }
            }
            if (st.qoff + st.queue.size < st.qlen) {
                Text(tr("e altri {0} brani", st.qlen - st.qoff - st.queue.size), color = TextSecondary, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun FoundRow(f: FoundPc, onPair: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Computer, contentDescription = null, tint = if (f.pairingName != null) Accent else TextSecondary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.pairingName ?: tr("PC con Hybris"), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (f.pairingName != null) tr("Aspetta il PIN") else tr("Per abbinarlo apri il PIN sul PC"), color = TextSecondary, fontSize = 12.sp)
        }
        Button(onClick = onPair, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)) { Text(tr("Abbina")) }
    }
}

@Composable
private fun PairedRow(p: PairedPc, online: Boolean, visible: Boolean, onConnect: () -> Unit, onRemove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.name, color = Color.White, maxLines = 1, modifier = Modifier.scrollIfLong())
            val sync = if (p.lastSync > 0) tr("allineato {0}", DateUtils.getRelativeTimeSpanString(p.lastSync).toString().lowercase()) else tr("mai allineato")
            Text((if (online) tr("collegato · ") else if (visible) tr("in rete · ") else "") + sync, color = TextSecondary, fontSize = 12.sp)
        }
        if (!online) TextButton(onClick = onConnect) { Text(tr("Collega"), color = Accent) }
        TextButton(onClick = { confirm = true }) { Text(tr("Rimuovi"), color = TextSecondary) }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Rimuovere {0}?", p.name)) },
            text = { Text(tr("Il telefono dimentica il PC e il suo token. Per ricollegarlo servirà un nuovo PIN. Toglilo anche dal PC (Impostazioni › Connect).")) },
            confirmButton = { TextButton(onClick = { confirm = false; onRemove() }) { Text(tr("Rimuovi")) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("Annulla")) } }
        )
    }
}

/** host:porta scritto a mano. Accetta solo IP o nomi semplici, e porte valide. */
private fun parseAddress(text: String): Pair<String, Int>? {
    val t = text.trim()
    if (t.isEmpty() || t.length > 80) return null
    val host = t.substringBeforeLast(':', t)
    val port = if (t.contains(':')) t.substringAfterLast(':').toIntOrNull() ?: return null else 47123
    if (port !in 1..65535) return null
    if (!host.matches(Regex("[A-Za-z0-9.\\-]{1,63}"))) return null
    return host to port
}

@Composable
private fun ManualAddress(paired: List<PairedPc>, onPair: (String, Int) -> Unit, onConnect: (String, String, Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    if (!open) {
        TextButton(onClick = { open = true }) { Text(tr("Scrivi l'indirizzo del PC"), color = Accent) }
        return
    }
    val addr = parseAddress(text)
    OutlinedTextField(
        value = text, onValueChange = { text = it.take(80) }, singleLine = true,
        label = { Text(tr("Indirizzo del PC (es. 192.168.1.20)")) },
        supportingText = { Text(tr("Lo trovi sul PC in Impostazioni › Connect. Porta 47123 se non la scrivi.")) },
        isError = text.isNotBlank() && addr == null,
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { addr?.let { onPair(it.first, it.second) } }, enabled = addr != null, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)) { Text(tr("Abbina")) }
        paired.forEach { p ->
            OutlinedButton(onClick = { addr?.let { onConnect(p.pc, it.first, it.second) } }, enabled = addr != null) { Text(tr("Collega a {0}", p.name), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun PinDialog(connect: ConnectManager, host: String, port: Int, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(tr("PIN del PC")) },
        text = {
            Column {
                Text(PAIR_HINT, color = TextSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v -> pin = v.filter(Char::isDigit).take(6); error = null },
                    singleLine = true, enabled = !busy,
                    label = { Text(tr("6 cifre")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = error != null,
                    supportingText = error?.let { e -> { Text(e) } }
                )
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Accent)
            }
        },
        confirmButton = {
            TextButton(enabled = pin.length == 6 && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        connect.pair(host, port, pin)
                        onDone()
                    } catch (e: ConnectManager.PairError) {
                        error = e.message
                    } catch (e: Exception) {
                        error = tr("Abbinamento non riuscito")
                    } finally {
                        busy = false
                    }
                }
            }) { Text(tr("Abbina")) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(tr("Annulla")) } }
    )
}
