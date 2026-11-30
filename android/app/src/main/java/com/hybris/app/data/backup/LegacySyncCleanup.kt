package com.hybris.app.data.backup

import android.content.Context
import android.content.Intent
import com.hybris.app.player.PlaybackDiagnostics
import java.io.File
import java.security.KeyStore
import com.hybris.app.i18n.tr

/**
 * La 1.00(beta) aveva la sincronizzazione (cartella o WebDAV). Tolta nella 1.01(beta): qui si
 * cancella quello che può aver lasciato sul telefono — impostazioni, password WebDAV cifrata e
 * relativa chiave, permesso sulla cartella. Non tocca i file già scritti nella cartella scelta.
 */
object LegacySyncCleanup {
    private const val PREFS = "hybris_sync"
    private const val KEY_ALIAS = "hybris_sync_webdav"

    fun run(context: Context) {
        runCatching {
            val prefsFile = File(context.applicationInfo.dataDir, "shared_prefs/$PREFS.xml")
            val idFile = File(context.noBackupFilesDir, "sync_device_id")
            if (!prefsFile.exists() && !idFile.exists()) return
            val folder = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("folder_uri", null)
            if (folder != null) {
                val uri = android.net.Uri.parse(folder)
                context.contentResolver.persistedUriPermissions.filter { it.uri == uri }.forEach {
                    runCatching {
                        context.contentResolver.releasePersistableUriPermission(
                            it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }
                }
            }
            runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
            }
            context.deleteSharedPreferences(PREFS)
            idFile.delete()
            PlaybackDiagnostics.log("Impostazioni della vecchia sincronizzazione rimosse")
        }.onFailure { PlaybackDiagnostics.error("Pulizia della vecchia sincronizzazione non riuscita", it) }
    }
}
