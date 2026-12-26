package com.hybris.app.ui.theme

import androidx.compose.ui.unit.em
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.i18n.tr

/**
 * Temi dell'app: tre scuri, tre chiari (gli stessi di Sumika) e i due Adattivi, che prendono i
 * colori dalla copertina in riproduzione. [key] è il valore salvato; "indigo" e "adattivo" sono le
 * chiavi di prima, comuni con Windows. Per l'icona del launcher c'è [AppIcon].
 */
enum class HybrisThemeChoice(val key: String, private val labelIt: String, internal val fixed: HybrisPalette?) {
    SCURO(
        "scuro", "Scuro",
        darkPalette(Color(0xFF18181A), Color(0xFF262629), Color(0xFF3A3A3F), Color.White, Color(0xFFAEAEB5), Color.White)
    ),
    INDIGO(
        "indigo", "Indaco",
        darkPalette(Color(0xFF0B1220), Color(0xFF141F33), Color(0xFF23324E), Color(0xFFEEF3FC), Color(0xFFA0AEC8), Color(0xFF8FB8FF))
    ),
    PRUGNA(
        "prugna", "Prugna",
        darkPalette(Color(0xFF160F1B), Color(0xFF231829), Color(0xFF38283F), Color(0xFFF7F0FA), Color(0xFFB7A7C2), Color(0xFFE3A6F5))
    ),
    BIANCO(
        "bianco", "Bianco",
        lightPalette(Color.White, Color(0xFFF1F1F4), Color(0xFFDEDEE4), Color(0xFF111114), Color(0xFF5E5E66), Color(0xFF111114))
    ),
    ROSA(
        "rosa", "Rosa",
        lightPalette(Color(0xFFF8DFE0), Color(0xFFFDEFEF), Color(0xFFE9BFC3), Color(0xFF37131E), Color(0xFF74404D), Color(0xFFA3183F))
    ),
    /** Non "verde": quella chiave era il vecchio accento Verde sul nero, che ora è Scuro. */
    VERDE(
        "verde_chiaro", "Verde",
        lightPalette(Color(0xFFDDEBDD), Color(0xFFEFF7EE), Color(0xFFBFD6C1), Color(0xFF13271B), Color(0xFF445C4C), Color(0xFF1C613C))
    ),
    ADATTIVO_PIENO("adattivo_pieno", "Adattivo pieno", null),
    /** Ha la chiave del vecchio Adattivo, il più simile: chi lo usava si ritrova qui. */
    ADATTIVO("adattivo", "Adattivo sfumato", null);

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)

    val adaptive: Boolean get() = fixed == null
    val light: Boolean get() = fixed?.light == true

    companion object {
        /** Chiavi dei colori fino alla 1.37 che non esistono più. Lavanda è diventato Prugna, gli altri Scuro. */
        private val OLD = mapOf(
            "lavanda" to PRUGNA, "verde" to SCURO, "oro" to SCURO, "emerald" to SCURO, "cyan" to SCURO,
            "amber" to SCURO, "corallo" to SCURO, "cremisi" to SCURO, "ghiaccio" to SCURO
        )

        private fun find(key: String?): HybrisThemeChoice? = entries.firstOrNull { it.key == key } ?: OLD[key]

        /** Chiave salvata → tema; Scuro se manca o non è valida. */
        fun fromKey(key: String?): HybrisThemeChoice = find(key) ?: SCURO

        /**
         * Tema da un file di backup (anche del PC o di una versione vecchia); null se non si conosce.
         * Un vecchio colore senza un tema equivalente sostituisce solo l'Adattivo di partenza: chi ha
         * scelto un tema nuovo ([current]) non deve ritrovarsi in Scuro per un "cyan" salvato dal PC.
         */
        fun fromRestoreKey(key: String?, current: HybrisThemeChoice = ADATTIVO): HybrisThemeChoice? =
            find(key)?.takeUnless { it == SCURO && key != SCURO.key && current != ADATTIVO }

        /** Tema di chi non l'ha mai scelto: Adattivo sulle nuove installazioni, Scuro per chi aggiorna. */
        fun defaultFor(newInstall: Boolean) = if (newInstall) ADATTIVO else SCURO
    }
}

