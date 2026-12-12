package com.hybris.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import com.hybris.app.data.cloud.FolderTarget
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
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

internal fun cloudHow(): String = listOf(
    tr("Scegli una cartella: meglio una nuova, per esempio \"Hybris backup\"."),
    tr("Da lì il backup va da solo dopo ogni modifica."),
    tr("Per averlo anche su un altro dispositivo, fai sincronizzare quella cartella con Google Drive, OneDrive, Dropbox o simili, scegli la stessa cartella lì e tocca Ripristina."),
).mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")

internal val CLOUD_WHAT: String get() = tr("Salva in una cartella a tua scelta le playlist (con l'ordine dei brani), i preferiti, la cronologia degli ascolti e le impostazioni principali (colore e qualità audio). Niente audio né testi. Un file per dispositivo, più una copia al giorno tenuta per 30 giorni. Nessun account e nessun server di Hybris: se la cartella è sincronizzata dall'app del tuo cloud, il resto lo fa lei.")

private fun stamp(ms: Long): String = if (ms <= 0) tr("mai") else SimpleDateFormat(tr("dd/MM/yyyy 'alle' HH:mm"), I18n.locale).format(Date(ms))

/** Impostazioni › Backup › Backup in una cartella (come la pagina Cloud di Windows). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudSettingsSection() {
    val context = LocalContext.current
    val cloud = (context.applicationContext as MusicApp).cloud
    val ui by cloud.ui.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(cloud) {
        cloud.events.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val ok = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.isSuccess
            if (ok) cloud.linkFolder(uri.toString(), FolderTarget.displayName(context, uri))
            else Toast.makeText(context, tr("Questa cartella non si può usare per il backup: scegline un'altra."), Toast.LENGTH_LONG).show()
        }
    }

    Text(tr("Le tue playlist al sicuro"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    Spacer(Modifier.height(4.dp))
    Text(CLOUD_WHAT, color = TextSecondary, fontSize = 13.sp)
    Spacer(Modifier.height(14.dp))
    Section(tr("Come funziona"))
    Text(cloudHow(), color = Color.White, fontSize = 14.sp)
    Spacer(Modifier.height(10.dp))
    ui.busy?.let { b ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(b, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
    }
    val busy = ui.busy != null

    Section(tr("Cartella del backup"))
    if (!ui.linked) {
        Info(tr("Nessuna cartella"), tr("Scegli dove salvare i file del backup."))
        CloudButton(tr("Scegli la cartella"), Icons.Outlined.Folder, enabled = !busy) { picker.launch(null) }
    } else {
        Info(tr("Cartella"), ui.state.folderName.ifEmpty { tr("(senza nome)") })
        Info(tr("Ultimo backup riuscito"), stamp(ui.state.lastBackupAt))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudButton(tr("Salva ora"), Icons.Outlined.CloudUpload, enabled = !busy) { cloud.backupNow() }
            CloudButton(tr("Ripristina"), Icons.Outlined.CloudDownload, enabled = !busy) { dialog = "restore" }
            CloudButton(tr("Cambia cartella"), Icons.Outlined.Folder, enabled = !busy) { picker.launch(null) }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            tr("Ripristinare aggiunge solo quello che manca: non cancella niente di quello che hai qui. Puoi scegliere la copia (la più recente di ogni dispositivo, o quella di un giorno degli ultimi 30) e cosa ripristinare. Non è una sincronizzazione: ogni dispositivo salva il suo file."),
            color = TextSecondary, fontSize = 12.sp
        )
        Section(tr("Salvataggio automatico"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Dopo ogni modifica"), color = Color.White, fontSize = 15.sp)
                Text(tr("30 secondi dopo l'ultima modifica a playlist o preferiti, e una copia al giorno anche senza modifiche"), color = TextSecondary, fontSize = 12.sp)
            }
            Switch(
                checked = ui.state.auto, onCheckedChange = { cloud.setAuto(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = com.hybris.app.ui.theme.OnAccent)
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { dialog = "unlink" }, enabled = !busy) { Text(tr("Smetti di usare la cartella"), color = Color.White) }
    }
    Footer(ui)

    when (dialog) {
        "restore" -> RestoreDialog(onDismiss = { dialog = "" })
        "unlink" -> GlassAlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text(tr("Smettere di usare la cartella?")) },
            text = { Text(tr("Hybris smette di salvare e dimentica la cartella. I file già salvati restano dove sono e puoi cancellarli da lì.")) },
            confirmButton = { TextButton(onClick = { dialog = ""; cloud.unlink() }) { Text(tr("Smetti"), color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text(tr("Annulla"), color = Accent) } }
        )
    }
}

@Composable
private fun Footer(ui: com.hybris.app.data.cloud.CloudUi) {
    if (ui.state.lastError.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Info(tr("Errore del {0}", stamp(ui.state.lastErrorAt)), ui.state.lastError)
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

// Getter: i nomi seguono la lingua dell'app anche se cambia con l'app aperta.
private val PART_LABELS: List<Pair<Part, String>> get() = listOf(
    Part.PLAYLISTS to tr("Playlist"),
    Part.FAVORITES to tr("Preferiti"),
    Part.HISTORY to tr("Cronologia"),
    Part.SETTINGS to tr("Impostazioni")
)

/** "PC Windows", "Telefono Android", col nome del dispositivo quando si conosce. */
internal fun copyDevice(c: CloudCopy): String {
    val kind = when (c.platform) {
        "windows" -> tr("PC Windows")
        "android" -> tr("Telefono Android")
        else -> c.platform.ifEmpty { tr("dispositivo") }
    }
    val extra = listOfNotNull(c.deviceName.takeIf { it.isNotBlank() }, if (c.own) tr("questo") else null)
    return if (extra.isEmpty()) kind else "$kind (${extra.joinToString(", ")})"
}

