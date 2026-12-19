package io.github.nuke.oss.app.shared.init

import io.github.nuke.oss.app.shared.dex.DexCache
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.DexSearch
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.diagnostics.MemoryDiagnosticsStore
import io.github.nuke.oss.app.shared.process.MirrorState
import io.github.nuke.oss.app.shared.process.ProcessMirror
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManualRescanTest {
    @get:Rule val directory = TemporaryFolder()
    private val catalog = listOf("player", "emoji", "bottom", "refresh").associateWith { DexQuery { error("unused") } }
    private val original = catalog.keys.associate { name ->
        if (name == "player") "build|player|v1|failed" to "old failure" else "build|$name|v1" to "old"
    }
    private val store = MemoryDiagnosticsStore(true)
    private val tasks = ArrayList<Runnable>()
    private var required = "player"
    private val file by lazy { File(directory.root, "mirror") }
    private val mirror by lazy { ProcessMirror(file) }
    private val previous = MirrorState("build", mapOf("child" to true), true, emptySet(), original)
    private var sequence = catalog.keys.toList()
    private var afterFirst: () -> Unit = {}
    private fun resolver() = DexResolver(object : DexCache {
        override fun get(key: String) = original[key]
        override fun put(key: String, descriptor: String) = error("Cannot mutate the live cache")
    }, "build", DexSearch { queries, _, each ->
        assertEquals(catalog.keys, queries.keys)
        for ((index, name) in sequence.withIndex()) {
            each(name, if (name in listOf("bottom", "refresh")) Result.failure(IllegalStateException("not found"))
                else Result.success("new-$name"))
            if (index == 0) afterFirst()
        }
    }, catalog)

    private val live = resolver()
    private fun needs(name: String) = object : UsesDexQueries {
        override val dexQueries = listOf(catalog.getValue(name))
    }
    private val scan = ManualRescan(live, store, {
        mapOf("recovered" to needs(required), "missing" to needs("bottom"), "callback" to needs("emoji"))
    }, { entries, locks -> mirror.write(previous.copy(dex = entries, locked = locks)) }, { tasks += it })
    private fun runScan() {
        scan.start()
        tasks.removeAt(0).run()
    }

    private fun failure(id: String, phase: String = FailurePhases.DEX_FIND) =
        FailureRecord(id, phase, "Exception", "reason", "trace", 123).also(store::write)

    @Test fun partialScanSwitchesBothReadersAndUnlocksOnlyConfirmedDexFailure() {
        val recovered = failure("recovered")
        val missing = failure("missing")
        val callback = failure("callback", FailurePhases.AFTER_CALLBACK)
        mirror.write(previous)
        afterFirst = {
            assertEquals(original, live.outcomes())
            assertEquals(previous, mirror.read("build"))
            assertEquals(1, (scan.state.value as RescanState.Running).progress.done)
        }
        runScan()
        val result = scan.state.value as RescanState.Done
        assertEquals(4, result.analysis.searched)
        assertEquals(setOf("bottom", "refresh"), result.analysis.failures.keys)
        assertEquals(listOf(recovered), result.recoverable)
        val child = checkNotNull(mirror.read("build"))
        assertEquals(live.outcomes(), child.dex)
        val cold = resolver().apply { adopt(child.dex) }
        assertEquals("new-player", cold.resolve(listOf(catalog.getValue("player"))).single())
        assertEquals(result.analysis.failures, cold.failures())
        assertTrue(cold.pending().isEmpty())
        assertFalse(cold.complete(child.dex - "build|player|v1"))
        assertFalse(cold.complete(child.dex + ("build|player|v1|failed" to "old")))
        scan.unlock(missing)
        scan.unlock(callback)
        assertEquals(3, store.read().size)
        scan.unlock(recovered)
        scan.unlock(recovered)
        assertEquals(listOf(recovered.copy(stackTrace = "")), store.history())
        assertEquals(listOf(missing, callback), store.read())
        assertTrue(store.safeMode())
        assertEquals(child.copy(locked = setOf("missing", "callback")), mirror.read("build"))
    }

    @Test fun cancellationAndIncompleteOrDuplicateSearchNeverPublish() {
        mirror.write(previous)
        scan.start()
        scan.start()
        assertEquals(1, tasks.size)
        afterFirst = scan::cancel
        tasks.single().run()
        tasks.clear()
        assertEquals(RescanState.Idle, scan.state.value)
        afterFirst = {}
        for (invalid in listOf(listOf("player"), listOf("player", "player", "bottom", "refresh"))) {
            sequence = invalid
            runScan()
            assertTrue(scan.state.value is RescanState.Failed)
            assertEquals(original, live.outcomes())
            assertEquals(previous, mirror.read("build"))
        }
    }

    @Test fun failedMirrorWriteCanRetryWithoutLosingTheLastRound() {
        mirror.write(previous)
        val blocked = directory.newFolder("mirror.tmp")
        runScan()
        assertTrue((scan.state.value as RescanState.Failed).mirror)
        assertEquals(previous, mirror.read("build"))
        assertEquals(original, live.outcomes())
        assertTrue(blocked.delete())
        runScan()
        assertTrue(scan.state.value is RescanState.Done)
        assertEquals(live.outcomes(), mirror.read("build")!!.dex)
        assertNotEquals(original, live.outcomes())
    }

    @Test fun mirrorFailureAfterUnlockPreservesHistoryAndCanResync() {
        val recovered = failure("recovered")
        failure("callback", FailurePhases.BEFORE_CALLBACK)
        runScan()
        val blocked = directory.newFolder("mirror.tmp")
        scan.unlock(recovered)
        assertTrue((scan.state.value as RescanState.Done).mirrorFailed)
        assertEquals(listOf(recovered.copy(stackTrace = "")), store.history())
        assertEquals("callback", store.read().single().featureId)
        assertTrue(blocked.delete())
        runScan()
        assertFalse((scan.state.value as RescanState.Done).mirrorFailed)
        assertEquals(setOf("callback"), mirror.read("build")!!.locked)
    }

    @Test fun confirmationRechecksSavedOptionsAndLaterFailures() {
        val old = failure("recovered")
        runScan()
        required = "refresh"
        scan.unlock(old)
        assertEquals(listOf(old), store.read())
        required = "emoji"
        runScan()
        val newer = failure("recovered", FailurePhases.BEFORE_CALLBACK)
        scan.unlock(old)
        assertEquals(listOf(newer), store.read())
        assertTrue(store.history().isEmpty())
    }
}
