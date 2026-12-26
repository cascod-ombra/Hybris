package com.hybris.app.ui

import com.hybris.app.ui.components.ActionValueRow
import com.hybris.app.ui.components.CardGroup
import com.hybris.app.ui.components.HybrisSlider
import com.hybris.app.ui.components.InfoRow
import com.hybris.app.ui.components.LinkRow
import com.hybris.app.ui.components.OptionSheet
import com.hybris.app.ui.components.PageHeader
import com.hybris.app.ui.components.SoftCard
import com.hybris.app.ui.components.SwitchRow
import com.hybris.app.ui.components.HybrisIcons
import com.hybris.app.ui.components.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.BuildConfig
import com.hybris.app.data.prefs.UserSettings
import com.hybris.app.model.AudioQuality
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.TextSecondary
import com.hybris.app.ui.theme.TextPrimary
import com.hybris.app.ui.theme.Danger
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

/** Voci delle impostazioni, in tre gruppi. Quelle con [sheet] aprono solo un foglio con le scelte, le altre una pagina. */
internal enum class SettingsPage(
    private val titleIt: String,
    val icon: ImageVector,
    private val groupIt: String,
    val sheet: Boolean = false,
) {
    QUALITY("Qualità audio", HybrisIcons.Headphones, "Ascolto", sheet = true),
    SOUND("Suono", HybrisIcons.Equalizer, "Ascolto"),
    PLAYBACK("Riproduzione", HybrisIcons.PlayCircle, "Ascolto"),
    CONNECT("Connect", HybrisIcons.Devices, "Ascolto"),
    STORAGE("Dati e spazio", HybrisIcons.Storage, "Libreria e dati"),
    STATS("Statistiche e privacy", HybrisIcons.Chart, "Libreria e dati"),
    BACKUP("Backup", HybrisIcons.Backup, "Libreria e dati"),
    APPEARANCE("Aspetto", HybrisIcons.Theme, "App"),
    LANGUAGE("Lingua", HybrisIcons.Globe, "App", sheet = true),
    COUNTRY("Paese", HybrisIcons.Flag, "App", sheet = true),
    ABOUT("Info e diagnostica", HybrisIcons.Info, "App");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val title: String get() = tr(titleIt)
    val group: String get() = tr(groupIt)
}

@Composable
internal fun SettingsScreen(viewModel: MainViewModel, cover: Color?, initialPage: SettingsPage? = null, onOpened: () -> Unit = {}) {
    var pageName by rememberSaveable { mutableStateOf(initialPage?.name) }
    val page = pageName?.let { runCatching { SettingsPage.valueOf(it) }.getOrNull() }
    var sheet by remember { mutableStateOf<SettingsPage?>(null) }
    // La pagina chiesta da fuori vale una volta sola.
    LaunchedEffect(Unit) { onOpened() }
    // Indietro da una pagina torna all'elenco, non alla Home.
    BackHandler(enabled = page != null) { pageName = null }
    val bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current

    if (page == null) {
        LazyColumn(contentPadding = PaddingValues(bottom = bottom)) {
            item { com.hybris.app.ui.components.ScreenHeader(tr("Impostazioni")) }
            item { AppCard() }
            item(key = "update") { UpdateRow() }
            item(key = "space") { Spacer(Modifier.height(16.dp)) }
            SettingsPage.entries.groupBy { it.group }.forEach { (group, pages) ->
                item(key = "g-$group") {
                    CardGroup(group, modifier = Modifier.padding(horizontal = 16.dp)) {
                        pages.forEach { p -> LinkRow(p.icon, p.title, valueOf(p, viewModel)) { if (p.sheet) sheet = p else pageName = p.name } }
                        if (SettingsPage.ABOUT in pages) KofiRow()
                    }
                }
            }
        }
        when (sheet) {
            SettingsPage.QUALITY -> QualitySheet(viewModel) { sheet = null }
            SettingsPage.LANGUAGE -> LanguageSheet { sheet = null }
            SettingsPage.COUNTRY -> CountrySheet { sheet = null }
            else -> Unit
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom)) {
        item {
            PageHeader(page.title, onBack = { pageName = null }, inset = 16.dp)
            Spacer(Modifier.height(8.dp))
            when (page) {
                SettingsPage.SOUND -> SoundPage(viewModel)
                SettingsPage.PLAYBACK -> PlaybackPage(viewModel)
                SettingsPage.STORAGE -> StoragePage(viewModel)
                SettingsPage.APPEARANCE -> AppearanceSettingsSection(cover)
                SettingsPage.STATS -> StatsPage(viewModel)
                SettingsPage.BACKUP -> {
                    BackupSettingsSection(viewModel)
                    CloudSettingsSection()
                }
                SettingsPage.CONNECT -> ConnectPanel()
                SettingsPage.ABOUT -> AboutPage(viewModel)
                // Si aprono in un foglio dall'elenco.
                SettingsPage.QUALITY, SettingsPage.LANGUAGE, SettingsPage.COUNTRY -> Unit
            }
        }
    }
}

