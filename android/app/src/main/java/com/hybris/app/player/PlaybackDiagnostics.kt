package com.hybris.app.player

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Diario della riproduzione su file (filesDir/diagnostics.log, max ~2 x 256 KB).
 * Serve a capire sul telefono vero perché l'audio si ferma: errori con tutta la catena
 * delle cause, buffering, pause decise dal sistema (focus audio, cuffie staccate),
 * avvio e chiusura del servizio. Nessun dato personale: solo ID dei video ed eventi.
 */
object PlaybackDiagnostics {
    private const val TAG = "HybrisDiag"
    private const val MAX_BYTES = 256 * 1024L

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "hybris-diag").apply { isDaemon = true } }
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var file: File? = null

    fun init(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "diagnostics.log")
        log("--- avvio processo, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
    }

    fun log(message: String) {
        Log.i(TAG, message)
        val target = file ?: return
        val line = "${synchronized(timeFormat) { timeFormat.format(Date()) }} $message\n"
        writer.execute {
            runCatching {
                if (target.length() > MAX_BYTES) {
                    val old = File(target.parentFile, "diagnostics.1.log")
                    old.delete()
                    target.renameTo(old)
                }
                target.appendText(line)
            }
        }
    }

    fun error(message: String, error: Throwable) {
        val chain = generateSequence(error) { it.cause }
            .take(6)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message?.take(160)}" }
        log("$message | $chain")
    }

    /** Testo completo (file precedente + corrente) da condividere. Bloccante: chiamare da I/O. */
    fun readAll(): String {
        val current = file ?: return "Diagnostica non inizializzata"
        val previous = File(current.parentFile, "diagnostics.1.log")
        return buildString {
            if (previous.exists()) append(previous.readText())
            if (current.exists()) append(current.readText())
        }.ifBlank { "Nessun evento registrato" }
    }

    fun clear() {
        val current = file ?: return
        writer.execute {
            current.delete()
            File(current.parentFile, "diagnostics.1.log").delete()
        }
    }
}
