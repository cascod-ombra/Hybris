package com.hybris.app.data.cloud

import com.hybris.app.data.backup.BackupSnapshot
import com.hybris.app.data.backup.ImportPlan
import com.hybris.app.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Quello che la pagina delle impostazioni mostra. */
data class CloudUi(
    val linked: Boolean,
    val state: CloudState,
    /** Operazione in corso (testo), null se nessuna. */
    val busy: String? = null,
    /** Dopo la prima scelta della cartella: il backup più recente di un altro dispositivo, da proporre. */
    val firstRestore: CloudCopy? = null
)

/**
 * Un file di backup nella cartella. [folder] null = copia più recente del dispositivo (cartella
 * del backup), [Backup.VERSIONS] = copia del giorno [day] ("YYYY-MM-DD").
 */
data class CloudCopy(
    val name: String,
    val folder: String?,
    val platform: String,
    val id: String,
    val day: String,
    /** Ultima modifica in millisecondi (0 = sconosciuta). */
    val lastModified: Long,
    /** Nome del dispositivo, se si conosce (per ora solo quello di questo telefono). */
    val deviceName: String = "",
    val own: Boolean = false
)

/**
 * Backup su cartella sul telefono: scelta della cartella, salvataggio, ripristino e salvataggio
 * automatico 30 s dopo l'ultima modifica a playlist o preferiti (come gui/cloud.rs su Windows).
 */
