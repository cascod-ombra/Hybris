package com.hybris.app.widget

import android.content.Context
import com.hybris.app.i18n.tr

/**
 * Stili del widget "In ascolto". Adattivo è gratis; gli altri sono di Hybris Pro. Senza licenza
 * uno stile Pro scelto prima torna Adattivo (come i colori riservati dell'app).
 */
enum class WidgetStyle(val key: String, private val labelIt: String, val premium: Boolean) {
    /** Sfumatura dal colore della copertina, come i widget di Apple Music. */
    ADATTIVO("adattivo", "Adattivo", false),
    /** La copertina riempie il widget, con un velo scuro sotto le scritte. */
    COPERTINA("copertina", "Copertina", true),
    /** Nero pieno, tasto Play nel colore dell'app. */
    NOTTE("notte", "Notte", true),
    /** Fondo scuro semitrasparente: si vede lo sfondo del telefono. */
    VETRO("vetro", "Vetro", true);

    val label: String get() = tr(labelIt)

    companion object {
        private const val PREFS = "hybris_widget"
        private const val KEY = "style"

        fun saved(context: Context): WidgetStyle {
            val k = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.key == k } ?: ADATTIVO
        }

        /** Lo stile che si vede: uno Pro senza licenza torna Adattivo. */
        fun effective(saved: WidgetStyle, unlocked: Boolean): WidgetStyle =
            if (saved.premium && !unlocked) ADATTIVO else saved

        fun save(context: Context, style: WidgetStyle) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, style.key).apply()
        }
    }
}
