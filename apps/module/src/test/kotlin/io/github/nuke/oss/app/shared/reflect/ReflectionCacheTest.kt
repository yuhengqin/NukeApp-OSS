package io.github.nuke.oss.app.shared.reflect

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Field

class ReflectionCacheTest {
    class Model(val title: String)

    // The desktop JDK has ClassValue even when the Android runtime we ship to does not.
    private class Android13Loader(parent: ClassLoader) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == "java.lang.ClassValue") throw ClassNotFoundException(name)
            if (!name.startsWith("io.github.nuke.oss.app.shared.reflect.")) return super.loadClass(name, resolve)
            return findLoadedClass(name) ?: run {
                val bytes = checkNotNull(parent.getResourceAsStream(name.replace('.', '/') + ".class")).use { it.readBytes() }
                defineClass(name, bytes, 0, bytes.size)
            }
        }
    }

    @Test fun `Android 13 resolves fields independently for same-named classes in different loaders`() {
        val parent = checkNotNull(javaClass.classLoader)
        val loader = Android13Loader(parent)
        val reader = loader.loadClass(SerializedField::class.java.name)
        val lookup = reader.getConstructor(String::class.java).newInstance("title")
        val of = reader.getMethod("of", Any::class.java)
        val first = Model("first")
        val second = loader.loadClass(Model::class.java.name).getConstructor(String::class.java).newInstance("second")
        assertEquals("first", (of.invoke(lookup, first) as Field).get(first))
        assertEquals("second", (of.invoke(lookup, second) as Field).get(second))
        assertNull(of.invoke(lookup, Any()))
    }

    @Test fun `a missing member is cached and a failed lookup can be retried`() {
        var calls = 0
        val cache = object : ClassCache<String?>() {
            override fun computeValue(type: Class<*>): String? {
                calls++
                if (calls == 1) error("Lookup failed")
                return null
            }
        }
        assertThrows(IllegalStateException::class.java) { cache.get(Model::class.java) }
        assertNull(cache.get(Model::class.java))
        assertNull(cache.get(Model::class.java))
        assertEquals(2, calls)
    }
}
