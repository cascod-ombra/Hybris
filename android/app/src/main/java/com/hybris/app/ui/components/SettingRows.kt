package com.hybris.app.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.Danger
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary

/*
 * Righe e schede delle Impostazioni, con le stesse misure di Sumika (SettingRows.kt, Apache-2.0):
 * gruppi in schede arrotondate, valore di oggi sempre a destra, scelte in un foglio dal basso.
 */

/** Altezza delle intestazioni, uguale in tutte le pagine: il titolo non salta da una all'altra. */
val HeaderHeight = 56.dp

/**
 * Intestazione di ogni pagina interna: freccia, titolo (null = solo la freccia) e tasti a destra.
 * [inset] è il margine della lista in cui sta: l'intestazione lo ignora.
 */
@Composable
fun PageHeader(title: String?, onBack: () -> Unit, inset: Dp = 0.dp, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier
            .layout { measurable, constraints ->
                val px = inset.roundToPx()
                val p = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * px, maxWidth = constraints.maxWidth + 2 * px))
                layout(constraints.maxWidth, p.height) { p.place(-px, 0) }
            }
            .padding(top = 8.dp).height(HeaderHeight).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) { Icon(HybrisIcons.Back, contentDescription = tr("Indietro"), tint = TextPrimary) }
        Spacer(Modifier.width(4.dp))
        Text(
            title.orEmpty(), color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        actions()
    }
}

/** Titoletto sopra una scheda. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, color = TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(start = 16.dp, bottom = 8.dp)
    )
}

/** Gruppo di righe in una scheda arrotondata, con un titolo sopra e una nota sotto se servono. */
@Composable
fun CardGroup(title: String? = null, note: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        if (title != null) GroupLabel(title)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CardSurface).padding(vertical = 4.dp),
            content = content
        )
        if (note != null) Text(note, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

/** Una scheda da sola, con lo stesso aspetto di [CardGroup]. */
@Composable
fun SoftCard(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CardSurface).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun RowText(title: String, hint: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        if (hint != null) Text(hint, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Riga che informa e basta: non si tocca. */
@Composable
fun InfoRow(title: String, hint: String?) {
    RowText(title, hint, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp))
}

/** Impostazione con il valore di oggi sempre in vista; al tocco si aprono le scelte. */
@Composable
fun ValueRow(title: String, value: String, hint: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp).padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RowText(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(
            value, color = TextSecondary, fontSize = 15.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp)
        )
        Icon(HybrisIcons.Chevron, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(22.dp))
    }
}

/** [ValueRow] che apre l'elenco delle scelte in un foglio, dove [hint] le spiega. */
@Composable
fun <T> ChoiceValueRow(title: String, hint: String?, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ValueRow(title, label(selected)) { open = true }
    if (open) OptionSheet(title, hint, options, selected, label, onDismiss = { open = false }) { open = false; onSelect(it) }
}

/** Foglio con un elenco di scelte e la spunta su quella attuale. */
@Composable
fun <T> OptionSheet(
    title: String,
    hint: String?,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit
) {
    GlassSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 24.dp))
            if (hint != null) Text(hint, color = TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
            Spacer(Modifier.size(10.dp))
            Column(Modifier.selectableGroup()) {
                options.forEach { o -> OptionRow(label(o), o == selected) { onSelect(o) } }
            }
        }
    }
}

@Composable
internal fun OptionRow(
    label: String, selected: Boolean, icon: ImageVector? = null, subtitle: String? = null,
    busy: Boolean = false, onRemove: (() -> Unit)? = null, action: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) TextPrimary.copy(alpha = 0.10f) else Color.Transparent)
            .then(
                if (action) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
            )
            .heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = TextPrimary)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = TextPrimary, fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            if (subtitle != null) Text(subtitle, color = TextSecondary, fontSize = 13.sp)
        }
        when {
            busy -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
            selected -> Icon(HybrisIcons.Done, tr("Scelto"), tint = Accent, modifier = Modifier.size(22.dp))
            onRemove != null -> IconButton(onClick = onRemove) {
                Icon(HybrisIcons.Close, tr("Rimuovi"), tint = TextSecondary)
            }
        }
    }
}

/** Interruttore: si tocca tutta la riga, il pallino mostra solo lo stato. */
@Composable
fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RowText(title, hint, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Accent, checkedThumbColor = OnAccent, checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = TextPrimary.copy(alpha = 0.16f), uncheckedThumbColor = TextSecondary, uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

/** Riga con un'azione a destra. [danger] segna quelle che non si annullano. */
@Composable
fun ActionValueRow(title: String, value: String?, action: String, enabled: Boolean = true, danger: Boolean = false, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RowText(title, value, Modifier.weight(1f))
        TextButton(enabled = enabled, onClick = onAction) {
            Text(
                action, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                color = if (!enabled) TextSecondary.copy(alpha = 0.6f) else if (danger) Danger else Accent
            )
        }
    }
}

