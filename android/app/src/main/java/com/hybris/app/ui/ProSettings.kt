package com.hybris.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.MusicApp
import com.hybris.app.data.cloud.CloudUi
import com.hybris.app.data.cloud.Lic
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.i18n.tr

/** Stato di Hybris Pro in poche parole, per la scheda in cima alla pagina. */
internal fun proStatus(ui: CloudUi): Pair<String, String> = when {
    ui.owner -> tr("Attivo") to tr("Versione personale: tutto sbloccato su questo telefono, anche dopo gli aggiornamenti dall'app.")
    ui.free -> tr("Gratis per ora") to tr("Per ora tutte le funzioni Pro sono gratis per tutti: backup OneDrive, AutoEQ, preset dell'equalizzatore, colori e stili del widget riservati.")
    ui.lic == Lic.ACTIVE -> tr("Attivo") to tr("Grazie per sostenere Hybris: backup OneDrive, AutoEQ, preset dell'equalizzatore, colori e stili del widget riservati sono sbloccati.")
    ui.lic == Lic.STALE -> tr("Da ricontrollare") to tr("Funziona ancora, ma serve un controllo online: collegati a Internet e apri Backup OneDrive.")
    ui.lic == Lic.EXPIRED -> tr("Sospeso") to tr("La licenza non si controlla da più di 90 giorni: collegati a Internet e apri Backup OneDrive per riattivarla.")
    else -> tr("Non attivo") to tr("Hybris resta gratis e senza pubblicità. Pro aggiunge il backup automatico, AutoEQ e qualche stile in più.")
}

/**
 * Impostazioni › Hybris Pro: cosa sblocca la licenza, cosa resta gratis, quanto costa e come si
 * attiva. Il codice si inserisce nella pagina Backup OneDrive ([onCloud]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProSettingsSection(onCloud: () -> Unit) {
    val context = LocalContext.current
    val cloud = (context.applicationContext as MusicApp).cloud
    val ui by cloud.ui.collectAsStateWithLifecycle()
    val active = ui.owner || ui.free || ui.lic.usable
    val (state, detail) = proStatus(ui)

    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.WorkspacePremium, contentDescription = null, tint = if (active) Accent else TextSecondary, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("Hybris Pro: {0}", state), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(detail, color = TextSecondary, fontSize = 13.sp)
        }
    }

    ProSection(tr("Cosa sblocca"))
    Perk(
        Icons.Outlined.CloudDone, tr("Backup automatico su OneDrive"),
        tr("Playlist con l'ordine dei brani, preferiti, cronologia e impostazioni principali si salvano da sole 30 secondi dopo ogni modifica, più una copia al giorno tenuta per 30 giorni. Sul tuo OneDrive, senza server di Hybris in mezzo.")
    )
    Perk(
        Icons.Outlined.CloudDownload, tr("Ripristino da OneDrive"),
        tr("Su questo telefono, su un telefono nuovo o sul PC: scegli la copia (anche di un giorno passato) e cosa riportare. Aggiunge solo quello che manca, non cancella niente.")
    )
    Perk(
        Icons.Outlined.GraphicEq, tr("AutoEQ e preset dell'equalizzatore"),
        tr("AutoEQ corregge il suono delle tue cuffie con un profilo misurato (oltre 6000 modelli); i preset Bassi, Alti, Voce, Rock, Pop, Elettronica e Acustica sono a un tocco (Impostazioni › Suono).")
    )
    Perk(
        Icons.Outlined.Palette, tr("Colori riservati"),
        tr("Corallo, Lavanda e Cremisi per l'app (Impostazioni › Aspetto).")
    )
    Perk(
        Icons.Outlined.Widgets, tr("Stili del widget"),
        tr("Copertina, Notte e Vetro per il widget In ascolto (Impostazioni › Aspetto).")
    )

    ProSection(tr("Cosa resta gratis"))
    Text(
        tr("Tutto il resto, per sempre e senza pubblicità: ascolto, download e brani offline con l'esportazione, podcast, playlist, equalizzatore a 10 bande regolato a mano, velocità di riproduzione, Chromecast, Connect con il PC, statistiche e Wrapped, e il backup manuale in un file (Impostazioni › Backup › Backup manuale)."),
        color = Color.White, fontSize = 14.sp
    )

    ProSection(tr("Quanto costa"))
    Text(
        if (ui.free) tr("Per ora niente: tutte le funzioni Pro sono gratis per tutti, senza codice. Più avanti Pro costerà 4 € una volta sola, senza abbonamento.") else tr("4 € una volta sola, nessun abbonamento. Un codice vale per due dispositivi: un telefono e un PC. Se cambi telefono, disattivalo sul vecchio e attivalo sul nuovo."),
        color = Color.White, fontSize = 14.sp
    )

    if (!ui.free) {
    ProSection(tr("Come si attiva"))
    Step(1, if (ui.buyUrl.isNotEmpty()) tr("Acquista il codice con il tasto Acquista qui sotto.") else tr("Procurati un codice di licenza."))
    Step(2, tr("Apri Backup › Backup OneDrive, incolla il codice e tocca Attiva."))
    Step(3, tr("Tocca Collega OneDrive e accedi con il tuo account Microsoft personale: da lì il backup va da solo."))
    Text(
        tr("La licenza si ricontrolla online una volta a settimana. Senza Internet tutto continua a funzionare; dopo 45 giorni il salvataggio automatico va in pausa e dopo 90 le funzioni Pro si sospendono, finché non torni online."),
        color = TextSecondary, fontSize = 12.sp
    )
    }
    Spacer(Modifier.height(12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onCloud,
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)
        ) { Text(if (active) tr("Apri Backup OneDrive") else tr("Ho già un codice")) }
        if (!active && ui.buyUrl.isNotEmpty()) {
            OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ui.buyUrl))) } }) {
                Text(tr("Acquista"), color = Color.White)
            }
        }
    }
}

@Composable
private fun ProSection(title: String) {
    Spacer(Modifier.height(20.dp))
    Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Perk(icon: ImageVector, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Icon(icon, contentDescription = null, tint = Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(body, color = TextSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text("$n.", color = Accent, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.width(22.dp))
        Text(text, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}
