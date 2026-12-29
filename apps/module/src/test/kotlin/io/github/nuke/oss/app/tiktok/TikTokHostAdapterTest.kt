package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.query.TikTokQueries
import io.github.nuke.oss.app.shared.activity.HostPromptsFactory
import io.github.nuke.oss.app.shared.dex.DexCache
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexSearch
import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.diagnostics.MemoryDiagnosticsStore
import io.github.nuke.oss.app.shared.init.HostInit
import io.github.nuke.oss.app.shared.init.InitPresenter
import io.github.nuke.oss.app.shared.init.InitStage
import io.github.nuke.oss.app.shared.init.SetupStore
import io.github.nuke.oss.app.shared.process.MirrorStatus
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.HostAccount
import io.github.nuke.oss.app.shared.settings.HostContacts
import io.github.nuke.oss.app.shared.settings.HostSettingsSession
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.shared.settings.MemoryOptionStore
import io.github.nuke.oss.app.shared.settings.UiConfig
import io.github.nuke.oss.app.shared.settings.UiConfigStore
import io.github.nuke.oss.app.tiktok.settings.SettingsEntry
import io.github.nuke.oss.assembly.HostScope
import io.github.nuke.oss.core.*
import io.github.nuke.oss.hook.api.HookFailureSink
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.*
import io.github.nuke.oss.ui.hostsettings.HostSettingsViewModel
import io.github.nuke.oss.ui.hostsettings.featureLabels
import org.junit.Assert.*
import org.junit.Test
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.util.concurrent.Executor

class TikTokHostAdapterTest {
    // Stands in for BaseListFragmentPanel: a void instance method the feature must be able to skip.
    class FakePanel {
        var taps = 0
        fun onDoubleTap(tag: String) { taps++ }
    }

    object FakeDexCacheExpandOpt {
        var oneArgCalls = 0
        var fourArgCalls = 0
        @JvmStatic fun expand(size: Int): Boolean { oneArgCalls++; return size > 1024 }
        @JvmStatic fun expand(a: Int, b: Int, c: Int, d: Int): Boolean { fourArgCalls++; return a > 1024 }
    }

    private object UnlinkedExpandOpt {
        class Result
        @JvmStatic fun expand(size: Int): Result? = null
    }

    private val method = FakePanel::class.java.getDeclaredMethod("onDoubleTap", String::class.java)
    private val backend = FakeHookBackend()
    private val dataDir = java.nio.file.Files.createTempDirectory("nuke-host").toFile()
    private val paths = HostPaths(dataDir.path, dataDir.resolve("base.apk").path)
    private val scope = buildScope(paths)
    private val event = LoadEvent(
        ProcessIdentity(1, 10001, HostScope.TIKTOK, HostScope.TIKTOK),
        BuildIdentity("io.github.nuke.oss", "build", "g"), "xposed82", LoadStage.HOST_CLASSLOADER_READY,
        FakePanel::class.java.classLoader, paths,
    )
    private val mirrorFile = dataDir.resolve("no_backup/nuke/${TikTokHostAdapter.MIRROR_FILE}")
    private var searches = 0
    private val presented = ArrayList<HostInit>()
    private val presenter = { _: BuildIdentity, _: Logger -> InitPresenter { _, init -> presented += init } }
    private val prompts = HostPromptsFactory { _, _, _, _ -> RecordingPrompts() }
    private var bugReports: Boolean? = false
    private val memory = io.github.nuke.oss.app.shared.settings.MemoryFeatureMemory()
    private val lesson = io.github.nuke.oss.app.tiktok.settings.EntryLesson(memory)
    private val diagnostics = MemoryDiagnosticsStore()
    private val options = MemoryOptionStore()
    private val lifetime = RuntimeLifetime(HostScope.TIKTOK)
    private val hooks = DefaultHookService(backend, HookFailureSink { manager.reportCallbackFailure(it) })
    private val manager: FeatureManager = FeatureManager("g", hooks, Logger {}, lifetime)
    private lateinit var host: TikTokServices

