package com.hybris.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.i18n.tr

/**
 * Temi disponibili, sia per l'app sia per l'icona: [key] è il valore salvato (uguale su Windows),
 * [base] il colore di partenza, [onBase] il colore di testo e icone sopra il colore pieno.
 * [premium] = colore che prima era riservato al Pro, ora per tutti: solo per l'app, senza icona.
 */
enum class HybrisThemeChoice(val key: String, private val labelIt: String, val base: Color, val onBase: Color, val premium: Boolean = false) {
    /** Segue la copertina del brano in riproduzione (grigio chiaro se è grigia); senza brano è Verde. */
    // Senza brano (anche al primo avvio) Adattivo è Cremisi, dalla 1.31; prima era Verde.
    ADATTIVO("adattivo", "Adattivo", Color(0xFFEE2A4A), Color.Black),
    VERDE("verde", "Verde", Color(0xFF1DB954), Color.Black),
    /** Tolto dalla 1.21 come colore e nella 1.26 anche come icona: resta per le preferenze vecchie. */
    ORO("oro", "Oro", Color(0xFFD8B25A), Color.Black),
    EMERALD("emerald", "Smeraldo", Color(0xFF10B981), Color.Black),
    INDIGO("indigo", "Indaco", Color(0xFF6366F1), Color.White),
    CYAN("cyan", "Ciano", Color(0xFF06B6D4), Color.Black),
    AMBER("amber", "Ambra", Color(0xFFF59E0B), Color.Black),
    CORALLO("corallo", "Corallo", Color(0xFFFF7A59), Color.Black, premium = true),
    LAVANDA("lavanda", "Lavanda", Color(0xFFA78BFA), Color.Black, premium = true),
    /** Al posto di Ghiaccio dalla 1.28: chi aveva "ghiaccio" salvato passa a Cremisi ([fromKey]). */
    CREMISI("cremisi", "Cremisi", Color(0xFFEE2A4A), Color.Black, premium = true);

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)

    /** Nome nella scelta dell'icona: l'icona Adattivo non cambia colore, quindi è "Cromatica" (1.21). */
    val iconLabel: String get() = if (this == ADATTIVO) tr("Cromatica") else label

    companion object {
        /** Colori dell'app tra cui scegliere: Oro tolto nella 1.21; quelli [premium] dopo i liberi. */
        val appChoices: List<HybrisThemeChoice> get() = entries.filter { it != ORO }.sortedBy { it.premium }

        /** Icone tra cui scegliere: Verde e Oro tolte (1.21 dalla scelta, 1.26 il disegno: gli alias spenti mostrano la Cromatica); i colori [premium] non hanno icona. */
        val iconChoices: List<HybrisThemeChoice> get() = entries.filter { it != VERDE && it != ORO && !it.premium }

        /** Tema da un file di backup: solo le chiavi dei colori sceglibili, il resto si ignora. */
        fun fromRestoreKey(key: String?): HybrisThemeChoice? = appChoices.firstOrNull { it.key == canon(key) }

        /** Tema mostrato: un colore [premium] senza licenza diventa Adattivo (la scelta salvata resta). */
        fun effective(choice: HybrisThemeChoice, premiumUnlocked: Boolean) =
            if (choice.premium && !premiumUnlocked) ADATTIVO else choice

        /** Chiave salvata → tema; Smeraldo se manca o non è valida. Dalla 1.14 "verde" e "oro" sono di nuovo temi veri. */
        fun fromKey(key: String?) = entries.firstOrNull { it.key == canon(key) } ?: EMERALD

        /** Ghiaccio è diventato Cremisi nella 1.28: le preferenze e i backup vecchi lo trovano ancora. */
        private fun canon(key: String?) = if (key == "ghiaccio") "cremisi" else key

        /** Tema di chi non l'ha mai scelto: Adattivo sulle nuove installazioni, Smeraldo per chi aggiorna. */
        fun defaultFor(newInstall: Boolean) = if (newInstall) ADATTIVO else EMERALD
    }
}

