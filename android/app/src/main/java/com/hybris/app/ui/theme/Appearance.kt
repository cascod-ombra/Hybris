package com.hybris.app.ui.theme

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Tema dell'app (salvato in SharedPreferences, letto in modo sincrono all'avvio così il primo
 * frame ha già i colori giusti) e icona del launcher (un activity-alias per tema nel manifest).
 */
object Appearance {
    private const val PREFS = "hybris_appearance"
    private const val KEY_APP_THEME = "app_theme"

    /**
     * Gli alias del launcher. Quello Smeraldo si chiama ancora "MainActivity", come l'activity
     * delle prime versioni: così l'icona già messa sulla home resta valida dopo l'aggiornamento.
     */
    private fun aliasName(choice: HybrisThemeChoice): String? = when (choice) {
        HybrisThemeChoice.ADATTIVO -> "com.hybris.app.LauncherAdattivo"
        HybrisThemeChoice.VERDE -> "com.hybris.app.LauncherVerde"
        HybrisThemeChoice.ORO -> "com.hybris.app.LauncherOro"
        HybrisThemeChoice.EMERALD -> "com.hybris.app.MainActivity"
        HybrisThemeChoice.INDIGO -> "com.hybris.app.LauncherIndigo"
        HybrisThemeChoice.CYAN -> "com.hybris.app.LauncherCyan"
        HybrisThemeChoice.AMBER -> "com.hybris.app.LauncherAmber"
        // Colori solo per l'app: nessun alias nel manifest (chiedere al sistema un componente
        // che non esiste fa un'eccezione).
        HybrisThemeChoice.CORALLO, HybrisThemeChoice.LAVANDA, HybrisThemeChoice.GHIACCIO -> null
    }

    private fun alias(context: Context, choice: HybrisThemeChoice) = aliasName(choice)?.let { ComponentName(context.packageName, it) }

    /** Temi con un'icona nel manifest. */
    private val withIcon get() = HybrisThemeChoice.entries.filter { aliasName(it) != null }

    fun loadAppTheme(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_APP_THEME, null)
        if (saved != null) {
            HybrisThemeState.choice = HybrisThemeChoice.fromKey(saved)
            return
        }
        // Mai scelto: si decide una volta sola e si salva, così non cambia ai prossimi aggiornamenti.
        // Chi aggiorna da una versione vecchia (prima installazione ≠ ultimo aggiornamento) resta su Smeraldo.
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val newInstall = info != null && info.firstInstallTime == info.lastUpdateTime
        val choice = HybrisThemeChoice.defaultFor(newInstall)
        prefs.edit().putString(KEY_APP_THEME, choice.key).apply()
        HybrisThemeState.choice = choice
    }

    fun setAppTheme(context: Context, choice: HybrisThemeChoice) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_APP_THEME, choice.key).apply()
        HybrisThemeState.choice = choice
    }

    /** L'icona attiva si legge dal sistema, non da una preferenza: è lui a decidere cosa mostra il launcher. */
    fun iconTheme(context: Context): HybrisThemeChoice {
        val pm = context.packageManager
        val on = withIcon.firstOrNull {
            it != HybrisThemeChoice.EMERALD &&
                pm.getComponentEnabledSetting(alias(context, it)!!) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: HybrisThemeChoice.EMERALD
        // Icone Verde e Oro tolte nella 1.26: i loro alias, se ancora accesi, mostrano la Cromatica.
        return if (on == HybrisThemeChoice.VERDE || on == HybrisThemeChoice.ORO) HybrisThemeChoice.ADATTIVO else on
    }

    /**
     * Prima si accende il nuovo alias, poi si riapre l'app da lì, infine si spegne il vecchio:
     * in nessun momento l'app resta senza icona. Android chiude il task aperto dall'alias spento
     * (il processo e la musica restano: DONT_KILL_APP), per questo l'app si riapre subito dal
     * nuovo alias invece di lasciare l'utente sul launcher.
     */
    fun setIconTheme(activity: Activity, choice: HybrisThemeChoice) {
        if (iconTheme(activity) == choice) return
        switchIcon(activity, choice, openSettings = true)
    }

    private fun switchIcon(activity: Activity, choice: HybrisThemeChoice, openSettings: Boolean) {
        val pm = activity.packageManager
        val target = alias(activity, choice) ?: return
        val others = withIcon.filter { it != choice }.mapNotNull { alias(activity, it) }
        pm.setComponentEnabledSetting(target, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        activity.startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(target)
                .putExtra(EXTRA_OPEN_SETTINGS, openSettings)
                // Android chiude l'alias spento e tutto il suo task: la nuova schermata deve stare
                // in un task separato, altrimenti si chiuderebbe anche lei. Per questo l'activity
                // non è singleTop: se lo fosse, Android consegnerebbe l'intent a quella in cima.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        )
        others.forEach { pm.setComponentEnabledSetting(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP) }
    }

    /**
     * Versioni che, al primo avvio dopo l'aggiornamento, rimettono a tutti tema Adattivo e icona
     * Cromatica: 1.21(beta) = 32 e 1.22(beta) = 33. Una chiave per versione,
     * così chi aveva cambiato tema dopo la 1.21 lo ritrova Adattivo anche con la 1.22.
     */
    private val FORCED_VERSIONS = mapOf(32 to "forced_adattivo_121", 33 to "forced_adattivo_122")

    /**
     * Solo nelle versioni di [FORCED_VERSIONS]: al primo avvio dopo
     * l'aggiornamento colore dell'app e icona diventano Adattivo/Cromatica per tutti, una volta
     * sola per versione. Nelle altre versioni non succede. Ritorna true se l'activity è stata riaperta dalla nuova icona
     * (quella corrente va chiusa: Android chiude il task dell'alias spento).
     */
    fun applyOneTimeAdattivo(activity: Activity, versionCode: Int): Boolean {
        val key = FORCED_VERSIONS[versionCode] ?: return false
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(key, false)) return false
        prefs.edit().putBoolean(key, true).apply()
        setAppTheme(activity, HybrisThemeChoice.ADATTIVO)
        if (iconTheme(activity) == HybrisThemeChoice.ADATTIVO) return false
        switchIcon(activity, HybrisThemeChoice.ADATTIVO, openSettings = false)
        return true
    }

    /** L'activity riaperta dopo il cambio d'icona torna sulle Impostazioni. */
    const val EXTRA_OPEN_SETTINGS = "com.hybris.app.OPEN_SETTINGS"
}
