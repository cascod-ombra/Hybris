package com.hybris.app.widget

import android.content.Context
import com.hybris.app.i18n.tr

/** Stili del widget "In ascolto". */
enum class WidgetStyle(val key: String, private val labelIt: String) {
    /** Sfumatura dal colore della copertina, come i widget di Apple Music. */
    ADATTIVO("adattivo", "Adattivo"),
    /** La copertina riempie il widget, con un velo scuro sotto le scritte. */
    COPERTINA("copertina", "Copertina"),
    /** Nero pieno, tasto Play nel colore dell'app. */
    NOTTE("notte", "Notte"),
    /** Fondo scuro semitrasparente: si vede lo sfondo del telefono. */
    VETRO("vetro", "Vetro");

    val label: String get() = tr(labelIt)

    companion object {
        private const val PREFS = "hybris_widget"
        private const val KEY = "style"

        fun saved(context: Context): WidgetStyle {
            val k = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.key == k } ?: ADATTIVO
        }

        fun save(context: Context, style: WidgetStyle) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, style.key).apply()
        }
    }
}
