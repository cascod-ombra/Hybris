package com.hybris.app.ui

import com.hybris.app.ui.components.CardGroup
import com.hybris.app.ui.components.GroupLabel
import com.hybris.app.ui.components.SwitchRow
import com.hybris.app.ui.components.HybrisIcons
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.AppIcon
import com.hybris.app.ui.theme.Appearance
import com.hybris.app.ui.theme.HybrisThemeChoice
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.LocalHybrisPalette
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.OutlineColor
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.darkOf
import com.hybris.app.ui.theme.paletteOf
import kotlinx.coroutines.launch

@Composable
internal fun AppearanceSettingsSection(cover: Color?) {
    val context = LocalContext.current
    var icon by remember { mutableStateOf(Appearance.icon(context)) }
    val follow = HybrisThemeState.followSystem
    CardGroup {
        SwitchRow(tr("Segui il sistema"), tr("Un tema di giorno e uno di notte"), follow) { Appearance.setFollowSystem(context, it) }
    }

    val groups = listOf(
        tr("Dalla copertina che suona") to listOf(HybrisThemeChoice.ADATTIVO_PIENO, HybrisThemeChoice.ADATTIVO),
        tr("Scuri") to listOf(HybrisThemeChoice.VETRO, HybrisThemeChoice.SCURO, HybrisThemeChoice.INDIGO, HybrisThemeChoice.PRUGNA),
        tr("Chiari") to listOf(HybrisThemeChoice.BIANCO, HybrisThemeChoice.ROSA, HybrisThemeChoice.VERDE)
    )
    groups.forEach { (title, themes) ->
        GroupLabel(title)
        ChoiceGrid(
            choices = themes,
            columns = themes.size,
            selected = {
                if (follow) it == HybrisThemeState.darkPick || it == HybrisThemeState.lightPick
                else it == HybrisThemeState.picked
            },
            label = { it.label },
            onPick = { Appearance.setAppTheme(context, it) }
        ) { choice, selected ->
            val p = remember(choice, cover) { paletteOf(choice, cover) }
            val shape = RoundedCornerShape(18.dp)
            val background = p.halo?.let {
                Modifier.background(Brush.verticalGradient(0f to it, 0.7f to p.background))
            } ?: Modifier.background(p.background)
            Box(
                Modifier.fillMaxWidth().height(116.dp).clip(shape).then(background)
                    .border(if (selected) 2.5.dp else 1.dp, if (selected) Accent else OutlineColor, shape)
            ) {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Box(Modifier.size(38.dp, 7.dp).background(p.textPrimary, CircleShape))
                    Row(Modifier.fillMaxWidth().height(40.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.weight(1f).fillMaxHeight().background(p.accent, RoundedCornerShape(6.dp)))
                        Box(Modifier.weight(1f).fillMaxHeight().background(p.elevatedSurface, RoundedCornerShape(6.dp)))
                    }
                    Row(
                        Modifier.fillMaxWidth().height(16.dp).background(p.cardSurface, CircleShape).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(4) { i -> Box(Modifier.size(5.dp).background(if (i == 0) p.accent else p.textSecondary, CircleShape)) }
                    }
                }
                if (selected) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(8.dp).size(22.dp).background(Accent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(HybrisIcons.Done, contentDescription = null, tint = OnAccent, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
    CardGroup(
        tr("Icona"),
        note = tr("Cambiando icona l'app si riapre (la musica continua). Su alcuni telefoni l'icona sulla schermata Home sparisce e va rimessa dall'elenco delle app.")
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
            AppIcon.entries.forEach { choice ->
                val sel = choice == icon
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .selectable(sel, role = Role.RadioButton) {
                            val activity = context as? android.app.Activity ?: return@selectable
                            Appearance.setIcon(activity, choice)
                            icon = Appearance.icon(context)
                        }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.border(2.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(18.dp)).padding(4.dp)) { AppIconTile(choice, 46.dp) }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        choice.label, color = if (sel) TextPrimary else TextSecondary, fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
    WidgetStyleSection()
    CardGroup(tr("Sezioni della Home")) {
        HomeSection.entries.forEach { section ->
            SwitchRow(section.label, null, section.id !in Appearance.hiddenHomeSections) { visible ->
                Appearance.saveHiddenHomeSections(context, section.setVisible(Appearance.hiddenHomeSections, visible))
            }
        }
    }
}

/** L'icona dell'app disegnata come sul telefono; il simbolo si ingrandisce come fa il launcher (108/72). */
@Composable
internal fun AppIconTile(icon: AppIcon, size: Dp) {
    val shape = RoundedCornerShape(size * 0.28f)
    Box(Modifier.size(size).clip(shape).background(IconBackground).border(1.dp, TextPrimary.copy(alpha = 0.12f), shape), contentAlignment = Alignment.Center) {
        Image(
            painterResource(icon.foreground), contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }
        )
    }
}

/** Stile del widget "In ascolto". */
@Composable
private fun WidgetStyleSection() {
    val context = LocalContext.current
    var style by remember { mutableStateOf(com.hybris.app.widget.WidgetStyle.saved(context)) }
    val shown = style
    CardGroup(
        tr("Stile del widget"),
        note = tr("Il widget si adatta alla grandezza che gli dai sulla schermata Home: barra, quadrato piccolo, medio con gli ascoltati di recente o grande.")
    ) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.hybris.app.widget.WidgetStyle.entries.forEach { s ->
            val sel = s == shown
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .selectable(selected = sel, role = Role.RadioButton, onClick = {
                        com.hybris.app.widget.WidgetStyle.save(context, s)
                        style = s
                        val app = context.applicationContext
                        kotlinx.coroutines.MainScope().launch {
                            runCatching { com.hybris.app.widget.HybrisWidget().updateAll(app) }
                        }
                    })
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WidgetStylePreview(s, sel)
                Spacer(Modifier.height(6.dp))
                Text(
                    s.label, fontSize = 12.sp,
                    color = if (sel) TextPrimary else TextSecondary,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
    }
}

/** Anteprima in piccolo: fondo dello stile, un quadrato al posto della copertina e il Play. */
@Composable
private fun WidgetStylePreview(style: com.hybris.app.widget.WidgetStyle, selected: Boolean) {
    val cover = Color(0xFF7A4BD6)
    val bg: Modifier = when (style) {
        com.hybris.app.widget.WidgetStyle.ADATTIVO -> Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF8355DA), Color(0xFF432976))))
        com.hybris.app.widget.WidgetStyle.COPERTINA -> Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFFB07CF0), Color(0xFF120A20))))
        com.hybris.app.widget.WidgetStyle.NOTTE -> Modifier.background(Color.Black)
        com.hybris.app.widget.WidgetStyle.VETRO -> Modifier.background(Color(0x99303030))
    }
    Box(
        Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(12.dp)).then(bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else OutlineColor, RoundedCornerShape(12.dp))
            .padding(8.dp)
    ) {
        if (style != com.hybris.app.widget.WidgetStyle.COPERTINA) Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(cover))
        Box(
            Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape)
                .background(if (style == com.hybris.app.widget.WidgetStyle.NOTTE) darkOf(LocalHybrisPalette.current).accent else Color.White)
        )
    }
}

/** Fondo delle icone adattive (ic_launcher_background), uguale per tutte. */
private val IconBackground = Color(0xFF121212)

@Composable
private fun <T> ChoiceGrid(
    choices: List<T>,
    columns: Int,
    selected: (T) -> Boolean,
    label: (T) -> String,
    onPick: (T) -> Unit,
    preview: @Composable (T, Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { choice ->
                    val isSel = selected(choice)
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .selectable(selected = isSel, role = Role.RadioButton, onClick = { onPick(choice) })
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        preview(choice, isSel)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            label(choice), fontSize = 14.sp, textAlign = TextAlign.Center,
                            color = if (isSel) TextPrimary else TextSecondary,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}
