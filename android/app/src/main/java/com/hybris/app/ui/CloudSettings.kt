package com.hybris.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.MusicApp
import com.hybris.app.data.cloud.Lic
import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.GlassAlertDialog
import com.hybris.app.ui.components.OutlinedButton
import com.hybris.app.ui.components.TextButton
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val CLOUD_WHAT =
    "Salva sul tuo OneDrive personale le playlist (con l'ordine dei brani) e i preferiti. Niente audio, testi, ascolti o statistiche. " +
        "Un file per dispositivo, nella cartella App › Hybris: va direttamente da questo telefono a Microsoft, senza server di Hybris in mezzo."

private const val LINK_BODY =
    "Cosa si salva: le playlist con l'ordine dei brani e i preferiti (titolo, artista, copertina di ogni brano). Niente audio, testi, ascolti o statistiche.\n\n" +
        "Dove: nella cartella App › Hybris del tuo OneDrive personale, un file per questo telefono. Il file va direttamente da qui a Microsoft.\n\n" +
        "Permesso chiesto: \"Files.ReadWrite.AppFolder\", cioè leggere e scrivere solo nella cartella di Hybris. Il resto del tuo OneDrive resta invisibile all'app.\n\n" +
        "L'accesso si fa nel browser, sul sito di Microsoft: Hybris non vede la tua password."

private fun stamp(ms: Long): String = if (ms <= 0) "mai" else SimpleDateFormat("dd/MM/yyyy 'alle' HH:mm", Locale.ITALY).format(Date(ms))

/** Impostazioni › Backup OneDrive (come la pagina Cloud di Windows). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudSettingsSection() {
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
    if (!ui.configured) {
        Info("Non disponibile", "Questa versione di Hybris è stata compilata senza la configurazione del backup OneDrive. Il backup manuale (Impostazioni › Backup) funziona sempre.")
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

    Section("Licenza")
    if (ui.lic == Lic.NONE) {
        Info("Non attiva", "Acquisto una tantum di 9,90 €: un codice vale per due dispositivi, un telefono e un PC.")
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
    Info(
        "Attiva",
        if (ui.lic == Lic.STALE) "Da ricontrollare: collegati a Internet e riapri l'app. Il salvataggio automatico è in pausa."
        else "Attiva su questo telefono dal ${stamp(ui.state.activatedAt)}"
    )
    OutlinedButton(onClick = { dialog = "deactivate" }, enabled = !busy) { Text("Disattiva su questo telefono", color = Color.White) }

    Section("OneDrive")
    if (!ui.linked) {
        Info("Non collegato", "Collega il tuo account Microsoft personale (Outlook, Hotmail, Live).")
        CloudButton("Collega OneDrive", Icons.Outlined.Link, enabled = !busy) { dialog = "link" }
    } else {
        Info("Collegato", "Dal ${stamp(ui.state.linkedAt)} · file ${ui.state.fileName}")
        Info("Ultimo backup riuscito", stamp(ui.state.lastBackupAt))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudButton("Salva su OneDrive", Icons.Outlined.CloudUpload, enabled = !busy) { cloud.backupNow() }
            CloudButton("Ripristina da OneDrive", Icons.Outlined.CloudDownload, enabled = !busy) { cloud.restore() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Ripristinare aggiunge solo quello che manca, dai backup di tutti i tuoi dispositivi: non cancella niente di quello che hai qui. " +
                "Non è una sincronizzazione: ogni dispositivo salva il suo file.",
            color = TextSecondary, fontSize = 12.sp
        )
        Section("Salvataggio automatico")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dopo ogni modifica", color = Color.White, fontSize = 15.sp)
                Text("30 secondi dopo l'ultima modifica a playlist o preferiti", color = TextSecondary, fontSize = 12.sp)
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
