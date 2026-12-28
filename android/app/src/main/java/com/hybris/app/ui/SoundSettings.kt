package com.hybris.app.ui

import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import com.hybris.app.ui.components.ActionValueRow
import com.hybris.app.ui.components.CardGroup
import com.hybris.app.ui.components.ChoiceValueRow
import com.hybris.app.ui.components.SwitchRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.player.AudioFx
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.Danger
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.hybris.app.data.autoeq.AutoEq
import com.hybris.app.ui.components.GlassAlertDialog
import kotlinx.coroutines.launch

/** Impostazioni > Suono: normalizzazione, equalizzatore a 10 bande e crossfade (come su Windows). */
@Composable
internal fun SoundPage(viewModel: MainViewModel) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    CardGroup {
        SwitchRow(
            tr("Normalizzazione del volume"),
            tr("Porta i brani allo stesso volume percepito, con i dati di volume di YouTube: niente salti tra un brano forte e uno piano."),
            s.normalize
        ) { viewModel.setNormalize(it) }
        ChoiceValueRow(
            tr("Crossfade"),
            tr("Il brano che finisce sfuma mentre parte il successivo. Non vale per i brani molto brevi, con Ripeti brano o quando cambi brano tu."),
            AudioFx.CROSSFADE_STEPS, s.crossfadeS, { if (it == 0) tr("Spento") else "$it s" }
        ) { viewModel.setCrossfade(it) }
    }
    val preset = AudioFx.presetOf(s.eqGains)
    CardGroup(
        tr("Equalizzatore"),
        note = tr("Corregge il suono delle tue cuffie con un profilo misurato in laboratorio (progetto AutoEq, oltre 6000 modelli). Il profilo si scarica quando lo scegli e va nei cursori qui sopra.")
    ) {
        SwitchRow(
            tr("Equalizzatore"),
            tr("10 bande, da -12 a +12 dB. Le bande alzate abbassano un po' il volume generale, così il suono non distorce."),
            s.eqOn
        ) { viewModel.setEqOn(it) }
        // -1 = curva fatta a mano: compare solo finché è quella in uso.
        ChoiceValueRow(
            tr("Preset"), null,
            if (preset == null) listOf(-1) + AudioFx.PRESETS.indices else AudioFx.PRESETS.indices.toList(), preset ?: -1,
            { if (it < 0) tr("Personalizzato") else AudioFx.PRESETS[it].name }
        ) { i ->
            // Un preset accende l'equalizzatore (Piatto lo lascia com'è).
            if (i >= 0) viewModel.setEqGains(AudioFx.PRESETS[i].gains, on = if (i == 0) null else true)
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp)) {
            EqBands(s.eqGains, s.eqOn) { band, db ->
                viewModel.setEqGains(s.eqGains.toMutableList().also { it[band] = db }, on = true)
            }
        }
        AutoEqRow(s.eqGains) { name, gains ->
            viewModel.setEqGains(gains, on = true)
            AutoEq.saveApplied(context, name, gains)
        }
    }
}

/** AutoEQ: l'equalizzatore corregge le tue cuffie con un profilo misurato. */
@Composable
private fun AutoEqRow(gains: List<Float>, onApply: (String, List<Float>) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val applied = remember(gains) { AutoEq.applied(context, gains) }
    ActionValueRow(tr("AutoEQ"), if (applied != null) tr("In uso: {0}", applied) else tr("Scegli le tue cuffie"), tr("Scegli")) { open = true }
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
    // Elenco non scaricato: restano le cuffie incluse nell'app, e lo si dice.
    var offline by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { AutoEq.index(context) }
            .onSuccess { entries = it }
            .onFailure { entries = AutoEq.withBuiltIn(emptyList()); offline = tr("Elenco delle cuffie non disponibile: controlla la connessione") }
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
                        error != null -> Text(error!!, color = Danger, fontSize = 13.sp)
                        entries == null -> CircularProgressIndicator(color = Accent, modifier = Modifier.align(Alignment.Center))
                        query.isBlank() -> Text(offline ?: tr("Scrivi marca e modello, per esempio Sony WH-1000XM4."), color = TextSecondary, fontSize = 13.sp)
                        results.isEmpty() -> Text(offline ?: tr("Nessun profilo per queste cuffie."), color = TextSecondary, fontSize = 13.sp)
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
                                        Text(e.name, color = TextPrimary, fontSize = 15.sp)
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
    // Mezzo pallino sopra e sotto la barra: si deve poter prendere anche a +12 e a -12.
    val pad = 8.dp
    Row(Modifier.fillMaxWidth().height(trackH + 66.dp)) {
        AudioFx.BANDS.forEachIndexed { i, f ->
            val saved = gains.getOrElse(i) { 0f }
            var drag by remember(saved) { mutableFloatStateOf(saved) }
            val label = if (f >= 1000f) tr("{0}k", (f / 1000).let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }) else f.toInt().toString()
            val dbText = if (drag == 0f) "0" else (if (drag > 0) "+" else "") + (if (drag % 1f == 0f) drag.toInt().toString() else drag.toString())
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(dbText, color = TextSecondary, fontSize = 11.sp)
                Box(
                    Modifier
                        .width(36.dp)
                        .height(trackH + pad * 2)
                        .semantics {
                            contentDescription = tr("Banda {0} Hz", label)
                            stateDescription = "$dbText dB"
                            // Con TalkBack: scatti di mezzo dB.
                            progressBarRangeInfo = ProgressBarRangeInfo(drag, -AudioFx.BAND_MAX_DB..AudioFx.BAND_MAX_DB, (AudioFx.BAND_MAX_DB * 4).toInt() - 1)
                            setProgress { v ->
                                drag = ((v * 2).roundToInt() / 2f).coerceIn(-AudioFx.BAND_MAX_DB, AudioFx.BAND_MAX_DB)
                                set(i, drag)
                                true
                            }
                        }
                        .pointerInput(i, saved) {
                            val edge = pad.toPx()
                            val track = size.height - 2 * edge
                            fun dbAt(y: Float): Float {
                                val v = (1f - (y - edge) / track).coerceIn(0f, 1f)
                                return ((v * 48).roundToInt() / 2f) - AudioFx.BAND_MAX_DB
                            }
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // Si trascina solo prendendo il pallino: dal resto della barra il dito scorre la pagina.
                                val knob = (1f - (drag + AudioFx.BAND_MAX_DB) / (2 * AudioFx.BAND_MAX_DB)) * track + edge
                                val grab = knob - down.position.y
                                if (kotlin.math.abs(grab) > 24.dp.toPx()) return@awaitEachGesture
                                val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
                                drag = dbAt(start.position.y + grab)
                                val done = verticalDrag(start.id) { change ->
                                    drag = dbAt(change.position.y + grab)
                                    change.consume()
                                }
                                // Gesto annullato dal sistema: la banda torna dov'era.
                                if (done) set(i, drag) else drag = saved
                            }
                        }
                        .pointerInput(i, saved) {
                            detectTapGestures { pos ->
                                val v = (1f - (pos.y - pad.toPx()) / (size.height - 2 * pad.toPx())).coerceIn(0f, 1f)
                                drag = ((v * 48).roundToInt() / 2f) - AudioFx.BAND_MAX_DB
                                set(i, drag)
                            }
                        }
                        .padding(vertical = pad),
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
                Text(label, color = TextSecondary, fontSize = 10.sp)
            }
        }
    }
}
