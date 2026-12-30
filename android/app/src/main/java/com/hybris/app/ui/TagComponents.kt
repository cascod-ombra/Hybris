package com.hybris.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.pointer.pointerInput
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.components.glassGlowHere
import androidx.compose.foundation.BorderStroke
import com.hybris.app.ui.theme.pageBackgroundHere
import com.hybris.app.ui.components.scrollIfLong
import com.hybris.app.ui.components.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.MutableState
import com.hybris.app.data.tags.TagFilter
import com.hybris.app.data.tags.Tags
import com.hybris.app.model.Track
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.Danger
import com.hybris.app.ui.theme.OnDanger
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.i18n.tr

/** Filtro per lista, conservato anche ruotando lo schermo; [key] separa le liste. */
@Composable
fun rememberTagFilter(key: Any): MutableState<TagFilter> =
    rememberSaveable(key, saver = listSaver(save = { it.value.encode() }, restore = { mutableStateOf(TagFilter.decode(it)) })) {
        mutableStateOf(TagFilter())
    }

/**
 * Filtro per tag dietro un'icona: tocca l'icona del tag per aprire o chiudere le due file
 * Includi / Escludi (ogni tocco su un tag aggiorna subito la lista). Da chiuso, se un filtro è
 * attivo, accanto all'icona restano il filtro in breve, il conteggio e "Azzera", così un filtro
 * nascosto non passa inosservato.
 */
@Composable
fun TagFilterBar(
    available: List<String>,
    filter: TagFilter,
    shown: Int,
    total: Int,
    showCount: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (TagFilter) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val lit = open || filter.isActive
    // pointerInput: un tocco nel vuoto non deve arrivare al brano che scorre sotto.
    Column(Modifier.fillMaxWidth().pageBackgroundHere().glassGlowHere().pointerInput(Unit) {}) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) Box(Modifier.weight(1f)) { leading() }
            IconButton(onClick = { open = !open }) {
                Icon(
                    HybrisIcons.Tag,
                    contentDescription = if (open) tr("Chiudi filtro per tag") else tr("Filtra per tag"),
                    tint = if (lit) Accent else TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            trailing?.invoke()
            if (leading == null && filter.isActive) {
                val count = if (showCount) tr("{0} di {1}", shown, countLabel(total)) else ""
                Text(
                    when {
                        open -> count
                        count.isEmpty() -> filter.describe()
                        else -> "${filter.describe()} · $count"
                    },
                    color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onChange(TagFilter()) }) {
                    Text(tr("Azzera"), color = TextPrimary, fontSize = 13.sp)
                }
            }
        }
        if (leading != null && filter.isActive) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    filter.describe(), color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onChange(TagFilter()) }) {
                    Text(tr("Azzera"), color = TextPrimary, fontSize = 13.sp)
                }
            }
        }
        if (!open) return@Column
        if (available.isEmpty()) {
            Text(
                tr("Nessun tag in questa lista. Aggiungili dal menu ⋮ di un brano (es. #corsa) per filtrare."),
                color = TextSecondary, fontSize = 12.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            )
            return@Column
        }
        TagChipRow(tr("Includi"), available, filter.include, Accent, com.hybris.app.ui.theme.OnAccent, null) { onChange(filter.toggleInclude(it)) }
        Spacer(Modifier.height(6.dp))
        TagChipRow(tr("Escludi"), available, filter.exclude, Danger, OnDanger, HybrisIcons.Block) { onChange(filter.toggleExclude(it)) }
        if (filter.include.size >= 2) {
            TextButton(
                onClick = { onChange(filter.copy(matchAll = !filter.matchAll)) },
                modifier = Modifier.padding(start = 4.dp)
            ) {
                Text(if (filter.matchAll) tr("Con tutti i tag") else tr("Con almeno un tag"), color = Accent, fontSize = 13.sp)
            }
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun TagChipRow(
    label: String,
    tags: List<String>,
    selected: Set<String>,
    selectedColor: Color,
    selectedText: Color,
    selectedIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    onToggle: (String) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp).width(56.dp))
        LazyRow(
            contentPadding = PaddingValues(end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(tags, key = { it }) { tag ->
                val glass = HybrisThemeState.choice.glass
                val isOn = tag in selected
                FilterChip(
                    selected = isOn,
                    onClick = { onToggle(tag) },
                    label = { Text(Tags.label(tag), fontSize = 13.sp) },
                    leadingIcon = if (isOn && selectedIcon != null) {
                        { Icon(selectedIcon, null, Modifier.size(16.dp)) }
                    } else null,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = if (glass) Color.White.copy(alpha = 0.18f) else CardSurface,
                        labelColor = TextPrimary,
                        selectedContainerColor = selectedColor,
                        selectedLabelColor = selectedText,
                        selectedLeadingIconColor = selectedText
                    ),
                    shape = androidx.compose.foundation.shape.CircleShape,
                    border = if (glass) {
                        if (isOn) null else BorderStroke(1.2.dp, Color.White.copy(alpha = 0.32f))
                    } else FilterChipDefaults.filterChipBorder(enabled = true, selected = isOn),
                    modifier = Modifier.height(32.dp)
                )
            }
        }
    }
}

