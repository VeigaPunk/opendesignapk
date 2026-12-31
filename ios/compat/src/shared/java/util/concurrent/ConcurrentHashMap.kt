package java.util.concurrent

import kotlin.concurrent.Volatile

/** Every change makes a new map, so that whoever goes through the old one is not disturbed. What it lists is a copy. */
class ConcurrentHashMap<K, V> : MutableMap<K, V> {
    @Volatile
    private var kept: Map<K, V> = emptyMap()

    private fun <T> change(act: (MutableMap<K, V>) -> T): T = opd.jvm.synchronized(this) {
        val next = kept.toMutableMap()
        act(next).also { kept = next }
    }

    override val size: Int get() = kept.size
    override fun isEmpty(): Boolean = kept.isEmpty()
    override fun get(key: K): V? = kept[key]
    override fun containsKey(key: K): Boolean = kept.containsKey(key)
    override fun containsValue(value: V): Boolean = kept.containsValue(value)
    override fun put(key: K, value: V): V? = change { it.put(key, value) }
    override fun putAll(from: Map<out K, V>) = change { it.putAll(from) }
    override fun remove(key: K): V? = change { it.remove(key) }
    override fun clear() = change { it.clear() }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = kept.toMutableMap().entries
    override val keys: MutableSet<K> get() = kept.toMutableMap().keys
    override val values: MutableCollection<V> get() = kept.toMutableMap().values
}