/** Riga che apre una pagina, con l'icona e, quando serve, il suo stato in [value]. */
@Composable
fun LinkRow(icon: ImageVector, title: String, value: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 54.dp).padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = Accent, modifier = Modifier.size(23.dp))
        Spacer(Modifier.width(16.dp))
        Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        if (value != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                value, color = TextSecondary, fontSize = 14.sp, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp)
            )
        }
        Icon(HybrisIcons.Chevron, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(22.dp))
    }
}

/** Foglio dal basso in vetro, come le finestre dell'app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val blur = rememberBlurAvailable()
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = glassColor(blur),
        contentColor = TextPrimary,
        tonalElevation = 0.dp,
        scrimColor = Color.Transparent
    ) {
        BlurBehindWindow()
        val view = LocalView.current
        // Il foglio non disegna un suo velo: senza questo flag l'oscuramento verrebbe ignorato.
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        CompositionLocalProvider(LocalGlassSource provides null) { content() }
    }
}

/** Cursore: riga arrotondata di 4 dp, parte attiva nel colore del tema e pallino tondo. */
@Composable
fun HybrisSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    /** Scatti intermedi per chi usa TalkBack (0 = continuo). */
    steps: Int = 0,
    /** Quanto sposta una freccia della tastiera quando non ci sono scatti (parte della corsa). */
    keyStep: Float = 0.05f,
    accent: Color = Accent,
    track: Color = TextPrimary.copy(alpha = 0.18f),
    onValueChangeCancelled: (() -> Unit)? = null,
    onValueChangeFinished: () -> Unit = {}
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var held by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var keying by remember { mutableStateOf(false) }
    val thumb by animateDpAsState(if (held || focused) 16.dp else 12.dp, label = "thumb")
    val cancelled by rememberUpdatedState(onValueChangeCancelled ?: onValueChangeFinished)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val range by rememberUpdatedState(valueRange)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    fun valueAt(x: Float, width: Int): Float {
        var f = (x / width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (rtl) f = 1f - f
        return range.start + f * (range.endInclusive - range.start)
    }

    Canvas(
        modifier.fillMaxWidth().height(40.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (!focused && keying) { keying = false; finished() }
            }
            // Tastiera e telecomando. Il valore si applica al rilascio, come alla fine di un trascinamento.
            .onKeyEvent { e ->
                val step = (if (steps > 0) 1f / (steps + 1) else keyStep) * if (rtl) -1 else 1
                val f = when (e.key) {
                    Key.DirectionRight -> fraction + step
                    Key.DirectionLeft -> fraction - step
                    Key.PageUp -> fraction + 0.1f
                    Key.PageDown -> fraction - 0.1f
                    Key.MoveHome -> 0f
                    Key.MoveEnd -> 1f
                    else -> return@onKeyEvent false
                }.coerceIn(0f, 1f)
                if (e.type == KeyEventType.KeyDown) {
                    keying = true
                    change(range.start + f * (range.endInclusive - range.start))
                } else if (e.type == KeyEventType.KeyUp && keying) {
                    keying = false
                    finished()
                }
                true
            }
            .focusable()
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                setProgress { v -> change(v.coerceIn(range.start, range.endInclusive)); finished(); true }
            }
            .pointerInput(rtl) {
                detectTapGestures(
                    onPress = { held = true; tryAwaitRelease(); held = false },
                    onTap = { o -> change(valueAt(o.x, size.width)); finished() }
                )
            }
            .pointerInput(rtl) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> held = true; change(valueAt(o.x, size.width)) },
                    onHorizontalDrag = { c, _ -> c.consume(); change(valueAt(c.position.x, size.width)) },
                    onDragEnd = { held = false; finished() },
                    onDragCancel = { held = false; cancelled() }
                )
            }
    ) {
        val r = thumb.toPx() / 2
        val width = size.width - 2 * r
        val h = 4.dp.toPx()
        val y = size.height / 2
        val x = r + width * (if (rtl) 1f - fraction else fraction)
        drawRoundRect(track, Offset(r, y - h / 2), Size(width, h), CornerRadius(h / 2))
        drawRoundRect(accent, Offset(if (rtl) x else r, y - h / 2), Size(if (rtl) r + width - x else x - r, h), CornerRadius(h / 2))
        drawCircle(accent, r, Offset(x, y))
    }
}
