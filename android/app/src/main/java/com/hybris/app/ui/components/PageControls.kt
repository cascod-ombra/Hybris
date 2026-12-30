package com.hybris.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints

// Comandi delle pagine principali, gli stessi di Sumika (Apache-2.0).

/** Etichetta corta su una riga: se non ci sta (schermo piccolo, testo grande) si rimpicciolisce invece di tagliarsi. */
fun Modifier.shrinkToFit(): Modifier = layout { measurable, constraints ->
    val p = measurable.measure(Constraints(maxHeight = constraints.maxHeight))
    val k = if (constraints.hasBoundedWidth && p.width > constraints.maxWidth) constraints.maxWidth.toFloat() / p.width else 1f
    val w = (p.width * k).toInt()
    layout(w, p.height) { p.placeWithLayer((w - p.width) / 2, 0) { scaleX = k; scaleY = k } }
}

/** Scelta fra poche voci: cursore pieno che scorre sotto quella scelta. */
@Composable
fun SegmentedSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val track = if (HybrisThemeState.choice.glass) Modifier.lightGlass()
        else Modifier.clip(RoundedCornerShape(50)).background(CardSurface)
    BoxWithConstraints(modifier.height(44.dp).then(track).padding(3.dp)) {
        val segment = maxWidth / options.size
        val thumb by animateDpAsState(segment * selected, spring(dampingRatio = 0.75f, stiffness = 500f), label = "segThumb")
        Box(Modifier.offset(x = thumb).width(segment).fillMaxHeight().clip(RoundedCornerShape(50)).background(Accent))
        Row {
            options.forEachIndexed { i, label ->
                val color by animateColorAsState(if (i == selected) OnAccent else TextPrimary, label = "segText")
                Box(
                    Modifier.width(segment).fillMaxHeight()
                        .semantics { role = Role.Tab; this.selected = i == selected }
                        .clickable(remember { MutableInteractionSource() }, indication = null) { onSelect(i) }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.shrinkToFit())
                }
            }
        }
    }
}

/** Campo di ricerca a pillola. [onSearch] parte dal tasto Cerca della tastiera. */
@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, hint: String, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    val glass = HybrisThemeState.choice.glass
    val surface = if (glass) Modifier.lightGlass() else Modifier.clip(RoundedCornerShape(16.dp)).background(CardSurface)
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).then(surface),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 16.sp),
            cursorBrush = SolidColor(TextPrimary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f)
        ) { field ->
            // Tutto il campo porta il cursore, lente compresa, non solo la riga di testo.
            Row(Modifier.heightIn(min = 48.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(HybrisIcons.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = if (glass) lerp(TextSecondary, TextPrimary, 0.25f) else TextSecondary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            }
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }) { Icon(HybrisIcons.Close, contentDescription = tr("Cancella"), tint = TextPrimary) }
        }
    }
}

/** Una voce di [ActionSheet]. */
class SheetAction(val icon: ImageVector, val label: String, val run: () -> Unit)

/** Foglio dal basso con un elenco di azioni: il tocco lo chiude e la esegue. */
@Composable
fun ActionSheet(title: String, actions: List<SheetAction>, onDismiss: () -> Unit) {
    GlassSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.size(10.dp))
            actions.forEach { a ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { onDismiss(); a.run() }
                        .heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(a.icon, contentDescription = null, tint = Accent, modifier = Modifier.size(23.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(a.label, color = TextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
