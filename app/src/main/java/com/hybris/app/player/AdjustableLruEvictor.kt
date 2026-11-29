package com.hybris.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Come LeastRecentlyUsedCacheEvictor di Media3, ma con il limite modificabile mentre l'app è
 * aperta: abbassandolo si eliminano subito le parti ascoltate meno di recente.
 *
 * Finché il limite scelto non è stato letto dalle preferenze vale [Long.MAX_VALUE], così
 * all'avvio la cache non viene tagliata con un limite sbagliato.
 *
 * SimpleCache chiama questi metodi tenendo il proprio lock; [setMaxBytes] prende lo stesso lock.
 */
@OptIn(UnstableApi::class)
class AdjustableLruEvictor : CacheEvictor {
    private val leastRecentlyUsed = TreeSet<CacheSpan> { a, b ->
        when {
            a.lastTouchTimestamp != b.lastTouchTimestamp -> a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
            else -> a.compareTo(b)
        }
    }
    private var currentSize = 0L

    @Volatile var maxBytes: Long = Long.MAX_VALUE
        private set

    fun setMaxBytes(bytes: Long, cache: Cache) {
        synchronized(cache) {
            maxBytes = bytes
            evict(cache, 0)
        }
    }

    override fun requiresCacheSpanTouches() = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        leastRecentlyUsed.add(span)
        currentSize += span.length
        evict(cache, 0)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        leastRecentlyUsed.remove(span)
        currentSize -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    private fun evict(cache: Cache, requiredSpace: Long) {
        while (currentSize + requiredSpace > maxBytes && leastRecentlyUsed.isNotEmpty()) {
            val oldest = leastRecentlyUsed.first()
            cache.removeSpan(oldest)
            // Per sicurezza: se la cache non l'ha tolta (e quindi non ha chiamato onSpanRemoved)
            // si esce invece di girare all'infinito.
            if (leastRecentlyUsed.contains(oldest)) break
        }
    }
}
