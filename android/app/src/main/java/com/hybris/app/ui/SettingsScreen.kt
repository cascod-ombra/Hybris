package com.hybris.app.ui

import com.hybris.app.ui.components.Button
import com.hybris.app.ui.components.OutlinedButton
import com.hybris.app.ui.components.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hybris.app.BuildConfig
import com.hybris.app.data.prefs.UserSettings
import com.hybris.app.model.AudioQuality
import com.hybris.app.ui.theme.Accent
import com.hybris.app.ui.theme.ElevatedSurface
import com.hybris.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt
import com.hybris.app.i18n.tr
import com.hybris.app.i18n.I18n

/**
 * Pagine delle impostazioni: in alto l'elenco delle categorie, ognuna apre la sua pagina.
 * Le pagine con [hub] stanno dentro quella categoria (Audio › Qualità e Suono, Backup › manuale e
 * OneDrive): l'elenco mostra solo le categorie, la categoria mostra le sue pagine.
 */
internal enum class SettingsPage(
    private val titleIt: String,
    private val subtitleIt: String,
    val icon: ImageVector,
    private val groupIt: String,
    val hub: String? = null,
) {
    AUDIO("Audio", "Qualità audio e suono", Icons.Outlined.GraphicEq, "Ascolto"),
    QUALITY("Qualità audio", "Streaming e download", Icons.Outlined.HighQuality, "Ascolto", hub = "AUDIO"),
    SOUND("Suono", "Normalizzazione, equalizzatore, crossfade", Icons.Outlined.Tune, "Ascolto", hub = "AUDIO"),
    PLAYBACK("Riproduzione", "Interruzioni e schermo spento", Icons.Outlined.PlayCircle, "Ascolto"),
    STORAGE("Dati e spazio", "Cache audio, brani offline, copertine", Icons.Outlined.Storage, "Libreria e dati"),
    STATS("Statistiche e privacy", "Ascolti, Wrapped, shuffle intelligente", Icons.Outlined.Insights, "Libreria e dati"),
    BACKUP("Backup", "Manuale in un file o automatico su OneDrive", Icons.Outlined.Backup, "Libreria e dati"),
    BACKUP_FILE("Backup manuale", "Esporta e importa la libreria in un file, gratis", Icons.Outlined.SaveAlt, "Libreria e dati", hub = "BACKUP"),
    CLOUD("Backup OneDrive", "Automatico sul tuo OneDrive, con Hybris Pro", Icons.Outlined.CloudUpload, "Libreria e dati", hub = "BACKUP"),
    APPEARANCE("Aspetto", "Tema dell'app e icona", Icons.Outlined.Palette, "Personalizza"),
    LANGUAGE("Lingua", "Lingua dell'app", Icons.Outlined.Language, "Personalizza"),
    COUNTRY("Paese", "Tendenze in Home", Icons.Outlined.Flag, "Personalizza"),
    CONNECT("Connect", "Comanda il PC e sincronizza la libreria in Wi-Fi", Icons.Outlined.Devices, "Dispositivi"),
    PRO("Hybris Pro", "Cosa sblocca, quanto costa e come si attiva", Icons.Outlined.WorkspacePremium, "Hybris"),
    ABOUT("Info e diagnostica", "Versione, sorgente audio, segnalazioni", Icons.Outlined.Info, "Hybris");

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val title: String get() = tr(titleIt)
    val subtitle: String get() = tr(subtitleIt)
    val group: String get() = tr(groupIt)

    /** Pagine dentro questa categoria (vuoto se è una pagina normale). */
    val children: List<SettingsPage> get() = entries.filter { it.hub == name }
    val parent: SettingsPage? get() = hub?.let { valueOf(it) }
}

