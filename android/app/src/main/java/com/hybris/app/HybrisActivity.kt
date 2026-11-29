package com.hybris.app

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.hybris.app.ui.MainScreen
import com.hybris.app.ui.MainViewModel
import com.hybris.app.ui.theme.HybrisTheme

/** Unica activity. Si apre dagli alias del launcher (icona Oro o Verde) definiti nel manifest. */
class HybrisActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 1.21: colore e icona Adattivo per tutti, una volta sola. Se l'icona cambia l'app si
        // riapre dalla nuova (questa schermata si chiude subito, la musica non si ferma).
        if (savedInstanceState == null &&
            com.hybris.app.ui.theme.Appearance.applyOneTimeAdattivo(this, BuildConfig.VERSION_CODE)
        ) {
            finish()
            return
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && savedInstanceState == null) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Logo all'avvio solo all'apertura vera, non dopo una rotazione o il cambio d'icona.
        val showSplash = savedInstanceState == null &&
            !intent.getBooleanExtra(com.hybris.app.ui.theme.Appearance.EXTRA_OPEN_SETTINGS, false)
        setContent {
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
