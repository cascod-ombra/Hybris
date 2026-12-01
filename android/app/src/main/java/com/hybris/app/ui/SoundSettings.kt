package com.hybris.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.player.AudioFx
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.TextSecondary
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.hybris.app.data.autoeq.AutoEq
import com.hybris.app.ui.components.GlassAlertDialog
import com.hybris.app.ui.theme.HybrisThemeState
import kotlinx.coroutines.launch

/** Impostazioni > Suono: normalizzazione, equalizzatore a 10 bande e crossfade (come su Windows). */
@Composable
internal fun SoundPage(viewModel: MainViewModel) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val unlocked = HybrisThemeState.premiumUnlocked
    val proOnly = { android.widget.Toast.makeText(context, tr("Riservato a Hybris Pro: trovi cosa dà in Impostazioni › Hybris Pro"), android.widget.Toast.LENGTH_LONG).show() }

    SwitchRow(
        tr("Normalizzazione del volume"),
        tr("Porta i brani allo stesso volume percepito, con i dati di volume di YouTube: niente salti tra un brano forte e uno piano."),
        s.normalize, viewModel::setNormalize
    )
    Gap()
    SwitchRow(
        tr("Equalizzatore"),
        tr("10 bande, da -12 a +12 dB. Le bande alzate abbassano un po' il volume generale, così il suono non distorce."),
        s.eqOn, viewModel::setEqOn
    )
    Spacer(Modifier.height(10.dp))
    val preset = AudioFx.presetOf(s.eqGains)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudioFx.PRESETS.forEachIndexed { i, p ->
            // Un preset accende l'equalizzatore (Piatto lo lascia com'è). Gli altri sono di Hybris Pro.
            val locked = i != 0 && !unlocked
            Chip(p.name, preset == i, locked) {
                if (locked) proOnly() else viewModel.setEqGains(p.gains, on = if (i == 0) null else true)
            }
        }
        if (preset == null) Chip(tr("Personalizzato"), true) {}
    }
    Spacer(Modifier.height(12.dp))
    EqBands(s.eqGains, s.eqOn) { band, db ->
        viewModel.setEqGains(s.eqGains.toMutableList().also { it[band] = db }, on = true)
    }
    Spacer(Modifier.height(4.dp))
    Text(
        if (unlocked) tr("Preset sbloccati (Hybris Pro). I cursori restano liberi per tutti.") else tr("Preset col lucchetto: con Hybris Pro. I cursori restano liberi per tutti."),
        color = TextSecondary, fontSize = 12.sp
    )
    Gap()
    AutoEqSection(s.eqGains, unlocked, proOnly) { name, gains ->
        viewModel.setEqGains(gains, on = true)
        AutoEq.saveApplied(context, name, gains)
    }
    Gap()
    Text(tr("Crossfade"), color = Color.White, fontWeight = FontWeight.Bold)
    Text(
        tr("Il brano che finisce sfuma mentre parte il successivo. Non vale per i brani molto brevi, con Ripeti brano o quando cambi brano tu."),
        color = TextSecondary, fontSize = 13.sp
    )
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudioFx.CROSSFADE_STEPS.forEach { sec ->
            Chip(if (sec == 0) tr("Spento") else "$sec s", s.crossfadeS == sec) { viewModel.setCrossfade(sec) }
        }
    }
}

@Composable
private fun Gap() {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = ElevatedSurface)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold)
            Text(hint, color = TextSecondary, fontSize = 13.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = OnAccent)
        )
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, locked: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Accent else ElevatedSurface)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (locked) {
            Icon(Icons.Outlined.Lock, contentDescription = tr("Hybris Pro"), tint = TextSecondary, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, color = if (selected) OnAccent else if (locked) TextSecondary else Color.White, fontSize = 14.sp)
    }
}