@Composable
internal fun SettingsScreen(viewModel: MainViewModel, initialPage: SettingsPage? = null) {
    var pageName by rememberSaveable { mutableStateOf(initialPage?.name) }
    val page = pageName?.let { runCatching { SettingsPage.valueOf(it) }.getOrNull() }
    // Indietro da una pagina torna alla sua categoria o all'elenco, non alla Home.
    val back = { pageName = page?.parent?.name }
    BackHandler(enabled = page != null) { back() }

    if (page == null) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
            item { com.hybris.app.ui.components.ScreenHeader(tr("Impostazioni")) }
            item { AppCard() }
            item(key = "update") { UpdateRow() }
            SettingsPage.entries.groupBy { it.group }.forEach { (group, pages) ->
                item(key = "g-$group") {
                    Text(
                        group, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, top = 22.dp, bottom = 4.dp)
                    )
                }
                pages.filter { it.hub == null }.forEach { p -> item(key = p.name) { CategoryRow(p) { pageName = p.name } } }
            }
            item(key = "kofi") { KofiRow() }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp + com.hybris.app.ui.components.LocalBarInset.current)) {
        run {
            item {
                PageHeader(page.title, back)
                Spacer(Modifier.height(8.dp))
                when (page) {
                    SettingsPage.AUDIO, SettingsPage.BACKUP -> HubPage(page) { pageName = it.name }
                    SettingsPage.QUALITY -> AudioPage(viewModel)
                    SettingsPage.SOUND -> SoundPage(viewModel)
                    SettingsPage.PLAYBACK -> PlaybackPage(viewModel)
                    SettingsPage.STORAGE -> StoragePage(viewModel)
                    SettingsPage.APPEARANCE -> AppearanceSettingsSection()
                    SettingsPage.LANGUAGE -> LanguageSettingsSection()
                    SettingsPage.COUNTRY -> CountrySettingsSection()
                    SettingsPage.STATS -> StatsPage(viewModel)
                    SettingsPage.BACKUP_FILE -> BackupSettingsSection(viewModel)
                    SettingsPage.CLOUD -> CloudSettingsSection(onPro = { pageName = SettingsPage.PRO.name })
                    SettingsPage.PRO -> ProSettingsSection(onCloud = { pageName = SettingsPage.CLOUD.name })
                    SettingsPage.CONNECT -> ConnectPanel(showTitle = false)
                    SettingsPage.ABOUT -> AboutPage(viewModel)
                }
            }
        }
    }
}

/** Categoria con più pagine (Audio, Backup): una riga per pagina, come l'elenco principale. */
@Composable
private fun HubPage(page: SettingsPage, open: (SettingsPage) -> Unit) {
    page.children.forEach { p -> CategoryRow(p, inset = false) { open(p) } }
}

/** Riga di categoria: icona a contorno bianca, titolo, descrizione e freccia (stile Spotify). */
@Composable
private fun CategoryRow(page: SettingsPage, inset: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (inset) 16.dp else 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(page.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(page.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(page.subtitle, color = TextSecondary, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = TextSecondary)
    }
}

/** Pagina Ko-fi del tasto in fondo alle Impostazioni. */
const val KOFI_URL = "https://ko-fi.com/cascodombra"

/** In fondo alle Impostazioni: sostieni il progetto su Ko-fi (apre il browser). */
@Composable
private fun KofiRow() {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Text(
        tr("Supporta Hybris"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 22.dp, bottom = 4.dp)
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { runCatching { uri.openUri(KOFI_URL) } }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(tr("Sostienimi su Ko-fi"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(tr("Hybris è gratis e senza pubblicità: un caffè aiuta a farlo crescere"), color = TextSecondary, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = TextSecondary)
    }
}

/** Scheda in cima alle impostazioni: logo, nome e versione dell'app, tema in uso. */
@Composable
private fun AppCard() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
            com.hybris.app.ui.components.HybrisLogo(32.dp, chromaInAdattivo = true)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Hybris", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                tr("Versione {0} • Tema {1}", BuildConfig.VERSION_NAME, com.hybris.app.ui.theme.HybrisThemeState.effective.label),
                color = TextSecondary, fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = tr("Indietro"), tint = Color.White)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SectionTitle(text: String, hint: String? = null) {
    Text(text, color = Color.White, fontWeight = FontWeight.Bold)
    if (hint != null) Text(hint, color = TextSecondary, fontSize = 13.sp)
}

@Composable
private fun Divider() {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = ElevatedSurface)
    Spacer(Modifier.height(16.dp))
}

// ------------------------------------------------------------------ Pagine

@Composable
private fun AudioPage(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    SectionTitle(tr("Qualità in streaming"), tr("Vale subito, anche per il brano in ascolto e per la coda, e per i download. Più alta = più dati."))
    Spacer(Modifier.height(6.dp))
    AudioQuality.entries.forEach { q ->
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.RadioButton) { viewModel.setAudioQuality(q) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = settings.audioQuality == q,
                onClick = { viewModel.setAudioQuality(q) },
                colors = RadioButtonDefaults.colors(selectedColor = Accent, unselectedColor = TextSecondary)
            )
            Text(q.label, color = Color.White)
        }
    }
}

