package android.util

import opd.jvm.synchronized

open class LruCache<K : Any, V : Any>(private val most: Int) {
    private val kept = LinkedHashMap<K, V>()
    private var size = 0

    protected open fun sizeOf(key: K, value: V): Int = 1

    fun get(key: K): V? = synchronized(this) { kept.remove(key)?.also { kept[key] = it } }

    fun put(key: K, value: V): V? = synchronized(this) {
        val old = remove(key)
        kept[key] = value
        size += sizeOf(key, value)
        while (size > most && kept.isNotEmpty()) remove(kept.keys.first())
        old
    }

    fun remove(key: K): V? = synchronized(this) { kept.remove(key)?.also { size -= sizeOf(key, it) } }

    fun evictAll() = synchronized(this) {
        kept.clear()
        size = 0
    }
}
