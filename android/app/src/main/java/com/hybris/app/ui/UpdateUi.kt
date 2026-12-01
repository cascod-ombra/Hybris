package com.hybris.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.BuildConfig
import com.hybris.app.MusicApp
import com.hybris.app.data.update.AppUpdater
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.i18n.tr

@Composable
private fun rememberUpdater(): AppUpdater {
    val context = LocalContext.current
    return remember { (context.applicationContext as MusicApp).appUpdater }
}

/**
 * Tasto "Verifica aggiornamenti" in Info: controlla subito su GitHub. Con una versione nuova apre la
 * sua finestra; altrimenti scrive sotto se sei già all'ultima o se il controllo non è riuscito.
 */
@Composable
internal fun CheckUpdatesButton() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    var result by remember { mutableStateOf<String?>(null) }
    com.hybris.app.ui.components.OutlinedButton(
        onClick = {
            result = null
            updater.checkNow { r ->
                result = when (r) {
                    null -> tr("Controllo non riuscito: verifica la connessione.")
                    false -> tr("Hai già l'ultima versione.")
                    true -> null
                }
            }
        },
        enabled = !state.checking && state.progress == null && !state.installing
    ) {
        Text(if (state.checking) tr("Controllo…") else tr("Verifica aggiornamenti"), color = Color.White)
    }
    result?.let { Text(it, color = TextSecondary, fontSize = 13.sp) }
}

/** "Installa nuova versione" in cima alle Impostazioni: c'è solo se su GitHub c'è una versione più nuova. */
@Composable
internal fun UpdateRow() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    val info = state.available ?: return
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = updater::openDialog)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("Installa nuova versione"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(tr("Hybris {0} è disponibile", info.version), color = TextSecondary, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = TextSecondary)
    }
}

/**
 * Finestra dell'aggiornamento: note, poi download con avanzamento e conferma di Android.
 * Sta nella schermata principale, così una versione importante si propone appena si apre l'app.
 */
@Composable
internal fun AppUpdateDialog() {
    val updater = rememberUpdater()
    val state by updater.state.collectAsStateWithLifecycle()
    if (!state.dialog) return
    val info = state.available ?: return
    val context = LocalContext.current
    // Il permesso "installa app sconosciute" si dà nelle impostazioni di sistema: al ritorno si rilegge.
    var resumes by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val canInstall = remember(resumes) { updater.canInstall() }
    val busy = state.progress != null || state.installing

    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = { if (!state.installing) updater.closeDialog() },
        title = { Text(tr("Nuova versione: Hybris {0}", info.version)) },
        text = {
            Column {
                Text(
                    tr("Ora hai la {0}.", BuildConfig.VERSION_NAME) + if (info.important) tr(" È un aggiornamento importante.") else "",
                    color = Color.White, fontSize = 14.sp
                )
                if (info.notes.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        Text(info.notes, color = TextSecondary, fontSize = 13.sp)
                    }
                }
                when {
                    info.apk == null -> {
                        Spacer(Modifier.height(10.dp))
                        Text(tr("Questa versione non si installa dall'app: si apre la pagina della release."), color = TextSecondary, fontSize = 13.sp)
                    }
                    state.progress != null -> {
                        Spacer(Modifier.height(14.dp))
                        Text(tr("Scarico la nuova versione… {0} %", state.progress), color = Color.White, fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { (state.progress ?: 0) / 100f }, color = Accent, modifier = Modifier.fillMaxWidth())
                    }
                    state.installing -> {
                        Spacer(Modifier.height(14.dp))
                        Text(tr("Conferma l'installazione nella finestra di Android. La libreria e le impostazioni restano."), color = Color.White, fontSize = 13.sp)
                    }
                    !canInstall -> {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            tr("Per installare, Android chiede di permettere a Hybris di installare app: si apre l'impostazione, attivala e torna qui."),
                            color = TextSecondary, fontSize = 13.sp
                        )
                    }
                }
                state.error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            if (!busy) {
                TextButton(onClick = {
                    when {
                        info.apk == null -> {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.page))) }
                            updater.closeDialog()
                        }
                        !canInstall -> runCatching {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                        }
                        else -> updater.install()
                    }
                }) {
                    Text(
                        when {
                            info.apk == null -> tr("Apri la pagina")
                            !canInstall -> tr("Consenti")
                            state.error != null -> tr("Riprova")
                            else -> tr("Installa")
                        },
                        color = Accent
                    )
                }
            }
        },
        dismissButton = {
            if (!state.installing) {
                TextButton(onClick = updater::closeDialog) {
                    Text(if (state.progress != null) tr("Annulla") else tr("Più tardi"), color = TextSecondary)
                }
            }
        }
    )
}

/** Licenze di Hybris e dei componenti, dal file nell'APK (assets/THIRD_PARTY_LICENSES.txt). */
@Composable
internal fun LicensesButton() {
    var open by remember { mutableStateOf(false) }
    androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text(tr("Licenze open source"), color = Color.White) }
    if (!open) return
    val context = LocalContext.current
    val blocks = remember {
        runCatching { context.assets.open("THIRD_PARTY_LICENSES.txt").bufferedReader().use { it.readText() } }
            .getOrElse { tr("Elenco delle licenze non trovato: {0}", it.message) }
            .split("\n\n")
    }
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = { open = false },
        title = { Text(tr("Licenze open source")) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                item {
                    Text(
                        tr("Hybris è software libero: GNU General Public License, versione 3 o successiva. Codice: github.com/cascod-ombra/Hybris. Sotto, i componenti di terze parti e le loro licenze."),
                        color = Color.White, fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                }
                items(blocks) { b ->
                    Text(b, color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(tr("Chiudi"), color = Accent) } }
    )
}
