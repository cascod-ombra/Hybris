package com.hybris.app.ui

import android.app.Activity
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hybris.app.i18n.I18n
import com.hybris.app.i18n.tr
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary

/** Impostazioni › Aspetto › Lingua: quella del sistema (inglese se non è tra le nostre) o una scelta. */
@Composable
internal fun LanguageSettingsSection() {
    val context = LocalContext.current
    Text(tr("Lingua"), color = Color.White, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
    Text(
        tr("I titoli dei brani e i nomi delle playlist restano come sono."),
        color = TextSecondary, fontSize = 12.sp
    )
    Spacer(Modifier.height(8.dp))
    val system = I18n.languages.first { it.first == I18n.systemLanguage() }.second
    val options = listOf("" to tr("Lingua del sistema ({0})", system)) + I18n.languages
    Column(Modifier.selectableGroup()) {
        options.forEach { (code, name) ->
            val selected = I18n.choice == code
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected, role = Role.RadioButton) { if (!selected) pickLanguage(context, code) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Accent))
                Spacer(Modifier.padding(start = 8.dp))
                Text(name, color = Color.White, fontSize = 15.sp)
            }
        }
    }
    Spacer(Modifier.height(20.dp))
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