    // Every query looks up the stand-in panel method unless lookup says otherwise; searches counts the adapter's own
    // searches. An empty cache starts as a launch after the init's analysis, with every query but the pending ones
    // already holding the outcome lookup gives it.
    private fun services(
        lookup: (String) -> Result<String> = { Result.success(DexMethod(method).serialize()) },
        enabled: (String, Boolean) -> Boolean = { _, default -> default },
        pending: List<DexQuery> = emptyList(),
        entries: MutableMap<String, String> = HashMap(),
        written: MutableMap<String, Boolean>? = null,
        worker: Executor = Executor { it.run() },
        hotReloadEnabled: Boolean = false,
        dexCacheGuardTarget: String = HotReloadDexCacheGuard.TARGET_CLASS,
    ) = TikTokHostAdapter({ _, _ ->
        val cache = object : DexCache {
            override fun get(key: String) = entries[key]
            override fun put(key: String, descriptor: String) { entries[key] = descriptor }
        }
        val answer = DexSearch { queries, _, onEach -> queries.keys.forEach { onEach(it, lookup(it)) } }
        if (entries.isEmpty()) {
            val analysed = generatedDexQueries.filterValues { query -> pending.none { it === query } }
            DexResolver(cache, scope, answer, analysed).analyze { _, _, _ -> }
        }
        val search = DexSearch { queries, onStep, onEach -> searches++; answer.search(queries, onStep, onEach) }
        TikTokServices(DexResolver(cache, scope, search, generatedDexQueries), object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = written?.get(featureId) ?: enabled(featureId, default)
            override fun write(featureId: String, enabled: Boolean) {
                checkNotNull(written) { "Registration never writes switches" }[featureId] = enabled
            }
        }, object : UiConfigStore {
            override val backgroundFile = java.io.File("unused-background")
            override fun read() = UiConfig()
            override fun write(config: UiConfig) = error("Registration never writes the appearance")
        }, options, memory, object : SetupStore {
            override fun bugReports() = bugReports
            override fun setBugReports(enabled: Boolean) { bugReports = enabled }
        }, diagnostics, io.github.nuke.oss.app.shared.settings.ModuleConfig(
            "scope", io.github.nuke.oss.app.shared.settings.MemoryConfigValues(), { null }, forgetDex = {},
        ) {}, java.io.File("unused-streak"), io.github.nuke.oss.app.shared.process.ProcessMirror(mirrorFile), scope,
            kotlin.io.path.createTempDirectory("scripts").toFile(),
            HashMap<String, String>().let { values ->
                io.github.nuke.oss.app.shared.script.KeyedScriptStates(values::get) { key, value ->
                    if (value == null) values.remove(key) else values[key] = value
                }
            }).also { host = it }
    }, presenter, prompts, worker, hotReloadEnabled = hotReloadEnabled, dexCacheGuardTarget = dexCacheGuardTarget)

    private fun register(adapter: TikTokHostAdapter, e: LoadEvent = event) =
        adapter.register(HostEnvironment(e, backend.id, Logger {}), manager)

    private fun state() = manager.snapshot().single { it.id == "DisableDoubleTapDigg" }

    private val digg = "DisableDoubleTapDigg"
    private val comments = "DoubleTapOpenComment"
    private val stored = mutableMapOf<String, Boolean>()

    private fun settings(adapter: TikTokHostAdapter, load: LoadEvent = event): HostSettingsViewModel {
        val controller = checkNotNull(adapter.registerMain(HostEnvironment(load, backend.id, Logger {}, lifetime), manager, paths))
        return HostSettingsViewModel(HostSettingsSession(
            HostScope.TIKTOK, controller, host.ui, host.setup, { HostAccount.Unavailable }, HostContacts { error("unused") },
            diagnostics, host.config, { error("unused") }, lifetime = lifetime,
        ))
    }

    private fun HostSettingsViewModel.switch(id: String, enabled: Boolean): FeatureDisplay {
        setEnabled(id, enabled)
        return state.value.features.single { it.id == id }.display()
    }

    private val panelClass = TikTokFeaturesTest.Panel::class.java
    private val tap = panelClass.getDeclaredMethod("onDoubleTap", String::class.java)
    private fun gestures(name: String) = Result.success(DexMethod(when (name) {
        "TikTokQueries.DOUBLE_TAP" -> tap
        "TikTokQueries.CURRENT_AWEME" -> panelClass.getDeclaredMethod("getCurrentAweme")
        "TikTokQueries.VIDEO_EVENT" -> panelClass.getDeclaredMethod("handleVideoEvent", TikTokFeaturesTest.VideoEvent::class.java)
        else -> method
    }).serialize())

    @Test fun `plugin changes apply to future loads and flag earlier decisions that cannot be undone`() {
        val id = "BlockPluginUpdates"
        val loader = PlaybackFeaturesTest.PluginLoader()
        val load = loader.javaClass.getDeclaredMethod("load", String::class.java, Int::class.javaPrimitiveType)
        val model = settings(services(
            lookup = { Result.success(DexMethod(if (it == "OptionQueries.PLUGIN_LOAD") load else method).serialize()) },
            enabled = { key, _ -> key == id }, written = stored,
        ))
        fun block(vararg names: String) {
            assertTrue(model.setOptions(id, mapOf("blocked" to names.toList())))
            assertEquals(names.toList(), model.state.value.features.single { it.id == id }.options.single().running)
        }
        block("a")
        assertFalse(model.state.value.restartNeeded)
        assertEquals(false, backend.call(load, loader, "a", 0))
        assertEquals(true, backend.call(load, loader, "b", 0))
        block("a", "b")
        assertEquals(listOf(id), model.state.value.restartChanges.map { it.id })
        block("a")
        assertFalse(model.state.value.restartNeeded)
        block("b")
        assertEquals(false, backend.call(load, loader, "b", 0))
        assertEquals(true, backend.call(load, loader, "a", 0))
        model.switch(id, false)
        assertTrue(model.state.value.restartNeeded)
        assertEquals(true, backend.call(load, loader, "b", 0))
        assertTrue(model.setOptions(id, mapOf("blocked" to listOf("later"))))
        model.switch(id, true)
        assertEquals(false, backend.call(load, loader, "later", 0))
        assertEquals(0, searches)
    }

    @Test fun `late plugin enable accounts for unobserved loads but empty rules need no restart`() {
        val id = "BlockPluginUpdates"
        val load = PlaybackFeaturesTest.PluginLoader::class.java.getDeclaredMethod("load", String::class.java, Int::class.javaPrimitiveType)
        val model = settings(services(
            lookup = { Result.success(DexMethod(if (it == "OptionQueries.PLUGIN_LOAD") load else method).serialize()) },
            enabled = { _, _ -> false }, written = stored,
        ))
        assertTrue(model.setOptions(id, mapOf("blocked" to listOf("late"))))
        assertFalse(model.state.value.restartNeeded)
        assertEquals(FeatureDisplay.PARTIAL_RESTART, model.switch(id, true))
        assertTrue(model.state.value.restartNeeded)
        assertTrue(model.setOptions(id, mapOf("blocked" to emptyList<String>())))
        assertFalse(model.state.value.restartNeeded)
        assertEquals(FeatureDisplay.OFF, model.switch(id, false))
    }

    @Test fun `every restart only switch leaves existing main subscriptions and expected features unchanged`() {
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        val expected = lifetime.expectedFeatures().toSet()
        val before = manager.snapshot()
        val shared = setOf("SkipMinorCheck", "SkipMiniAppRealName", "SkipMiniAppRewardAds", "SkipMiniAppInterstitialAds", "DisableHotUpdates")
        val local = setOf("HideHomeBottomTabs", "HideHomeTopTabs", "CustomDpi", "TransparentBottomBar")
        for (id in shared + local) {
            assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch(id, true))
            assertEquals(id, model.state.value.restartChanges.single().id)
            val snapshot = checkNotNull(host.mirror.read(scope))
            assertEquals(shared, snapshot.switches.keys)
            assertEquals(setOf(id).intersect(shared), snapshot.switches.filterValues { it }.keys)
            assertEquals(before, manager.snapshot())
            assertEquals(expected, lifetime.expectedFeatures())
            assertEquals(FeatureDisplay.OFF, model.switch(id, false))
            assertFalse(model.state.value.restartNeeded)
        }
    }

    @Test fun `shared switches publish a full snapshot while main and old children keep their own hooks`() {
        // Keep Android-only shortcut cleanup out of this JVM process replay.
        diagnostics.write(FailureRecord("SettingsVideoEntry", FailurePhases.INSTALL, "E", null, "trace", 1))
        val mini = "SkipMiniAppRealName"
        val patch = "DisableHotUpdates"
        val dialog = MiniAppFeaturesTest.VerifyDialog::class.java
        val reparo = ProcessScopeTest.Reparo::class.java
        val adapter = services(enabled = { _, _ -> false }, written = stored, lookup = { name ->
            Result.success(when (name) {
                "MiniAppQueries.REAL_NAME_STARTED" -> DexMethod(dialog.getDeclaredMethod("onStart")).serialize()
                "MiniAppQueries.REAL_NAME_STATE" -> DexField(dialog.getDeclaredField("state")).serialize()
                "MiniAppQueries.REPARO_INIT" -> DexMethod(reparo.getDeclaredMethod("init", com.bytedance.reparo.IReparoConfig::class.java)).serialize()
                "MiniAppQueries.REPARO_FETCH" -> DexMethod(reparo.getDeclaredMethod("fetch")).serialize()
                else -> DexMethod(method).serialize()
            })
        })
        val model = settings(adapter)
        fun launch(pid: Int, suffix: String = ""): FeatureManager {
            val hooks = DefaultHookService(FakeHookBackend(), HookFailureSink {})
            val instance = FeatureManager("generation-$pid", hooks, Logger {})
            val process = event.process.copy(pid = pid, processName = HostScope.TIKTOK + suffix)
            adapter.register(HostEnvironment(event.copy(process = process), backend.id, Logger {}), instance)
            return instance
        }
        fun FeatureManager.active() = snapshot().filter { it.state == FeatureState.ACTIVE }.map { it.id }.toSet()
        val old = launch(2, ":miniapp1")
        val initial = checkNotNull(host.mirror.read(scope))
        host.mirror.delete()
        launch(3, ":miniapp2").use { assertTrue(it.snapshot().isEmpty()) }
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch(mini, true))
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch(patch, true))
        assertEquals(initial.copy(switches = initial.switches + mapOf(mini to true, patch to true)), host.mirror.read(scope))
        assertEquals(setOf(ActivationTiming.NEW_PROCESS, ActivationTiming.FORCE_STOP), model.state.value.restartChanges.map { it.timing }.toSet())
        assertTrue(manager.active().intersect(setOf(mini, patch)).isEmpty())
        assertTrue(old.active().isEmpty())
        val fresh = launch(4, ":miniapp2")
        val other = launch(5, ":push")
        assertEquals(setOf(mini, patch), fresh.active())
        assertEquals(setOf(patch), other.active())
        model.switch(mini, false)
        model.switch(patch, false)
        assertFalse(model.state.value.restartNeeded)
        assertEquals(setOf(mini, patch), fresh.active())
        assertEquals(initial, host.mirror.read(scope))
        model.switch(mini, true)
        model.switch(patch, true)
        manager.close()
        launch(6).use { main ->
            assertEquals(setOf(mini, patch), main.active().intersect(setOf(mini, patch)))
            assertTrue(old.active().isEmpty())
        }
        listOf(old, fresh, other).forEach { it.close() }
        launch(7).use { assertEquals(setOf(mini, patch), it.active().intersect(setOf(mini, patch))) }
        launch(8, ":miniapp1").use { assertEquals(setOf(mini, patch), it.active()) }
        launch(9, ":push").use { assertEquals(setOf(patch), it.active()) }
    }

    @Test fun `a failed child update keeps the old file and the next shared edit repairs every switch`() {
        val first = "SkipMiniAppRewardAds"
        val second = "SkipMinorCheck"
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        val before = checkNotNull(host.mirror.read(scope))
        val obstacle = mirrorFile.resolveSibling("${mirrorFile.name}.tmp")
        assertTrue(obstacle.mkdir())
        model.switch(first, true)
        val row = model.state.value.restartChanges.single()
        assertEquals(MirrorStatus.FAILED, row.mirror)
        assertTrue(row.configured)
        assertEquals(FeatureState.DISABLED, row.state)
        assertEquals(before, host.mirror.read(scope))
        assertTrue(obstacle.delete())
        model.switch("CustomDpi", true)
        assertEquals(before, host.mirror.read(scope))
        assertNull(model.state.value.features.single { it.id == "CustomDpi" }.mirror)
        model.switch(second, true)
        assertEquals(before.copy(switches = before.switches + mapOf(first to true, second to true)), host.mirror.read(scope))
        assertEquals(MirrorStatus.WRITTEN, model.state.value.features.single { it.id == first }.mirror)
    }

    @Test fun `startup mirror errors are visible and a delayed failure cannot revive a cleaned mirror`() {
        val queued = mutableListOf<Runnable>()
        val obstacle = mirrorFile.resolveSibling("${mirrorFile.name}.tmp")
        assertTrue(obstacle.mkdirs())
        val model = settings(services(enabled = { _, _ -> false }, written = stored, worker = Executor { queued += it }))
        val id = "SkipMiniAppInterstitialAds"
        fun row() = model.state.value.features.single { it.id == id }
        assertEquals(MirrorStatus.FAILED, row().mirror)
        assertNull(host.mirror.read(scope))
        assertTrue(obstacle.delete())
        model.switch(id, true)
        assertEquals(MirrorStatus.WRITTEN, row().mirror)
        assertEquals(true, host.mirror.read(scope)?.switches?.get(id))
        manager.reportFailure(id, FailurePhase.INSTALL, IllegalStateException("simulated"))
        assertTrue(model.cleanConfig())
        queued.forEach(Runnable::run)
        assertNull(host.mirror.read(scope))
    }

    @Test fun `a recorded failure reaches the child mirror before another settings edit`() {
        val id = "SkipMiniAppRewardAds"
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        model.switch(id, true)
        manager.reportFailure(id, FailurePhase.INSTALL, IllegalStateException("simulated"))
        assertTrue(id in checkNotNull(host.mirror.read(scope)).locked)
    }

    @Test fun `safe mode and manual unlock publish the latest protection without starting features`() {
        val id = "DisableHotUpdates"
        diagnostics.write(FailureRecord(id, FailurePhases.INSTALL, "E", null, "trace", 1))
        val model = settings(services(enabled = { key, _ -> key == id }, written = stored))
        fun snapshot() = checkNotNull(host.mirror.read(scope))
        assertTrue(id in snapshot().locked)
        model.unlock(id)
        assertFalse(id in snapshot().locked)
        model.setSafeMode(true)
        assertTrue(snapshot().safeMode)
        model.setSafeMode(false)
        assertFalse(snapshot().safeMode)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.state.value.features.single { it.id == id }.display())
    }

    @Test fun `a failed bind is visible in settings and the same MCP service can recover`() {
        val id = "McpServer"
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { occupied ->
            memory.write(id, "config", io.github.nuke.oss.app.tiktok.mcp.McpConfig(port = occupied.localPort).encode())
            assertEquals(FeatureDisplay.FAILED, model.switch(id, true))
            assertEquals(FeatureDisplay.OFF, model.switch(id, false))
        }
        try {
            assertEquals(FeatureDisplay.ACTIVE, model.switch(id, true))
        } finally {
            assertTrue(model.switch(id, false) in setOf(FeatureDisplay.APPLYING, FeatureDisplay.OFF))
            lifetime.close(io.github.nuke.oss.runtime.ReloadDeadline(5_000))
        }
    }

    @Test fun `the generated sender cycles without loading the transport or requiring restart`() {
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        val id = "CustomProtocolSender"
        repeat(3) {
            assertEquals(FeatureDisplay.ACTIVE, model.switch(id, true))
            assertTrue(id in lifetime.expectedFeatures())
            assertEquals(FeatureDisplay.OFF, model.switch(id, false))
            assertFalse(id in lifetime.expectedFeatures())
        }
        assertEquals(0, searches)
    }

    @Test fun `disabled presets and zero crossings change the cache limit without scanning or reattaching`() {
        val page = OptionFeaturesTest.CachePage()
        val count = page.javaClass.getDeclaredMethod("cacheCount")
        val id = "OfflineCacheCount"
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            Result.success(DexMethod(if (it == "OptionQueries.CACHE_COUNT") count else method).serialize())
        }))
        fun edit(value: Int) = assertTrue(model.setOptions(id, mapOf("count" to value)))
        edit(9)
        assertEquals(5, backend.call(count, page))
        assertEquals(FeatureDisplay.NEXT_EVENT, model.switch(id, true))
        assertEquals(9, backend.call(count, page))
        val attached = backend.attachments.get()
        for (value in listOf(7, 0, 12)) {
            edit(value)
            assertEquals(if (value == 0) 5 else value, backend.call(count, page))
            assertEquals(if (value == 0) 0 else 1, hooks.snapshot().single { it.target == count.toString() }.subscriptions)
        }
        model.switch(id, false)
        edit(19)
        assertEquals(5, backend.call(count, page))
        model.switch(id, true)
        assertEquals(19, backend.call(count, page))
        assertEquals(attached, backend.attachments.get())
        assertFalse(model.state.value.restartNeeded)
        assertEquals(0, searches)
    }

    @Test fun `host speed can be enabled without a target and adding the first speed checks adaptation`() {
        val id = "CustomPlaybackSpeed"
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            if (it == "OptionQueries.PLAYER_PREPARE") Result.failure(IllegalStateException("missing"))
            else Result.success(DexMethod(method).serialize())
        }))
        assertEquals(FeatureDisplay.NEXT_EVENT, model.switch(id, true))
        assertTrue(model.setOptions(id, mapOf("speed" to "2")))
        val missing = model.state.value.features.single { it.id == id }
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, missing.display())
        assertEquals("host", missing.options.single().running)
        assertTrue(model.setOptions(id, mapOf("speed" to "host")))
        assertEquals(FeatureDisplay.ACTIVE, model.state.value.features.single { it.id == id }.display())
        assertEquals(0, searches)
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `a later target failure keeps the original formatter until a valid replacement succeeds`() {
        val id = "ShowPreciseCounts"
        val short = ScreenFeaturesTest.CountFormat::class.java.getDeclaredMethod("shorten", Long::class.javaPrimitiveType)
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            Result.success(DexMethod(if (it == "OptionQueries.COUNT_FORMATTERS") short else method).serialize())
        }))
        assertTrue(model.setOptions(id, mapOf("live" to false)))
        assertEquals(FeatureDisplay.NEXT_EVENT, model.switch(id, true))
        assertEquals("15000", backend.call(short, null, 15000L))
        assertTrue(model.setOptions(id, mapOf("live" to true)))
        val rejected = model.state.value.features.single { it.id == id }
        assertEquals(FeatureDisplay.FAILED, rejected.display())
        assertEquals(FeatureState.ACTIVE, rejected.state)
        assertEquals(false, rejected.options.single { it.option.key == "live" }.running)
        assertEquals(true, rejected.options.single { it.option.key == "live" }.saved)
        assertEquals("15000", backend.call(short, null, 15000L))
        assertEquals(1, hooks.snapshot().single { it.target == short.toString() }.subscriptions)
        assertTrue(model.setOptions(id, mapOf("counts" to false, "live" to false)))
        assertEquals("1.2w", backend.call(short, null, 15000L))
        assertEquals(0, searches)
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `a missing new kind dependency keeps the accepted feed rules and permits correction`() {
        val panel = FilterFeedVideosTest.Panel()
        val refresh = panel.javaClass.getDeclaredMethod("refresh", List::class.java, Boolean::class.javaPrimitiveType)
        val id = "FilterFeedVideos"
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            when (it) {
                "FeedQueries.AWEME_KIND" -> Result.failure(IllegalStateException("missing kind"))
                "FeedQueries.FEED_RESULTS" -> Result.success(DexMethod(refresh).serialize())
                else -> Result.success(DexMethod(method).serialize())
            }
        }))
        assertEquals(FeatureDisplay.REBIND, model.switch(id, true))
        assertTrue(model.setOptions(id, mapOf("images" to true, "ads" to false)))
        val row = model.state.value.features.single { it.id == id }
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, row.display())
        assertEquals(true, row.options.single { it.option.key == "ads" }.running)
        assertEquals(false, row.options.single { it.option.key == "ads" }.saved)
        val plain = FilterFeedVideosTest.Aweme()
        val items = listOf(FilterFeedVideosTest.Aweme(is_ads = true), plain)
        backend.call(refresh, panel, items, true)
        assertEquals(listOf(plain), panel.received.last())
        assertTrue(model.setOptions(id, mapOf("images" to false)))
        backend.call(refresh, panel, items, true)
        assertEquals(items, panel.received.last())
        assertFalse(model.state.value.restartNeeded)
        assertEquals(0, searches)
    }

    @Test fun `saved follow and live confirmations start together and survive a selection change`() {
        val id = "ConfirmBeforeActions"
        val follow = ConfirmActionsTest.BoolFollower::class.java.getDeclaredMethod("follow", String::class.java)
        val live = ConfirmActionsTest.AvatarPresenter::class.java.getDeclaredMethod("open", Any::class.java, Any::class.java, Any::class.java)
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            Result.success(DexMethod(when (it) {
                "ConfirmQueries.FOLLOW" -> follow
                "ConfirmQueries.LIVE_AVATAR" -> live
                else -> method
            }).serialize())
        }))
        assertTrue(model.setOptions(id, mapOf("events" to setOf("follow", "live"))))
        assertEquals(FeatureDisplay.NEXT_EVENT, model.switch(id, true))
        val follower = ConfirmActionsTest.BoolFollower()
        val avatar = ConfirmActionsTest.AvatarPresenter()
        val video = ConfirmActionsTest.LiveVideo(ConfirmActionsTest.Author(1))
        assertEquals(false, backend.call(follow, follower, "user"))
        assertEquals(true, backend.call(live, avatar, null, null, video))

        assertTrue(model.setOptions(id, mapOf("events" to setOf("follow"))))
        assertEquals(false, backend.call(follow, follower, "user"))
        assertEquals(false, backend.call(live, avatar, null, null, video))
        assertEquals(1, avatar.opened)
    }

    @Test fun `both gesture switch orders take effect on the next tap without duplicate callbacks`() {
        val model = settings(services(lookup = ::gestures, enabled = { _, _ -> false }, written = stored))
        val initial = backend.attachments.get()
        assertTrue(hooks.snapshot().none { it.target == method.toString() || it.target == tap.toString() })
        val like = FakePanel()
        val panel = TikTokFeaturesTest.Panel()
        fun checkTap(block: Boolean, open: Boolean) {
            val taps = like.taps
            val events = panel.events.size
            panel.current = TikTokFeaturesTest.Aweme()
            backend.call(method, like, "x")
            backend.call(tap, panel, "x")
            assertEquals(if (block) taps else taps + 1, like.taps)
            assertEquals(if (open) events + 1 else events, panel.events.size)
            if (open) assertSame(panel.current, panel.events.last().aweme)
            assertEquals(block, digg in lifetime.expectedFeatures())
            assertEquals(open, comments in lifetime.expectedFeatures())
            assertFalse(model.state.value.restartNeeded)
        }
        checkTap(false, false)
        for ((first, second) in listOf(digg to comments, comments to digg)) {
            assertEquals(FeatureDisplay.NEXT_EVENT, model.switch(first, true))
            checkTap(first == digg, first == comments)
            model.switch(second, true)
            model.switch(second, true)
            checkTap(true, true)
            assertEquals(FeatureDisplay.OFF, model.switch(first, false))
            checkTap(second == digg, second == comments)
            model.switch(second, false)
            checkTap(false, false)
        }
        assertEquals(initial + 2, backend.attachments.get())
        assertEquals(0, searches)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch("CustomDpi", true))
        assertTrue(model.state.value.restartNeeded)
        assertEquals(initial + 2, backend.attachments.get())
    }

    @Test fun `the forward limit and menu use independent subscriptions and timings`() {
        val action = ChatFeaturesTest.ForwardAction()
        val apply = action.javaClass.getDeclaredMethod("applies", Any::class.java)
        val picker = MigratedFeaturesTest.ForwardSettings()
        val limit = picker.javaClass.getDeclaredMethod("limit", Any::class.java, Any::class.java, Any::class.java)
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = { name ->
            Result.success(DexMethod(when (name) {
                "ChatQueries.FORWARD_ACTION" -> action.javaClass.getDeclaredMethod("type")
                "ChatQueries.FORWARD_LIMIT" -> limit
                else -> method
            }).serialize())
        }))
        repeat(2) {
            assertEquals(FeatureDisplay.REBIND, model.switch("AllowAnyForward", true))
            assertEquals(true, backend.call(apply, action, null))
            assertEquals(30, backend.call(limit, picker, 1, 2, 3))
            assertEquals(FeatureDisplay.NEXT_EVENT, model.switch("LiftForwardLimit", true))
            assertEquals(1000, backend.call(limit, picker, 1, 2, 3))
            model.switch("AllowAnyForward", false)
            assertEquals(false, backend.call(apply, action, null))
            assertEquals(1000, backend.call(limit, picker, 1, 2, 3))
            model.switch("LiftForwardLimit", false)
            assertEquals(30, backend.call(limit, picker, 1, 2, 3))
        }
        assertFalse(model.state.value.restartNeeded)
        assertEquals(0, searches)
    }

    @Test fun `a callback queued before a switch cycle cannot lock the new subscription`() {
        val queued = mutableListOf<Runnable>()
        val model = settings(services(lookup = ::gestures, written = stored, worker = Executor { queued += it }))
        fun drain() = queued.toList().also { queued.clear() }.forEach(Runnable::run)
        drain()
        val panel = TikTokFeaturesTest.Panel().apply { broken = true }
        model.switch(comments, true)
        backend.call(tap, panel, "x")
        model.switch(comments, false)
        model.switch(comments, true)
        drain()
        model.refresh()
        assertFalse(comments in model.state.value.failures)
        panel.broken = false
        backend.call(tap, panel, "x")
        assertEquals(1, panel.events.size)
        panel.broken = true
        backend.call(tap, panel, "x")
        drain()
        model.refresh()
        assertEquals(FailurePhases.AFTER_CALLBACK, model.state.value.failures.getValue(comments).phase)
        assertEquals(FeatureDisplay.LOCKED, model.switch(comments, false))
        assertFalse(comments in lifetime.expectedFeatures())
        assertEquals(FeatureState.ACTIVE, state().state)
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `safe mode holds a saved switch even after leaving safe mode until restart`() {
        diagnostics.setSafeMode(true)
        val model = settings(services(enabled = { _, _ -> false }, written = stored))
        assertEquals(FeatureDisplay.SAFE_MODE, model.switch(digg, true))
        assertEquals(true, stored[digg])
        model.setSafeMode(false)
        model.switch(digg, false)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch(digg, true))
        assertEquals(FeatureState.DISABLED, state().state)
        assertFalse(digg in lifetime.expectedFeatures())
    }

    @Test fun `missing adaptation cannot be enabled and unlocking a failure preserves the restart boundary`() {
        diagnostics.write(FailureRecord(digg, FailurePhases.AFTER_CALLBACK, "E", null, "trace", 1))
        val model = settings(services(enabled = { _, _ -> false }, written = stored, lookup = {
            if (it == "TikTokQueries.DOUBLE_TAP") Result.failure(IllegalStateException("missing")) else gestures(it)
        }))
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, model.switch(comments, true))
        assertEquals(FeatureDisplay.LOCKED, model.switch(digg, true))
        assertTrue(stored.isEmpty())
        model.unlock(digg)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.switch(digg, true))
        assertTrue(hooks.snapshot().none { it.target == method.toString() || it.target == tap.toString() })
        assertEquals(0, searches)
    }

    @Test fun `a pending dex failure blocks edits even before the diagnostics worker writes it`() {
        val queued = mutableListOf<Runnable>()
        val model = settings(services(enabled = { _, _ -> false }, written = stored, worker = Executor { queued += it }, lookup = {
            if (it == "TikTokQueries.DOUBLE_DIGG") Result.failure(IllegalStateException("missing")) else gestures(it)
        }))
        assertTrue(diagnostics.read().isEmpty())
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, model.switch(digg, true))
        assertTrue(stored.isEmpty())
        queued.forEach(Runnable::run)
        model.refresh()
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, model.switch(digg, true))
        assertTrue(stored.isEmpty())
    }

    @Test fun `a lost cache entry never triggers a settings thread dex scan or a successful activation`() {
        val cache = mutableMapOf<String, String>()
        val model = settings(services(enabled = { _, _ -> false }, written = stored, entries = cache))
        cache.keys.removeAll { "|TikTokQueries.DOUBLE_DIGG|" in it }
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, model.switch(digg, true))
        assertEquals(0, searches)
        assertTrue(hooks.snapshot().none { it.target == method.toString() || it.target == tap.toString() })
        assertFalse(digg in lifetime.expectedFeatures())
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `a missing linked host dependency during activation cannot escape to the settings thread`() {
        val loader = object : ClassLoader(event.hostClassLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.endsWith(".CheckUpdateRequest")) throw NoClassDefFoundError("missing dependency")
                return super.loadClass(name, resolve)
            }
        }
        val model = settings(services(written = stored), event.copy(hostClassLoader = loader))
        assertEquals(FeatureDisplay.LOCKED, model.switch("DisableUpdateChecks", true))
        assertEquals(FailurePhases.INSTALL, model.state.value.failures.getValue("DisableUpdateChecks").phase)
        assertFalse(model.state.value.restartNeeded)
        assertEquals(FeatureState.ACTIVE, state().state)
    }

    @Test fun `an installation failure leaves the saved switch locked and other owners running`() {
        val model = settings(services(written = stored))
        assertEquals(FeatureDisplay.LOCKED, model.switch(comments, true))
        assertEquals(true, stored[comments])
        assertEquals(FeatureState.FAILED, manager.snapshot().single { it.id == comments }.state)
        assertFalse(comments in lifetime.expectedFeatures())
        assertFalse(model.state.value.restartNeeded)
        assertEquals(FeatureState.ACTIVE, state().state)
        val panel = FakePanel()
        backend.call(method, panel, "x")
        assertEquals(0, panel.taps)
    }

    @Test fun `descriptor identifies the scoped Douyin package`() {
        assertEquals(HostScope.TIKTOK, TikTokHostAdapter(presenter, prompts).descriptor.packageName)
        assertTrue(TikTokHostAdapter(presenter, prompts).descriptor.implemented)
    }

    @Test fun `enabled feature skips the double tap handler`() {
        register(services())
        val panel = FakePanel()
        assertEquals(FeatureState.ACTIVE, state().state)
        backend.call(method, panel, "x")
        assertEquals(0, panel.taps)
        manager.setEnabled("DisableDoubleTapDigg", false)
        backend.call(method, panel, "x")
        assertEquals(1, panel.taps)
        // Installed from the analysed cache; a launch after the analysis searches nothing.
        assertEquals(0, searches)
    }

    @Test fun `a switch stored as off leaves the feature registered but not installed`() {
        register(services(enabled = { _, _ -> false }))
        assertEquals(FeatureState.DISABLED, state().state)
        assertEquals(0, searches)
        val panel = FakePanel()
        backend.call(method, panel, "x")
        assertEquals(1, panel.taps)
    }

    @Test fun `features without a stored switch take their own default`() {
        register(services())
        val active = manager.snapshot().filter { it.state == FeatureState.ACTIVE }.map { it.id }
        assertEquals(listOf("DisableDoubleTapDigg", "SettingsVideoEntry"), active)
        assertTrue(manager.snapshot().filter { it.id in setOf("SettingsProfileEntry", "SettingsSidebarEntry") }
            .all { it.state == FeatureState.DISABLED })
        val registered = manager.snapshot().map { it.id }
        assertEquals(registered.size, registered.toSet().size)
        assertTrue(registered.containsAll(listOf(
            "DoubleTapOpenComment", "PauseOnPlaybackCompleted", "BlockForegroundPlaybackResume",
            "HideFeedAvatarFollow", "DisableUpdateChecks", "ForceHighVideoQuality",
            "KeepFeedOnReturn", "SkipSplashAd", SettingsEntry.ID,
        )))
    }

    @Test fun `a saved shortcut overrides all three legacy switches at startup`() {
        options.write(SettingsEntry.ID, "shortcut", "SettingsSidebarEntry")
        val ids = setOf("SettingsVideoEntry", "SettingsSidebarEntry", "SettingsProfileEntry")
        register(services(enabled = { id, default -> id in ids || default }))
        val shortcuts = manager.snapshot().filter { it.id in ids }
        assertEquals("SettingsSidebarEntry", shortcuts.single { it.state == FeatureState.ACTIVE }.id)
        assertEquals(2, shortcuts.count { it.state == FeatureState.DISABLED })
    }

    @Test fun `the settings entry is always attempted and fails explicitly without the host settings screen`() {
        register(services(enabled = { _, _ -> false }))
        val entry = manager.snapshot().single { it.id == SettingsEntry.ID }
        assertEquals(FeatureState.FAILED, entry.state)
        assertTrue(entry.reason!!.contains("settings Activity"))
    }

    @Test fun `every switchable feature has a label in the settings screen`() {
        register(services(enabled = { _, _ -> false }))
        val switchable = manager.snapshot().map { it.id } - SettingsEntry.ID
        assertEquals(switchable.toSet(), featureLabels.keys)
    }

    @Test fun `a query the analysis could not locate holds the features that need it before anything installs`() {
        register(services(lookup = { Result.failure(IllegalStateException("expected one method, found 0")) }))
        // The switch is on by default, yet the feature stays off and is recorded with the analysis's reason.
        assertEquals(FeatureState.DISABLED, state().state)
        val record = diagnostics.read().single { it.featureId == "DisableDoubleTapDigg" }
        assertEquals(FailurePhases.DEX_FIND, record.phase)
        assertTrue(record.message!!.contains("TikTokQueries.DOUBLE_DIGG"))
        assertTrue(record.message!!.contains("found 0"))
        val panel = FakePanel()
        backend.call(method, panel, "x")
        assertEquals(1, panel.taps)
    }

    @Test fun `only the features that need the missing query are held`() {
        register(services(lookup = { if (it == "TikTokQueries.DOUBLE_DIGG") Result.failure(IllegalStateException("gone")) else Result.success(DexMethod(method).serialize()) }))
        assertEquals(listOf("DisableDoubleTapDigg"), diagnostics.read().map { it.featureId } - SettingsEntry.ID)
        assertEquals(FeatureState.DISABLED, state().state)
    }

    private fun heldWithMissingQueries(vararg missing: String): Set<String> {
        register(services(lookup = { name ->
            if (name in missing) Result.failure(IllegalStateException("gone")) else Result.success(DexMethod(method).serialize())
        }))
        return diagnostics.read().filter { it.phase == FailurePhases.DEX_FIND }.mapTo(mutableSetOf()) { it.featureId }
    }

    @Test fun `missing queries for unused modes do not lock working alternatives`() {
        options.write("HideFeedComponents", "comment", "true")
        options.write("CommentDetails", "bookmarks", "false")
        val held = heldWithMissingQueries(
            "FeedQueries.PLAY_PROGRESS", "FeedQueries.AWEME_KIND", "OptionQueries.COUNTDOWN_TASK",
            "FeedQueries.COMPONENT_LIFECYCLE", "ShareQueries.BIND_ROWS", "DownloadQueries.COMMENT_AUDIO_CONTENT",
        )
        val independent = setOf(
            "KeepAutoplayOn", "FilterFeedVideos", "TimedClose", "HideFeedComponents",
            "CommentDetails", "CommentPanelLook", "SaveCommentEmoji",
        )
        assertEquals(emptySet<String>(), held.intersect(independent))
        assertTrue(held.containsAll(listOf("ShowVideoFields", "CheckSentComments", "SaveCommentAudio")))
    }

    @Test fun `selecting a mode that requires a missing query still locks the feature`() {
        options.write("KeepAutoplayOn", "scheme", "module")
        options.write("FilterFeedVideos", "images", "true")
        options.write("TimedClose", "scheme", "host")
        options.write("HideFeedComponents", "components", "like")
        options.write("CommentPanelLook", "background", "true")
        val held = heldWithMissingQueries(
            "FeedQueries.PLAY_PROGRESS", "FeedQueries.AWEME_KIND", "OptionQueries.COUNTDOWN_TASK",
            "FeedQueries.COMPONENT_LIFECYCLE", "ShareQueries.BIND_ROWS",
        )
        val required = setOf("KeepAutoplayOn", "FilterFeedVideos", "TimedClose", "HideFeedComponents", "CommentDetails", "CommentPanelLook")
        assertEquals(emptySet<String>(), required - held)
    }

    @Test fun `a feature with alternative queries is held only when none of them was located`() {
        val one = services(lookup = { if (it == "CommentQueries.BUTTONS_STATE") Result.failure(IllegalStateException("gone")) else Result.success(DexMethod(method).serialize()) })
        register(one)
        assertTrue(diagnostics.read().none { it.featureId == "HideCommentButtons" })
    }

    @Test fun `a feature that is already locked is not recorded again`() {
        diagnostics.write(FailureRecord("DisableDoubleTapDigg", FailurePhases.AFTER_CALLBACK, "E", null, "trace", 1))
        register(services(lookup = { Result.failure(IllegalStateException("gone")) }))
        assertEquals(1, diagnostics.read().count { it.featureId == "DisableDoubleTapDigg" })
        assertEquals(FailurePhases.AFTER_CALLBACK, diagnostics.read().single { it.featureId == "DisableDoubleTapDigg" }.phase)
    }


    @Test fun `a launch with unanalysed queries installs only the init and no Dex search runs during registration`() {
        // Unanswered choices keep the init waiting on the dialog; answered ones would start the analysis thread and race.
        bugReports = null
        register(services(pending = listOf(TikTokQueries.DOUBLE_DIGG)))
        val active = manager.snapshot().filter { it.state == FeatureState.ACTIVE }.map { it.id }
        assertEquals(listOf(TikTokHostAdapter.INIT_ID), active)
        assertEquals(FeatureState.DISABLED, state().state)
        assertFalse(manager.snapshot().any { it.id == SettingsEntry.ID })
        assertEquals(0, searches)
        assertEquals(1, presented.size)
        assertTrue(lesson.pending)
    }

    @Test fun `every template names registered features and the larger one holds the smaller`() {
        register(services())
        val registered = manager.snapshot().map { it.id }.toSet()
        for (template in featureTemplates) {
            assertTrue(template.id, template.features.isNotEmpty())
            assertEquals(template.id, emptySet<String>(), template.features - registered)
        }
        assertEquals(listOf(TEMPLATE_ESSENTIALS, TEMPLATE_RECOMMENDED), featureTemplates.map { it.id })
        assertTrue(featureTemplates[1].features.containsAll(featureTemplates[0].features))
    }

    @Test fun `the init offers the templates and a chosen one stores its switches as on`() {
        val written = LinkedHashMap<String, Boolean>()
        bugReports = null
        register(services(pending = listOf(TikTokQueries.DOUBLE_DIGG), written = written))
        val init = presented.single()
        assertEquals(featureTemplates, init.state.value.templates)
        assertTrue(written.isEmpty())
        init.setTemplate(TEMPLATE_ESSENTIALS)
        init.confirm()
        assertEquals(featureTemplates.first().features.associateWith { true }, written)
        // Continuing started the analysis on its own thread; let it finish before the test ends.
        val deadline = System.nanoTime() + 5_000_000_000
        while (init.state.value.stage !is InitStage.Restarting && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(InitStage.Restarting(searched = 1, failed = 0), init.state.value.stage)
    }

    @Test fun `the init analyses every query and the next launch installs from the cache without searching`() {
        val cache = HashMap<String, String>()
        bugReports = true
        register(services(pending = listOf(TikTokQueries.DOUBLE_DIGG), entries = cache))
        // The choices were answered before, so the analysis started on its own thread at install; wait for it.
        val init = presented.single()
        val deadline = System.nanoTime() + 5_000_000_000
        while (init.state.value.stage !is InitStage.Restarting && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(InitStage.Restarting(searched = 1, failed = 0), init.state.value.stage)
        assertEquals(1, searches)

        val next = FeatureManager("g2", DefaultHookService(FakeHookBackend(), HookFailureSink {}), Logger {})
        services(pending = listOf(TikTokQueries.DOUBLE_DIGG), entries = cache).register(HostEnvironment(event, backend.id, Logger {}), next)
        assertEquals(FeatureState.ACTIVE, next.snapshot().single { it.id == "DisableDoubleTapDigg" }.state)
        assertFalse(next.snapshot().any { it.id == TikTokHostAdapter.INIT_ID })
        assertFalse(lesson.pending)
        assertEquals(1, searches)
    }

    @Test fun `a feature with a failure record stays off until it is unlocked`() {
        diagnostics.write(FailureRecord("DisableDoubleTapDigg", FailurePhases.AFTER_CALLBACK, "E", null, "trace", 1))
        register(services())
        assertEquals(FeatureState.DISABLED, state().state)
        val panel = FakePanel()
        backend.call(method, panel, "x")
        assertEquals(1, panel.taps)
    }

    @Test fun `safe mode registers every feature but installs none`() {
        diagnostics.setSafeMode(true)
        register(services())
        assertEquals(FeatureState.DISABLED, state().state)
        assertTrue(manager.snapshot().none { it.id != SettingsEntry.ID && it.state == FeatureState.ACTIVE })
        assertEquals(0, searches)
    }

    @Test fun `a target the host build lacks is recorded as a Dex failure and locks the feature`() {
        register(services(lookup = { Result.failure(IllegalStateException("Dex query $it was not located")) }))
        assertEquals(FeatureState.DISABLED, state().state)
        val record = diagnostics.read().single { it.featureId == "DisableDoubleTapDigg" }
        assertEquals(FailurePhases.DEX_FIND, record.phase)
        assertTrue(record.stackTrace.contains("DexQueryUnavailable"))
    }

    @Test fun `missing host paths fail registration explicitly`() {
        val error = assertThrows(IllegalStateException::class.java) { register(services(), event.copy(hostPaths = null)) }
        assertTrue(error.message!!.contains("paths"))
        assertTrue(manager.snapshot().isEmpty())
    }

    @Test fun `hot reload dex cache guard registers only for debug libxposed102 main process`() {
        val envLifetime = RuntimeLifetime(HostScope.TIKTOK)
        val modernEvent = event.copy(loaderId = "libxposed102")
        FakeDexCacheExpandOpt.oneArgCalls = 0
        FakeDexCacheExpandOpt.fourArgCalls = 0
        services(
            hotReloadEnabled = true,
            dexCacheGuardTarget = FakeDexCacheExpandOpt::class.java.name,
        ).register(HostEnvironment(modernEvent, backend.id, Logger {}, envLifetime), manager)
        assertEquals(FeatureState.ACTIVE, manager.snapshot().single { it.id == HotReloadDexCacheGuard.ID }.state)
        assertTrue(HotReloadDexCacheGuard.ID in envLifetime.expectedFeatures())

        val oneArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod("expand", Int::class.javaPrimitiveType)
        val fourArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod(
            "expand",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        assertEquals(false, backend.call(oneArg, null, 4096))
        assertEquals(false, backend.call(fourArg, null, 4096, 4096, 4096, 4096))
        assertEquals(0, FakeDexCacheExpandOpt.oneArgCalls)
        assertEquals(0, FakeDexCacheExpandOpt.fourArgCalls)

        val releaseManager = FeatureManager("g-rel", DefaultHookService(FakeHookBackend(), HookFailureSink {}), Logger {})
        services(hotReloadEnabled = false).register(HostEnvironment(modernEvent, backend.id, Logger {}), releaseManager)
        assertFalse(releaseManager.snapshot().any { it.id == HotReloadDexCacheGuard.ID })

        val xp82Manager = FeatureManager("g-xp82", DefaultHookService(FakeHookBackend(), HookFailureSink {}), Logger {})
        services(hotReloadEnabled = true).register(HostEnvironment(event.copy(loaderId = "xposed82"), backend.id, Logger {}), xp82Manager)
        assertFalse(xp82Manager.snapshot().any { it.id == HotReloadDexCacheGuard.ID })

        val zygiskManager = FeatureManager("g-zygisk", DefaultHookService(FakeHookBackend(), HookFailureSink {}), Logger {})
        services(hotReloadEnabled = true).register(HostEnvironment(event.copy(loaderId = "zygisk"), backend.id, Logger {}), zygiskManager)
        assertFalse(zygiskManager.snapshot().any { it.id == HotReloadDexCacheGuard.ID })

        val childManager = FeatureManager("g-child", DefaultHookService(FakeHookBackend(), HookFailureSink {}), Logger {})
        val childEvent = modernEvent.copy(process = modernEvent.process.copy(processName = "${HostScope.TIKTOK}:push"))
        services(hotReloadEnabled = true).register(HostEnvironment(childEvent, backend.id, Logger {}), childManager)
        assertFalse(childManager.snapshot().any { it.id == HotReloadDexCacheGuard.ID })
    }

    @Test fun `safe mode does not enable or install hot reload dex cache guard`() {
        diagnostics.setSafeMode(true)
        FakeDexCacheExpandOpt.oneArgCalls = 0
        FakeDexCacheExpandOpt.fourArgCalls = 0
        val envLifetime = RuntimeLifetime(HostScope.TIKTOK)
        val modernEvent = event.copy(loaderId = "libxposed102")
        services(
            hotReloadEnabled = true,
            dexCacheGuardTarget = FakeDexCacheExpandOpt::class.java.name,
        ).register(HostEnvironment(modernEvent, backend.id, Logger {}, envLifetime), manager)

        val guardStatus = manager.snapshot().single { it.id == HotReloadDexCacheGuard.ID }
        assertEquals(FeatureState.DISABLED, guardStatus.state)
        assertFalse(HotReloadDexCacheGuard.ID in envLifetime.expectedFeatures())
        assertTrue(manager.snapshot().none { it.id != SettingsEntry.ID && it.state == FeatureState.ACTIVE })

        val oneArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod("expand", Int::class.javaPrimitiveType)
        val fourArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod(
            "expand",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        assertEquals(true, backend.call(oneArg, null, 4096))
        assertEquals(true, backend.call(fourArg, null, 4096, 4096, 4096, 4096))
        assertEquals(1, FakeDexCacheExpandOpt.oneArgCalls)
        assertEquals(1, FakeDexCacheExpandOpt.fourArgCalls)
    }

    @Test fun `missing dex cache expand opt reports guard as FAILED and keeps other features active`() {
        val envLifetime = RuntimeLifetime(HostScope.TIKTOK)
        val modernEvent = event.copy(loaderId = "libxposed102")
        services(
            hotReloadEnabled = true,
            dexCacheGuardTarget = "com.example.missing.DexCacheExpandOpt",
        ).register(HostEnvironment(modernEvent, backend.id, Logger {}, envLifetime), manager)

        val guardStatus = manager.snapshot().single { it.id == HotReloadDexCacheGuard.ID }
        assertEquals(FeatureState.FAILED, guardStatus.state)
        assertTrue(guardStatus.reason.orEmpty().contains("class_not_found"))
        assertTrue(HotReloadDexCacheGuard.ID in envLifetime.expectedFeatures())
        assertEquals(FeatureState.ACTIVE, state().state)
    }

    @Test fun `missing expand return type fails only the guard during hot reload`() {
        val target = UnlinkedExpandOpt::class.java.name
        val missing = UnlinkedExpandOpt.Result::class.java.name
        // Resolve the target in a host that lacks its return type. Only method lookup needs that type.
        val loader = object : ClassLoader(event.hostClassLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == missing) throw ClassNotFoundException(name)
                if (name != target) return super.loadClass(name, resolve)
                findLoadedClass(name)?.let { return it }
                val bytes = parent.getResourceAsStream(name.replace('.', '/') + ".class")!!.use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        val lifetime = RuntimeLifetime(HostScope.TIKTOK)
        val reload = event.copy(loaderId = "libxposed102", hostClassLoader = loader, reloading = true)
        services(hotReloadEnabled = true, dexCacheGuardTarget = target)
            .register(HostEnvironment(reload, backend.id, Logger {}, lifetime), manager)

        val guard = manager.snapshot().single { it.id == HotReloadDexCacheGuard.ID }
        assertEquals(FeatureState.FAILED, guard.state)
        assertTrue(guard.reason.orEmpty().contains(DexCacheExpandUnavailableException::class.java.simpleName))
        assertTrue(guard.reason.orEmpty().contains("NoClassDefFoundError"))
        assertTrue(guard.id in lifetime.expectedFeatures())
        assertEquals(FeatureState.ACTIVE, state().state)
    }
}
