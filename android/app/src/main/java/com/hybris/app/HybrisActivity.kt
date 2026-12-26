package com.hybris.app

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import com.hybris.app.ui.MainScreen
import com.hybris.app.ui.MainViewModel
import com.hybris.app.ui.theme.Appearance
import com.hybris.app.ui.theme.HybrisTheme
import com.hybris.app.ui.theme.HybrisThemeState

/** Unica activity, aperta dagli alias del launcher. */
class HybrisActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HybrisThemeState.systemDark = Appearance.isNight(resources.configuration)
        window.setBackgroundDrawable(ColorDrawable(HybrisThemeState.palette.background.toArgb()))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        // Nessuna richiesta di notifiche all'avvio (voluto da Claudio, 2026-12-13): si attivano,
        // se servono, dalle impostazioni di Android.

        // Logo all'avvio solo all'apertura vera, non dopo una rotazione o il cambio d'icona.
        val showSplash = savedInstanceState == null &&
            !intent.getBooleanExtra(Appearance.EXTRA_OPEN_SETTINGS, false)
        setContent {
            HybrisThemeState.systemDark = isSystemInDarkTheme()
            val lightBars = HybrisThemeState.lightBars
            LaunchedEffect(lightBars) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
            HybrisTheme {
                var splash by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(showSplash) }
                androidx.compose.foundation.layout.Box {
                    MainScreen(viewModel = viewModel)
                    if (splash) com.hybris.app.ui.components.LaunchSplash { splash = false }
                }
            }
        }
    }

    // Connect cerca i PC solo con l'app aperta; in background si scollega dopo 30 secondi.
    override fun onStart() {
        super.onStart()
        (application as MusicApp).connect.setForeground(true)
    }

    override fun onStop() {
        (application as MusicApp).connect.setForeground(false)
        super.onStop()
    }
}
