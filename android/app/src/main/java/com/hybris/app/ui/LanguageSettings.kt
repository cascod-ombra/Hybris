package com.hybris.app.ui

import com.hybris.app.ui.components.OptionSheet
import android.app.Activity
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.hybris.app.i18n.I18n
import com.hybris.app.i18n.tr

/** Impostazioni › Lingua: quella del sistema (inglese se non è tra le nostre) o una scelta. */
@Composable
internal fun LanguageSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val system = I18n.languages.first { it.first == I18n.systemLanguage() }.second
    val names = listOf("" to tr("Lingua del sistema ({0})", system)) + I18n.languages
    OptionSheet(
        tr("Lingua"), tr("I titoli dei brani e i nomi delle playlist restano come sono."),
        names.map { it.first }, I18n.choice, { c -> names.first { it.first == c }.second }, onDismiss
    ) { code ->
        onDismiss()
        if (code != I18n.choice) pickLanguage(context, code)
    }
}

/** Impostazioni › Paese: quali Tendenze si vedono in Home (dalla lingua, o uno scelto). */
@Composable
internal fun CountrySheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val auto = I18n.countries.first { it.first == I18n.countryOfLanguage(I18n.lang) }.second
    val names = listOf("" to tr("Dalla lingua dell'app ({0})", tr(auto))) + I18n.countries.map { it.first to tr(it.second) }
    OptionSheet(
        tr("Paese"), tr("Decide quali Tendenze vedi in Home. Le Tendenze nel mondo restano sempre."),
        names.map { it.first }, I18n.country, { c -> names.first { it.first == c }.second }, onDismiss
    ) { code ->
        onDismiss()
        if (code != I18n.country) I18n.selectCountry(context, code)
    }
}

/**
 * Salva la lingua e la passa anche ad Android (da Android 13), così i widget e le scritte di
 * sistema dell'app la seguono. Android ricrea da solo la schermata; prima del 13 la ricreiamo noi.
 */
private fun pickLanguage(context: android.content.Context, code: String) {
    I18n.select(context, code)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.getSystemService(LocaleManager::class.java)?.applicationLocales =
            if (code.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(code)
    } else {
        (context as? Activity)?.recreate()
    }
}