/** Tutti i colori che cambiano con il tema. */
data class HybrisPalette(
    val background: Color,
    val darkSurface: Color,
    val cardSurface: Color,
    val elevatedSurface: Color,
    val accent: Color,
    val onAccent: Color,
    val accentLight: Color,
    val accentDeep: Color,
    val textSecondary: Color,
    val outline: Color,
    /** Card "Wrapped" e banner settimanale: gradiente e colore del testo sopra. */
    val cta: List<Color>,
    val ctaInk: Color,
    /** Fondo delle pagine della storia Wrapped che usano il colore del tema. */
    val story: List<Color>
)

/**
 * Fondo dell'app: nero pieno (#000), così sugli OLED i pixel del fondo restano spenti.
 */
val BaseDark = Color(0xFF000000)

/**
 * Colori del tema. Verde e Oro hanno le palette storiche, gli altri derivano da un solo colore.
 */
fun paletteOf(choice: HybrisThemeChoice, coverAccent: Color? = null): HybrisPalette = when (choice) {
    HybrisThemeChoice.ADATTIVO -> coverAccent?.let { derivedPalette(it, AdaptiveAccent.onAccent(it)) }
        ?: derivedPalette(HybrisThemeChoice.ADATTIVO.base, HybrisThemeChoice.ADATTIVO.onBase)
    HybrisThemeChoice.VERDE -> VerdePalette
    HybrisThemeChoice.ORO -> OroPalette
    else -> derivedPalette(choice.base, choice.onBase)
}

/** Verde: i colori dell'app fino alla 1.11, con le card Wrapped viola-rosa di allora. */
private val VerdePalette = HybrisPalette(
    background = BaseDark,
    darkSurface = Color(0xFF0D0D0D),
    cardSurface = Color(0xFF161616),
    elevatedSurface = Color(0xFF242424),
    accent = Color(0xFF1DB954),
    onAccent = Color.Black,
    accentLight = Color(0xFF1ED760),
    accentDeep = Color(0xFF168D40),
    textSecondary = Color(0xFFB3B3B3),
    outline = Color(0xFF3E3E3E),
    cta = listOf(Color(0xFF7B2FF7), Color(0xFFF107A3)),
    ctaInk = Color.White,
    story = listOf(Color(0xFF06331A), Color(0xFF1DB954))
)

/** Oro: i colori del logo, con superfici in grigi caldi perché l'oro non stoni. */
private val OroPalette = HybrisPalette(
    background = BaseDark,
    darkSurface = Color(0xFF100E0B),
    cardSurface = Color(0xFF1A1611),
    elevatedSurface = Color(0xFF27211A),
    accent = Color(0xFFD8B25A),
    onAccent = Color.Black,
    accentLight = Color(0xFFEBCD82),
    accentDeep = Color(0xFFB0832C),
    textSecondary = Color(0xFFA9A091),
    outline = Color(0xFF4D4537),
    cta = listOf(Color(0xFFEBCD82), Color(0xFFB0832C)),
    ctaInk = Color.Black,
    story = listOf(Color(0xFF3A2A08), Color(0xFFB0832C))
)

/**
 * Tutte le varianti da un solo colore. Le superfici prendono un filo del colore del tema
 * (2–5%): restano grigie ma stanno insieme all'accento. L'accento pieno si usa su elementi
 * piccoli (pulsanti, icone attive, barre); sulle aree grandi c'è la versione scura.
 */
private fun derivedPalette(a: Color, onBase: Color): HybrisPalette {
    return HybrisPalette(
        background = BaseDark,
        darkSurface = lerp(Color(0xFF0D0D0D), a, 0.025f),
        cardSurface = lerp(Color(0xFF161616), a, 0.035f),
        elevatedSurface = lerp(Color(0xFF242424), a, 0.05f),
        accent = a,
        onAccent = onBase,
        accentLight = lerp(a, Color.White, 0.25f),
        accentDeep = lerp(a, Color.Black, 0.3f),
        textSecondary = Color(0xFFB3B3B3),
        outline = Color(0xFF3E3E3E),
        cta = listOf(lerp(a, Color.White, 0.2f), lerp(a, Color.Black, 0.35f)),
        ctaInk = onBase,
        story = listOf(lerp(BaseDark, a, 0.22f), lerp(a, Color.Black, 0.3f))
    )
}