/** "30/11/2026 · PC Windows": giorno della copia, o data dell'ultima modifica per la copia più recente. */
internal fun copyLabel(c: CloudCopy): String {
    val date = if (c.day.isNotEmpty()) {
        runCatching { java.time.LocalDate.parse(c.day).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) }.getOrDefault(c.day)
    } else {
        if (c.lastModified > 0) stamp(c.lastModified) else ""
    }
    return if (date.isEmpty()) copyDevice(c) else "$date · ${copyDevice(c)}"
}

/** Ripristino: quale copia e cosa. Prima legge l'elenco delle copie nella cartella. */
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
        title = { Text(tr("Ripristina")) },
        text = {
            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Leggo le copie nella cartella…"), fontSize = 14.sp)
                }
            } else {
                Column {
                    Text(tr("Quale copia"), color = TextSecondary, fontSize = 12.sp)
                    Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        CopyRow(tr("Le copie più recenti di tutti i dispositivi"), chosen == null) { chosen = null }
                        daily.forEach { c -> CopyRow(copyLabel(c), chosen == c) { chosen = c } }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(tr("Cosa ripristinare"), color = TextSecondary, fontSize = 12.sp)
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
                    Text(tr("Si aggiunge solo quello che manca: niente di quello che hai qui viene cancellato."), color = TextSecondary, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); cloud.restore(chosen, parts) }, enabled = !loading && parts.isNotEmpty()) {
                Text(tr("Ripristina"), color = if (!loading && parts.isNotEmpty()) Accent else TextSecondary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Annulla"), color = Accent) } }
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
 * Subito dopo la prima scelta della cartella su questo dispositivo, se dentro c'è il backup di un altro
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
        title = { Text(tr("Ripristinare il backup?")) },
        text = {
            Text(
                tr("Nella cartella c'è il backup di un altro dispositivo: {0}.\n\nRipristinarlo aggiunge a questo telefono le playlist, i preferiti, la cronologia e le impostazioni che mancano. Niente di quello che hai qui viene cancellato.\n\nPuoi farlo anche dopo da Impostazioni › Backup › Backup nella cartella.", copyLabel(copy)),
                fontSize = 14.sp
            )
        },
        confirmButton = { TextButton(onClick = { cloud.acceptFirstRestore() }) { Text(tr("Ripristina"), color = Accent) } },
        dismissButton = { TextButton(onClick = { cloud.dismissFirstRestore() }) { Text(tr("Non ora"), color = Accent) } }
    )
}
