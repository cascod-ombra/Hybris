package com.hybris.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.hybris.app.data.stats.StatsSummary
import com.hybris.app.ui.theme.HybrisThemeState
import com.hybris.app.ui.theme.darkOf
import com.hybris.app.ui.theme.storyOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import com.hybris.app.i18n.tr

/** Condivisione del Wrapped come immagine: file in cache (FileProvider) e foglio di sistema. */
internal object WrappedShare {
    private const val DIR = "wrapped"
    private const val COVER_PX = 224

    fun authority(context: Context) = "${context.packageName}.fileprovider"

    /** Disegna l'immagine con i colori del tema attivo e la salva in cache. Ritorna il file PNG. */
    suspend fun createFile(context: Context, s: StatsSummary): File = withContext(Dispatchers.Default) {
        val data = wrappedImageData(s)
        val covers = loadCovers(context, data.coverUrls)
        val palette = darkOf(HybrisThemeState.palette)
        val bmp = WrappedImageRenderer.render(context, data, storyOf(palette), palette.accentLight, palette.elevatedSurface, covers)
        writePng(File(context.cacheDir, DIR), bmp)
    }

    /** Scrive il PNG in [dir] (la crea) con il nome del giorno; sostituisce i file vecchi. */
    internal fun writePng(dir: File, bmp: Bitmap): File {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "hybris-wrapped.png")
        file.outputStream().use { out ->
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) { tr("PNG non scritto") }
        }
        return file
    }

    /** Copertine in parallelo; quelle che mancano o falliscono restano null (segnaposto). */
    private suspend fun loadCovers(context: Context, urls: List<String?>): List<Bitmap?> = coroutineScope {
        urls.map { url ->
            async {
                if (url.isNullOrBlank()) return@async null
                runCatching {
                    val req = ImageRequest.Builder(context).data(url).size(COVER_PX).allowHardware(false).build()
                    val r = context.imageLoader.execute(req)
                    ((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                }.getOrNull()
            }
        }.awaitAll()
    }

    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** Foglio di condivisione di sistema (ACTION_SEND) con l'immagine. */
    fun share(context: Context, file: File) {
        val uri = uriFor(context, file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "Il mio Hybris Wrapped")
            clipData = ClipData.newRawUri("Wrapped", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, tr("Condividi il tuo Wrapped")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    /** Copia il PNG nel file scelto dall'utente (selettore di documenti, nessun permesso di archivio). */
    suspend fun saveTo(context: Context, file: File, dest: Uri) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(dest) ?: error("file non apribile")
        out.use { o -> file.inputStream().use { it.copyTo(o) } }
    }
}
