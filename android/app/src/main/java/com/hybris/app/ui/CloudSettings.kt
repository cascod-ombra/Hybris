package com.hybris.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.MusicApp
import com.hybris.app.data.cloud.CloudCopy
import com.hybris.app.data.cloud.CloudState
import com.hybris.app.data.cloud.Lic
import com.hybris.app.data.cloud.Part
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.GlassAlertDialog
import com.hybris.app.ui.components.OutlinedButton
import com.hybris.app.ui.components.TextButton
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** I passi, per chi non l'ha mai usato; la versione personale non ha codice da attivare. */
internal fun cloudHow(owner: Boolean): String = listOfNotNull(
    if (owner) null else "Attiva Hybris Pro con il codice di licenza.",
    "Collega il tuo OneDrive: l'accesso si fa sul sito di Microsoft, Hybris non vede la password.",
    "Da lì il backup va da solo dopo ogni modifica.",
    if (owner) "Su un telefono nuovo o sul PC colleghi lo stesso OneDrive e tocchi Ripristina."
    else "Su un telefono nuovo o sul PC attivi lo stesso codice, colleghi lo stesso OneDrive e tocchi Ripristina.",
).mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")

internal const val CLOUD_WHAT =
    "Salva sul tuo OneDrive personale le playlist (con l'ordine dei brani), i preferiti, la cronologia degli ascolti e le impostazioni principali (colore e qualità audio). Niente audio né testi. " +
        "Un file per dispositivo nella cartella App › Hybris, più una copia al giorno tenuta per 30 giorni: va direttamente da questo telefono a Microsoft, senza server di Hybris in mezzo."

private const val LINK_BODY =
    "Cosa si salva: le playlist con l'ordine dei brani, i preferiti (titolo, artista, copertina di ogni brano), gli ultimi 10.000 ascolti, il colore dell'app e la qualità audio. Niente audio né testi.\n\n" +
        "Dove: nella cartella App › Hybris del tuo OneDrive personale, un file per questo telefono e una copia al giorno (cartella versions, tenuta 30 giorni). I file vanno direttamente da qui a Microsoft.\n\n" +
        "Permesso chiesto: \"Files.ReadWrite.AppFolder\", cioè leggere e scrivere solo nella cartella di Hybris. Il resto del tuo OneDrive resta invisibile all'app.\n\n" +
        "L'accesso si fa nel browser, sul sito di Microsoft: Hybris non vede la tua password."

private fun stamp(ms: Long): String = if (ms <= 0) "mai" else SimpleDateFormat("dd/MM/yyyy 'alle' HH:mm", Locale.ITALY).format(Date(ms))
private fun day(ms: Long): String = SimpleDateFormat("d MMMM yyyy", Locale.ITALY).format(Date(ms))

