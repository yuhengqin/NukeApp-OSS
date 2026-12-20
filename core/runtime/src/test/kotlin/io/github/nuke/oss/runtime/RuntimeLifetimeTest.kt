package io.github.nuke.oss.runtime

import org.junit.Assert.*
import org.junit.Test

class RuntimeLifetimeTest {
    @Test fun `task admission is atomic and rejection resumes accepting`() {
        val lifetime = RuntimeLifetime()
        val task = checkNotNull(lifetime.begin("media_write"))
        assertEquals("media_write", lifetime.prepare())
        task.close()
        checkNotNull(lifetime.begin("dex_scan")).close()
        var paused = false
        lifetime.participate({ paused = true; "mcp_active" }, { paused = false })
        assertEquals("mcp_active", lifetime.prepare())
        assertFalse(paused)
        checkNotNull(lifetime.begin("next")).close()
    }

    @Test fun `accepted generation denies work and waits for actual worker death`() {
        val lifetime = RuntimeLifetime()
        val latch = java.util.concurrent.CountDownLatch(1)
        val worker = lifetime.startThread("test-worker", Runnable { latch.await() })
        assertNull(lifetime.prepare())
        assertNull(lifetime.begin("late"))
        try {
            assertThrows(IllegalStateException::class.java) { lifetime.close(ReloadDeadline(20)) }
            assertTrue(worker.isAlive)
        } finally { latch.countDown(); worker.join(1_000) }
    }
}