/** Colore dei temi Adattivi quando non suona niente: Cremisi, come dalla 1.31. */
val IdleCover = Color(0xFFEE2A4A)

/** Colori del tema; [cover] è il colore medio della copertina e conta solo negli Adattivi. */
fun paletteOf(choice: HybrisThemeChoice, cover: Color? = null): HybrisPalette = when (choice) {
    HybrisThemeChoice.ADATTIVO_PIENO -> CoverPalettes.full(cover ?: IdleCover)
    HybrisThemeChoice.ADATTIVO -> CoverPalettes.halo(cover ?: IdleCover)
    else -> choice.fixed!!
}

/** Tema scelto. È uno stato Compose: quando cambia l'app si ridisegna senza riavviare l'activity. */
object HybrisThemeState {
    /** Tema usato quando l'app non segue il sistema. */
    var picked by mutableStateOf(HybrisThemeChoice.SCURO)

    /** Un tema chiaro di giorno e uno scuro di notte, come decide Android. */
    var followSystem by mutableStateOf(false)
    var darkPick by mutableStateOf(HybrisThemeChoice.SCURO)
    var lightPick by mutableStateOf(HybrisThemeChoice.BIANCO)

    /** Android è in modalità scura adesso. */
    var systemDark by mutableStateOf(true)

    /** Tema mostrato. */
    val choice: HybrisThemeChoice get() = if (!followSystem) picked else if (systemDark) darkPick else lightPick

    /** Colore medio della copertina in riproduzione (non animato: ci pensa [HybrisTheme]); null senza brano. */
    var cover by mutableStateOf<Color?>(null)

    /** Palette di arrivo del tema mostrato, per chi disegna fuori da Compose (immagine del Wrapped). */
    val palette: HybrisPalette get() = paletteOf(choice, cover)

    /** Quante pagine sempre scure e a tutto schermo sono aperte (player, storia Wrapped). */
    internal var darkPages by mutableIntStateOf(0)

    /** true se l'orologio e i tasti di sistema devono essere scuri. */
    val lightBars: Boolean get() = choice.light && darkPages == 0

    /** Sceglie [theme] e lo ricorda come tema del giorno o della notte. */
    fun pick(theme: HybrisThemeChoice) {
        picked = theme
        if (theme.light) lightPick = theme else darkPick = theme
    }
}

/** Colori della pagina che si sta disegnando: il tema dell'app, oppure quello scuro dentro [HybrisDarkTheme]. */
val LocalHybrisPalette = compositionLocalOf { HybrisThemeChoice.SCURO.fixed!! }

/**
 * Palette scura di chi resta scuro in ogni tema: i temi scuri e gli Adattivi tengono i loro colori,
 * i chiari usano Scuro.
 */
fun darkOf(p: HybrisPalette): HybrisPalette = if (p.light) HybrisThemeChoice.SCURO.fixed!! else p

/** Fondo dell'app. Le pagine usano [pageBackground], che disegna anche l'alone. */
val AppBackground: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.background
val DarkSurface: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.darkSurface
val CardSurface: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.cardSurface
val ElevatedSurface: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.elevatedSurface

/** Colore del tema: stati attivi, selezioni, pulsante principale. */
val Accent: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.accent
/** Testo e icone sopra un fondo [Accent] pieno. */
val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.onAccent

/** Testo e icone sul fondo e sulle card. */
val TextPrimary: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.textPrimary
val TextSecondary: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.textSecondary
val OutlineColor: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.outline

/** Errori e azioni che cancellano, e il testo sopra un fondo [Danger] pieno. */
val Danger: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.danger
val OnDanger: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.onDanger

/** Card "Wrapped" e banner settimanale: gradiente dell'accento; il testo sopra è [CtaInk]. */
val CtaColors: List<Color> @Composable @ReadOnlyComposable get() = ctaOf(LocalHybrisPalette.current)
val CtaInk: Color @Composable @ReadOnlyComposable get() = LocalHybrisPalette.current.onAccent

internal fun ctaOf(p: HybrisPalette): List<Color> = listOf(p.accent, lerp(p.accent, p.elevatedSurface, if (p.light) 0f else 0.18f))

/** Fondo scuro delle pagine della storia Wrapped (testi bianchi in ogni tema). */
val StoryColors: List<Color> @Composable @ReadOnlyComposable get() = storyOf(LocalHybrisPalette.current)

