package com.hybris.app.model
import com.hybris.app.i18n.tr

/**
 * Due livelli (1.09(beta)), sempre Opus quando YouTube lo dà:
 * - [DATA_SAVER]: Opus più vicino a 70 kbps; senza Opus, AAC più vicino a 64 kbps.
 * - [HIGH]: il flusso più alto disponibile senza Premium, Opus (~130–160 kbps) o, senza Opus, AAC.
 */
enum class AudioQuality(private val labelIt: String, private val shortLabelIt: String, val targetBitrateKbps: Int, val aacTargetKbps: Int) {
    DATA_SAVER("Risparmio dati (~70 kbps)", "70 kbps", 70, 64),
    HIGH("Alta qualità (massima disponibile)", "Max", Int.MAX_VALUE, Int.MAX_VALUE);

    // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
    val label: String get() = tr(labelIt)
    val shortLabel: String get() = tr(shortLabelIt)

    companion object {
        /** Nome salvato → livello; "BALANCED" delle versioni fino alla 1.08 diventa Alta qualità. */
        fun parse(name: String?): AudioQuality? = when (name) {
            null -> null
            "BALANCED" -> HIGH
            else -> entries.firstOrNull { it.name == name }
        }
    }
}

enum class RepeatModeUi {
    OFF, ALL, ONE
}

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val lowResThumbUrl: String,
    val highResThumbUrl: String,
    val isFavorite: Boolean = false,
    val localFilePath: String? = null,
    /** Ascolti come li mostra YouTube Music ("2,4 Mld riproduzioni"), solo per la UI. */
    val plays: String? = null,
    /** Primo artista collegato secondo YouTube Music (per le statistiche). */
    val mainArtist: String? = null,
    /** Brano aggiunto dallo shuffle intelligente, non scelto dall'utente. */
    val recommended: Boolean = false
) {
    val youtubeUrl: String get() = "https://www.youtube.com/watch?v=$id"
    val isOffline: Boolean get() = !localFilePath.isNullOrBlank()
}

data class ResolvedAudioStream(
    val url: String,
    val bitrateKbps: Int,
    val extension: String,
    val mimeType: String,
    /** Validità dichiarata dall'endpoint player (0 = sconosciuta). */
    val expiresInSeconds: Long = 0L,
    /** Chi ha dato l'URL: nome del client InnerTube o "NewPipe". */
    val source: String = "",
    /** Volume percepito del brano (dB rispetto al riferimento di YouTube), se lo dice. */
    val loudnessDb: Float? = null
)

data class PlaylistImportProgress(
    val sourceName: String,
    val playlistTitle: String,
    val processed: Int,
    val total: Int,
    val matched: Int,
    val currentTrackLabel: String
)

data class PlaylistImportResult(
    val playlistId: Long,
    val playlistName: String,
    val importedCount: Int,
    val skippedCount: Int,
    /** Brani rimasti fuori, con il motivo: si mostrano a fine import e nella playlist. */
    val skipped: List<SkippedImport> = emptyList()
)

/**
 * Un brano (o un gruppo) non importato: [label] è "Artista – Titolo", [reason] il perché.
 * [count] è quanti brani rappresenta la riga: 1 di solito, N per "N video" nascosti, 0 se non si sa.
 */
data class SkippedImport(val label: String, val reason: String, val count: Int = 1)

/** "1 brano non importato", "7 brani non importati", "Brani non importati" se il numero non è noto. */
fun skippedTitle(items: List<SkippedImport>): String {
    if (items.any { it.count <= 0 }) return tr("Brani non importati")
    val n = items.sumOf { it.count }
    return if (n == 1) tr("1 brano non importato") else tr("{0} brani non importati", n)
}
