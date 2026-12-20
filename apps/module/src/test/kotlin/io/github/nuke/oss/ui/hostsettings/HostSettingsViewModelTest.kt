package io.github.nuke.oss.ui.hostsettings

import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.diagnostics.MemoryDiagnosticsStore
import io.github.nuke.oss.app.shared.init.SetupStore
import io.github.nuke.oss.app.shared.process.ChildSettings
import io.github.nuke.oss.app.shared.process.MirrorState
import io.github.nuke.oss.app.shared.process.MirrorStatus
import io.github.nuke.oss.app.shared.process.ProcessMirror
import io.github.nuke.oss.app.shared.settings.ActivationPolicy
import io.github.nuke.oss.app.shared.settings.ConfigKind
import io.github.nuke.oss.app.shared.settings.ConversationsOption
import io.github.nuke.oss.app.shared.settings.ActivationTiming
import io.github.nuke.oss.app.shared.settings.FeatureDefault
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.FeatureHold
import io.github.nuke.oss.app.shared.settings.MultiOption
import io.github.nuke.oss.app.shared.settings.OptionStore
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.tiktok.preferenceKind
import io.github.nuke.oss.app.tiktok.settings.ShortcutSwitches
import io.github.nuke.oss.app.shared.settings.HostAccount
import io.github.nuke.oss.app.shared.settings.HostContacts
import io.github.nuke.oss.app.shared.settings.HostContactsUnavailable
import io.github.nuke.oss.app.shared.settings.HostContactList
import io.github.nuke.oss.app.shared.settings.FeatureOptions
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.MemoryConfigValues
import io.github.nuke.oss.app.shared.settings.MemoryOptionStore
import io.github.nuke.oss.app.shared.settings.ModuleConfig
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.load
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.HostSettingsSession
import io.github.nuke.oss.app.shared.settings.UiConfig
import io.github.nuke.oss.app.shared.settings.UiConfigStore
import io.github.nuke.oss.app.shared.settings.ThemeChoice
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.FeatureStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Test
import io.github.nuke.oss.app.shared.environment.EnvironmentInfo
import io.github.nuke.oss.app.shared.environment.ModuleVersion
import io.github.nuke.oss.app.shared.settings.HostFeature
import io.github.nuke.oss.app.shared.settings.OptionEntry
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class HostSettingsViewModelTest {
    private val stored = LinkedHashMap<String, Boolean>()
    private val controller = HostSettingsController(
        listOf(FeatureDefault("a", false)),
        object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = stored[featureId] ?: default
            override fun write(featureId: String, enabled: Boolean) { stored[featureId] = enabled }
        },
    ) { listOf(FeatureStatus("a", FeatureState.DISABLED)) }
    private var storedUi = UiConfig()
    private val ui = object : UiConfigStore {
        override val backgroundFile = java.io.File("unused-background")
        override fun read() = storedUi
        override fun write(config: UiConfig) { storedUi = config }
    }
    private var bugReports: Boolean? = null
    private val setup = object : SetupStore {
        override fun bugReports() = bugReports
        override fun setBugReports(enabled: Boolean) { bugReports = enabled }
    }
    private val diagnostics = MemoryDiagnosticsStore()
    private val noContacts = HostContacts { throw HostContactsUnavailable("none") }
    private val noEnvironment: (ModuleVersion) -> EnvironmentInfo = { EnvironmentInfo(emptyList()) }
    private val configValues = MemoryConfigValues()
    private val config = ModuleConfig("com.example.host", configValues, { key -> ConfigKind.BOOLEAN.takeIf { key.startsWith("enabled.") } }, forgetDex = {}) {}
    private var account: HostAccount = HostAccount.SignedIn("1", "first", listOf("https://cdn/first"))
    private val model = HostSettingsViewModel(HostSettingsSession("com.example.host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment))

    @Test fun `contact reads use the worker supplied by the host session`() {
        val thread = AtomicReference<Thread>()
        val executor = Executors.newSingleThreadExecutor { Thread(it, "test-settings-worker").also(thread::set) }
        executor.asCoroutineDispatcher().use { worker ->
            val contacts = HostContacts {
                assertSame(thread.get(), Thread.currentThread())
                HostContactList(emptyList(), emptyList())
            }
            val session = HostSettingsSession("com.example.host", controller, ui, setup, { account }, contacts,
                diagnostics, config, noEnvironment, worker = worker)
            assertEquals(HostContactList(emptyList(), emptyList()), runBlocking { HostSettingsViewModel(session).contacts() })
        }
    }

    @Test fun `the account is read at start and refreshed on return`() {
        assertEquals(account, model.state.value.account)
        account = HostAccount.Unavailable
        model.refresh()
        assertEquals(HostAccount.SignedIn("1", "first", listOf("https://cdn/first")), model.state.value.account)
        account = HostAccount.SignedOut
        model.refresh()
        assertEquals(HostAccount.SignedOut, model.state.value.account)
    }

    @Test fun `the screen starts live with the stored switches`() {
        val state = model.state.value
        assertEquals(HostSession.LIVE, state.session)
        assertEquals("com.example.host", state.host)
        assertEquals(false, state.features.single().configured)
    }

    @Test fun `the bug report choice from the init is shown and can be changed`() {
        assertEquals(null, model.state.value.bugReports)
        model.setBugReports(true)
        assertEquals(true, bugReports)
        assertEquals(true, model.state.value.bugReports)
        model.setBugReports(false)
        assertEquals(false, bugReports)
    }

    @Test fun `leaving asks for a restart only for changes made on this visit`() {
        assertFalse(model.state.value.restartNeeded)
        model.setEnabled("a", true)
        assertTrue(model.state.value.restartNeeded)
        // Switching it back leaves nothing for a restart to apply.
        model.setEnabled("a", false)
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `a change left over from an earlier visit does not ask again until something else changes`() {
        stored["a"] = true
        val reopened = HostSettingsViewModel(HostSettingsSession("com.example.host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment))
        assertFalse(reopened.state.value.restartNeeded)
        reopened.setEnabled("a", false)
        assertFalse(reopened.state.value.restartNeeded)
        reopened.setEnabled("a", true)
        assertFalse(reopened.state.value.restartNeeded)
    }

    @Test fun `an option saved with a value other than the running one is waiting for a restart`() {
        val minutes = NumberOption("minutes", default = 10, min = 1, max = 120)
        val waiting = HostFeature("a", true, FeatureState.ACTIVE, options = listOf(OptionEntry(minutes, 30L, 10L)))
        val settled = HostFeature("a", true, FeatureState.ACTIVE, options = listOf(OptionEntry(minutes, 10L, 10L)))
        assertEquals(setOf("a"), restartPending(listOf(waiting)).keys)
        assertEquals(emptySet<String>(), restartPending(listOf(settled)).keys)
        assertEquals(setOf("a"), restartPending(listOf(HostFeature("a", false, FeatureState.ACTIVE))).keys)
        assertEquals(setOf("a"), restartPending(listOf(HostFeature("a", true, FeatureState.DISABLED))).keys)
        assertEquals(emptySet<String>(), restartPending(listOf(HostFeature("a", true, FeatureState.ACTIVE))).keys)
    }

    @Test fun `a disabled preset and a locked feature never request a restart`() {
        val preset = HostFeature("a", false, FeatureState.DISABLED, options = listOf(
            OptionEntry(NumberOption("n", 1, 0, 10), 2L, 1L),
        ))
        assertFalse(HostSettingsUiState("host", listOf(preset), HostSession.LIVE).restartNeeded)
        diagnostics.write(FailureRecord("a", FailurePhases.DEX_FIND, "E", null, "t", 1))
        model.refresh()
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, model.state.value.features.single().display())
        model.setEnabled("a", true)
        assertEquals(ConfigNotice.Blocked, model.state.value.configNotice)
        assertFalse(model.state.value.restartNeeded)
        assertTrue(stored.isEmpty())
        diagnostics.write(FailureRecord("a", FailurePhases.INSTALL, "E", null, "t", 2))
        model.refresh()
        assertEquals(FeatureDisplay.LOCKED, model.state.value.features.single().display())
        model.unlock("a")
        model.setEnabled("a", true)
        assertTrue(model.state.value.restartNeeded)
        model.setSafeMode(true)
        assertEquals(FeatureDisplay.SAFE_MODE, model.state.value.features.single().display())
        assertFalse(model.state.value.restartNeeded)
    }

    @Test fun `changing a pending value on a later visit asks only about the new value`() {
        val minutes = NumberOption("minutes", 10, 1, 120)
        val options = MemoryOptionStore()
        val controller = HostSettingsController(
            listOf(FeatureDefault("a", true)),
            object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = default
                override fun write(featureId: String, enabled: Boolean) = error("unexpected switch")
            },
            listOf(FeatureOptions("a", listOf(minutes), options.load("a", listOf(minutes)))), options,
        ) { listOf(FeatureStatus("a", FeatureState.ACTIVE)) }
        val session = HostSettingsSession("host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment)
        HostSettingsViewModel(session).setOptions("a", mapOf("minutes" to 30L))
        val visit = HostSettingsViewModel(session)
        assertFalse(visit.state.value.restartNeeded)
        visit.setOptions("a", mapOf("minutes" to 45L))
        assertTrue(visit.state.value.restartNeeded)
        visit.setOptions("a", mapOf("minutes" to 30L))
        assertFalse(visit.state.value.restartNeeded)
        visit.setOptions("a", mapOf("minutes" to 10L))
        assertFalse(visit.state.value.restartNeeded)
    }

    @Test fun `a toggle is stored and shown at once`() {
        model.setEnabled("a", true)
        assertEquals(mapOf("a" to true), stored)
        assertEquals(true, model.state.value.features.single().configured)
    }

    @Test fun `a disabled option change is stored without a running value`() {
        val minutes = NumberOption("minutes", default = 10, min = 1, max = 120)
        val options = MemoryOptionStore()
        val configurable = HostSettingsViewModel(HostSettingsSession("com.example.host", HostSettingsController(
            listOf(FeatureDefault("a", false)),
            object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = default
                override fun write(featureId: String, enabled: Boolean) {}
            },
            listOf(FeatureOptions("a", listOf(minutes), options.load("a", listOf(minutes)))), options,
        ) { listOf(FeatureStatus("a", FeatureState.DISABLED)) }, ui, setup, { HostAccount.Unavailable }, noContacts, diagnostics, config, noEnvironment))
        configurable.setOptions("a", mapOf("minutes" to 30L))
        configurable.setOptions("a", mapOf("missing" to 1L))
        configurable.setOptions("a", mapOf("minutes" to "soon"))
        val entry = configurable.state.value.features.single().options.single()
        assertEquals(30L, entry.saved)
        assertFalse(entry.pending)
        assertEquals(null, entry.running)
        assertFalse(configurable.state.value.restartNeeded)
        assertEquals("30", options.stored["a/minutes"])
        HostSettingsViewModel(null).setOptions("a", mapOf("minutes" to 5L))
    }

    @Test fun `an invalid option rejects the entire draft before a single publication`() {
        val minutes = NumberOption("minutes", default = 10, min = 1, max = 120)
        val chats = ConversationsOption("chats")
        val options = MemoryOptionStore()
        val configurable = HostSettingsViewModel(HostSettingsSession("com.example.host", HostSettingsController(
            listOf(FeatureDefault("a", false)),
            object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = default
                override fun write(featureId: String, enabled: Boolean) {}
            },
            listOf(FeatureOptions("a", listOf(minutes, chats), options.load("a", listOf(minutes, chats)))), options,
        ) { listOf(FeatureStatus("a", FeatureState.DISABLED)) }, ui, setup, { HostAccount.Unavailable }, noContacts, diagnostics, config, noEnvironment))
        val changes = mapOf("minutes" to 30L, "chats" to listOf("7000", "0:1:1:2"))
        assertFalse(configurable.setOptions("a", changes + ("missing" to 1L)))
        assertEquals(ConfigNotice.InvalidOptions, configurable.state.value.configNotice)
        assertTrue(options.stored.isEmpty())
        assertTrue(configurable.setOptions("a", changes))
        assertEquals(1L, configurable.state.value.features.single().revision)
        assertEquals(null, configurable.state.value.configNotice)
        val saved = configurable.state.value.features.single().options.associate { it.option.key to it.saved }
        assertEquals(mapOf("minutes" to 30L, "chats" to listOf("7000", "0:1:1:2")), saved)
        assertEquals("7000\n0:1:1:2", options.stored["a/chats"])
    }

    @Test fun `contacts are unavailable without a session`() {
        val error = assertThrows(HostContactsUnavailable::class.java) { runBlocking { HostSettingsViewModel(null).contacts() } }
        assertEquals("No session", error.message)
    }

    @Test fun `failures shown at start are unlocked one by one`() {
        diagnostics.write(FailureRecord("a", FailurePhases.INSTALL, "E", null, "t", 1))
        diagnostics.write(FailureRecord("b", FailurePhases.DEX_FIND, "E", null, "t", 2))
        val fresh = HostSettingsViewModel(HostSettingsSession("com.example.host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment))
        assertEquals(setOf("a", "b"), fresh.state.value.failures.keys)
        fresh.unlock("a")
        assertEquals(setOf("b"), fresh.state.value.failures.keys)
        assertEquals(setOf("b"), diagnostics.stored.keys)
    }

    @Test fun `a whole file import publishes shared defaults and a failed cleanup preserves preferences`() {
        val directory = kotlin.io.path.createTempDirectory("settings-import").toFile()
        val file = directory.resolve("mirror")
        val mirror = ProcessMirror(file)
        val children = ChildSettings(mirror) {}
        val switches = object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = configValues.all()["enabled.$featureId"] as? Boolean ?: default
            override fun write(featureId: String, enabled: Boolean) = configValues.put("enabled.$featureId", enabled)
        }
        val feature = FeatureDefault("a", false, ActivationPolicy(ActivationTiming.NEW_PROCESS))
        val settings = HostSettingsController(listOf(feature), switches, children = children) {
            listOf(FeatureStatus("a", FeatureState.DISABLED))
        }
        children.start(mapOf("key" to "value")) { outcomes ->
            MirrorState("build", mapOf("a" to switches.read("a", false)), false, emptySet(), outcomes)
        }
        val session = HostSettingsSession("host", settings, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment)
        val model = HostSettingsViewModel(session)
        val defaults = config.export()
        model.setEnabled("a", true)
        val enabled = config.export()
        assertEquals(0, session.importConfig(defaults))
        assertEquals(false, mirror.read("build")?.switches?.get("a"))
        assertEquals(1, session.importConfig(enabled))
        model.refresh()
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, model.state.value.features.single().display())
        assertEquals(MirrorStatus.WRITTEN, model.state.value.features.single().mirror)
        assertEquals(true, mirror.read("build")?.switches?.get("a"))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        val blocker = file.resolve("blocker").apply { writeText("test") }
        assertFalse(model.cleanConfig())
        assertEquals(ConfigNotice.CleanFailed, model.state.value.configNotice)
        assertEquals(enabled, config.export())
        assertTrue(blocker.delete())
        assertTrue(model.cleanConfig())
        assertFalse(file.exists())
        assertEquals(defaults, config.export())
        directory.delete()
    }

    @Test fun `cleaning the configuration empties the store`() {
        configValues.put("enabled.a", true)
        configValues.put("failure.a", "record")
        model.cleanConfig()
        assertTrue(configValues.all().isEmpty())
    }

    @Test fun `the failure export is offered only when something failed`() {
        assertFalse(model.hasFailures())
        model.noFailures()
        assertEquals(ConfigNotice.NoFailures, model.state.value.configNotice)
        model.dismissConfigNotice()
        diagnostics.write(FailureRecord("a", FailurePhases.AFTER_CALLBACK, "E", "boom", "t", 3))
        assertTrue(model.hasFailures())
    }

    @Test fun `a failure recorded while the screen was away shows on return`() {
        assertTrue(model.state.value.failures.isEmpty())
        diagnostics.write(FailureRecord("a", FailurePhases.AFTER_CALLBACK, "E", "boom", "t", 3))
        model.refresh()
        assertEquals("boom", model.state.value.failures.getValue("a").message)
    }

    @Test fun `safe mode is stored and shown`() {
        assertEquals(false, model.state.value.safeMode)
        model.setSafeMode(true)
        assertEquals(true, diagnostics.safeMode())
        assertEquals(true, model.state.value.safeMode)
    }

    @Test fun `an unknown feature changes nothing`() {
        model.setEnabled("missing", true)
        assertTrue(stored.isEmpty())
        assertEquals(1, model.state.value.features.size)
    }

    @Test fun `a launch without a session is unavailable and ignores toggles`() {
        val lost = HostSettingsViewModel(null)
        lost.setEnabled("a", true)
        assertEquals(HostSession.UNAVAILABLE, lost.state.value.session)
        assertTrue(lost.state.value.features.isEmpty())
        assertTrue(stored.isEmpty())
    }

    @Test fun `the appearance is stored and shown at once`() {
        val dark = UiConfig(ThemeChoice.DARK, accent = "#14B8A6", clickHaptic = true)
        model.setUi(dark)
        assertEquals(dark, storedUi)
        assertEquals(dark, model.state.value.ui)
    }

    @Test fun `a screen restored without a session keeps the default appearance and stores nothing`() {
        val lost = HostSettingsViewModel(null)
        lost.setUi(UiConfig(ThemeChoice.DARK))
        assertEquals(UiConfig(), lost.state.value.ui)
        assertEquals(UiConfig(), storedUi)
    }

    @Test fun `only new pending values count and blocked or applying changes do not`() {
        val original = HostFeature("a", true, FeatureState.ACTIVE, options = listOf(
            OptionEntry(NumberOption("one", 1, 0, 10), 2L, 1L),
            OptionEntry(NumberOption("two", 1, 0, 10), 3L, 1L),
        ))
        val previous = listOf(original, HostFeature("b", true, FeatureState.DISABLED))
        val state = HostSettingsUiState("host", previous, HostSession.LIVE, restartBaseline = restartPending(previous))
        val reverted = original.copy(options = listOf(original.options.first().copy(saved = 1L), original.options.last()))
        assertFalse(state.copy(features = listOf(reverted)).restartNeeded)
        val changed = reverted.copy(options = listOf(reverted.options.first(), reverted.options.last().copy(saved = 4L)))
        assertEquals(listOf(changed), state.copy(features = listOf(changed, previous.last())).restartChanges)
        val noRestart = listOf(
            changed.copy(hold = FeatureHold.APPLY_FAILED), original.copy(state = FeatureState.INSTALLING),
            original.copy(state = FeatureState.FAILED), original.copy(hold = FeatureHold.MISSING_ADAPTATION),
            HostFeature("c", true, FeatureState.ACTIVE, timing = ActivationTiming.REBIND),
            HostFeature("d", true, FeatureState.ACTIVE, timing = ActivationTiming.NEXT_EVENT),
        )
        assertTrue(restartPending(noRestart).isEmpty())
    }

    @Test fun `old imports preserve empty options and one shortcut with a shared revision across visits`() {
        val video = "SettingsVideoEntry"
        val sidebar = "SettingsSidebarEntry"
        val profile = "SettingsProfileEntry"
        val ids = listOf(video, sidebar, profile)
        val options = object : OptionStore {
            override fun read(featureId: String, key: String) = configValues.string("option.$featureId.$key")
            override fun write(featureId: String, key: String, value: String) = configValues.put("option.$featureId.$key", value)
            override fun remove(featureId: String, key: String) = configValues.remove("option.$featureId.$key")
        }
        val switches = ShortcutSwitches(object : FeatureSwitches {
            override fun read(featureId: String, default: Boolean) = configValues.all()["enabled.$featureId"] as? Boolean ?: default
            override fun write(featureId: String, enabled: Boolean) = configValues.put("enabled.$featureId", enabled)
        }, options)
        val declarations = listOf(MultiOption("hidden", listOf("x"), setOf("x")))
        val all = ids + "a"
        val controller = HostSettingsController(
            all.map { FeatureDefault(it, it == video || it == "a") }, switches,
            listOf(FeatureOptions("a", declarations, options.load("a", declarations))), options,
        ) { all.map { FeatureStatus(it, if (it == video || it == "a") FeatureState.ACTIVE else FeatureState.DISABLED) } }
        val config = ModuleConfig("host", configValues, ::preferenceKind, {}, ShortcutSwitches::normalizeConfig) {}
        val session = HostSettingsSession("host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment)
        val first = HostSettingsViewModel(session)
        val old = """{"format":"io.github.nuke.oss.config","host":"host","version":1,"values":{
            "enabled.$video":false,"enabled.$profile":true,"enabled.$sidebar":true,"option.a.hidden":""
        }}"""
        assertEquals(2, session.importConfig(old))
        first.refresh()
        assertEquals(listOf(sidebar, "a"), first.state.value.restartChanges.map { it.id })
        val option = first.state.value.features.last().options.single()
        assertEquals(emptySet<String>(), option.saved)
        assertEquals(setOf("x"), option.running)
        val next = HostSettingsViewModel(session)
        assertFalse(next.state.value.restartNeeded)
        next.setEnabled(profile, true)
        val rows = next.state.value.features.filter { it.id in ids }
        assertEquals(profile, rows.single { it.configured }.id)
        assertEquals(1, rows.map { it.revision }.distinct().size)
        assertEquals(listOf(profile), next.state.value.restartChanges.map { it.id })
        next.setEnabled(video, true)
        assertFalse(next.state.value.restartNeeded)
        assertFalse(config.export().contains("enabled.Settings"))
    }

    @Test fun `a failure recorded during a save reaches the row and debug state in the same update`() {
        val controller = HostSettingsController(
            listOf(FeatureDefault("a", false)),
            object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = stored[featureId] ?: default
                override fun write(featureId: String, enabled: Boolean) {
                    stored[featureId] = enabled
                    diagnostics.write(FailureRecord(featureId, FailurePhases.INSTALL, "E", null, "t", 1))
                }
            },
        ) { listOf(FeatureStatus("a", FeatureState.DISABLED)) }
        val model = HostSettingsViewModel(HostSettingsSession("host", controller, ui, setup, { account }, noContacts, diagnostics, config, noEnvironment))
        model.setEnabled("a", true)
        val state = model.state.value
        assertTrue(state.features.single().configured)
        assertEquals(FeatureDisplay.LOCKED, state.features.single().display())
        assertEquals(setOf("a"), state.failures.keys)
        assertFalse(state.restartNeeded)
    }
}
