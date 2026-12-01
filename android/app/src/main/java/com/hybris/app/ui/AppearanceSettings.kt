package com.hybris.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import com.hybris.app.R
import kotlinx.coroutines.launch
import com.hybris.app.ui.theme.Appearance
import com.hybris.app.ui.theme.HybrisThemeChoice
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.i18n.tr

/** Tema dell'app e icona del launcher, scelti separatamente (Adattivo più sei colori). */
@Composable
internal fun AppearanceSettingsSection() {
    val context = LocalContext.current
    var icon by remember { mutableStateOf(Appearance.iconTheme(context)) }

    Text(tr("Colore dell'app"), color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
    Text(
        tr("Pulsanti, barre, icone attive e sfumature del player. Adattivo prende il colore dalla copertina in riproduzione (Cremisi se non suona niente)."),
        color = TextSecondary, fontSize = 12.sp
    )
    Spacer(Modifier.height(12.dp))
    val unlocked = HybrisThemeState.premiumUnlocked
    ChoiceGrid(HybrisThemeChoice.appChoices, selected = HybrisThemeState.effective, onPick = {
        if (it.premium && !unlocked) android.widget.Toast.makeText(context, PREMIUM_LOCKED, android.widget.Toast.LENGTH_LONG).show()
        else Appearance.setAppTheme(context, it)
    }) { choice, isSel ->
        // Solo il colore: un cerchio pieno, con la spunta su quello scelto.
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .then(
                    // Adattivo: un cerchio a sfumatura, perché il colore cambia con la copertina.
                    if (choice == HybrisThemeChoice.ADATTIVO) Modifier.background(
                        androidx.compose.ui.graphics.Brush.sweepGradient(
                            listOf(Color(0xFF7C3AED), Color(0xFFEC4899), Color(0xFFF97316), Color(0xFFFACC15), Color(0xFF1DB954), Color(0xFF7C3AED))
                        )
                    ) else Modifier.background(choice.base)
                )
                .border(if (isSel) 3.dp else 0.dp, if (isSel) Color.White else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (isSel) Icon(Icons.Filled.Check, contentDescription = null, tint = choice.onBase, modifier = Modifier.size(24.dp))
            else if (choice.premium && !unlocked) Icon(Icons.Filled.Lock, contentDescription = tr("Riservato"), tint = choice.onBase.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
        }
    }
    if (HybrisThemeChoice.appChoices.any { it.premium }) {
        Spacer(Modifier.height(4.dp))
        Text(
            if (unlocked) tr("Colori riservati sbloccati (Hybris Pro).") else tr("Colori col lucchetto: con Hybris Pro (Impostazioni › Hybris Pro)."),
            color = TextSecondary, fontSize = 12.sp
        )
    }
    Spacer(Modifier.height(20.dp))
    Text(tr("Icona"), color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(12.dp))
    ChoiceGrid(HybrisThemeChoice.iconChoices, selected = icon, label = { it.iconLabel }, onPick = { choice ->
        val activity = context as? android.app.Activity ?: return@ChoiceGrid
        Appearance.setIconTheme(activity, choice)
        icon = Appearance.iconTheme(context)
    }) { choice, isSel ->
        // L'icona com'è sul telefono: fondo e simbolo; il simbolo si ingrandisce come fa il launcher (108/72).
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(IconBackground)
                .border(if (isSel) 3.dp else 1.dp, if (isSel) choice.base else Color.White.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painterResource(foregroundOf(choice)), contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        tr("Cambiando icona l'app si riapre (la musica continua). Su alcuni telefoni l'icona sulla schermata Home sparisce e va rimessa dall'elenco delle app."),
        color = TextSecondary, fontSize = 12.sp
    )
    Spacer(Modifier.height(20.dp))
    WidgetStyleSection()
}

/** Stile del widget "In ascolto": Adattivo gratis, gli altri con Hybris Pro. */
@Composable
private fun WidgetStyleSection() {
    val context = LocalContext.current
    val unlocked = HybrisThemeState.premiumUnlocked
    var style by remember { mutableStateOf(com.hybris.app.widget.WidgetStyle.saved(context)) }
    val shown = com.hybris.app.widget.WidgetStyle.effective(style, unlocked)
    Text(tr("Stile del widget"), color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
    Text(
        tr("Il widget si adatta alla grandezza che gli dai sulla schermata Home: barra, quadrato piccolo, medio con gli ascoltati di recente o grande."),
        color = TextSecondary, fontSize = 12.sp
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.hybris.app.widget.WidgetStyle.entries.forEach { s ->
            val sel = s == shown
            val locked = s.premium && !unlocked
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .selectable(selected = sel, role = Role.RadioButton, onClick = {
                        if (locked) android.widget.Toast.makeText(context, tr("Stile riservato a Hybris Pro: trovi cosa dà in Impostazioni › Hybris Pro"), android.widget.Toast.LENGTH_LONG).show()
                        else {
                            com.hybris.app.widget.WidgetStyle.save(context, s)
                            style = s
                            val app = context.applicationContext
                            kotlinx.coroutines.MainScope().launch {
                                runCatching { com.hybris.app.widget.HybrisWidget().updateAll(app) }
                            }
                        }
                    })
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WidgetStylePreview(s, sel, locked)
                Spacer(Modifier.height(6.dp))
                Text(
                    s.label, fontSize = 12.sp,
                    color = if (sel) Color.White else TextSecondary,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        if (unlocked) tr("Stili riservati sbloccati (Hybris Pro).") else tr("Stili col lucchetto: con Hybris Pro (Impostazioni › Hybris Pro)."),
        color = TextSecondary, fontSize = 12.sp
    )
}

/** Anteprima in piccolo: fondo dello stile, un quadrato al posto della copertina e il Play. */
@Composable
private fun WidgetStylePreview(style: com.hybris.app.widget.WidgetStyle, selected: Boolean, locked: Boolean) {
    val cover = Color(0xFF7A4BD6)
    val bg: Modifier = when (style) {
        com.hybris.app.widget.WidgetStyle.ADATTIVO -> Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF8355DA), Color(0xFF432976))))
        com.hybris.app.widget.WidgetStyle.COPERTINA -> Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFFB07CF0), Color(0xFF120A20))))
        com.hybris.app.widget.WidgetStyle.NOTTE -> Modifier.background(Color.Black)
        com.hybris.app.widget.WidgetStyle.VETRO -> Modifier.background(Color(0x99303030))
    }
    Box(
        Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(12.dp)).then(bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(8.dp)
    ) {
        if (style != com.hybris.app.widget.WidgetStyle.COPERTINA) Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(cover))
        Box(
            Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape)
                .background(if (style == com.hybris.app.widget.WidgetStyle.NOTTE) com.hybris.app.ui.theme.Accent else Color.White)
        )
        if (locked) Icon(Icons.Filled.Lock, contentDescription = tr("Riservato"), tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.align(Alignment.BottomEnd).size(16.dp))
    }
}

