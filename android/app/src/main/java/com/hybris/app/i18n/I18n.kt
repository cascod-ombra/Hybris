package com.hybris.app.i18n

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Lingue dell'app. I testi restano in italiano nel codice e passano da [tr]: il testo italiano è la
 * chiave del catalogo della lingua scelta (i18n/<lingua>.json in cima al progetto, lo stesso del PC). Le parti
 * variabili sono `{0}`, `{1}`… nell'ordine degli argomenti; la traduzione può spostarle.
 * Un testo che manca nel catalogo resta in italiano.
 */
object I18n {
    /** Locale della lingua in uso, per date e numeri. */
    val locale: Locale get() = Locale.forLanguageTag(lang)

    /** Lingue tra cui scegliere: codice e nome scritto nella lingua stessa. */
    val languages = listOf("it" to "Italiano", "en" to "English", "fr" to "Français", "es" to "Español")

    private const val PREFS = "hybris_lang"
    private const val KEY = "lang"
    private const val KEY_COUNTRY = "country"

    /** Paesi delle Tendenze in Home: codice e nome (testo italiano, da tradurre). Come su Windows. */
    val countries = listOf("IT" to "Italia", "US" to "Stati Uniti", "FR" to "Francia", "ES" to "Spagna")

    /** Paese scelto per le Tendenze: "" = quello della lingua dell'app. */
    var country by mutableStateOf("")
        private set

    /** Paese delle Tendenze quando non ne scegli uno: quello della lingua. */
    fun countryOfLanguage(lang: String): String = when (lang) {
        "en" -> "US"
        "fr" -> "FR"
        "es" -> "ES"
        else -> "IT"
    }

    /** Paese in uso per le Tendenze (letto dentro i composable). */
    val trendsCountry: String get() = country.ifEmpty { countryOfLanguage(lang) }

    fun selectCountry(context: Context, code: String) {
        val c = code.takeIf { countries.any { it.first == code } }.orEmpty()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_COUNTRY, c).apply()
        country = c
    }

    /** Scelta salvata: "" = lingua del sistema. */
    var choice by mutableStateOf("")
        private set

    /** Lingua in uso (letta dentro i composable: cambiandola si ridisegnano). */
    var lang by mutableStateOf("it")
        private set

    @Volatile private var catalog: Map<String, String> = emptyMap()
    private var assets: android.content.res.AssetManager? = null

    private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
        assets = context.applicationContext.assets
        choice = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        country = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_COUNTRY, "").orEmpty()
            .takeIf { c -> countries.any { it.first == c } }.orEmpty()
        apply()
    }

    /** Sceglie la lingua ("" = del sistema) e la salva. */
    fun select(context: Context, code: String) {
        val c = code.takeIf { it.isEmpty() || languages.any { l -> l.first == it } }.orEmpty()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, c).apply()
        choice = c
        apply()
    }

    /**
     * Lingua del sistema se è una delle nostre, altrimenti inglese. Da Android 13, quando l'app ha
     * una lingua sua, Resources.getSystem() restituisce quella dell'app: lì si chiede a LocaleManager.
     */
    fun systemLanguage(): String {
        val sys = if (android.os.Build.VERSION.SDK_INT >= 33) {
            app?.getSystemService(android.app.LocaleManager::class.java)?.systemLocales?.get(0)
        } else null
        val l = sys ?: android.content.res.Resources.getSystem().configuration.locales.get(0)
        return resolve(l?.language ?: Locale.getDefault().language)
    }

    internal fun resolve(system: String): String = if (languages.any { it.first == system }) system else "en"

    private fun apply() {
        val l = choice.ifEmpty { systemLanguage() }
        catalog = if (l == "it") emptyMap() else load(l)
        lang = l
    }

    private fun load(l: String): Map<String, String> = runCatching {
        val text = assets?.open("$l.json")?.bufferedReader()?.use { it.readText() } ?: return emptyMap()
        parse(text)
    }.getOrDefault(emptyMap())

    internal fun parse(text: String): Map<String, String> =
        (Json.parseToJsonElement(text) as JsonObject).mapValues { it.value.jsonPrimitive.content }
            .filter { it.value.isNotEmpty() }

    /** Solo per i test: catalogo e lingua senza file. */
    internal fun useForTest(l: String, entries: Map<String, String>) {
        catalog = entries
        lang = l
    }

    /** Testo nella lingua in uso, con gli argomenti al posto di `{0}`, `{1}`… */
    fun t(text: String, vararg args: Any?): String {
        @Suppress("UNUSED_VARIABLE") val l = lang // lettura dello stato: ricomposizione al cambio
        val tpl = catalog[text] ?: text
        return if (args.isEmpty()) tpl else fill(tpl, args)
    }

    internal fun fill(tpl: String, args: Array<out Any?>): String {
        val out = StringBuilder(tpl.length + 16)
        var i = 0
        while (i < tpl.length) {
            val c = tpl[i]
            if (c == '{') {
                val end = tpl.indexOf('}', i + 1)
                val n = if (end > i + 1) tpl.substring(i + 1, end).toIntOrNull() else null
                if (n != null && n in args.indices) {
                    out.append(args[n].toString())
                    i = end + 1
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }
}

/** Abbreviazione usata in tutto il codice: `tr("Riproduci")`, `tr("{0} brani", n)`. */
fun tr(text: String, vararg args: Any?): String = I18n.t(text, *args)
