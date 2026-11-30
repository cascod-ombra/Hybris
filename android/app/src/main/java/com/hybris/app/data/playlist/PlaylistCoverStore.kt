package com.hybris.app.data.playlist

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream
import com.hybris.app.i18n.tr

/**
 * Copertine scelte a mano per le playlist, come file in una cartella dell'app.
 *
 * Un file per playlist, `<uid>_<istante>.jpg`: l'istante nel nome cambia a ogni nuova copertina,
 * così Coil non mostra quella vecchia dalla cache. Senza file la playlist torna alla copertina
 * automatica (quella del primo brano). Le copertine restano su questo telefono: non vanno nel
 * backup né al PC.
 */
class PlaylistCoverStore(private val dir: File) {
    private val _covers = MutableStateFlow(scan())

    /** uid della playlist → URL del file (`file://…`). */
    val covers: StateFlow<Map<String, String>> = _covers.asStateFlow()

    /** Salva la copertina da un'immagine qualsiasi: ritaglio quadrato centrale, al massimo 1080 px. */
    @Synchronized
    fun set(uid: String, open: () -> InputStream?, now: Long = System.currentTimeMillis()) {
        require(uid.isNotBlank()) { tr("playlist senza uid") }
        val bitmap = decodeSquare(open) ?: error("immagine non leggibile")
        dir.mkdirs()
        val dest = File(dir, fileName(uid, now))
        val tmp = File(dir, dest.name + ".part")
        try {
            tmp.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) error("immagine non salvata")
            }
            if (!tmp.renameTo(dest)) error("immagine non salvata")
        } finally {
            bitmap.recycle()
            tmp.delete()
        }
        filesOf(uid).filter { it != dest }.forEach { it.delete() }
        _covers.value = scan()
    }

    /** Torna alla copertina automatica. */
    @Synchronized
    fun clear(uid: String) {
        filesOf(uid).forEach { it.delete() }
        _covers.value = scan()
    }

    private fun filesOf(uid: String): List<File> =
        dir.listFiles().orEmpty().filter { uidOf(it.name) == uid }

    private fun scan(): Map<String, String> = latest(dir.listFiles().orEmpty().map { it.name })
        .mapValues { (_, name) -> "file://" + File(dir, name).absolutePath }

    private fun decodeSquare(open: () -> InputStream?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Con inJustDecodeBounds decodeStream restituisce sempre null: contano solo le dimensioni.
        (open() ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        // Si legge già ridotta (potenze di 2) finché il lato corto resta sopra i 1080 px.
        var sample = 1
        while (minOf(w, h) / (sample * 2) >= MAX_PX) sample *= 2
        val full = open()?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val side = minOf(full.width, full.height)
        val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
        val out = if (side > MAX_PX) Bitmap.createScaledBitmap(square, MAX_PX, MAX_PX, true) else square
        if (square !== full) full.recycle()
        if (out !== square) square.recycle()
        return out
    }

    companion object {
        const val MAX_PX = 1080

        fun fileName(uid: String, at: Long) = "${uid}_$at.jpg"

        /** uid dal nome del file, o null se il file non è una copertina. */
        fun uidOf(name: String): String? {
            if (!name.endsWith(".jpg")) return null
            val base = name.removeSuffix(".jpg")
            val cut = base.lastIndexOf('_')
            if (cut <= 0 || base.substring(cut + 1).toLongOrNull() == null) return null
            return base.substring(0, cut)
        }

        /** Per ogni playlist il file più recente (se ne fossero rimasti due dopo un'interruzione). */
        fun latest(names: List<String>): Map<String, String> = names
            .mapNotNull { n -> uidOf(n)?.let { it to n } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.maxBy { it.removeSuffix(".jpg").substringAfterLast('_').toLong() } }
    }
}
