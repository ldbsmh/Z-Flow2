package io.relimus.zflow.foundation

import java.util.concurrent.ConcurrentHashMap

/** null means unknown: concurrent misses do not block a host hook or issue a duplicate read. */
class ReadCache<T : Any>(private val ttlMillis: Long) {
    private class Entry<T>(val value: T, val at: Long)
    private val entries = ConcurrentHashMap<String, Entry<T>>()
    private val publication = Any()
    private val loading = HashMap<String, Any>()
    private var generation = 0L

    init {
        require(ttlMillis >= 0)
    }

    fun get(key: String, now: Long): T? {
        val entry = entries[key] ?: return null
        return entry.value.takeIf { now - entry.at in 0 until ttlMillis }
    }

    fun getOrLoad(key: String, now: Long, read: () -> T?): T? {
        get(key, now)?.let { return it }
        val flight = Any()
        val token = synchronized(publication) {
            get(key, now)?.let { return it }
            if (loading.containsKey(key)) return null
            loading[key] = flight
            generation
        }
        try {
            val value = read() ?: return null
            synchronized(publication) {
                if (token != generation) return null
                entries[key] = Entry(value, now)
            }
            return value
        } finally {
            synchronized(publication) {
                if (loading[key] === flight) loading.remove(key)
            }
        }
    }

    fun clear() = synchronized(publication) {
        generation++
        entries.clear()
        loading.clear()
    }
}