/**
 * Su molti telefoni (Xiaomi, Samsung, Huawei, Oppo…) il risparmio energetico chiude le app
 * in background anche mentre suonano. L'esclusione dall'ottimizzazione lo evita.
 */
@Composable
private fun PlaybackPage(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SectionTitle(
                tr("Riprendi dopo le interruzioni"),
                tr("Se un video, un vocale o una chiamata di un'altra app ferma la musica, riparte da sola quando finiscono (entro 30 minuti). Le chiamate normali la riprendono sempre.")
            )
        }
        Switch(
            checked = settings.resumeAfterInterruption,
            onCheckedChange = viewModel::setResumeAfterInterruption,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = com.hybris.app.ui.theme.OnAccent)
        )
    }
    Divider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SectionTitle(
                tr("Ferma la musica se chiudi l'app"),
                tr("Se togli Hybris dalle app recenti la musica si ferma. Spenta, continua a suonare finché non la fermi tu.")
            )
        }
        Switch(
            checked = settings.stopOnTaskRemoved,
            onCheckedChange = viewModel::setStopOnTaskRemoved,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = com.hybris.app.ui.theme.OnAccent)
        )
    }
    Divider()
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

    SectionTitle(
        tr("Riproduzione in background"),
        if (exempt) tr("Hybris è escluso dal risparmio energetico: il sistema non lo chiuderà mentre suona.")
        else tr("Se la musica si ferma a schermo spento, escludi Hybris dal risparmio energetico.")
    )
    if (!exempt) {
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                val intent = android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:${context.packageName}")
                )
                runCatching { context.startActivity(intent) }.onFailure {
                    runCatching {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = com.hybris.app.ui.theme.OnAccent)
        ) { Text(tr("Escludi dal risparmio energetico"), fontWeight = FontWeight.Bold) }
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
    // Si applica appena il dito si alza; un tocco sulla barra non sempre chiama
    // onValueChangeFinished, quindi c'è anche una rete dopo 300 ms senza movimenti. Applicare a
    // ogni scatto durante il trascinamento vorrebbe dire svuotare la cache passando per lo 0.
    LaunchedEffect(limitMb) {
        kotlinx.coroutines.delay(300)
        if (limitMb != settings.cacheLimitMb) viewModel.setCacheLimitMb(limitMb)
    }
    // Uscendo dalla pagina prima del mezzo secondo il valore scelto non si perde.
    val latestLimit by androidx.compose.runtime.rememberUpdatedState(limitMb)
    val savedLimit by androidx.compose.runtime.rememberUpdatedState(settings.cacheLimitMb)
    DisposableEffect(Unit) {
        onDispose { if (latestLimit != savedLimit) viewModel.setCacheLimitMb(latestLimit) }
    }

    SectionTitle(tr("Cache audio"), tr("I brani ascoltati restano qui e non consumano più dati. Quando è piena si eliminano quelli ascoltati meno di recente."))
    Spacer(Modifier.height(10.dp))
    Text(
        if (limitMb == 0) tr("Solo streaming: l'audio resta in RAM, sul disco non si salva niente")
        else tr("In uso {0} di {1} MB", formatBytes(storage.cacheBytes), limitMb),
        color = Color.White, fontSize = 14.sp
    )
    LinearProgressIndicator(
        progress = { if (limitBytes == 0L) 0f else (storage.cacheBytes.toFloat() / limitBytes).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        color = Accent,
        trackColor = ElevatedSurface,
        drawStopIndicator = {}
    )
    Text(if (limitMb == 0) tr("Spazio massimo: 0 MB (solo RAM)") else tr("Spazio massimo: {0} MB", limitMb), color = TextSecondary, fontSize = 13.sp)
    Slider(
        value = limit,
        onValueChange = { limit = it },
        onValueChangeFinished = { if (limitMb != settings.cacheLimitMb) viewModel.setCacheLimitMb(limitMb) },
        valueRange = 0f..stops.lastIndex.toFloat(),
        steps = stops.size - 2,
        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = ElevatedSurface)
    )
    Row {
        Text(tr("0 MB (solo RAM)"), color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text("${UserSettings.MAX_CACHE_MB} MB", color = TextSecondary, fontSize = 12.sp)
    }
    if (storage.cacheBytes > limitBytes) {
        Spacer(Modifier.height(4.dp))
        Text(tr("Con questo limite si libera subito lo spazio in eccesso."), color = TextSecondary, fontSize = 12.sp)
    }
    Spacer(Modifier.height(10.dp))
    OutlinedButton(onClick = viewModel::clearAudioCache) { Text(tr("Svuota cache audio"), color = Color.White) }

    Divider()
    SectionTitle(tr("Brani offline"), tr("Scaricati sul telefono: non contano nella cache e non vengono mai eliminati da soli."))
    Spacer(Modifier.height(6.dp))
    Text(tr("Occupano {0}", formatBytes(storage.offlineBytes)), color = Color.White, fontSize = 14.sp)

    Divider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SectionTitle(tr("Copertine grandi solo su Wi-Fi"), tr("Su rete cellulare usa miniature leggere. Il player resta sempre a piena risoluzione."))
        }
        Switch(
            checked = settings.wifiOnlyHighResCovers,
            onCheckedChange = viewModel::setWifiOnlyHighResCovers,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = com.hybris.app.ui.theme.OnAccent)
        )
    }
}

