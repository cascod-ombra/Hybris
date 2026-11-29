package com.hybris.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Ritorno dal login Microsoft (com.hybris.app://onedrive-auth?code=…&state=…). Passa codice e
 * state al backup OneDrive, che li confronta con il login avviato dall'app (un link aperto da
 * altrove non ha lo state giusto e viene ignorato), poi riporta in primo piano Hybris.
 */
class OneDriveAuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val uri = intent?.data
        if (uri != null && uri.scheme == "com.hybris.app" && uri.host == "onedrive-auth") {
            (application as MusicApp).cloud.finishLink(uri.getQueryParameter("state"), uri.getQueryParameter("code"), uri.getQueryParameter("error"))
        }
        startActivity(
            Intent(this, HybrisActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
