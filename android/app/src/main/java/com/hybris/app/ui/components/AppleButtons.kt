package com.hybris.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.OnAccent
import com.hybris.app.ui.theme.TextPrimary

/*
 * Bottoni nello stile di Apple Music (misurati su music.apple.com per dispositivi mobili):
 * capsula piena alta 48 px, testo 17 px semibold, nessun bordo e nessuna ombra.
 *  - Button: pieno, col colore del tema (sul sito è bianco; qui segue il tema dell'app).
 *  - OutlinedButton: il bottone "secondario" di Apple, vetro chiaro (bianco al 12 %) senza bordo.
 *  - TextButton: solo testo semibold col colore del tema, come i comandi di iOS.
 * Hanno gli stessi parametri dei bottoni Material, così basta cambiare l'import: shape, bordo ed
 * elevazione passati dalle schermate vengono ignorati di proposito, per avere ovunque lo stesso stile.
 */

private val Capsule = RoundedCornerShape(50)
private val AppleLabel @Composable get() = LocalTextStyle.current.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)

@Suppress("UNUSED_PARAMETER")
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = Capsule,
    colors: ButtonColors? = null,
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = Capsule,
        colors = colors ?: ButtonDefaults.buttonColors(
            containerColor = Accent, contentColor = OnAccent,
            disabledContainerColor = TextPrimary.copy(alpha = 0.08f), disabledContentColor = TextPrimary.copy(alpha = 0.35f)
        ),
        elevation = null,
        contentPadding = contentPadding,
        interactionSource = interactionSource
    ) { ProvideTextStyle(AppleLabel) { content() } }
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = Capsule,
    colors: ButtonColors? = null,
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    val base = colors ?: ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
    // Il vetro chiaro di Apple al posto del bordo: tiene il colore del testo scelto dalla schermata.
    val glass = base.copy(
        containerColor = if (base.containerColor.alpha == 0f) TextPrimary.copy(alpha = 0.12f) else base.containerColor,
        disabledContainerColor = TextPrimary.copy(alpha = 0.06f),
        contentColor = if (base.contentColor == Color.Unspecified) TextPrimary else base.contentColor
    )
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = Capsule,
        colors = glass,
        elevation = null,
        contentPadding = contentPadding,
        interactionSource = interactionSource
    ) { ProvideTextStyle(AppleLabel) { content() } }
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = Capsule,
    colors: ButtonColors? = null,
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    androidx.compose.material3.TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = Capsule,
        colors = colors ?: ButtonDefaults.textButtonColors(contentColor = Accent),
        contentPadding = contentPadding,
        interactionSource = interactionSource
    ) { ProvideTextStyle(AppleLabel.copy(fontSize = 15.sp)) { content() } }
}