@Composable
private fun StatsPage(viewModel: MainViewModel) {
    var confirm by remember { mutableStateOf(false) }
    SectionTitle(tr("Statistiche e Wrapped"), tr("Gli ascolti restano solo su questo telefono e servono anche allo shuffle intelligente. Nessun account, nessun invio."))
    Spacer(Modifier.height(10.dp))
    OutlinedButton(onClick = { confirm = true }) { Text(tr("Azzera statistiche"), color = Color.White) }
    if (confirm) {
        com.hybris.app.ui.components.GlassAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Azzerare le statistiche?")) },
            text = { Text(tr("Cancella tutti gli ascolti registrati: classifiche e Wrapped ripartono da zero. Non si può annullare.")) },
            confirmButton = {
                TextButton(onClick = { confirm = false; viewModel.clearStats() }) { Text(tr("Azzera"), color = Accent) }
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

    SectionTitle("Hybris ${BuildConfig.VERSION_NAME}", tr("Solo audio, nessun account."))
    Spacer(Modifier.height(8.dp))
    CheckUpdatesButton()
    Spacer(Modifier.height(8.dp))
    Divider()
    SectionTitle(tr("Sorgente audio"))
    Spacer(Modifier.height(4.dp))
    Text(
        if (source == null) tr("Nessun brano caricato da YouTube in questa sessione.") else tr("Ultimo brano da: {0}", source),
        color = Color.White, fontSize = 14.sp
    )
    Text(tr("Ordine di prova: {0} › NewPipe", chain), color = TextSecondary, fontSize = 13.sp)
    Text(
        tr("Se YouTube blocca un client si passa da solo al successivo. I client si aggiornano da remoto con un file firmato."),
        color = TextSecondary, fontSize = 12.sp
    )
    Divider()
    SectionTitle(tr("Diagnostica riproduzione"), tr("Registra errori di rete, buffering e pause decise dal sistema. Condividila se l'audio si interrompe."))
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            scope.launch {
                val text = viewModel.diagnosticsText()
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "Diagnostica Hybris")
                    putExtra(android.content.Intent.EXTRA_TEXT, text.takeLast(90_000))
                }
                context.startActivity(android.content.Intent.createChooser(send, tr("Condividi diagnostica")))
            }
        }) { Text(tr("Condividi"), color = Color.White) }
        TextButton(onClick = viewModel::clearDiagnostics) { Text(tr("Azzera"), color = TextSecondary) }
    }
    Divider()
    SectionTitle(tr("Licenze"), tr("Hybris è software libero (GNU GPL v3 o successiva). Usa componenti open source, ognuno con la sua licenza."))
    Spacer(Modifier.height(10.dp))
    LicensesButton()
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(I18n.locale, tr("%.2f GB"), bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(I18n.locale, tr("%.1f MB"), bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(I18n.locale, tr("%.0f KB"), bytes / 1024.0)
    else -> "$bytes B"
}
