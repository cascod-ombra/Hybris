package com.hybris.app.ui.theme

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hybris.app.R
import com.hybris.app.i18n.tr

/** Icone del launcher tra cui scegliere: ognuna è un activity-alias nel manifest. */
enum class AppIcon(internal val alias: String, private val labelIt: String, @DrawableRes val foreground: Int) {
    CROMATICA("com.hybris.app.LauncherAdattivo", "Cromatica", R.mipmap.ic_launcher_foreground_adattivo),
    /**
     * Si chiama ancora "MainActivity", come l'activity delle prime versioni: così l'icona già messa
     * sulla home resta valida dopo l'aggiornamento.
     */
    SMERALDO("com.hybris.app.MainActivity", "Smeraldo", R.mipmap.ic_launcher_foreground_emerald),
    INDACO("com.hybris.app.LauncherIndigo", "Indaco", R.mipmap.ic_launcher_foreground_indigo),
    CIANO("com.hybris.app.LauncherCyan", "Ciano", R.mipmap.ic_launcher_foreground_cyan),
    AMBRA("com.hybris.app.LauncherAmber", "Ambra", R.mipmap.ic_launcher_foreground_amber);

    val label: String get() = tr(labelIt)

    internal companion object {
        /** Icone Verde e Oro tolte nella 1.26: i loro alias, se ancora accesi, mostrano la Cromatica. */
        val RETIRED = listOf("com.hybris.app.LauncherVerde", "com.hybris.app.LauncherOro")
    }
}

/**
 * Tema dell'app (salvato in SharedPreferences, letto in modo sincrono all'avvio così il primo
 * frame ha già i colori giusti) e icona del launcher.
 */
object Appearance {
    private const val PREFS = "hybris_appearance"
    private const val KEY_HIDDEN_HOME = "hidden_home_sections"
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_FOLLOW_SYSTEM = "theme_follow_system"
    private const val KEY_DARK = "theme_dark"
    private const val KEY_LIGHT = "theme_light"
    private const val KEY_VETRO_MIGRATED = "vetro_migrated"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal data class SavedThemes(val picked: String?, val dark: String?, val migrated: Boolean) {
        fun migrateToVetro(): SavedThemes {
            if (migrated) return this
            // Conta il tema mostrato: anche le chiavi vecchie ("cyan", "emerald"...) si vedevano come Scuro.
            fun migrate(key: String?) = when {
                key == null -> null
                HybrisThemeChoice.fromKey(key) in listOf(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.SCURO, HybrisThemeChoice.VETRO) -> HybrisThemeChoice.VETRO.key
                else -> key
            }
            return SavedThemes(migrate(picked) ?: HybrisThemeChoice.VETRO.key, migrate(dark), migrated = true)
        }
    }

    var hiddenHomeSections by mutableStateOf(emptySet<String>())
        private set

    internal fun readHiddenHomeSections(prefs: SharedPreferences): Set<String> =
        (prefs.all[KEY_HIDDEN_HOME] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()

    internal fun writeHiddenHomeSections(prefs: SharedPreferences, hidden: Set<String>) {
        prefs.edit().putStringSet(KEY_HIDDEN_HOME, hidden).apply()
    }

    fun saveHiddenHomeSections(context: Context, hidden: Set<String>) {
        hiddenHomeSections = hidden.toSet()
        writeHiddenHomeSections(prefs(context), hiddenHomeSections)
    }

    fun loadAppTheme(context: Context) {
        val prefs = prefs(context)
        hiddenHomeSections = readHiddenHomeSections(prefs)
        val saved = SavedThemes(
            prefs.getString(KEY_APP_THEME, null),
            prefs.getString(KEY_DARK, null),
            prefs.getBoolean(KEY_VETRO_MIGRATED, false)
        )
        val themes = saved.migrateToVetro()
        if (themes != saved) {
            // Salva anche il flag di chi aveva già un tema personalizzato. Il ripristino non lo tocca.
            prefs.edit()
                .putString(KEY_APP_THEME, themes.picked)
                .putString(KEY_DARK, themes.dark)
                .putBoolean(KEY_VETRO_MIGRATED, themes.migrated)
                .apply()
        }
        HybrisThemeChoice.fromRestoreKey(prefs.getString(KEY_LIGHT, null))?.takeIf { it.light }?.let { HybrisThemeState.lightPick = it }
        HybrisThemeState.pick(HybrisThemeChoice.fromKey(themes.picked))
        // pick aggiorna anche la scelta notturna: una preferenza scura esplicita ha la precedenza.
        HybrisThemeChoice.fromRestoreKey(themes.dark)?.takeIf { !it.light }?.let { HybrisThemeState.darkPick = it }
        HybrisThemeState.followSystem = prefs.getBoolean(KEY_FOLLOW_SYSTEM, false)
        HybrisThemeState.systemDark = isNight(context.resources.configuration)
    }

    fun isNight(configuration: Configuration): Boolean =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun setAppTheme(context: Context, choice: HybrisThemeChoice) {
        HybrisThemeState.pick(choice)
        prefs(context).edit()
            .putString(KEY_APP_THEME, choice.key)
            .putString(KEY_DARK, HybrisThemeState.darkPick.key)
            .putString(KEY_LIGHT, HybrisThemeState.lightPick.key)
            .apply()
    }

    fun setFollowSystem(context: Context, follow: Boolean) {
        HybrisThemeState.followSystem = follow
        prefs(context).edit().putBoolean(KEY_FOLLOW_SYSTEM, follow).apply()
    }

    /** L'icona attiva si legge dal sistema, non da una preferenza: è lui a decidere cosa mostra il launcher. */
    fun icon(context: Context): AppIcon {
        fun enabled(alias: String) = context.packageManager.getComponentEnabledSetting(ComponentName(context.packageName, alias)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        // Smeraldo è acceso nel manifest: è l'icona attiva quando nessun'altra è stata accesa.
        return AppIcon.entries.firstOrNull { it != AppIcon.SMERALDO && enabled(it.alias) }
            ?: if (AppIcon.RETIRED.any(::enabled)) AppIcon.CROMATICA else AppIcon.SMERALDO
    }

    /**
     * Prima si accende il nuovo alias, poi si riapre l'app da lì, infine si spegne il vecchio:
     * in nessun momento l'app resta senza icona. Android chiude il task aperto dall'alias spento
     * (il processo e la musica restano: DONT_KILL_APP), per questo l'app si riapre subito dal
     * nuovo alias invece di lasciare l'utente sul launcher.
     */
    fun setIcon(activity: Activity, choice: AppIcon) {
        if (icon(activity) == choice) return
        val pm = activity.packageManager
        val target = ComponentName(activity.packageName, choice.alias)
        pm.setComponentEnabledSetting(target, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        activity.startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(target)
                .putExtra(EXTRA_OPEN_SETTINGS, true)
                // Android chiude l'alias spento e tutto il suo task: la nuova schermata deve stare
                // in un task separato, altrimenti si chiuderebbe anche lei. Per questo l'activity
                // non è singleTop: se lo fosse, Android consegnerebbe l'intent a quella in cima.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        )
        (AppIcon.entries.filter { it != choice }.map { it.alias } + AppIcon.RETIRED).forEach {
            pm.setComponentEnabledSetting(ComponentName(activity.packageName, it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }

    /** L'activity riaperta dopo il cambio d'icona torna sulle Impostazioni. */
    const val EXTRA_OPEN_SETTINGS = "com.hybris.app.OPEN_SETTINGS"
}
