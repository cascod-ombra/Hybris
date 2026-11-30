package com.hybris.app.player

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Volume percepito dei brani (loudnessDb di YouTube) ricordato per ID in files/loudness.tsv:
 * così la normalizzazione vale anche per i brani in cache e offline. Una riga per valore nuovo
 * ("id\tdB"), l'ultima vince; il file si riscrive compatto quando ha troppe righe vecchie.
 */
object Loudness {
    private const val MAX_ENTRIES = 20_000
    private val map = ConcurrentHashMap<String, Float>()
    @Volatile private var file: File? = null
    private var lines = 0

    /** Da chiamare una volta (servizio o app); in prova si può usare senza file. */
    @Synchronized
    fun init(dir: File) {
        if (file != null) return
        val f = File(dir, "loudness.tsv")
        file = f
        runCatching {
            if (f.exists()) f.forEachLine { line ->
                lines++
                val tab = line.indexOf('\t')
                val v = if (tab > 0) line.substring(tab + 1).toFloatOrNull() else null
                if (v != null && v.isFinite()) map[line.substring(0, tab)] = v
            }
        }
    }

    fun get(id: String?): Float? = id?.let { map[it] }

    @Synchronized
    fun remember(id: String, db: Float?) {
        if (db == null || !db.isFinite()) return
        val old = map.put(id, db)
        if (old != null && kotlin.math.abs(old - db) <= 0.005f) return
        if (map.size > MAX_ENTRIES) map.keys.take(map.size - MAX_ENTRIES).forEach { map.remove(it) }
        val f = file ?: return
        runCatching {
            if (lines > map.size * 2 + 1000) {
                val tmp = File(f.parentFile, "loudness.tsv.tmp")
                tmp.writeText(map.entries.joinToString("") { "${it.key}\t${it.value}\n" })
                tmp.renameTo(f)
                lines = map.size
            } else {
                f.appendText("$id\t$db\n")
                lines++
            }
        }
    }
}
