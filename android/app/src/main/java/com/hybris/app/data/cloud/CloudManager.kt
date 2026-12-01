package com.hybris.app.data.cloud

import com.hybris.app.data.backup.BackupSnapshot
import com.hybris.app.data.backup.ImportPlan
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
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import com.hybris.app.i18n.tr

/** Quello che la pagina delle impostazioni mostra. */
data class CloudUi(
    val configured: Boolean,
    /** Pro della versione personale: niente codice di licenza. */
    val owner: Boolean = false,
    /** Pro gratis per tutti (per ora): niente codice da inserire. */
    val free: Boolean = false,
    val buyUrl: String,
    val lic: Lic,
    val linked: Boolean,
    val state: CloudState,
    /** Operazione in corso (testo), null se nessuna. */
    val busy: String? = null,
    /** Errore dell'ultimo codice inserito (resta sotto il campo). */
    val codeError: String? = null,
    /** Dopo il primo collegamento: il backup più recente di un altro dispositivo, da proporre. */
    val firstRestore: CloudCopy? = null
)

/**
 * Un file di backup su OneDrive. [folder] null = copia più recente del dispositivo (cartella
 * dell'app), [OneDrive.VERSIONS] = copia del giorno [day] ("YYYY-MM-DD").
 */
data class CloudCopy(
    val name: String,
    val folder: String?,
    val platform: String,
    val id: String,
    val day: String,
    val lastModified: String,
    /** Nome del dispositivo, se si conosce (per ora solo quello di questo telefono). */
    val deviceName: String = "",
    val own: Boolean = false
)

/**
 * Backup OneDrive sul telefono: licenza, collegamento, salvataggio, ripristino e salvataggio
 * automatico 30 s dopo l'ultima modifica a playlist o preferiti (come gui/cloud.rs su Windows).
 */