/** Cosa dice l'elenco accanto a una voce: solo se c'è qualcosa da sapere senza aprirla. */
@Composable
private fun valueOf(page: SettingsPage, viewModel: MainViewModel): String? = when (page) {
    SettingsPage.QUALITY -> viewModel.settings.collectAsStateWithLifecycle().value.audioQuality.shortLabel
    SettingsPage.SOUND -> if (viewModel.settings.collectAsStateWithLifecycle().value.eqOn) tr("Equalizzatore") else null
    SettingsPage.CONNECT -> {
        val link by (LocalContext.current.applicationContext as com.hybris.app.MusicApp).connect.link.collectAsStateWithLifecycle()
        (link as? com.hybris.app.data.connect.ConnectLink.Online)?.name ?: tr("Non collegato")
    }
    SettingsPage.APPEARANCE -> com.hybris.app.ui.theme.HybrisThemeState.choice.label
    SettingsPage.LANGUAGE -> I18n.languages.firstOrNull { it.first == I18n.lang }?.second
    SettingsPage.COUNTRY -> I18n.countries.firstOrNull { it.first == I18n.trendsCountry }?.let { tr(it.second) }
    else -> null
}

/** Pagina Ko-fi del tasto in fondo alle Impostazioni. */
const val KOFI_URL = "https://ko-fi.com/cascodombra"

/** Sostieni il progetto su Ko-fi (apre il browser). */
@Composable
private fun KofiRow() {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    LinkRow(HybrisIcons.Cup, tr("Supporta Hybris"), "Ko-fi") { runCatching { uri.openUri(KOFI_URL) } }
}

/** Scheda in cima alle impostazioni: l'icona scelta, nome e versione dell'app. */
@Composable
private fun AppCard() {
    val context = LocalContext.current
    val icon = remember { com.hybris.app.ui.theme.Appearance.icon(context) }
    SoftCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        AppIconTile(icon, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Hybris", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(tr("Versione {0}", BuildConfig.VERSION_NAME), color = TextSecondary, fontSize = 13.sp)
        }
    }
}

// ------------------------------------------------------------------ Pagine

@Composable
private fun QualitySheet(viewModel: MainViewModel, onDismiss: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    OptionSheet(
        tr("Qualità in streaming"),
        tr("Vale subito, anche per il brano in ascolto e per la coda, e per i download. Più alta = più dati."),
        AudioQuality.entries, settings.audioQuality, { it.label }, onDismiss
    ) { viewModel.setAudioQuality(it); onDismiss() }
}

/**
 * Su molti telefoni (Xiaomi, Samsung, Huawei, Oppo…) il risparmio energetico chiude le app
 * in background anche mentre suonano. L'esclusione dall'ottimizzazione lo evita.
 */
@Composable
private fun PlaybackPage(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    CardGroup {
        SwitchRow(
            tr("Riprendi dopo le interruzioni"),
            tr("Se un video, un vocale o una chiamata di un'altra app ferma la musica, riparte da sola quando finiscono (entro 30 minuti). Le chiamate normali la riprendono sempre."),
            settings.resumeAfterInterruption
        ) { viewModel.setResumeAfterInterruption(it) }
        SwitchRow(
            tr("Ferma la musica se chiudi l'app"),
            tr("Se togli Hybris dalle app recenti la musica si ferma. Spenta, continua a suonare finché non la fermi tu."),
            settings.stopOnTaskRemoved
        ) { viewModel.setStopOnTaskRemoved(it) }
    }
    val context = LocalContext.current
    val powerManager = remember { context.getSystemService(android.os.PowerManager::class.java) }
    var exempt by remember { mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                exempt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    CardGroup {
        if (exempt) InfoRow(tr("Riproduzione in background"), tr("Hybris è escluso dal risparmio energetico: il sistema non lo chiuderà mentre suona."))
        else ActionValueRow(
            tr("Riproduzione in background"),
            tr("Se la musica si ferma a schermo spento, escludi Hybris dal risparmio energetico."),
            tr("Escludi")
        ) {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:${context.packageName}")
            )
            runCatching { context.startActivity(intent) }.onFailure {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
    }
}

@Composable
private fun StoragePage(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val storage by viewModel.storage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshStorage() }
    val stops = UserSettings.CACHE_STOPS_MB
    var limit by remember(settings.cacheLimitMb) { mutableFloatStateOf(UserSettings.cacheStopIndex(settings.cacheLimitMb).toFloat()) }
    val limitMb = stops[limit.roundToInt().coerceIn(0, stops.lastIndex)]
    val limitBytes = limitMb * 1024L * 1024L
    // Si applica solo quando il dito si alza: farlo durante il trascinamento vorrebbe dire svuotare
    // la cache passando per lo 0.
    // Uscendo dalla pagina col dito ancora sulla barra il valore scelto non si perde.
    val latestLimit by androidx.compose.runtime.rememberUpdatedState(limitMb)
    val savedLimit by androidx.compose.runtime.rememberUpdatedState(settings.cacheLimitMb)
    DisposableEffect(Unit) {
        onDispose { if (latestLimit != savedLimit) viewModel.setCacheLimitMb(latestLimit) }
    }

    CardGroup(
        tr("Cache audio"),
        note = tr("I brani ascoltati restano qui e non consumano più dati. Quando è piena si eliminano quelli ascoltati meno di recente.")
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 9.dp)) {
            Text(
                if (limitMb == 0) tr("Spazio massimo: 0 MB (solo RAM)") else tr("Spazio massimo: {0} MB", limitMb),
                color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium
            )
            HybrisSlider(
                value = limit,
                onValueChange = { limit = it },
                onValueChangeFinished = {
                    // Riletto adesso: limitMb qui può essere quello di prima del tocco.
                    val mb = stops[limit.roundToInt().coerceIn(0, stops.lastIndex)]
                    if (mb != settings.cacheLimitMb) viewModel.setCacheLimitMb(mb)
                },
                valueRange = 0f..stops.lastIndex.toFloat(),
                steps = stops.size - 2,
                modifier = Modifier.semantics {
                    contentDescription = tr("Spazio massimo")
                    stateDescription = "$limitMb MB"
                }
            )
            Row {
                Text(tr("0 MB (solo RAM)"), color = TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("${UserSettings.MAX_CACHE_MB} MB", color = TextSecondary, fontSize = 13.sp)
            }
            if (storage.cacheBytes > limitBytes) Text(
                tr("Con questo limite si libera subito lo spazio in eccesso."),
                color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)
            )
        }
        ActionValueRow(
            tr("Cache audio"),
            if (limitMb == 0) tr("Solo streaming: l'audio resta in RAM, sul disco non si salva niente")
            else tr("In uso {0} di {1} MB", formatBytes(storage.cacheBytes), limitMb),
            tr("Svuota")
        ) { viewModel.clearAudioCache() }
    }
    CardGroup {
        InfoRow(
            tr("Brani offline"),
            tr("Occupano {0}", formatBytes(storage.offlineBytes)) + "\n" + tr("Scaricati sul telefono: non contano nella cache e non vengono mai eliminati da soli.")
        )
        SwitchRow(
            tr("Copertine grandi solo su Wi-Fi"),
            tr("Su rete cellulare usa miniature leggere. Il player resta sempre a piena risoluzione."),
            settings.wifiOnlyHighResCovers
        ) { viewModel.setWifiOnlyHighResCovers(it) }
    }
}