/** Impostazioni › Backup › Backup OneDrive (come la pagina Cloud di Windows). [onPro] apre Hybris Pro. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudSettingsSection(onPro: () -> Unit = {}) {
    val context = LocalContext.current
    val cloud = (context.applicationContext as MusicApp).cloud
    val ui by cloud.ui.collectAsStateWithLifecycle()
    var code by rememberSaveable { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(cloud) {
        cloud.events.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    Text("Le tue playlist al sicuro", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    Spacer(Modifier.height(4.dp))
    Text(CLOUD_WHAT, color = TextSecondary, fontSize = 13.sp)
    Spacer(Modifier.height(14.dp))
    val (proState, proDetail) = proStatus(ui)
    Info("Hybris Pro: $proState", proDetail)
    TextButton(onClick = onPro) { Text("Cosa dà Hybris Pro", color = Accent) }
    Spacer(Modifier.height(4.dp))
    if (ui.configured) {
        Section("Come funziona")
        Text(cloudHow(ui.owner), color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.height(10.dp))
    }
    if (!ui.configured) {
        Info("Non disponibile", "Questa versione di Hybris è stata compilata senza la configurazione del backup OneDrive. Il backup manuale (Impostazioni › Backup › Backup manuale) funziona sempre.")
        return
    }
    ui.busy?.let { b ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(b, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (b.startsWith("Accesso")) TextButton(onClick = { cloud.cancelLink() }) { Text("Annulla", color = Accent) }
        }
        Spacer(Modifier.height(10.dp))
    }
    val busy = ui.busy != null

    // Versione personale: niente codice da attivare o disattivare, si passa a OneDrive.
    if (!ui.owner) Section("Licenza")
    if (!ui.owner && ui.lic == Lic.NONE) {
        Info("Non attiva", "Il backup OneDrive fa parte di Hybris Pro: 9,90 € una volta sola, un codice vale per due dispositivi, un telefono e un PC.")
        OutlinedTextField(
            value = code, onValueChange = { code = it.take(200) }, singleLine = true,
            label = { Text("Codice di licenza") },
            supportingText = ui.codeError?.let { e -> { Text(e) } },
            isError = ui.codeError != null,
            colors = textFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { cloud.activate(code) }, enabled = code.isNotBlank() && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)
            ) { Text("Attiva") }
            if (ui.buyUrl.isNotEmpty()) {
                OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ui.buyUrl))) } }) { Text("Acquista", color = Color.White) }
            }
        }
        Footer(ui)
        return
    }
    if (!ui.owner) {
        val expiresAt = ui.state.validatedAt + CloudState.EXPIRE_MS
        when (ui.lic) {
            Lic.EXPIRED -> Info(
                "Scaduta",
                "Non si riesce a controllare la licenza da più di 90 giorni: backup, ripristino e colori riservati sono sospesi. " +
                    "Collegati a Internet e tocca Ricontrolla: torna attiva da sola, senza reinserire il codice."
            )
            Lic.STALE -> Info(
                "Da ricontrollare",
                "Collegati a Internet e tocca Ricontrolla. Il salvataggio automatico è in pausa; senza un controllo riuscito entro il ${day(expiresAt)} la licenza scade."
            )
            else -> Info("Attiva", "Attiva su questo telefono dal ${stamp(ui.state.activatedAt)}")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.lic != Lic.ACTIVE) {
                Button(
                    onClick = { cloud.recheck() }, enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)
                ) { Text("Ricontrolla ora") }
            }
            OutlinedButton(onClick = { dialog = "deactivate" }, enabled = !busy) { Text("Disattiva su questo telefono", color = Color.White) }
        }
    }
    val usable = ui.lic.usable

    Section("OneDrive")
    if (!ui.linked) {
        Info("Non collegato", "Collega il tuo account Microsoft personale (Outlook, Hotmail, Live).")
        CloudButton("Collega OneDrive", Icons.Outlined.Link, enabled = !busy) { dialog = "link" }
    } else {
        Info("Collegato", "Dal ${stamp(ui.state.linkedAt)} · file ${ui.state.fileName}")
        Info("Ultimo backup riuscito", stamp(ui.state.lastBackupAt))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudButton("Salva su OneDrive", Icons.Outlined.CloudUpload, enabled = !busy && usable) { cloud.backupNow() }
            CloudButton("Ripristina da OneDrive", Icons.Outlined.CloudDownload, enabled = !busy && usable) { dialog = "restore" }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Ripristinare aggiunge solo quello che manca: non cancella niente di quello che hai qui. Puoi scegliere la copia (la più recente di ogni dispositivo, o quella di un giorno degli ultimi 30) e cosa ripristinare. " +
                "Non è una sincronizzazione: ogni dispositivo salva il suo file.",
            color = TextSecondary, fontSize = 12.sp
        )
        Section("Salvataggio automatico")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dopo ogni modifica", color = Color.White, fontSize = 15.sp)
                Text("30 secondi dopo l'ultima modifica a playlist o preferiti, e una copia al giorno anche senza modifiche", color = TextSecondary, fontSize = 12.sp)
            }
            Switch(
                checked = ui.state.auto, onCheckedChange = { cloud.setAuto(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = com.hybris.app.ui.theme.OnAccent)
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { dialog = "unlink" }, enabled = !busy) { Text("Scollega OneDrive", color = Color.White) }
    }
    Footer(ui)

    when (dialog) {
        "restore" -> RestoreDialog(onDismiss = { dialog = "" })
        "link" -> GlassAlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("Collega OneDrive") },
            text = { Text(LINK_BODY, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = ""
                    cloud.beginLink()?.let { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure { cloud.cancelLink(); Toast.makeText(context, "Nessun browser per l'accesso a Microsoft", Toast.LENGTH_LONG).show() }
                    }
                }) { Text("Continua nel browser", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Annulla", color = Accent) } }
        )
        "unlink" -> GlassAlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("Scollegare OneDrive?") },
            text = {
                Text(
                    "Hybris smette di salvare e dimentica l'accesso. I file già salvati restano nel tuo OneDrive (cartella App › Hybris) e puoi cancellarli da lì. " +
                        "Per togliere del tutto il permesso: account.live.com/consent/Manage."
                )
            },
            confirmButton = { TextButton(onClick = { dialog = ""; cloud.unlink() }) { Text("Scollega", color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Annulla", color = Accent) } }
        )
        "deactivate" -> GlassAlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("Disattivare la licenza su questo telefono?") },
            text = { Text("Il posto si libera per un altro dispositivo e il backup automatico si ferma. Puoi riattivarla qui con lo stesso codice.") },
            confirmButton = { TextButton(onClick = { dialog = ""; cloud.deactivate() }) { Text("Disattiva", color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Annulla", color = Accent) } }
        )
    }
}

@Composable
private fun Footer(ui: com.hybris.app.data.cloud.CloudUi) {
    if (ui.state.lastError.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Info("Errore del ${stamp(ui.state.lastErrorAt)}", ui.state.lastError)
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(18.dp))
    Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Info(title: String, body: String) {
    Text(title, color = TextSecondary, fontSize = 12.sp)
    Text(body, color = Color.White, fontSize = 14.sp)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun CloudButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = null, tint = if (enabled) Accent else TextSecondary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (enabled) Color.White else TextSecondary)
    }
}

private val PART_LABELS = listOf(
    Part.PLAYLISTS to "Playlist",
    Part.FAVORITES to "Preferiti",
    Part.HISTORY to "Cronologia",
    Part.SETTINGS to "Impostazioni"
)

/** "PC Windows", "Telefono Android", col nome del dispositivo quando si conosce. */
internal fun copyDevice(c: CloudCopy): String {
    val kind = when (c.platform) {
        "windows" -> "PC Windows"
        "android" -> "Telefono Android"
        else -> c.platform.ifEmpty { "dispositivo" }
    }
    val extra = listOfNotNull(c.deviceName.takeIf { it.isNotBlank() }, if (c.own) "questo" else null)
    return if (extra.isEmpty()) kind else "$kind (${extra.joinToString(", ")})"
}

