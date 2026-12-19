package io.github.nuke.oss.app.shared.reflect

import java.lang.ref.SoftReference
import java.util.WeakHashMap

// ClassValue is absent before API 34. A reflected member points back to its class, so a strong
// value would keep the class loader alive even with weak keys. Box null to cache missing members.
internal abstract class ClassCache<T> {
    private class Entry<T>(val value: T)
    private val entries = WeakHashMap<Class<*>, SoftReference<Entry<T>>>()

    protected abstract fun computeValue(type: Class<*>): T

    @Synchronized
    fun get(type: Class<*>): T {
        entries[type]?.get()?.let { return it.value }
        val entry = Entry(computeValue(type))
        entries[type] = SoftReference(entry)
        return entry.value
    }
}
