package io.github.nuke.oss.app.shared.dex

import com.android.dx.DexMaker
import com.android.dx.TypeId
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Modifier

class DexMakerScopeTest {
    private val scratch = Class.forName("com.android.dx.rop.code.RegisterSpec")
        .getDeclaredField("theInterningItem").apply { isAccessible = true }.get(null) as ThreadLocal<*>

    @Test fun `repeated generation drops dx scratch on the calling thread`() {
        val unrelated = ThreadLocal<Any>()
        val marker = Any()
        unrelated.set(marker)
        try {
            repeat(3) {
                val before = scratch.get()
                val bytes = withDexMaker { generate() }
                assertTrue(bytes.isNotEmpty())
                assertNotSame(before, scratch.get())
                assertSame(marker, unrelated.get())
            }
        } finally {
            unrelated.remove()
            scratch.remove()
        }
    }

    @Test fun `failed proxy creation drops dx scratch and propagates the original failure`() {
        val failure = IOException("proxy cache unavailable")
        val before = scratch.get()
        try {
            val thrown = assertThrows(IOException::class.java) {
                withDexMaker {
                    generate()
                    throw failure
                }
            }
            assertSame(failure, thrown)
            assertNotSame(before, scratch.get())
        } finally {
            scratch.remove()
        }
    }

    private fun generate(): ByteArray {
        val maker = DexMaker()
        val type = TypeId.get<Any>("Ltest/Generated;")
        maker.declare(type, "Generated.java", Modifier.PUBLIC, TypeId.OBJECT)
        val identity = type.getMethod(TypeId.INT, "identity", TypeId.INT)
        val code = maker.declare(identity, Modifier.PUBLIC or Modifier.STATIC)
        code.returnValue(code.getParameter(0, TypeId.INT))
        return maker.generate()
    }
}
