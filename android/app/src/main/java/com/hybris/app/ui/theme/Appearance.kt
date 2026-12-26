package com.hybris.app.ui.theme

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.annotation.DrawableRes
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
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_FOLLOW_SYSTEM = "theme_follow_system"
    private const val KEY_DARK = "theme_dark"
    private const val KEY_LIGHT = "theme_light"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadAppTheme(context: Context) {
        val prefs = prefs(context)
        val saved = prefs.getString(KEY_APP_THEME, null)
        // Un colore delle versioni vecchie si converte qui, senza riscriverlo: chi torna alla
        // versione di prima ritrova il suo.
        val theme = if (saved != null) HybrisThemeChoice.fromKey(saved) else {
            // Mai scelto: si decide una volta sola e si salva, così non cambia ai prossimi aggiornamenti.
            // Chi aggiorna da una versione vecchia ha prima installazione ≠ ultimo aggiornamento.
            val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            val newInstall = info != null && info.firstInstallTime == info.lastUpdateTime
            HybrisThemeChoice.defaultFor(newInstall).also { prefs.edit().putString(KEY_APP_THEME, it.key).apply() }
        }
        HybrisThemeChoice.fromRestoreKey(prefs.getString(KEY_DARK, null))?.takeIf { !it.light }?.let { HybrisThemeState.darkPick = it }
        HybrisThemeChoice.fromRestoreKey(prefs.getString(KEY_LIGHT, null))?.takeIf { it.light }?.let { HybrisThemeState.lightPick = it }
        HybrisThemeState.pick(theme)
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