class CloudManager(
    private val scope: CoroutineScope,
    private val store: CloudStore,
    /** Apre la cartella scelta (indirizzo salvato). Nei test è una cartella in memoria. */
    private val open: (String) -> CloudTarget,
    private val snapshot: suspend () -> BackupSnapshot,
    private val decode: (ByteArray) -> BackupSnapshot,
    private val importSnapshot: suspend (BackupSnapshot) -> ImportPlan,
    private val changes: Flow<Long>,
    private val deviceName: String,
    private val log: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val autoDelayMs: Long = 30_000,
    private val retryMs: Long = 5 * 60_000,
    /** Impostazioni da mettere nel file (tema, qualità audio). */
    private val settings: suspend () -> CloudFile.Settings? = { null },
    /** Applica tema e qualità audio ripristinati; i valori sconosciuti si ignorano. */
    private val applySettings: suspend (theme: String?, audioQuality: String?) -> Boolean = { _, _ -> false },
    /** Fuso del giorno locale delle copie. */
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Ogni quanto si guarda se è cominciato un giorno nuovo. */
    private val dailyCheckMs: Long = 3600_000
) {
    private val ops = Mutex()
    private val _ui = MutableStateFlow(snapshotUi())
    val ui: StateFlow<CloudUi> = _ui.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Avvisi brevi da mostrare (esito di salva, ripristina, scelta della cartella…). */
    val events: SharedFlow<String> = _events.asSharedFlow()
    private var started = false
    private var retry: Job? = null
    @Volatile private var firstRestore: CloudCopy? = null

    private fun today(): LocalDate = Instant.ofEpochMilli(now()).atZone(zone).toLocalDate()

    private fun snapshotUi(busy: String? = null) = CloudUi(linked = store.linked, state = store.state, busy = busy, firstRestore = firstRestore)

    private fun refresh(busy: String? = _ui.value.busy) {
        _ui.value = snapshotUi(busy)
    }

    private fun notify(msg: String) {
        _events.tryEmit(msg)
    }

    private suspend fun <T> op(label: String, block: suspend () -> T): T? {
        if (!ops.tryLock()) {
            notify(tr("Aspetta che finisca l'operazione in corso"))
            return null
        }
        try {
            refresh(busy = label)
            return block()
        } finally {
            ops.unlock()
            refresh(busy = null)
        }
    }

    /** Avvio dell'app: salvataggio automatico. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            // Room riemette a ogni modifica delle tabelle (anche col conteggio uguale): con
            // collectLatest il conto alla rovescia riparte a ogni modifica. La prima emissione
            // all'avvio controlla se c'è qualcosa rimasto da salvare (l'impronta evita invii inutili).
            changes.collectLatest {
                delay(autoDelayMs)
                scope.launch { autoBackup() }
            }
        }
        scope.launch {
            // Primo avvio di un giorno nuovo: si salva anche senza modifiche, così ogni giorno
            // d'uso ha la sua copia (e i suoi ascolti). Poi si ricontrolla ogni ora.
            while (true) {
                if (store.state.versionDay != today().toString()) autoBackup()
                delay(dailyCheckMs)
            }
        }
    }

    // ------------------------------------------------------------ scelta della cartella

    /** La cartella scelta dall'utente (permesso già preso). Controlla che si legga e propone il ripristino. */
    fun linkFolder(uri: String, name: String) = scope.launch {
        op(tr("Controllo della cartella…")) {
            try {
                val first = open(uri).list()
                store.update { it.copy(folderUri = uri, folderName = name, linkedAt = now(), lastError = "", lastHash = "") }
                log("Backup: cartella scelta")
                notify(tr("Cartella scelta: ora puoi salvare o ripristinare"))
                if (!store.state.restoreOffered) {
                    store.update { it.copy(restoreOffered = true) }
                    firstRestore = latestCopies(first).filter { !it.own }.maxByOrNull { it.lastModified }
                    if (firstRestore != null) log("Backup: nella cartella c'è il backup di un altro dispositivo, proposto il ripristino")
                }
            } catch (e: FolderException) {
                log("Backup: cartella non utilizzabile (${e.error})")
                notify(e.error.message)
            }
        }
    }

    fun unlink() {
        store.update { it.copy(folderUri = "", folderName = "", linkedAt = 0, lastHash = "", lastError = "") }
        log("Backup: cartella dimenticata")
        refresh()
    }

    fun setAuto(on: Boolean) {
        store.update { it.copy(auto = on) }
        refresh()
        if (on) scope.launch { autoBackup() }
    }

    // ------------------------------------------------------------ salvataggio e ripristino

    private fun failed(e: FolderError, manual: Boolean) {
        log("Backup: operazione non riuscita ($e)")
        store.update {
            val base = it.copy(lastError = e.message, lastErrorAt = now())
            if (e is FolderError.Gone) base.copy(folderUri = "", folderName = "", linkedAt = 0, lastHash = "") else base
        }
        if (e is FolderError.Io) {
            retry?.cancel()
            retry = scope.launch {
                delay(retryMs)
                autoBackup()
            }
        }
        if (manual) notify(e.message)
    }

    fun backupNow() = scope.launch { backup(manual = true) }

    private suspend fun autoBackup() {
        if (!store.state.auto || !store.linked) return
        if (ops.isLocked) {
            // Un'operazione è in corso: si riprova dopo.
            scope.launch {
                delay(autoDelayMs)
                autoBackup()
            }
            return
        }
        backup(manual = false)
    }

    private suspend fun backup(manual: Boolean) {
        val uri = store.state.folderUri.takeIf { it.isNotEmpty() } ?: return
        op(tr("Salvataggio nella cartella…")) {
            val reduced = CloudFile.reduce(snapshot())
            val hash = CloudFile.contentHash(reduced)
            val day = today()
            val firstOfDay = store.state.versionDay != day.toString()
            if (!manual && !firstOfDay && hash == store.state.lastHash) return@op
            val id12 = store.state.deviceId.take(12)
            val device = CloudFile.Device(CloudFile.PLATFORM, id12, deviceName)
            val extra = try {
                settings()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val bytes = CloudFile.encode(reduced, device, extra)
            try {
                val target = open(uri)
                target.upload(store.state.fileName, bytes)
                target.upload(CloudFile.versionName(CloudFile.PLATFORM, store.state.deviceId, day.toString()), bytes, Backup.VERSIONS)
                store.update { it.copy(lastBackupAt = now(), lastHash = hash, lastError = "") }
                if (firstOfDay) {
                    prune(target, id12, day)
                    store.update { it.copy(versionDay = day.toString()) }
                }
                log("Backup: salvato (${reduced.playlists.size} playlist, ${reduced.plays.size} ascolti${if (manual) "" else ", automatico"})")
                if (manual) notify(tr("Salvato nella cartella: {0} playlist, i preferiti e la cronologia", reduced.playlists.size))
            } catch (e: FolderException) {
                failed(e.error, manual)
            }
        }
    }

    /** Cancella le copie del giorno di questo dispositivo più vecchie di 30 giorni. Gli errori si annotano e basta. */
    private suspend fun prune(target: CloudTarget, id12: String, today: LocalDate) {
        try {
            val names = target.listFolder(Backup.VERSIONS).map { it.name }
            val old = CloudFile.toPrune(names, CloudFile.PLATFORM, id12, today)
            for (n in old) target.delete(n, Backup.VERSIONS)
            if (old.isNotEmpty()) log("Backup: ${old.size} copie vecchie cancellate")
        } catch (e: FolderException) {
            log("Backup: pulizia delle copie vecchie non riuscita (${e.error}), si riprova domani")
        }
    }

    /** Copie più recenti dei dispositivi, dall'elenco della cartella del backup. */
    private fun latestCopies(items: List<CloudItem>): List<CloudCopy> {
        val own = store.state.fileName
        return items.filter { CloudFile.isBackupName(it.name) && it.size <= MAX_FILE && CloudFile.parseVersionName(it.name) == null }.map { i ->
            val parts = i.name.removePrefix(CloudFile.PREFIX).removeSuffix(".json").split("-")
            CloudCopy(
                name = i.name, folder = null,
                platform = parts.getOrElse(0) { "" }, id = parts.getOrElse(1) { "" }, day = "",
                lastModified = i.modified,
                deviceName = if (i.name == own) deviceName else "",
                own = i.name == own
            )
        }
    }

    /**
     * Copie nella cartella: la più recente di ogni dispositivo e le copie del giorno, dalla più nuova.
     * null se non si è potuto leggere (l'avviso è già partito).
     */
    suspend fun listCopies(): List<CloudCopy>? {
        val uri = store.state.folderUri.takeIf { it.isNotEmpty() } ?: return null
        return op(tr("Lettura delle copie nella cartella…")) {
            try {
                val target = open(uri)
                val latest = latestCopies(target.list())
                val ownId = store.state.deviceId.take(12)
                val versions = target.listFolder(Backup.VERSIONS).filter { it.size <= MAX_FILE }.mapNotNull { i ->
                    val v = CloudFile.parseVersionName(i.name) ?: return@mapNotNull null
                    val own = v.platform == CloudFile.PLATFORM && v.id == ownId
                    CloudCopy(i.name, Backup.VERSIONS, v.platform, v.id, v.day, i.modified, if (own) deviceName else "", own)
                }
                latest.sortedByDescending { it.lastModified } +
                    versions.sortedWith(compareByDescending<CloudCopy> { it.day }.thenByDescending { it.lastModified })
            } catch (e: FolderException) {
                failed(e.error, manual = true)
                null
            }
        }
    }

    /** Proposta della prima scelta: "Non ora". Il ripristino normale resta disponibile. */
    fun dismissFirstRestore() {
        firstRestore = null
        refresh()
    }

    /** Proposta della prima scelta: ripristina tutto da quella copia. */
    fun acceptFirstRestore() {
        val c = firstRestore ?: return
        firstRestore = null
        refresh()
        restore(c, Part.entries.toSet())
    }

    /**
     * Ripristino che aggiunge e basta. [copy] null = la copia più recente di ogni dispositivo, dalla
     * più nuova; altrimenti solo quella. [parts] = cosa ripristinare. Le impostazioni vengono solo
     * dal file più nuovo che le ha.
     */
    fun restore(copy: CloudCopy? = null, parts: Set<Part> = Part.entries.toSet()) = scope.launch {
        val uri = store.state.folderUri.takeIf { it.isNotEmpty() } ?: return@launch
        if (parts.isEmpty()) return@launch
        op(tr("Ripristino dalla cartella…")) {
            try {
                val target = open(uri)
                val items: List<Pair<String, String?>> = if (copy != null) listOf(copy.name to copy.folder) else
                    target.list().filter { CloudFile.isBackupName(it.name) && it.size <= MAX_FILE }
                        .sortedByDescending { it.modified }.map { it.name to null }
                if (items.isEmpty()) {
                    notify(tr("Nella cartella non c'è ancora nessun backup di Hybris"))
                    return@op
                }
                val added = mutableListOf<String>()
                var bad = 0
                var settingsDone = Part.SETTINGS !in parts
                for ((name, folder) in items) {
                    val bytes = try {
                        target.download(name, folder)
                    } catch (e: FolderException) {
                        if (e.error is FolderError.Gone) throw e
                        bad++
                        continue
                    }
                    val snap = try {
                        decode(bytes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        bad++
                        log("Backup: $name non letto (${e.message})")
                        continue
                    }
                    if (!settingsDone) {
                        val st = CloudFile.settings(bytes)
                        if (st != null) {
                            settingsDone = true
                            try {
                                if (applySettings(st.theme, st.audioQuality)) added += tr("impostazioni")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                log("Backup: impostazioni non applicate (${e.message})")
                            }
                        }
                    }
                    val plan = importSnapshot(CloudFile.select(snap, parts))
                    if (!plan.isEmpty) {
                        log("Backup: ripristino da $name (${CloudFile.device(bytes).platform}): ${plan.describe()}")
                        added += plan.describe()
                    }
                }
                store.update { it.copy(lastError = "") }
                val tail = if (bad > 0) tr(" ({0} file illeggibili saltati)", bad) else ""
                notify(if (added.isEmpty()) tr("Ripristino fatto: la libreria aveva già tutto{0}", tail) else tr("Ripristinato dalla cartella: {0}{1}", added.joinToString("; "), tail))
            } catch (e: FolderException) {
                failed(e.error, manual = true)
            }
        }
    }

    private companion object {
        const val MAX_FILE = 32L * 1024 * 1024
    }
}
