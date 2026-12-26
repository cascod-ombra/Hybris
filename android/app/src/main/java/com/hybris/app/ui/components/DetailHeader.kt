package com.hybris.app.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.AppBackground
import com.hybris.app.ui.theme.CardSurface
import com.hybris.app.ui.theme.Danger
import com.hybris.app.ui.theme.LocalHybrisPalette
import com.hybris.app.ui.theme.TextPrimary
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze

// Misure e disposizione da DetailHeader e GlassIconButton di Sumika (Apache-2.0).
internal val LocalGlassSource = compositionLocalOf<HazeState?> { null }
internal val LocalDetailInset = compositionLocalOf { 0.dp }

@Composable
internal fun DetailList(
    cover: String?,
    state: LazyListState = rememberLazyListState(),
    listModifier: Modifier = Modifier,
    bottom: Dp = LocalBarInset.current + 24.dp,
    sharp: Boolean = false,
    headerKey: String? = null,
    header: @Composable (HazeState) -> Unit,
    content: LazyListScope.() -> Unit
) {
    val glass = remember { HazeState() }
    var height by remember { mutableIntStateOf(0) }
    val inset = LocalDetailInset.current
    Box(Modifier.fillMaxSize()) {
        // La lista ritaglia le voci. Il fondo, suo fratello, può salire dietro la barra di stato.
        if (height > 0) {
            Box(
                Modifier.fillMaxWidth().layout { measurable, constraints ->
                    val top = inset.roundToPx()
                    val child = measurable.measure(constraints.copy(minHeight = height + top, maxHeight = height + top))
                    layout(child.width, height.coerceAtMost(constraints.maxHeight)) { child.place(0, -top) }
                }.graphicsLayer {
                    alpha = if (state.firstVisibleItemIndex == 0) 1f else 0f
                    translationY = -state.firstVisibleItemScrollOffset.toFloat()
                }.haze(glass)
            ) {
                if (!cover.isNullOrBlank()) DetailBackdrop(cover, sharp)
            }
        }
        LazyColumn(listModifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = bottom)) {
            item(key = headerKey) {
                Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height }) { header(glass) }
            }
            content()
        }
    }
}

@Composable
private fun DetailBackdrop(cover: String, sharp: Boolean) {
    var loaded by remember(cover) { mutableStateOf(false) }
    val blur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val page = AppBackground
    val veil = if (sharp) {
        Brush.verticalGradient(0f to page.copy(alpha = 0.24f), 0.44f to page.copy(alpha = 0f), 1f to page)
    } else {
        Brush.verticalGradient(
            0f to page.copy(alpha = if (blur) 0.54f else 0.80f),
            0.70f to page.copy(alpha = if (blur) 0.76f else 0.86f),
            1f to page
        )
    }
    // Con l'alone si lascia affiorare il vero fondo pagina, anche mentre si scorre.
    val halo = LocalHybrisPalette.current.halo != null
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            compositingStrategy = if (halo) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }.drawWithContent {
            if (loaded) {
                drawContent()
                drawRect(veil, blendMode = if (halo) BlendMode.DstOut else BlendMode.SrcOver)
            }
        }.background(CardSurface)
    ) {
        AsyncImage(
            model = cover, contentDescription = null, contentScale = ContentScale.Crop,
            onSuccess = { loaded = true }, onError = { loaded = false },
            alignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize().then(if (sharp || !blur) Modifier else Modifier.blur(16.dp))
        )
    }
}

@Composable
internal fun GlassIconButton(
    glass: HazeState, icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Box(
            Modifier.size(42.dp).appleGlass(glass, CircleShape, elevation = 0.dp, blur = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, label, tint = if (active) Accent else TextPrimary, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
internal fun DetailTopBar(glass: HazeState, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 4.dp)) {
        GlassIconButton(glass, HybrisIcons.Back, tr("Indietro"), onClick = onBack)
        Spacer(Modifier.weight(1f))
        actions()
    }
}

@Composable
internal fun DetailHeader(
    title: String,
    cover: String?,
    glass: HazeState,
    onBack: () -> Unit,
    onTitle: (() -> Unit)? = null,
    onCover: (() -> Unit)? = null,
    coverMenu: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    lines: @Composable ColumnScope.() -> Unit
) {
    DetailTopBar(glass, onBack, actions)
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp)) {
        val shape = RoundedCornerShape(18.dp)
        val size = if (LocalConfiguration.current.screenWidthDp >= 600) 180.dp else 148.dp
        val coverLabel = tr("Cambia copertina")
        Box {
            CoverImage(
                cover, Modifier.size(size).shadow(14.dp, shape).clip(shape).then(
                    if (onCover == null) Modifier else Modifier.semantics { contentDescription = coverLabel }
                        .clickable(role = Role.Button, onClick = onCover)
                ), cornerRadius = 18.dp
            )
            coverMenu()
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(top = 4.dp)) {
            val long = title.length > 24
            Text(
                title, color = TextPrimary, fontSize = if (long) 20.sp else 26.sp,
                lineHeight = if (long) 25.sp else 31.sp, fontWeight = FontWeight.Bold,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
                modifier = if (onTitle == null) Modifier else Modifier.clickable(
                    role = Role.Button, onClickLabel = tr("Rinomina playlist"), onClick = onTitle
                )
            )
            Spacer(Modifier.height(12.dp))
            lines()
        }
    }
}

@Composable
internal fun HeaderLine(
    icon: ImageVector, text: String, onClick: (() -> Unit)? = null,
    links: (@Composable (Color) -> Unit)? = null
) {
    if (text.isBlank()) return
    val color = TextPrimary.copy(alpha = 0.85f)
    Row(
        Modifier.then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        if (links != null) links(color)
        else Text(text, color = color, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun HybrisDropdownMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    // Haze 1.1.1 somma alla posizione nella finestra l'origine sullo schermo anche nei Popup.
    val source = LocalGlassSource.current?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    val shape = RoundedCornerShape(20.dp)
    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest, shape = shape,
        modifier = Modifier.widthIn(min = 220.dp).then(
            if (source != null) Modifier.appleGlass(
                source, shape, veil = CardSurface.copy(alpha = 0.84f), elevation = 0.dp, blur = 32.dp
            ) else Modifier
        ),
        containerColor = if (source != null) Color.Transparent else CardSurface,
        tonalElevation = 0.dp,
        shadowElevation = if (source != null) 0.dp else 8.dp,
        border = if (source != null) null else BorderStroke(0.8.dp, Glass.edge)
    ) {
        CompositionLocalProvider(LocalGlassSource provides null) { content() }
    }
}

@Composable
internal fun HybrisMenuItem(
    icon: ImageVector, label: String, danger: Boolean = false, enabled: Boolean = true,
    trailingIcon: (@Composable () -> Unit)? = null, busy: Boolean = false, onClick: () -> Unit
) {
    val color = if (danger) Danger else if (enabled) TextPrimary else TextPrimary.copy(alpha = 0.5f)
    DropdownMenuItem(
        text = { Text(label, color = color) }, leadingIcon = {
            if (busy) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent)
            else Icon(icon, null, tint = color)
        },
        trailingIcon = trailingIcon, enabled = enabled, onClick = onClick
    )
}
