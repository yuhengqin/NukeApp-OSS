package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.injector.ShareFunctionMethods
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShareFunctionMethodsTest {
    abstract class AbstractClick {
        abstract fun title(): String
        abstract fun key(): String
        abstract fun icon(): Int?
        abstract fun description(): String
        abstract fun click(): Boolean
    }

    abstract class ConcreteClick {
        abstract fun title(): String
        abstract fun key(): String
        abstract fun icon(): Int?
        abstract fun description(): String
        open fun click(): Boolean = false
    }

    @Test fun `both abstract and concrete click handlers are overridden exactly once alongside the getters`() {
        for (type in listOf(ConcreteClick::class.java, AbstractClick::class.java)) {
            val methods = ShareFunctionMethods(type, "title", "click")
            assertEquals(type.getDeclaredMethod("click"), methods.click)
            assertEquals(listOf("click", "description", "icon", "key", "title"), methods.overrides.map { it.name }.sorted())
        }
    }

    @Test fun `an unknown label cannot be substituted by another getter`() {
        assertThrows(IllegalStateException::class.java) { ShareFunctionMethods(ConcreteClick::class.java, "unknown", "click") }
        assertThrows(IllegalStateException::class.java) { ShareFunctionMethods(AbstractClick::class.java, "icon", "click") }
    }
}
