package com.hybris.app.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.hybris.app.ui.theme.ElevatedSurface

/**
 * Effetto vetro dei pannelli e delle finestre: fondo scuro semitrasparente con la schermata
 * sotto sfocata. La sfocatura la fa il sistema (Android 12+, "blur behind" della finestra):
 * costa poco perché è il compositore a farla, non l'app. Dove non c'è (Android 11 o meno,
 * risparmio energetico, alcuni telefoni) il fondo diventa quasi pieno, così il testo resta leggibile.
 */
object Glass {
    /** Raggio della sfocatura dietro i pannelli. */
    val blurRadius = 48.dp
    /** Oscuramento della schermata sotto (0 = niente, 1 = nero). */
    const val dim = 0.35f
    /** Bordo sottile chiaro, come il riflesso sul bordo di un vetro. */
    val edge = Color.White.copy(alpha = 0.09f)
}

/** true se in questo momento il sistema sfoca davvero dietro le finestre. Si aggiorna da solo. */
@Composable
fun rememberBlurAvailable(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val wm = context.getSystemService(WindowManager::class.java)
        val listener = java.util.function.Consumer<Boolean> { enabled = it }
        // Chiama subito il listener con lo stato attuale, poi a ogni cambio (es. risparmio energetico).
        wm?.addCrossWindowBlurEnabledListener(listener)
        onDispose { wm?.removeCrossWindowBlurEnabledListener(listener) }
    }
    return enabled
}

/** Colore di fondo del vetro: più trasparente dove c'è la sfocatura. */
fun glassColor(blur: Boolean, base: Color = Color(0xFF1C1C1E)): Color =
    if (blur) base.copy(alpha = 0.62f) else base.copy(alpha = 0.97f)

/**
 * Da chiamare dentro il contenuto di un Dialog: accende la sfocatura e l'oscuramento della
 * schermata dietro la sua finestra. Fuori da un Dialog non fa niente.
 */
@Composable
fun BlurBehindWindow(dim: Float = Glass.dim) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val radiusPx = with(LocalDensity.current) { Glass.blurRadius.roundToPx() }
    DisposableEffect(window) {
        window.setDimAmount(dim)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = radiusPx }
        }
        onDispose { }
    }
}

/** AlertDialog con il fondo a vetro: stessi parametri di quello di Material 3 che usa l'app. */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null
) {
    val blur = rememberBlurAvailable()
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            BlurBehindWindow()
            confirmButton()
        },
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        containerColor = glassColor(blur, ElevatedSurface)
    )
}