/**
 * Tema attivo. È uno stato Compose: chi legge i colori qui sotto dentro una composable
 * viene ridisegnato quando il tema cambia, senza riavviare l'activity.
 */
object HybrisThemeState {
    /** Tema scelto e salvato. Per i colori si usa [effective]. */
    var choice by mutableStateOf(HybrisThemeChoice.EMERALD)

    /** Hybris non ha più un livello a pagamento: i colori e gli stili che erano "riservati" sono per tutti. */
    var premiumUnlocked by mutableStateOf(true)

    /** Tema mostrato: come [choice], ma Adattivo se il colore fosse riservato e bloccato (oggi mai). */
    val effective: HybrisThemeChoice get() = HybrisThemeChoice.effective(choice, premiumUnlocked)

    /**
     * Accento ricavato dalla copertina in riproduzione (già animato tra un brano e l'altro);
     * null senza brano. Conta solo col tema Adattivo.
     */
    var coverAccent by mutableStateOf<Color?>(null)
}

private val palette: HybrisPalette get() = paletteOf(HybrisThemeState.effective, HybrisThemeState.coverAccent)

/** Fondo dell'app (nero pieno). */
val AppBackground: Color get() = palette.background

/** Angoli morbidi ovunque: menu, campi, chip, snackbar e finestre di dialogo. */
val HybrisShapes = androidx.compose.material3.Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp)
)
val DarkSurface: Color get() = palette.darkSurface
val CardSurface: Color get() = palette.cardSurface
val ElevatedSurface: Color get() = palette.elevatedSurface

/** Colore del tema: stati attivi, selezioni, pulsante principale. */
val Accent: Color get() = palette.accent
/** Testo e icone sopra un fondo [Accent] pieno. */
val OnAccent: Color get() = palette.onAccent
/** Versioni più chiara e più scura dell'accento. */
val AccentLight: Color get() = palette.accentLight
val AccentDeep: Color get() = palette.accentDeep

val TextSecondary: Color get() = palette.textSecondary

val CtaColors: List<Color> get() = palette.cta
val CtaInk: Color get() = palette.ctaInk
val StoryColors: List<Color> get() = palette.story

private fun schemeOf(p: HybrisPalette) = darkColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    secondary = p.accent,
    onSecondary = p.onAccent,
    background = p.background,
    onBackground = Color.White,
    surface = p.darkSurface,
    onSurface = Color.White,
    surfaceVariant = p.cardSurface,
    onSurfaceVariant = p.textSecondary,
    surfaceContainer = p.cardSurface,
    surfaceContainerHigh = p.elevatedSurface,
    surfaceContainerHighest = p.elevatedSurface,
    surfaceContainerLow = p.background,
    secondaryContainer = p.elevatedSurface,
    onSecondaryContainer = Color.White,
    outline = p.outline
)

/** Titoli più pieni e stretti, testi correnti invariati. */
private val HybrisTypography = Typography().let { t ->
    fun TextStyle.tight(w: FontWeight) = copy(fontWeight = w, letterSpacing = (-0.3).sp)
    t.copy(
        headlineLarge = t.headlineLarge.tight(FontWeight.ExtraBold),
        headlineMedium = t.headlineMedium.tight(FontWeight.ExtraBold),
        headlineSmall = t.headlineSmall.tight(FontWeight.Bold),
        titleLarge = t.titleLarge.tight(FontWeight.Bold)
    )
}

@Composable
fun HybrisTheme(content: @Composable () -> Unit) {
    val choice = HybrisThemeState.effective
    val cover = if (choice == HybrisThemeChoice.ADATTIVO) HybrisThemeState.coverAccent else null
    val scheme = remember(choice, cover) { schemeOf(paletteOf(choice, cover)) }
    MaterialTheme(colorScheme = scheme, shapes = HybrisShapes, typography = HybrisTypography, content = content)
}