/** AutoEQ (Hybris Pro): l'equalizzatore corregge le tue cuffie con un profilo misurato. */
@Composable
private fun AutoEqSection(gains: List<Float>, unlocked: Boolean, proOnly: () -> Unit, onApply: (String, List<Float>) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val applied = remember(gains) { AutoEq.applied(context, gains) }
    Text(tr("AutoEQ"), color = Color.White, fontWeight = FontWeight.Bold)
    Text(
        tr("Corregge il suono delle tue cuffie con un profilo misurato in laboratorio (progetto AutoEq, oltre 6000 modelli). Il profilo si scarica quando lo scegli e va nei cursori qui sopra."),
        color = TextSecondary, fontSize = 13.sp
    )
    if (applied != null) {
        Spacer(Modifier.height(6.dp))
        Text(tr("In uso: {0}", applied), color = Accent, fontSize = 13.sp)
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { if (unlocked) open = true else proOnly() },
        colors = ButtonDefaults.buttonColors(containerColor = if (unlocked) Accent else ElevatedSurface, contentColor = if (unlocked) Color.Black else Color.White)
    ) {
        if (!unlocked) {
            Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(tr("Scegli le tue cuffie"))
    }
    if (open) AutoEqDialog(onDismiss = { open = false }) { name, g ->
        onApply(name, g)
        open = false
        android.widget.Toast.makeText(context, tr("AutoEQ: {0}", name), android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun AutoEqDialog(onDismiss: () -> Unit, onPicked: (String, List<Float>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<AutoEq.Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { AutoEq.index(context) }
            .onSuccess { entries = it }
            .onFailure { error = tr("Elenco delle cuffie non disponibile: controlla la connessione") }
    }
    val results = remember(entries, query) { entries?.let { AutoEq.search(it, query) } ?: emptyList() }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Chiudi"), color = Accent) } },
        title = { Text(tr("Le tue cuffie")) },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(80) }, singleLine = true,
                    label = { Text(tr("Marca e modello")) },
                    colors = textFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(300.dp)) {
                    when {
                        error != null -> Text(error!!, color = TextSecondary, fontSize = 13.sp)
                        entries == null -> CircularProgressIndicator(color = Accent, modifier = Modifier.align(Alignment.Center))
                        query.isBlank() -> Text(tr("Scrivi marca e modello, per esempio Sony WH-1000XM4."), color = TextSecondary, fontSize = 13.sp)
                        results.isEmpty() -> Text(tr("Nessun profilo per queste cuffie."), color = TextSecondary, fontSize = 13.sp)
                        else -> LazyColumn {
                            items(results, key = { it.name }) { e ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = busy == null) {
                                            busy = e.name
                                            scope.launch {
                                                runCatching { AutoEq.bands(e) }
                                                    .onSuccess { onPicked(e.name, it) }
                                                    .onFailure { error = tr("Profilo non scaricato: controlla la connessione") }
                                                busy = null
                                            }
                                        }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(e.name, color = Color.White, fontSize = 15.sp)
                                        Text(tr("Misurate da {0}", e.source), color = TextSecondary, fontSize = 12.sp)
                                    }
                                    if (busy == e.name) CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    )
}

/** 10 cursori verticali (passi di mezzo dB); il valore si salva quando lasci il dito. */
@Composable
private fun EqBands(gains: List<Float>, enabled: Boolean, onSet: (Int, Float) -> Unit) {
    val trackH = 150.dp
    val set by androidx.compose.runtime.rememberUpdatedState(onSet)
    Row(Modifier.fillMaxWidth().height(trackH + 60.dp)) {
        AudioFx.BANDS.forEachIndexed { i, f ->
            val saved = gains.getOrElse(i) { 0f }
            var drag by remember(saved) { mutableFloatStateOf(saved) }
            val label = if (f >= 1000f) tr("{0}k", (f / 1000).let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }) else f.toInt().toString()
            val dbText = if (drag == 0f) "0" else (if (drag > 0) "+" else "") + (if (drag % 1f == 0f) drag.toInt().toString() else drag.toString())
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(dbText, color = TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .width(36.dp)
                        .height(trackH)
                        .semantics {
                            contentDescription = tr("Banda {0} Hz", label)
                            stateDescription = "$dbText dB"
                        }
                        .pointerInput(i, saved) {
                            fun dbAt(y: Float): Float {
                                val v = (1f - y / size.height).coerceIn(0f, 1f)
                                return ((v * 48).roundToInt() / 2f) - AudioFx.BAND_MAX_DB
                            }
                            detectVerticalDragGestures(
                                onDragStart = { drag = dbAt(it.y) },
                                onDragEnd = { set(i, drag) },
                                onDragCancel = { set(i, drag) }
                            ) { change, _ -> drag = dbAt(change.position.y) }
                        }
                        .pointerInput(i, saved) {
                            detectTapGestures { pos ->
                                val v = (1f - pos.y / size.height).coerceIn(0f, 1f)
                                drag = ((v * 48).roundToInt() / 2f) - AudioFx.BAND_MAX_DB
                                set(i, drag)
                            }
                        },
                    contentAlignment = Alignment.TopCenter
                ) {
                    val color = if (enabled) Accent else TextSecondary
                    val frac = (drag + AudioFx.BAND_MAX_DB) / (2 * AudioFx.BAND_MAX_DB)
                    Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(ElevatedSurface))
                    Box(Modifier.offset(y = trackH / 2 - 1.dp).width(12.dp).height(2.dp).background(TextSecondary))
                    val top = trackH * (1f - maxOf(frac, 0.5f))
                    Box(Modifier.offset(y = top).width(4.dp).height(trackH * kotlin.math.abs(frac - 0.5f)).background(color))
                    Box(Modifier.offset { IntOffset(0, ((trackH * (1f - frac)).toPx() - 8.dp.toPx()).roundToInt()) }.size(16.dp).clip(CircleShape).background(color))
                }
                Spacer(Modifier.height(6.dp))
                Text(label, color = TextSecondary, fontSize = 10.sp)
            }
        }
    }
}
