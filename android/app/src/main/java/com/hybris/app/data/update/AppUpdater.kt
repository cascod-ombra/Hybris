package com.hybris.app.data.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.hybris.app.BuildConfig
import com.hybris.app.player.PlaybackDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import com.hybris.app.i18n.tr

/**
 * Aggiornamento dall'app: controlla GitHub 5 s dopo l'avvio e poi ogni 6 ore finché il processo
 * è vivo, scarica l'APK, ne controlla lo SHA-256 e lo passa all'installatore di Android
 * (PackageInstaller: Android chiede conferma, poi sostituisce l'app tenendo dati e libreria).
 * - "Installa nuova versione" compare nelle Impostazioni solo se c'è una versione più nuova;
 * - una versione segnata come importante si propone da sola all'avvio (una volta per avvio);
 * - senza rete non si vede niente.
 */
class AppUpdater(private val context: Context, http: OkHttpClient, private val scope: CoroutineScope) {

    data class State(
        val available: AppUpdate.Info? = null,
        /** Download in corso: percentuale 0..100. */
        val progress: Int? = null,
        /** APK passato ad Android: si aspetta la sua conferma. */
        val installing: Boolean = false,
        val error: String? = null,
        val dialog: Boolean = false,
        /** Controllo chiesto dal tasto "Verifica aggiornamenti" in corso. */
        val checking: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Il download ha bisogno di minuti con una rete lenta: l'agente comune chiude dopo 20 s di silenzio. */
    private val http = http.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()
    private val dir = File(context.cacheDir, "updates")
    private var importantShown = false
    private var download: Job? = null

    /** Nelle build di prova il controllo parte solo con il file "update_test" (come "force_newpipe"). */
    private fun enabled() = !BuildConfig.DEBUG || File(context.filesDir, "update_test").exists()

    fun start() {
        dir.deleteRecursively()
        if (!enabled()) return
        scope.launch {
            delay(FIRST_CHECK_MS)
            while (isActive) {
                check()
                delay(EVERY_MS)
            }
        }
    }

    /**
     * Tasto "Verifica aggiornamenti": controlla subito. Se c'è una versione nuova apre la finestra,
     * altrimenti [onResult] riceve false (nessuna) o null (controllo non riuscito).
     */
    fun checkNow(onResult: (Boolean?) -> Unit) {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true) }
        scope.launch {
            val ok = try { check() } finally { _state.update { it.copy(checking = false) } }
            val found = _state.value.available
            when {
                !ok -> onResult(null)
                found != null -> { openDialog(); onResult(true) }
                else -> onResult(false)
            }
        }
    }

    /** true se GitHub ha risposto (con o senza versione nuova), false se il controllo non è riuscito. */
    suspend fun check(): Boolean {
        if (_state.value.progress != null || _state.value.installing) return true
        val current = AppUpdate.versionKey(BuildConfig.VERSION_NAME) ?: return false
        val found = try {
            val req = Request.Builder().url(AppUpdate.RELEASES_URL)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "Hybris-Android/${BuildConfig.VERSION_NAME}")
                .build()
            http.newCall(req).execute().use { r ->
                if (r.code != 200) error("GitHub ha risposto ${r.code}")
                val body = r.body?.string().orEmpty()
                if (body.length > 4 * 1024 * 1024) error("risposta troppo grande")
                AppUpdate.pick(body, current)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PlaybackDiagnostics.log("Controllo aggiornamenti non riuscito: ${e.message}")
            return false
        }
        if (found != null) PlaybackDiagnostics.log("Aggiornamento disponibile: ${found.version}${if (found.important) " (importante)" else ""}")
        _state.update { s ->
            val show = found?.important == true && !importantShown && !s.dialog
            if (show) importantShown = true
            s.copy(available = found, dialog = s.dialog || show)
        }
        return true
    }

    fun openDialog() = _state.update { it.copy(dialog = true, error = null) }

    /** Chiusa la finestra: un download in corso si annulla. */
    fun closeDialog() {
        download?.cancel()
        download = null
        _state.update { it.copy(dialog = false, progress = null, error = null) }
    }

    /** Android permette a Hybris di installare app? Senza, va chiesto nelle impostazioni di sistema. */
    fun canInstall(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Scarica, controlla e passa ad Android l'APK della versione disponibile. */
    fun install() {
        val apk = _state.value.available?.apk ?: return
        if (download?.isActive == true || _state.value.installing) return
        _state.update { it.copy(progress = 0, error = null) }
        download = scope.launch {
            val result = runCatching { fetch(apk) }
            val file = result.getOrNull()
            when {
                result.exceptionOrNull() is CancellationException || !isActive -> {}
                file == null -> fail(tr("Download non riuscito: {0}", result.exceptionOrNull()?.message))
                else -> runCatching { commit(file) }
                    .onSuccess { _state.update { it.copy(progress = null, installing = true) } }
                    .onFailure { fail(tr("Installazione non riuscita: {0}", it.message)) }
            }
            file?.delete()
        }
    }

    private fun fail(msg: String) {
        PlaybackDiagnostics.log("Aggiornamento: $msg")
        _state.update { it.copy(progress = null, installing = false, error = msg) }
    }

    /** Risultato dell'installatore (da [UpdateInstallReceiver]). */
    internal fun onInstallResult(status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> _state.update { it.copy(installing = false, dialog = false) }
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.update { it.copy(installing = false, error = tr("Installazione annullata.")) }
            else -> fail(message ?: tr("errore {0}", status))
        }
    }

    private suspend fun fetch(apk: AppUpdate.Apk): File {
        dir.mkdirs()
        val part = File(dir, "update.apk.part")
        val dest = File(dir, "update.apk")
        try {
            val req = Request.Builder().url(apk.url).header("User-Agent", "Hybris-Android/${BuildConfig.VERSION_NAME}").build()
            val sha = MessageDigest.getInstance("SHA-256")
            var got = 0L
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val input = r.body?.byteStream() ?: error("risposta vuota")
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastPct = -1
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().let { if (!it.isActive) throw CancellationException() }
                        val n = input.read(buf)
                        if (n < 0) break
                        got += n
                        if (got > apk.size) error("file più grande del previsto")
                        sha.update(buf, 0, n)
                        out.write(buf, 0, n)
                        val pct = (got * 100 / apk.size).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            _state.update { it.copy(progress = pct) }
                        }
                    }
                }
            }
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            if (got != apk.size) error("file incompleto ($got di ${apk.size} byte)")
            if (hex != apk.sha256) error("il file scaricato non corrisponde (SHA-256 diverso): scartato")
            dest.delete()
            if (!part.renameTo(dest)) error("rinomina non riuscita")
            return dest
        } finally {
            part.delete()
        }
    }

    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                session.openWrite("hybris.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, UpdateInstallReceiver::class.java)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }

    companion object {
        private const val FIRST_CHECK_MS = 5_000L
        private const val EVERY_MS = 6 * 60 * 60 * 1000L
    }
}