/** "30/11/2026 · PC Windows": giorno della copia, o data dell'ultima modifica per la copia più recente. */
internal fun copyLabel(c: CloudCopy): String {
    val date = if (c.day.isNotEmpty()) {
        runCatching { java.time.LocalDate.parse(c.day).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) }.getOrDefault(c.day)
    } else {
        runCatching { stamp(java.time.Instant.parse(c.lastModified).toEpochMilli()) }.getOrDefault("")
    }
    return if (date.isEmpty()) copyDevice(c) else "$date · ${copyDevice(c)}"
}

/** Ripristino: quale copia e cosa. Prima legge l'elenco delle copie su OneDrive. */
@Composable
private fun RestoreDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cloud = (context.applicationContext as MusicApp).cloud
    var loading by remember { mutableStateOf(true) }
    var daily by remember { mutableStateOf<List<CloudCopy>>(emptyList()) }
    // null = le copie più recenti di tutti i dispositivi.
    var chosen by remember { mutableStateOf<CloudCopy?>(null) }
    var parts by remember { mutableStateOf(Part.entries.toSet()) }
    LaunchedEffect(Unit) {
        val all = cloud.listCopies()
        if (all == null) onDismiss() else {
            daily = all.filter { it.folder != null }
            loading = false
        }
    }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ripristina da OneDrive") },
        text = {
            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Leggo le copie su OneDrive…", fontSize = 14.sp)
                }
            } else {
                Column {
                    Text("Quale copia", color = TextSecondary, fontSize = 12.sp)
                    Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        CopyRow("Le copie più recenti di tutti i dispositivi", chosen == null) { chosen = null }
                        daily.forEach { c -> CopyRow(copyLabel(c), chosen == c) { chosen = c } }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Cosa ripristinare", color = TextSecondary, fontSize = 12.sp)
                    PART_LABELS.forEach { (p, label) ->
                        Row(
                            Modifier.fillMaxWidth().toggleable(value = p in parts, role = Role.Checkbox) { on -> parts = if (on) parts + p else parts - p },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = p in parts, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = Accent, checkmarkColor = com.hybris.app.ui.theme.OnAccent))
                            Spacer(Modifier.width(8.dp))
                            Text(label, fontSize = 14.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Si aggiunge solo quello che manca: niente di quello che hai qui viene cancellato.", color = TextSecondary, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); cloud.restore(chosen, parts) }, enabled = !loading && parts.isNotEmpty()) {
                Text("Ripristina", color = if (!loading && parts.isNotEmpty()) Accent else TextSecondary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla", color = Accent) } }
    )
}

@Composable
private fun CopyRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Accent))
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 14.sp)
    }
}

/**
 * Subito dopo il primo collegamento su questo dispositivo, se su OneDrive c'è il backup di un altro
 * dispositivo: proposta di ripristinarlo tutto. Sta nella schermata principale, così si vede ovunque.
 */
@Composable
internal fun CloudFirstRestoreDialog() {
    val context = LocalContext.current
    val cloud = (context.applicationContext as MusicApp).cloud
    val ui by cloud.ui.collectAsStateWithLifecycle()
    val copy = ui.firstRestore ?: return
    GlassAlertDialog(
        onDismissRequest = { cloud.dismissFirstRestore() },
        title = { Text("Ripristinare il backup?") },
        text = {
            Text(
                "Su OneDrive c'è il backup di un altro dispositivo: ${copyLabel(copy)}.\n\n" +
                    "Ripristinarlo aggiunge a questo telefono le playlist, i preferiti, la cronologia e le impostazioni che mancano. Niente di quello che hai qui viene cancellato.\n\n" +
                    "Puoi farlo anche dopo da Impostazioni › Backup › Backup OneDrive.",
                fontSize = 14.sp
            )
        },
        confirmButton = { TextButton(onClick = { cloud.acceptFirstRestore() }) { Text("Ripristina", color = Accent) } },
        dismissButton = { TextButton(onClick = { cloud.dismissFirstRestore() }) { Text("Non ora", color = Accent) } }
    )
}