private fun foregroundOf(choice: HybrisThemeChoice) = when (choice) {
    // Verde e Oro: icone tolte nella 1.26, i loro alias mostrano la Cromatica.
    HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.VERDE, HybrisThemeChoice.ORO -> R.mipmap.ic_launcher_foreground_adattivo
    HybrisThemeChoice.EMERALD -> R.mipmap.ic_launcher_foreground_emerald
    HybrisThemeChoice.INDIGO -> R.mipmap.ic_launcher_foreground_indigo
    HybrisThemeChoice.CYAN -> R.mipmap.ic_launcher_foreground_cyan
    HybrisThemeChoice.AMBER -> R.mipmap.ic_launcher_foreground_amber
    // Colori solo per l'app: non sono tra le icone.
    HybrisThemeChoice.CORALLO, HybrisThemeChoice.LAVANDA, HybrisThemeChoice.CREMISI -> R.mipmap.ic_launcher_foreground_adattivo
}

/** Fondo delle icone adattive (ic_launcher_background), uguale per tutte. */
private val IconBackground = Color(0xFF121212)

/** Tocco su un colore riservato senza licenza. */
private val PREMIUM_LOCKED: String get() = tr("Colore riservato a Hybris Pro: trovi cosa dà in Impostazioni › Hybris Pro")

/** Griglia a tre colonne: anteprima e nome sotto; il nome della scelta attiva è in grassetto. */
@Composable
private fun ChoiceGrid(
    choices: List<HybrisThemeChoice>,
    selected: HybrisThemeChoice,
    label: (HybrisThemeChoice) -> String = { it.label },
    onPick: (HybrisThemeChoice) -> Unit,
    preview: @Composable (HybrisThemeChoice, Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { choice ->
                    val isSel = choice == selected
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .selectable(selected = isSel, role = Role.RadioButton, onClick = { onPick(choice) })
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        preview(choice, isSel)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            label(choice), fontSize = 12.sp,
                            color = if (isSel) Color.White else TextSecondary,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}