class CloudManager(
    private val scope: CoroutineScope,
    private val ids: CloudIds,
    private val store: CloudStore,
    private val http: CloudHttp,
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
    /** Licenza cambiata (e all'avvio): true = c'è, attiva o da ricontrollare. */
    private val onLicensed: (Boolean) -> Unit = {},
    /** Fuso del giorno locale delle copie. */
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Ogni quanto si guarda se è cominciato un giorno nuovo. */
    private val dailyCheckMs: Long = 3600_000
) {
    private val ops = Mutex()
    private val _ui = MutableStateFlow(snapshotUi())
    val ui: StateFlow<CloudUi> = _ui.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Avvisi brevi da mostrare (esito di salva, ripristina, collega…). */
    val events: SharedFlow<String> = _events.asSharedFlow()
    private var started = false
    private var retry: Job? = null
    @Volatile private var firstRestore: CloudCopy? = null
    private var licensed: Boolean? = null

    init {
        refresh()
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(now()).atZone(zone).toLocalDate()

    private fun snapshotUi(busy: String? = null, codeError: String? = null) = CloudUi(
        configured = ids.oneDriveReady && (ids.licenseReady || store.owner || store.free),
        owner = store.owner,
        free = store.free && !store.owner,
        buyUrl = ids.buyUrl,
        lic = store.lic(now()),
        linked = store.linked,
        state = store.state,
        busy = busy,
        codeError = codeError,
        firstRestore = firstRestore
    )

    private fun refresh(busy: String? = _ui.value.busy, codeError: String? = _ui.value.codeError) {
        val u = snapshotUi(busy, codeError)
        _ui.value = u
        val l = u.lic.usable
        if (l != licensed) {
            licensed = l
            onLicensed(l)
        }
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

    /** Avvio dell'app: ricontrollo periodico della licenza e salvataggio automatico. */
    fun start() {
        if (started) return
        started = true
        if (store.validationDue(now())) scope.launch { validate() }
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

    // ------------------------------------------------------------ licenza

    fun activate(code: String) = scope.launch {
        refresh(codeError = null)
        val key = code.trim()
        val name = tr("Hybris Android {0}", store.state.deviceId.take(6))
        op(tr("Controllo del codice…")) {
            when (val r = License.activate(http, ids, key, name)) {
                is LicResult.Ok -> {
                    val enc = store.seal(key)
                    if (enc.isEmpty()) {
                        notify(tr("Licenza non salvata: cifratura del telefono non disponibile"))
                        return@op
                    }
                    val t = now()
                    store.update { it.copy(licenseEnc = enc, instanceId = r.value, activatedAt = t, validatedAt = t, lastError = "") }
                    log("OneDrive: licenza attivata su questo telefono")
                    notify(tr("Backup OneDrive attivato"))
                }
                is LicResult.Err -> {
                    log("OneDrive: attivazione non riuscita (${r.error})".replace(key, "…"))
                    refresh(codeError = r.error.message)
                }
            }
        }
    }

    fun deactivate() = scope.launch {
        val key = store.licenseKey()
        val inst = store.state.instanceId
        op(tr("Disattivazione…")) {
            if (key == null || inst.isEmpty()) {
                store.update { it.copy(licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0) }
                return@op
            }
            when (val r = License.deactivate(http, ids, key, inst)) {
                is LicResult.Ok -> {
                    store.update { it.copy(licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0) }
                    log("OneDrive: licenza disattivata su questo telefono")
                    notify(tr("Licenza disattivata: il posto è libero"))
                }
                is LicResult.Err -> {
                    log("OneDrive: disattivazione non riuscita (${r.error})")
                    notify(r.error.message)
                }
            }
        }
    }

    /** "Ricontrolla ora" (licenza da ricontrollare o scaduta): lo stesso controllo dell'avvio. */
    fun recheck() = scope.launch {
        op(tr("Controllo della licenza…")) { validate(manual = true) }
    }

    private suspend fun validate(manual: Boolean = false) {
        val key = store.licenseKey() ?: return
        val inst = store.state.instanceId
        when (val r = License.validate(http, ids, key, inst)) {
            is LicResult.Ok -> {
                store.update { it.copy(validatedAt = now()) }
                if (manual) notify(tr("Licenza controllata: attiva"))
            }
            is LicResult.Err -> if (r.error.transient || r.error == LicError.NotConfigured) {
                log("OneDrive: licenza non ricontrollata (${r.error}), riprovo più tardi")
                if (manual) notify(tr("Controllo non riuscito: verifica la connessione e riprova"))
            } else {
                log("OneDrive: licenza non più valida (${r.error})")
                store.update {
                    it.copy(
                        licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0,
                        lastError = tr("La licenza non è più valida (rimborsata, disattivata o di un altro prodotto). Il backup su OneDrive si è fermato."),
                        lastErrorAt = now()
                    )
                }
                notify(tr("Backup OneDrive: licenza non più valida"))
            }
        }
        refresh()
    }

    // ------------------------------------------------------------ collegamento

    /** Prepara il login e restituisce l'indirizzo da aprire nel browser. */
    fun beginLink(): String? {
        if (!ids.oneDriveReady) return null
        val pkce = OneDrive.Pkce.create()
        val st = OneDrive.Pkce.create().verifier.take(32)
        store.update { it.copy(pendingState = st, pendingVerifier = pkce.verifier, pendingAt = now()) }
        refresh(busy = tr("Accesso a Microsoft nel browser…"))
        return OneDrive.authUrl(ids.msClientId, OneDrive.REDIRECT, pkce.challenge, st)
    }

    fun cancelLink() {
        store.update { it.copy(pendingState = "", pendingVerifier = "", pendingAt = 0) }
        refresh(busy = null)
    }

    /** Ritorno dal browser (OneDriveAuthActivity). */
    fun finishLink(gotState: String?, code: String?, error: String?) = scope.launch {
        val s = store.state
        val pending = s.pendingState.isNotEmpty() && now() - s.pendingAt < 15 * 60_000
        val parsed = if (pending) OneDrive.parseRedirect(gotState, code, error, s.pendingState) else null
        val verifier = s.pendingVerifier
        store.update { it.copy(pendingState = "", pendingVerifier = "", pendingAt = 0) }
        if (parsed == null) {
            refresh(busy = null)
            notify(tr("Accesso a OneDrive scaduto: riprova da Impostazioni › Backup › Backup OneDrive"))
            return@launch
        }
        op(tr("Collegamento a OneDrive…")) {
            try {
                val c = parsed.getOrThrow()
                val t = OneDrive.exchangeCode(http, ids.msClientId, c, verifier, OneDrive.REDIRECT, now)
                val session = OneDrive.Session(http, ids.msClientId, t, now)
                val first = session.list()
                val enc = store.seal(session.tokens.refresh)
                if (enc.isEmpty()) {
                    notify(tr("Accesso non salvato: cifratura del telefono non disponibile"))
                    return@op
                }
                store.update { it.copy(refreshEnc = enc, linkedAt = now(), lastError = "", lastHash = "") }
                log("OneDrive collegato")
                notify(tr("OneDrive collegato: ora puoi salvare o ripristinare"))
                if (!store.state.restoreOffered) {
                    store.update { it.copy(restoreOffered = true) }
                    firstRestore = latestCopies(first).filter { !it.own }.maxByOrNull { it.lastModified }
                    if (firstRestore != null) log("OneDrive: c'è il backup di un altro dispositivo, proposto il ripristino")
                }
            } catch (e: DriveException) {
                log("OneDrive: collegamento non riuscito (${e.error})")
                notify(e.error.message)
            }
        }
    }

    fun unlink() {
        store.update { it.copy(refreshEnc = "", linkedAt = 0, lastHash = "", lastError = "") }
        log("OneDrive scollegato")
        refresh()
    }

    fun setAuto(on: Boolean) {
        store.update { it.copy(auto = on) }
        refresh()
        if (on) scope.launch { autoBackup() }
    }

    // ------------------------------------------------------------ salvataggio e ripristino

    private fun keepRotated(s: OneDrive.Session?) {
        if (s != null && s.rotated) {
            val enc = store.seal(s.tokens.refresh)
            if (enc.isNotEmpty()) store.update { it.copy(refreshEnc = enc) }
        }
    }

    private fun failed(e: DriveError, manual: Boolean) {
        log("OneDrive: operazione non riuscita ($e)")
        store.update {
            val base = it.copy(lastError = e.message, lastErrorAt = now())
            if (e is DriveError.Unlinked) base.copy(refreshEnc = "", linkedAt = 0, lastHash = "") else base
        }
        if (e is DriveError.Network || e is DriveError.Service) {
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
        if (!store.state.auto || !store.linked || store.lic(now()) != Lic.ACTIVE || !ids.oneDriveReady) return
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
        val refreshToken = store.refreshToken() ?: return
        if (!store.lic(now()).usable) return
        op(tr("Salvataggio su OneDrive…")) {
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
            var session: OneDrive.Session? = null
            try {
                session = OneDrive.Session.resume(http, ids.msClientId, refreshToken, now)
                session.upload(store.state.fileName, bytes)
                session.upload(CloudFile.versionName(CloudFile.PLATFORM, store.state.deviceId, day.toString()), bytes, OneDrive.VERSIONS)
                store.update { it.copy(lastBackupAt = now(), lastHash = hash, lastError = "") }
                if (firstOfDay) {
                    prune(session, id12, day)
                    store.update { it.copy(versionDay = day.toString()) }
                }
                keepRotated(session)
                log("OneDrive: backup salvato (${reduced.playlists.size} playlist, ${reduced.plays.size} ascolti${if (manual) "" else ", automatico"})")
                if (manual) notify(tr("Salvato su OneDrive: {0} playlist, i preferiti e la cronologia", reduced.playlists.size))
            } catch (e: DriveException) {
                keepRotated(session)
                failed(e.error, manual)
            }
        }
    }

    /** Cancella le copie del giorno di questo dispositivo più vecchie di 30 giorni. Gli errori si annotano e basta. */
    private suspend fun prune(session: OneDrive.Session, id12: String, today: LocalDate) {
        try {
            val names = session.listFolder(OneDrive.VERSIONS).map { it.name }
            val old = CloudFile.toPrune(names, CloudFile.PLATFORM, id12, today)
            for (n in old) session.delete(n, OneDrive.VERSIONS)
            if (old.isNotEmpty()) log("OneDrive: ${old.size} copie vecchie cancellate")
        } catch (e: DriveException) {
            log("OneDrive: pulizia delle copie vecchie non riuscita (${e.error}), si riprova domani")
        }
    }

    /** Copie più recenti dei dispositivi, dall'elenco della cartella dell'app. */
    private fun latestCopies(items: List<OneDrive.Item>): List<CloudCopy> {
        val own = store.state.fileName
        return items.filter { CloudFile.isBackupName(it.name) && it.size <= MAX_FILE && CloudFile.parseVersionName(it.name) == null }.map { i ->
            val parts = i.name.removePrefix(CloudFile.PREFIX).removeSuffix(".json").split("-")
            CloudCopy(
                name = i.name, folder = null,
                platform = parts.getOrElse(0) { "" }, id = parts.getOrElse(1) { "" }, day = "",
                lastModified = i.lastModifiedDateTime,
                deviceName = if (i.name == own) deviceName else "",
                own = i.name == own
            )
        }
    }

    /**
     * Copie su OneDrive: la più recente di ogni dispositivo e le copie del giorno, dalla più nuova.
     * null se non si è potuto leggere (l'avviso è già partito).
     */
    suspend fun listCopies(): List<CloudCopy>? {
        val refreshToken = store.refreshToken() ?: return null
        if (!store.lic(now()).usable) return null
        return op(tr("Lettura delle copie su OneDrive…")) {
            var session: OneDrive.Session? = null
            try {
                session = OneDrive.Session.resume(http, ids.msClientId, refreshToken, now)
                val latest = latestCopies(session.list())
                val ownId = store.state.deviceId.take(12)
                val versions = session.listFolder(OneDrive.VERSIONS).filter { it.size <= MAX_FILE }.mapNotNull { i ->
                    val v = CloudFile.parseVersionName(i.name) ?: return@mapNotNull null
                    val own = v.platform == CloudFile.PLATFORM && v.id == ownId
                    CloudCopy(i.name, OneDrive.VERSIONS, v.platform, v.id, v.day, i.lastModifiedDateTime, if (own) deviceName else "", own)
                }
                keepRotated(session)
                latest.sortedByDescending { it.lastModified } +
                    versions.sortedWith(compareByDescending<CloudCopy> { it.day }.thenByDescending { it.lastModified })
            } catch (e: DriveException) {
                keepRotated(session)
                failed(e.error, manual = true)
                null
            }
        }
    }

    /** Proposta del primo collegamento: "Non ora". Il ripristino normale resta disponibile. */
    fun dismissFirstRestore() {
        firstRestore = null
        refresh()
    }

    /** Proposta del primo collegamento: ripristina tutto da quella copia. */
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
        val refreshToken = store.refreshToken() ?: return@launch
        if (!store.lic(now()).usable) {
            notify(tr("Il ripristino da OneDrive richiede una licenza attiva"))
            return@launch
        }
        if (parts.isEmpty()) return@launch
        op(tr("Ripristino da OneDrive…")) {
            var session: OneDrive.Session? = null
            try {
                session = OneDrive.Session.resume(http, ids.msClientId, refreshToken, now)
                val items: List<Pair<String, String?>> = if (copy != null) listOf(copy.name to copy.folder) else
                    session.list().filter { CloudFile.isBackupName(it.name) && it.size <= MAX_FILE }
                        .sortedByDescending { it.lastModifiedDateTime }.map { it.name to null }
                if (items.isEmpty()) {
                    keepRotated(session)
                    notify(tr("Su OneDrive non c'è ancora nessun backup di Hybris"))
                    return@op
                }
                val added = mutableListOf<String>()
                var bad = 0
                var settingsDone = Part.SETTINGS !in parts
                for ((name, folder) in items) {
                    val bytes = try {
                        session.download(name, folder)
                    } catch (e: DriveException) {
                        if (e.error is DriveError.Network || e.error is DriveError.Unlinked) throw e
                        bad++
                        continue
                    }
                    val snap = try {
                        decode(bytes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        bad++
                        log("OneDrive: $name non letto (${e.message})")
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
                                log("OneDrive: impostazioni non applicate (${e.message})")
                            }
                        }
                    }
                    val plan = importSnapshot(CloudFile.select(snap, parts))
                    if (!plan.isEmpty) {
                        log("OneDrive: ripristino da $name (${CloudFile.device(bytes).platform}): ${plan.describe()}")
                        added += plan.describe()
                    }
                }
                keepRotated(session)
                store.update { it.copy(lastError = "") }
                val tail = if (bad > 0) tr(" ({0} file illeggibili saltati)", bad) else ""
                notify(if (added.isEmpty()) tr("Ripristino fatto: la libreria aveva già tutto{0}", tail) else tr("Ripristinato da OneDrive: {0}{1}", added.joinToString("; "), tail))
            } catch (e: DriveException) {
                keepRotated(session)
                failed(e.error, manual = true)
            }
        }
    }

    private companion object {
        const val MAX_FILE = 32L * 1024 * 1024
    }
}
