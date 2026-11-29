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

/** Quello che la pagina delle impostazioni mostra. */
data class CloudUi(
    val configured: Boolean,
    val buyUrl: String,
    val lic: Lic,
    val linked: Boolean,
    val state: CloudState,
    /** Operazione in corso (testo), null se nessuna. */
    val busy: String? = null,
    /** Errore dell'ultimo codice inserito (resta sotto il campo). */
    val codeError: String? = null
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
    private val retryMs: Long = 5 * 60_000
) {
    private val ops = Mutex()
    private val _ui = MutableStateFlow(snapshotUi())
    val ui: StateFlow<CloudUi> = _ui.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Avvisi brevi da mostrare (esito di salva, ripristina, collega…). */
    val events: SharedFlow<String> = _events.asSharedFlow()
    private var started = false
    private var retry: Job? = null

    private fun snapshotUi(busy: String? = null, codeError: String? = null) = CloudUi(
        configured = ids.licenseReady && ids.oneDriveReady,
        buyUrl = ids.buyUrl,
        lic = store.lic(now()),
        linked = store.linked,
        state = store.state,
        busy = busy,
        codeError = codeError
    )

    private fun refresh(busy: String? = _ui.value.busy, codeError: String? = _ui.value.codeError) {
        _ui.value = snapshotUi(busy, codeError)
    }

    private fun notify(msg: String) {
        _events.tryEmit(msg)
    }

    private suspend fun <T> op(label: String, block: suspend () -> T): T? {
        if (!ops.tryLock()) {
            notify("Aspetta che finisca l'operazione in corso")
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
    }

    // ------------------------------------------------------------ licenza

    fun activate(code: String) = scope.launch {
        refresh(codeError = null)
        val key = code.trim()
        val name = "Hybris Android ${store.state.deviceId.take(6)}"
        op("Controllo del codice…") {
            when (val r = License.activate(http, ids, key, name)) {
                is LicResult.Ok -> {
                    val enc = store.seal(key)
                    if (enc.isEmpty()) {
                        notify("Licenza non salvata: cifratura del telefono non disponibile")
                        return@op
                    }
                    val t = now()
                    store.update { it.copy(licenseEnc = enc, instanceId = r.value, activatedAt = t, validatedAt = t, lastError = "") }
                    log("OneDrive: licenza attivata su questo telefono")
                    notify("Backup OneDrive attivato")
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
        op("Disattivazione…") {
            if (key == null || inst.isEmpty()) {
                store.update { it.copy(licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0) }
                return@op
            }
            when (val r = License.deactivate(http, ids, key, inst)) {
                is LicResult.Ok -> {
                    store.update { it.copy(licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0) }
                    log("OneDrive: licenza disattivata su questo telefono")
                    notify("Licenza disattivata: il posto è libero")
                }
                is LicResult.Err -> {
                    log("OneDrive: disattivazione non riuscita (${r.error})")
                    notify(r.error.message)
                }
            }
        }
    }

    private suspend fun validate() {
        val key = store.licenseKey() ?: return
        val inst = store.state.instanceId
        when (val r = License.validate(http, ids, key, inst)) {
            is LicResult.Ok -> store.update { it.copy(validatedAt = now()) }
            is LicResult.Err -> if (r.error.transient || r.error == LicError.NotConfigured) {
                log("OneDrive: licenza non ricontrollata (${r.error}), riprovo più tardi")
            } else {
                log("OneDrive: licenza non più valida (${r.error})")
                store.update {
                    it.copy(
                        licenseEnc = "", instanceId = "", activatedAt = 0, validatedAt = 0,
                        lastError = "La licenza non è più valida (rimborsata, disattivata o di un altro prodotto). Il backup su OneDrive si è fermato.",
                        lastErrorAt = now()
                    )
                }
                notify("Backup OneDrive: licenza non più valida")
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
        refresh(busy = "Accesso a Microsoft nel browser…")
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
            notify("Accesso a OneDrive scaduto: riprova da Impostazioni › Backup OneDrive")
            return@launch
        }
        op("Collegamento a OneDrive…") {
            try {
                val c = parsed.getOrThrow()
                val t = OneDrive.exchangeCode(http, ids.msClientId, c, verifier, OneDrive.REDIRECT, now)
                val session = OneDrive.Session(http, ids.msClientId, t, now)
                session.list()
                val enc = store.seal(session.tokens.refresh)
                if (enc.isEmpty()) {
                    notify("Accesso non salvato: cifratura del telefono non disponibile")
                    return@op
                }
                store.update { it.copy(refreshEnc = enc, linkedAt = now(), lastError = "", lastHash = "") }
                log("OneDrive collegato")
                notify("OneDrive collegato: ora puoi salvare o ripristinare")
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
        if (store.lic(now()) == Lic.NONE) return
        op("Salvataggio su OneDrive…") {
            val reduced = CloudFile.reduce(snapshot())
            val hash = CloudFile.contentHash(reduced)
            if (!manual && hash == store.state.lastHash) return@op
            val device = CloudFile.Device(CloudFile.PLATFORM, store.state.deviceId.take(12), deviceName)
            var session: OneDrive.Session? = null
            try {
                session = OneDrive.Session.resume(http, ids.msClientId, refreshToken, now)
                session.upload(store.state.fileName, CloudFile.encode(reduced, device))
                keepRotated(session)
                store.update { it.copy(lastBackupAt = now(), lastHash = hash, lastError = "") }
                log("OneDrive: backup salvato (${reduced.playlists.size} playlist${if (manual) "" else ", automatico"})")
                if (manual) notify("Salvato su OneDrive: ${reduced.playlists.size} playlist e i preferiti")
            } catch (e: DriveException) {
                keepRotated(session)
                failed(e.error, manual)
            }
        }
    }

    fun restore() = scope.launch {
        val refreshToken = store.refreshToken() ?: return@launch
        op("Ripristino da OneDrive…") {
            var session: OneDrive.Session? = null
            try {
                session = OneDrive.Session.resume(http, ids.msClientId, refreshToken, now)
                val items = session.list().filter { CloudFile.isBackupName(it.name) && it.size <= 32L * 1024 * 1024 }
                    .sortedByDescending { it.lastModifiedDateTime }
                if (items.isEmpty()) {
                    keepRotated(session)
                    notify("Su OneDrive non c'è ancora nessun backup di Hybris")
                    return@op
                }
                val added = mutableListOf<String>()
                var bad = 0
                for (i in items) {
                    val bytes = try {
                        session.download(i.name)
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
                        log("OneDrive: ${i.name} non letto (${e.message})")
                        continue
                    }
                    val plan = importSnapshot(snap)
                    if (!plan.isEmpty) {
                        log("OneDrive: ripristino da ${i.name} (${CloudFile.device(bytes).platform}): ${plan.describe()}")
                        added += plan.describe()
                    }
                }
                keepRotated(session)
                store.update { it.copy(lastError = "") }
                val tail = if (bad > 0) " ($bad file illeggibili saltati)" else ""
                notify(if (added.isEmpty()) "Ripristino fatto: la libreria aveva già tutto$tail" else "Ripristinato da OneDrive: ${added.joinToString("; ")}$tail")
            } catch (e: DriveException) {
                keepRotated(session)
                failed(e.error, manual = true)
            }
        }
    }
}