@Composable
private fun StatsPage(viewModel: MainViewModel) {
    var confirm by remember { mutableStateOf(false) }
    CardGroup(note = tr("Gli ascolti restano solo su questo telefono e servono anche allo shuffle intelligente. Nessun account, nessun invio.")) {
        ActionValueRow(tr("Statistiche e Wrapped"), null, tr("Azzera"), danger = true) { confirm = true }
    }
    if (confirm) {
        com.hybris.app.ui.components.GlassAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Azzerare le statistiche?")) },
            text = { Text(tr("Cancella tutti gli ascolti registrati: classifiche e Wrapped ripartono da zero. Non si può annullare.")) },
            confirmButton = {
                TextButton(onClick = { confirm = false; viewModel.clearStats() }) { Text(tr("Azzera"), color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("Annulla"), color = TextSecondary) } }
        )
    }
}

@Composable
private fun AboutPage(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = remember { viewModel.lastAudioSource() }
    val chain = remember { viewModel.playerChainSummary() }

    CardGroup {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("Hybris ${BuildConfig.VERSION_NAME}", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(tr("Solo audio, nessun account."), color = TextSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            CheckUpdatesButton()
        }
    }
    CardGroup(
        tr("Sorgente audio"),
        note = tr("Se YouTube blocca un client si passa da solo al successivo. I client si aggiornano da remoto con un file firmato.")
    ) {
        InfoRow(
            if (source == null) tr("Nessun brano caricato da YouTube in questa sessione.") else tr("Ultimo brano da: {0}", source),
            tr("Ordine di prova: {0} › NewPipe", chain)
        )
    }
    CardGroup {
        InfoRow(tr("Diagnostica riproduzione"), tr("Registra errori di rete, buffering e pause decise dal sistema. Condividila se l'audio si interrompe."))
        Row(Modifier.padding(horizontal = 4.dp)) {
            TextButton(onClick = {
                scope.launch {
                    val text = viewModel.diagnosticsText()
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "Diagnostica Hybris")
                        putExtra(android.content.Intent.EXTRA_TEXT, text.takeLast(90_000))
                    }
                    context.startActivity(android.content.Intent.createChooser(send, tr("Condividi diagnostica")))
                }
            }) { Text(tr("Condividi"), color = Accent) }
            TextButton(onClick = viewModel::clearDiagnostics) { Text(tr("Azzera"), color = Danger) }
        }
    }
    CardGroup(tr("Licenze"), note = tr("Hybris è software libero (GNU GPL v3 o successiva). Usa componenti open source, ognuno con la sua licenza.")) {
        LicensesRow()
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(I18n.locale, tr("%.2f GB"), bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(I18n.locale, tr("%.1f MB"), bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(I18n.locale, tr("%.0f KB"), bytes / 1024.0)
    else -> "$bytes B"
}