internal fun storyOf(p: HybrisPalette): List<Color> =
    listOf(lerp(Color.Black, p.accent, 0.22f), if (p.light) lerp(p.accent, Color.Black, 0.3f) else lerp(p.accent, Color.Black, 0.62f))

/** Fondo di una pagina: pieno, con l'alone della copertina in cima nell'Adattivo sfumato. */
@Composable
fun Modifier.pageBackground(): Modifier {
    val p = LocalHybrisPalette.current
    val halo = p.halo ?: return background(p.background)
    return background(Brush.verticalGradient(0f to halo, 0.5f to p.background, 1f to p.background))
}

/**
 * Fondo di una barra fissa sopra l'elenco: la fetta di [pageBackground] che ha dietro, così copre
 * i brani che scorrono senza che nell'Adattivo sfumato si veda un rettangolo sull'alone.
 */
@Composable
fun Modifier.pageBackgroundHere(): Modifier {
    val p = LocalHybrisPalette.current
    val halo = p.halo ?: return background(p.background)
    val place = remember { mutableStateOf<Pair<Float, Int>?>(null) }
    return onGloballyPositioned { place.value = it.positionInRoot().y to it.findRootCoordinates().size.height }
        .drawBehind {
            val (y, page) = place.value ?: return@drawBehind drawRect(p.background)
            drawRect(Brush.verticalGradient(0f to halo, 0.5f to p.background, 1f to p.background, startY = -y, endY = page - y))
        }
}

/** Angoli morbidi ovunque: menu, campi, chip, snackbar e finestre di dialogo. */
val HybrisShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private fun schemeOf(p: HybrisPalette) = if (p.light) lightColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentDeep,
    onPrimaryContainer = Color.White,
    secondary = p.accent,
    onSecondary = p.onAccent,
    secondaryContainer = p.elevatedSurface,
    onSecondaryContainer = p.textPrimary,
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.background,
    onSurface = p.textPrimary,
    surfaceVariant = p.cardSurface,
    onSurfaceVariant = p.textSecondary,
    surfaceContainerLowest = p.background,
    surfaceContainerLow = p.background,
    surfaceContainer = p.cardSurface,
    surfaceContainerHigh = p.cardSurface,
    surfaceContainerHighest = p.elevatedSurface,
    // Bordi di interruttori e campi: con il colore dei divisori non si vedrebbero.
    outline = p.textSecondary,
    outlineVariant = p.outline,
    error = p.danger,
    onError = p.onDanger
) else darkColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentDeep,
    onPrimaryContainer = Color.White,
    secondary = p.accent,
    onSecondary = p.onAccent,
    secondaryContainer = p.elevatedSurface,
    onSecondaryContainer = p.textPrimary,
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.darkSurface,
    onSurface = p.textPrimary,
    surfaceVariant = p.cardSurface,
    onSurfaceVariant = p.textSecondary,
    surfaceContainerLowest = p.background,
    surfaceContainerLow = p.background,
    surfaceContainer = p.cardSurface,
    surfaceContainerHigh = p.elevatedSurface,
    surfaceContainerHighest = p.elevatedSurface,
    // Bordi di interruttori e campi: con il colore dei divisori non si vedrebbero.
    outline = p.textSecondary,
    outlineVariant = p.outline,
    error = p.danger,
    onError = p.onDanger
)

/** Titoli più pieni e stretti, testi correnti invariati. */
/**
 * Material mette 0,5 sp tra le lettere e righe fisse di 24 sp, che ogni Text senza valori suoi eredita: i testi
 * piccoli sembravano a doppia spaziatura. Qui lo spazio segue la grandezza del testo, come in Sumika.
 */
