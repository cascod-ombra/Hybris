package com.hybris.app.ui

import com.hybris.app.ui.components.OutlinedButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.hybris.app.i18n.tr

/** Backup su un file scelto dall'utente (anche Google Drive, dal selettore di Android) e importazione. */
@Composable
internal fun BackupSettingsSection(viewModel: MainViewModel) {
    val busy by viewModel.backupBusy.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importBackup(uri)
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr("File di backup"), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (busy) CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
    }
    Text(
        tr("Playlist, cuori, tag, ascolti e testi in un file tuo. I brani scaricati non sono inclusi."),
        color = TextSecondary, fontSize = 13.sp
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BackupButton(tr("Esporta"), Icons.Outlined.Share, enabled = !busy) {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
            exportLauncher.launch("hybris-backup-$day.json")
        }
        BackupButton(tr("Importa"), Icons.Outlined.Download, enabled = !busy) {
            importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
    }
    Text(
        tr("Importare aggiunge solo quello che manca, anche le playlist cancellate dopo il backup: non cancella niente. Per Google Drive scegli Drive nel selettore dei file."),
        color = TextSecondary, fontSize = 12.sp
    )
}

@Composable
private fun BackupButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = null, tint = if (enabled) Accent else TextSecondary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (enabled) Color.White else TextSecondary)
    }
}
