package io.relimus.zflow.foundation

import java.util.concurrent.ConcurrentHashMap

/** The existing in-process read cache: null means unknown and must be retried. */
class ReadCache<T : Any>(private val ttlMillis: Long) {
    private class Entry<T>(val value: T, val at: Long)
    private val entries = ConcurrentHashMap<String, Entry<T>>()
    private val publication = Any()
    private var generation = 0L

    init {
        require(ttlMillis >= 0)
    }

    fun get(key: String, now: Long): T? {
        val entry = entries[key] ?: return null
        return entry.value.takeIf { now - entry.at in 0 until ttlMillis }
    }

    fun getOrLoad(key: String, now: Long, read: () -> T?): T? {
        val token = synchronized(publication) {
            get(key, now)?.let { return it }
            generation
        }
        val value = read() ?: return null
        synchronized(publication) {
            if (token != generation) return null
            entries[key] = Entry(value, now)
        }
        return value
    }

    fun clear() = synchronized(publication) {
        generation++
        entries.clear()
    }
}
