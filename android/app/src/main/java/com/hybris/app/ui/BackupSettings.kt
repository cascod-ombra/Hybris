package com.hybris.app.ui

import com.hybris.app.ui.components.CardGroup
import com.hybris.app.ui.components.LinkRow
import com.hybris.app.ui.components.HybrisIcons
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.ui.theme.Accent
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

    CardGroup(
        tr("Backup manuale"),
        note = tr("Playlist, cuori, tag, ascolti e testi in un file tuo. I brani scaricati non sono inclusi.") + "\n\n" +
            tr("Importare aggiunge solo quello che manca, anche le playlist cancellate dopo il backup: non cancella niente. Per Google Drive scegli Drive nel selettore dei file.")
    ) {
        LinkRow(HybrisIcons.Upload, tr("Esporta"), enabled = !busy) {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
            exportLauncher.launch("hybris-backup-$day.json")
        }
        LinkRow(HybrisIcons.Download, tr("Importa"), enabled = !busy) {
            importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), color = Accent)
    }
}