/** "#corsa  #chill" sotto il nome del brano. */
@Composable
fun TagLine(tags: Set<String>, modifier: Modifier = Modifier, fontSize: Int = 12) {
    if (tags.isEmpty()) return
    Text(
        tags.sorted().joinToString("  ") { Tags.label(it) },
        color = Accent, fontSize = fontSize.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier
    )
}

/** Tag del brano: tocca la × per toglierne uno, scrivi per aggiungerne, o scegli tra quelli già usati. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagEditorDialog(
    track: Track,
    tags: Set<String>,
    allTags: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by rememberSaveable(track.id) { mutableStateOf("") }
    // Se non resta nessun tag valido il testo resta lì, da correggere, invece di sparire.
    val invalid = text.isNotBlank() && Tags.parseMany(text).isEmpty()
    val submit = {
        if (text.isNotBlank() && !invalid) {
            onAdd(text)
            text = ""
        }
    }
    com.hybris.app.ui.components.GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Tag del brano"), maxLines = 1) },
        text = {
            Column {
                Text(track.title, color = TextSecondary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.scrollIfLong())
                Spacer(Modifier.height(10.dp))
                if (tags.isEmpty()) {
                    Text(tr("Ancora nessun tag."), color = TextSecondary, fontSize = 13.sp)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.sorted().forEach { tag ->
                            InputChip(
                                selected = true,
                                onClick = { onRemove(tag) },
                                label = { Text(Tags.label(tag)) },
                                trailingIcon = { Icon(HybrisIcons.Close, tr("Togli {0}", Tags.label(tag)), Modifier.size(16.dp)) },
                                colors = InputChipDefaults.inputChipColors(
                                    selectedContainerColor = Accent,
                                    selectedLabelColor = com.hybris.app.ui.theme.OnAccent,
                                    selectedTrailingIconColor = com.hybris.app.ui.theme.OnAccent
                                )
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(tr("Nuovo tag")) },
                    placeholder = { Text(tr("es. corsa chill"), color = TextSecondary) },
                    isError = invalid,
                    supportingText = if (invalid) {
                        { Text(tr("Usa lettere, numeri, - o _"), color = Danger) }
                    } else null,
                    trailingIcon = {
                        val canAdd = text.isNotBlank() && !invalid
                        IconButton(onClick = submit, enabled = canAdd) {
                            Icon(HybrisIcons.Add, tr("Aggiungi tag"), tint = if (canAdd) Accent else TextSecondary)
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    colors = textFieldColors()
                )
                val suggestions = allTags.filter { it !in tags }.take(12)
                if (suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(tr("Già usati"), color = TextSecondary, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        suggestions.forEach { tag ->
                            SuggestionChip(
                                onClick = { onAdd(tag) },
                                label = { Text(Tags.label(tag)) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = CardSurface, labelColor = TextPrimary
                                )
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit(); onDismiss() }) { Text(tr("Fatto"), color = Accent) }
        }
    )
}
