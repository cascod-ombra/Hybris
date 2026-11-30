package com.hybris.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.hybris.app.R
import com.hybris.app.data.stats.StatsRepository
import com.hybris.app.data.stats.StatsPeriod
import com.hybris.app.data.stats.StatsSummary
import com.hybris.app.data.stats.fixedLabel
import com.hybris.app.i18n.tr

/**
 * Immagine del Wrapped da condividere: PNG verticale 1080×1920 (formato delle storie) con i dati
 * principali, il logo e i colori del tema attivo. Gli stessi contenuti dell'immagine di Windows.
 */
internal const val WRAPPED_IMAGE_W = 1080
internal const val WRAPPED_IMAGE_H = 1920
internal const val WRAPPED_IMAGE_ROWS = 5

/** Riga di classifica: artista (copertina tonda) o brano (quadrata). */
internal data class WrappedImageRow(val title: String, val subtitle: String, val coverUrl: String?)

internal data class WrappedImageData(
    val title: String,
    val period: String,
    val minutes: String,
    val plays: String,
    val tracks: String,
    val artists: String,
    val listener: String?,
    val artistRows: List<WrappedImageRow>,
    val trackRows: List<WrappedImageRow>,
    /** Nessun ascolto nel periodo: si disegna solo l'invito ad ascoltare. */
    val empty: Boolean
) {
    /** Indirizzi delle copertine: prima gli artisti poi i brani, nell'ordine delle righe. */
    val coverUrls: List<String?> get() = artistRows.map { it.coverUrl } + trackRows.map { it.coverUrl }
}

internal fun wrappedImageData(s: StatsSummary): WrappedImageData {
    if (s.isEmpty) {
        return WrappedImageData("", s.range.fixedLabel(), "", "", "", "", null, emptyList(), emptyList(), empty = true)
    }
    val title = when (s.range.period) {
        StatsPeriod.WEEK -> tr("Wrapped della settimana")
        StatsPeriod.MONTH -> tr("Wrapped del mese")
        StatsPeriod.YEAR -> "Wrapped ${s.range.label}"
        StatsPeriod.ALL -> tr("Il tuo Wrapped di sempre")
    }
    return WrappedImageData(
        title = title,
        period = s.range.fixedLabel(),
        minutes = minutesLabel(s.minutes),
        plays = num(s.plays),
        tracks = num(s.distinctTracks),
        artists = num(s.distinctArtists),
        listener = StatsRepository.listenerType(s.peakHour).first,
        artistRows = s.topArtists.take(WRAPPED_IMAGE_ROWS).map {
            WrappedImageRow(it.name, minutesLabel((it.listenedMs / 60_000L).toInt()), it.thumbUrl.ifBlank { null })
        },
        trackRows = s.topTracks.take(WRAPPED_IMAGE_ROWS).map {
            WrappedImageRow(it.title, it.artist, it.thumbUrl.ifBlank { null })
        },
        empty = false
    )
}

/** Accorcia con "…" finché il testo sta in [maxW] pixel. */
internal fun fitText(paint: TextPaint, text: String, maxW: Float): String {
    val t = text.trim()
    if (paint.measureText(t) <= maxW) return t
    var n = t.length
    while (n > 0) {
        val s = t.substring(0, n).trimEnd() + "…"
        if (paint.measureText(s) <= maxW) return s
        n--
    }
    return "…"
}

/** A capo a parole in al più [maxLines] righe; l'ultima si accorcia con "…". */
internal fun wrapText(paint: TextPaint, text: String, maxW: Float, maxLines: Int): List<String> {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val lines = ArrayList<String>()
    var cur = ""
    var i = 0
    while (i < words.size) {
        val w = words[i]
        val cand = if (cur.isEmpty()) w else "$cur $w"
        if (paint.measureText(cand) <= maxW) {
            cur = cand
            i++
            continue
        }
        if (cur.isNotEmpty()) {
            lines += cur
            cur = ""
            if (lines.size >= maxLines - 1) {
                lines += fitText(paint, words.drop(i).joinToString(" "), maxW)
                return lines
            }
        } else {
            // Parola sola più larga della riga.
            lines += fitText(paint, words.drop(i).joinToString(" "), maxW)
            return lines
        }
    }
    if (cur.isNotEmpty()) lines += fitText(paint, cur, maxW)
    return lines
}