private val HybrisTypography = Typography().run {
    fun TextStyle.tidy(line: Float = 1.34f) = copy(letterSpacing = 0.sp, lineHeight = line.em)
    fun TextStyle.tight(w: FontWeight, line: Float) = copy(fontWeight = w, letterSpacing = (-0.3).sp, lineHeight = line.em)
    copy(
        displayLarge = displayLarge.tidy(1.15f), displayMedium = displayMedium.tidy(1.15f), displaySmall = displaySmall.tidy(1.15f),
        headlineLarge = headlineLarge.tight(FontWeight.ExtraBold, 1.2f),
        headlineMedium = headlineMedium.tight(FontWeight.ExtraBold, 1.2f),
        headlineSmall = headlineSmall.tight(FontWeight.Bold, 1.2f),
        titleLarge = titleLarge.tight(FontWeight.Bold, 1.25f), titleMedium = titleMedium.tidy(1.3f), titleSmall = titleSmall.tidy(1.3f),
        bodyLarge = bodyLarge.tidy(), bodyMedium = bodyMedium.tidy(), bodySmall = bodySmall.tidy(),
        labelLarge = labelLarge.tidy(1.25f), labelMedium = labelMedium.tidy(1.25f), labelSmall = labelSmall.tidy(1.25f)
    )
}

@Composable
private fun WithPalette(p: HybrisPalette, content: @Composable () -> Unit) {
    val scheme = remember(p) { schemeOf(p) }
    CompositionLocalProvider(LocalHybrisPalette provides p) {
        MaterialTheme(colorScheme = scheme, shapes = HybrisShapes, typography = HybrisTypography, content = content)
    }
}

/** Il tema dell'app. Negli Adattivi il passaggio da una copertina all'altra è morbido. */
@Composable
fun HybrisTheme(content: @Composable () -> Unit) {
    val choice = HybrisThemeState.choice
    val cover = if (choice.adaptive) HybrisThemeState.cover else null
    WithPalette(rememberFading(choice, remember(choice, cover) { paletteOf(choice, cover) }), content)
}

/**
 * Resta scuro in ogni tema, per ciò che sta sopra il colore di una copertina (player, mini player,
 * storia Wrapped). [fullScreen]: copre anche la barra di stato, che quindi vuole icone chiare.
 */
@Composable
fun HybrisDarkTheme(fullScreen: Boolean = false, content: @Composable () -> Unit) {
    if (fullScreen) DisposableEffect(Unit) {
        HybrisThemeState.darkPages++
        onDispose { HybrisThemeState.darkPages-- }
    }
    WithPalette(darkOf(LocalHybrisPalette.current), content)
}

/** Passi del cambio di colore: ognuno ridisegna tutta l'app, e su colori così vicini 24 bastano. */
private const val FADE_STEPS = 24

/**
 * [target] raggiunta con un passaggio morbido quando cambia la copertina; se cambia il tema si
 * passa subito. Un cambio a metà strada riparte dai colori che si vedono in quel momento.
 */
@Composable
private fun rememberFading(choice: HybrisThemeChoice, target: HybrisPalette): HybrisPalette {
    var shown by remember(choice) { mutableStateOf(target) }
    LaunchedEffect(choice, target) {
        val from = shown
        if (from == target) return@LaunchedEffect
        var step = 0
        Animatable(0f).animateTo(1f, tween(COVER_FADE_MS, easing = FastOutSlowInEasing)) {
            val now = (value * FADE_STEPS).toInt()
            if (now != step) {
                step = now
                shown = lerp(from, target, now / FADE_STEPS.toFloat())
            }
        }
        shown = target
    }
    return shown
}

/** Durata del passaggio di colore tra una copertina e l'altra, uguale per tema, mini player e player. */
const val COVER_FADE_MS = 1200

internal fun lerp(a: HybrisPalette, b: HybrisPalette, t: Float): HybrisPalette = HybrisPalette(
    light = if (t < 0.5f) a.light else b.light,
    background = lerp(a.background, b.background, t),
    darkSurface = lerp(a.darkSurface, b.darkSurface, t),
    cardSurface = lerp(a.cardSurface, b.cardSurface, t),
    elevatedSurface = lerp(a.elevatedSurface, b.elevatedSurface, t),
    accent = lerp(a.accent, b.accent, t),
    onAccent = lerp(a.onAccent, b.onAccent, t),
    textPrimary = lerp(a.textPrimary, b.textPrimary, t),
    textSecondary = lerp(a.textSecondary, b.textSecondary, t),
    outline = lerp(a.outline, b.outline, t),
    danger = lerp(a.danger, b.danger, t),
    onDanger = lerp(a.onDanger, b.onDanger, t),
    halo = if (a.halo == null && b.halo == null) null else lerp(a.halo ?: a.background, b.halo ?: b.background, t)
)