internal object WrappedImageRenderer {
    private const val MARGIN = 84f
    private const val COVER = 96f
    private const val PITCH = COVER + 20f

    /**
     * Disegna l'immagine. [covers] ha lo stesso ordine di [WrappedImageData.coverUrls]; le copertine
     * che mancano (null) diventano un segnaposto con l'iniziale.
     */
    fun render(context: Context?, data: WrappedImageData, colors: List<Color>, accentLight: Color, surface: Color, covers: List<Bitmap?>): Bitmap {
        val bmp = Bitmap.createBitmap(WRAPPED_IMAGE_W, WRAPPED_IMAGE_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val w = WRAPPED_IMAGE_W.toFloat()
        val h = WRAPPED_IMAGE_H.toFloat()
        val top = colors.firstOrNull()?.toArgb() ?: 0xFF000000.toInt()
        val bottom = colors.lastOrNull()?.toArgb() ?: top
        c.drawRect(0f, 0f, w, h, Paint().apply { shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP) })

        fun paint(size: Float, bold: Boolean, alpha: Int = 255) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (alpha shl 24) or 0xFFFFFF
            textSize = size
            typeface = if (!bold) Typeface.create("sans-serif", Typeface.NORMAL)
            else if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 800, false)
            else Typeface.create("sans-serif", Typeface.BOLD)
        }
        val inner = w - 2 * MARGIN

        // Intestazione: logo e nome.
        val logo = context?.let { runCatching { BitmapFactory.decodeResource(it.resources, R.drawable.logo_mark) }.getOrNull() }
        if (logo != null) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = PorterDuffColorFilter(0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN) }
            c.drawBitmap(logo, null, RectF(MARGIN, 96f, MARGIN + 112f, 96f + 112f), p)
        }
        c.drawText("Hybris", MARGIN + 112f + 20f, 170f, paint(56f, true))
        val foot = paint(28f, false, 153)
        val footText = tr("Il mio Wrapped, fatto con Hybris")
        c.drawText(footText, (w - foot.measureText(footText)) / 2f, h - 84f, foot)

        if (data.empty) {
            val mid = h / 2f
            val big = paint(72f, true)
            val lines = wrapText(big, tr("Ancora niente da raccontare"), inner, 3)
            if (data.period.isNotBlank()) c.drawText(fitText(paint(34f, true, 190), data.period, inner), MARGIN, mid - 110f, paint(34f, true, 190))
            lines.forEachIndexed { i, l -> c.drawText(l, MARGIN, mid + i * 88f, big) }
            val sub = paint(36f, false, 204)
            c.drawText(fitText(sub, tr("Ascolta un po' di musica e torna qui."), inner), MARGIN, mid + lines.size * 88f + 20f, sub)
            return bmp
        }

        val titleP = paint(84f, true)
        val titleLines = wrapText(titleP, data.title, inner, 2)
        val minutesP = paint(150f, true).apply { color = mix(colors.getOrNull(1) ?: Color.White, Color.White, 0.55f) }
        val minutesText = fitText(minutesP, data.minutes, inner)
        val topY = 250
        val bottomY = WRAPPED_IMAGE_H - 140
        var headH = 56 + titleLines.size * 98 + 40 + 150 + 50 + 130 + 40
        if (data.listener != null) headH += 100
        // Quante righe per lista ci stanno (al più WRAPPED_IMAGE_ROWS): coi nomi lunghi o molti dati si scende.
        val listH = { len: Int, n: Int -> if (len == 0) 0 else 56 + minOf(len, n) * PITCH.toInt() + 28 }
        val rowsFit = (WRAPPED_IMAGE_ROWS downTo 1).firstOrNull { headH + listH(data.artistRows.size, it) + listH(data.trackRows.size, it) <= bottomY - topY } ?: 1
        val bodyH = headH + listH(data.artistRows.size, rowsFit) + listH(data.trackRows.size, rowsFit)
        var y = (topY + maxOf(0, bottomY - topY - bodyH) / 2).toFloat()

        c.drawText(fitText(paint(32f, true, 190), data.period, inner), MARGIN, y + 30f, paint(32f, true, 190))
        y += 56f
        titleLines.forEach { c.drawText(it, MARGIN, y + 76f, titleP); y += 98f }
        y += 40f
        c.drawText(minutesText, MARGIN - 4f, y + 120f, minutesP)
        y += 150f
        c.drawText(tr("di musica"), MARGIN, y + 34f, paint(36f, false, 204))
        y += 50f

        val colW = inner / 3f
        listOf(data.plays to tr("ascolti"), data.tracks to tr("brani"), data.artists to tr("artisti")).forEachIndexed { i, (v, l) ->
            val x = MARGIN + colW * i
            val vp = paint(60f, true)
            c.drawText(fitText(vp, v, colW - 12f), x, y + 66f, vp)
            c.drawText(l, x, y + 108f, paint(28f, false, 178))
        }
        y += 170f
        data.listener?.let { l ->
            val lp = paint(36f, true)
            val text = fitText(lp, l, inner - 56f)
            val pill = RectF(MARGIN, y, MARGIN + lp.measureText(text) + 56f, y + 58f)
            c.drawRoundRect(pill, 29f, 29f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF })
            c.drawText(text, MARGIN + 28f, y + 41f, lp)
            y += 100f
        }

        var ci = 0
        fun list(heading: String, rows: List<WrappedImageRow>, round: Boolean) {
            // Righe disegnate: quante ci stanno nell'immagine.
            if (rows.isEmpty()) return
            c.drawText(heading.uppercase(), MARGIN, y + 24f, paint(30f, true, 190))
            y += 56f
            val textX = MARGIN + COVER + 28f
            val maxW = w - MARGIN - textX
            rows.take(rowsFit).forEachIndexed { i, row ->
                drawCover(c, MARGIN, y, COVER, round, row.title, covers.getOrNull(ci++), surface, accentLight, paint(44f, true))
                val tp = paint(38f, true)
                val sub = row.subtitle.isNotBlank()
                c.drawText(fitText(tp, "${i + 1}. ${row.title}", maxW), textX, y + if (sub) 44f else 62f, tp)
                if (sub) {
                    val sp = paint(29f, false, 184)
                    c.drawText(fitText(sp, row.subtitle, maxW), textX, y + 82f, sp)
                }
                y += PITCH
            }
            y += 28f
        }
        list(tr("I tuoi artisti top"), data.artistRows, true)
        list(tr("Le tue canzoni top"), data.trackRows, false)
        return bmp
    }

    private fun mix(a: Color, b: Color, t: Float): Int {
        val m = { x: Float, y: Float -> x + (y - x) * t }
        return Color(m(a.red, b.red), m(a.green, b.green), m(a.blue, b.blue)).toArgb()
    }

    private fun drawCover(c: Canvas, x: Float, y: Float, size: Float, round: Boolean, title: String, cover: Bitmap?, surface: Color, accentLight: Color, initialPaint: TextPaint) {
        val r = if (round) size / 2f else 16f
        val rect = RectF(x, y, x + size, y + size)
        val clip = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
        if (cover != null && cover.width > 0 && cover.height > 0) {
            // Ritaglio centrale quadrato.
            val side = minOf(cover.width, cover.height)
            val src = android.graphics.Rect((cover.width - side) / 2, (cover.height - side) / 2, (cover.width + side) / 2, (cover.height + side) / 2)
            c.save()
            c.clipPath(clip)
            c.drawBitmap(cover, src, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            c.restore()
        } else {
            c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surface.toArgb() })
            val initial = title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "♪"
            initialPaint.color = accentLight.toArgb()
            c.drawText(initial, x + (size - initialPaint.measureText(initial)) / 2f, y + size / 2f + 15f, initialPaint)
        }
    }
}
