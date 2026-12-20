package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.feature.LiveRule
import io.fastkv.FastKV
import io.github.nuke.oss.app.shared.init.ManualRescan
import io.github.nuke.oss.app.shared.settings.load
import io.github.nuke.oss.app.shared.activity.AndroidForeground
import io.github.nuke.oss.app.shared.activity.HostPrompts
import io.github.nuke.oss.app.shared.activity.HostPromptsFactory
import io.github.nuke.oss.app.shared.activity.AndroidSystemBars
import io.github.nuke.oss.app.shared.activity.WindowBars
import io.github.nuke.oss.app.shared.activity.mainThreadScheduler
import io.github.nuke.oss.app.shared.activity.processExit
import io.github.nuke.oss.app.shared.dex.DexKitSearch
import io.github.nuke.oss.app.shared.diagnostics.DiagnosticsStore
import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.diagnostics.FailureRecorder
import io.github.nuke.oss.app.shared.diagnostics.diagnosticsWorker
import io.github.nuke.oss.app.shared.dex.DexCache
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.DexSearch
import io.github.nuke.oss.app.shared.dex.DexQueryUnavailable
import io.github.nuke.oss.app.shared.process.MirrorState
import io.github.nuke.oss.app.shared.process.ProcessMirror
import io.github.nuke.oss.app.shared.registry.HostProcess
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.script.AndroidScriptUi
import io.github.nuke.oss.app.shared.script.KeyedScriptStates
import io.github.nuke.oss.app.shared.script.ScriptManifest
import io.github.nuke.oss.app.tiktok.feature.navigation.HideHomeTabs
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.app.tiktok.script.DouyinAccountModule
import io.github.nuke.oss.app.tiktok.script.DouyinImModule
import io.github.nuke.oss.app.tiktok.sdk.chat.HostContentSender
import io.github.nuke.oss.app.tiktok.sdk.contact.DouyinAccountReader
import io.github.nuke.oss.app.tiktok.settings.SettingsProfileEntry
import io.github.nuke.oss.app.tiktok.settings.SettingsVideoEntry
import io.github.nuke.oss.script.module.FsModule
import io.github.nuke.oss.script.module.HttpModule
import io.github.nuke.oss.script.module.UiModule
import io.github.nuke.oss.app.shared.script.ScriptHold
import io.github.nuke.oss.app.shared.script.ScriptLogs
import io.github.nuke.oss.app.shared.script.ScriptRepository
import io.github.nuke.oss.app.shared.script.ScriptRuntime
import io.github.nuke.oss.app.shared.script.ScriptStateStore
import io.github.nuke.oss.script.SCRIPT_API_VERSION
import io.github.nuke.oss.script.ScriptEngine
import io.github.nuke.oss.app.shared.dex.FastKvDexCache
import io.github.nuke.oss.app.shared.init.HostInit
import io.github.nuke.oss.app.shared.init.InitPresenter
import io.github.nuke.oss.app.shared.init.SetupStore
import io.github.nuke.oss.app.shared.settings.ConfigKind
import io.github.nuke.oss.app.shared.settings.ConfigValues
import io.github.nuke.oss.app.shared.settings.ActivationResult
import io.github.nuke.oss.app.shared.settings.FeatureActivationCoordinator
import io.github.nuke.oss.app.shared.settings.FeatureActivity
import io.github.nuke.oss.app.shared.settings.FeatureDefault
import io.github.nuke.oss.app.shared.settings.FeatureHold
import io.github.nuke.oss.app.shared.settings.FeatureMemory
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.McpConsole
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.MediaCategory
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.ModuleConfig
import io.github.nuke.oss.app.shared.settings.Option
import io.github.nuke.oss.app.shared.settings.OptionRegistry
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.OptionStore
import io.github.nuke.oss.app.shared.settings.SettingsWriteException
import io.github.nuke.oss.app.shared.settings.PetConsole
import io.github.nuke.oss.app.shared.settings.ProtocolConsole
import io.github.nuke.oss.app.shared.settings.UiAppearance
import io.github.nuke.oss.app.shared.settings.UiConfig
import io.github.nuke.oss.app.shared.settings.UiConfigStore
import io.github.nuke.oss.app.shared.settings.UiConfigValues
import io.github.nuke.oss.app.shared.settings.ValuesUiConfigStore
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.protocol.PacketHost
import io.github.nuke.oss.app.tiktok.feature.chat.streak.AutoStreak
import io.github.nuke.oss.app.tiktok.feature.comment.CustomCommentStyle
import io.github.nuke.oss.app.tiktok.injector.AndroidAuthorRow
import io.github.nuke.oss.app.tiktok.injector.AndroidBottomInfoLabels
import io.github.nuke.oss.app.tiktok.injector.AndroidChatSwipe
import io.github.nuke.oss.app.shared.activity.AndroidFilePicker
import io.github.nuke.oss.app.shared.media.SilkAudioConverter
import io.github.nuke.oss.app.tiktok.injector.AndroidCommentPanelStyle
import io.github.nuke.oss.app.tiktok.injector.AndroidCommentPages
import io.github.nuke.oss.app.tiktok.injector.AndroidCommentDetailsRow
import io.github.nuke.oss.app.tiktok.injector.AndroidRecallMarks
import io.github.nuke.oss.app.tiktok.injector.AndroidCleanScreen
import io.github.nuke.oss.app.tiktok.injector.AndroidCommentButtons
import io.github.nuke.oss.app.tiktok.injector.AndroidCoverDecorator
import io.github.nuke.oss.app.tiktok.injector.AndroidDanmakuMenu
import io.github.nuke.oss.app.tiktok.injector.AndroidAutoPlayButton
import io.github.nuke.oss.app.tiktok.injector.AndroidDislikeButton
import io.github.nuke.oss.app.tiktok.injector.AndroidMessageTimeLabels
import io.github.nuke.oss.app.tiktok.injector.AndroidOpacityScreen
import io.github.nuke.oss.app.tiktok.injector.FeedAlphas
import io.github.nuke.oss.app.tiktok.injector.AndroidProgressLabel
import io.github.nuke.oss.app.tiktok.injector.AndroidRepeatMarks
import io.github.nuke.oss.app.tiktok.injector.AndroidFriendPrefixes
import io.github.nuke.oss.app.tiktok.injector.AndroidSharePanelEntries
import io.github.nuke.oss.app.tiktok.injector.AndroidRecallNotice
import io.github.nuke.oss.app.tiktok.injector.AndroidMiniApps
import io.github.nuke.oss.app.tiktok.injector.AndroidPickerViews
import io.github.nuke.oss.app.tiktok.injector.AndroidAvatarPreviews
import io.github.nuke.oss.app.tiktok.injector.AndroidLocationLabels
import io.github.nuke.oss.app.tiktok.injector.AndroidTextCopier
import io.github.nuke.oss.app.tiktok.injector.AndroidMediaFiles
import io.github.nuke.oss.app.tiktok.injector.AndroidNotificationPermission
import io.github.nuke.oss.app.tiktok.injector.AndroidTabMenu
import io.github.nuke.oss.app.tiktok.injector.AndroidModuleStrings
import io.github.nuke.oss.app.tiktok.settings.EntryLesson
import io.github.nuke.oss.app.tiktok.settings.SettingsEntry
import io.github.nuke.oss.app.tiktok.settings.ShortcutSwitches
import io.github.nuke.oss.assembly.HostScope
import io.github.nuke.oss.common.releaseThreadFactory
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.HostDescriptor
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.runtime.*
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import io.github.nuke.oss.app.shared.environment.EnvironmentCollector
import io.github.nuke.oss.app.shared.environment.ProcessFacts

// What the adapter needs from the host's private storage: Dex lookups, per-feature switches, options and memory, the
// screen appearance, the first-launch choices and the diagnostics. The resolver's catalog is every Dex query the init analyses.
internal class TikTokServices(
    val resolver: DexResolver,
    val switches: FeatureSwitches,
    val ui: UiConfigStore,
    val options: OptionStore,
    val memory: FeatureMemory,
    val setup: SetupStore,
    val diagnostics: DiagnosticsStore,
    val config: ModuleConfig,
    val streakDirectory: File,
    val mirror: ProcessMirror,
    val scope: String,
    val scriptRoot: File,
    val scriptStates: ScriptStateStore,
    val directories: MediaDirectories? = null,
)

// Hooks only the Douyin main process. Features install lazily through FeatureManager, so a failed Dex lookup
// leaves that feature FAILED without blocking the others.
class TikTokHostAdapter internal constructor(
    private val services: (HostPaths, RuntimeLifetime) -> TikTokServices,
    private val presenter: (BuildIdentity, Logger) -> InitPresenter,
    private val prompts: HostPromptsFactory,
    private val diagnosticsWorker: Executor? = null,
    private val hotReloadEnabled: Boolean = false,
    private val dexCacheGuardTarget: String = HotReloadDexCacheGuard.TARGET_CLASS,
) : HostAdapter {
    internal constructor(presenter: (BuildIdentity, Logger) -> InitPresenter, prompts: HostPromptsFactory) : this(
        ::hostServices,
        presenter,
        prompts,
        hotReloadEnabled = io.github.nuke.oss.BuildConfig.DEBUG,
    )

    override val descriptor = HostDescriptor("tiktok", HostScope.TIKTOK, implemented = true)

    override fun register(environment: HostEnvironment, manager: FeatureManager) {
        val paths = checkNotNull(environment.event.hostPaths) { "The TikTok host needs the host data and APK paths" }
        val process = HostScope.processOf(environment.event.process.packageName, environment.event.process.processName)
        if (process != HostProcess.MAIN) return registerChild(environment, manager, paths, checkNotNull(process) { "The process is outside the host scope" })
        registerMain(environment, manager, paths)
    }

    internal fun registerMain(environment: HostEnvironment, manager: FeatureManager, paths: HostPaths): HostSettingsController? {
        val host = services(paths, environment.lifetime)
        val worker = diagnosticsWorker ?: diagnosticsWorker(environment.lifetime)
        (host.switches as? MirroredSwitches)?.onFailure = { environment.logger.log("process_mirror_failed ${it.javaClass.simpleName}") }
        val loader = environment.event.hostClassLoader
        // Failures are recorded from here on. A feature with a record stays off until it is unlocked on the debug
        // page, and safe mode keeps every feature off; both still register, so the settings list and status show them.
        val recorder = FailureRecorder(
            host.diagnostics, setOf(SettingsEntry.ID, INIT_ID, HotReloadDexCacheGuard.ID), manager, environment.logger, worker,
        )
        manager.failureSink = recorder
        val locked = recorder.locked()
        val safeMode = host.diagnostics.safeMode()
        if (safeMode || locked.isNotEmpty()) environment.logger.log("features_held safe_mode=$safeMode locked=${locked.size}")
        // Register the initial options once. Live candidates receive the entire validated draft instead.
        val switches = ShortcutSwitches(host.switches, host.options)
        val optionRegistry = OptionRegistry(host.options)
        // Read all switches at registration. The matching settings screen uses the same defaults.
        fun servicesFor(values: (String, List<Option>) -> OptionValues) = featureServices(
            environment, loader, host.resolver, values, host.memory, host.streakDirectory,
            { id -> prompts.create(id, environment.event.build, environment.logger) { UiAppearance(host.ui).read() } },
            directories = host.directories,
        )
        val services = servicesFor(optionRegistry::values)
        val features = generatedHookEntries.filter { HostProcess.MAIN in it.processes }
            .flatMap { entry -> entry.create(services).map { Built(it, entry.enabledByDefault, entry) } }
        val pending = host.resolver.pending()
        environment.lifetime.pendingAdaptation = pending.size
        if (pending.isNotEmpty()) {
            EntryLesson(host.memory).preparing(host.setup.bugReports() == null)
            // A new host or module build: like NukeCore, install nothing this launch and let the init ask its choices,
            // analyse every query and restart the host. The features are registered so their state is still reported.
            for ((feature, _) in features) manager.register(feature)
            val init = HostInit(
                INIT_ID, host.ui, host.setup,
                analyze = { progress -> host.resolver.analyze(progress) },
                presenter = presenter(environment.event.build, environment.logger),
                logger = environment.logger,
                // Only features this build registers in the main process, so a template never stores a stray switch.
                templates = featureTemplates.map { template ->
                    template.copy(features = template.features.filterTo(LinkedHashSet()) { id -> features.any { it.feature.id == id } })
                },
                enable = { id -> switches.write(id, true) },
                lifetime = environment.lifetime,
            )
            manager.register(init)
            environment.lifetime.expect(INIT_ID)
            environment.logger.log("feature=$INIT_ID init_pending queries=${pending.size}")
            manager.setEnabled(INIT_ID, true)
            return null
        }
        val held = locked + holdUnlocated(features, host.resolver, recorder, locked, environment.logger)
        if (hotReloadEnabled && environment.event.loaderId == "libxposed102") {
            val guard = HotReloadDexCacheGuard(loader, environment.logger, dexCacheGuardTarget)
            manager.register(guard)
            if (!safeMode) {
                environment.lifetime.expect(guard.id)
                manager.setEnabled(guard.id, true)
            }
        }
        lateinit var coordinator: FeatureActivationCoordinator
        val tasks = features.mapNotNull { it.feature as? TaskFeature }.associate { task ->
            task.id to TaskBinding(task, environment.lifetime, { coordinator.changed() })
        }
        val byId = features.associateBy { it.feature.id }
        coordinator = FeatureActivationCoordinator(pendingHold = { id ->
            when (recorder.pendingPhase(id)) {
                null -> services.settings.hold(id) ?: tasks[id]?.feature?.work?.let { if (it.active) it.hold else null }
                FailurePhases.DEX_FIND -> FeatureHold.MISSING_ADAPTATION
                else -> FeatureHold.LOCKED
            }
        }) { change ->
            if (safeMode || change.id in held) return@FeatureActivationCoordinator ActivationResult.RESTART
            if (change.onlyPresets()) return@FeatureActivationCoordinator ActivationResult.PRESET
            val built = byId.getValue(change.id)
            val saved = change.saved
            val original = built.feature
            val current = { change.isCurrent() && !host.diagnostics.safeMode() && !recorder.hasReported(change.id) }
            val state = try {
                if (change.id in ShortcutSwitches.ids) {
                    return@FeatureActivationCoordinator if (services.settings.select(original, manager, change.isCurrent, current))
                        ActivationResult.APPLIED else ActivationResult.FAILED
                }
                tasks[change.id]?.let { task ->
                    return@FeatureActivationCoordinator task.apply(manager, change, current) {
                        // Keep the MCP console and its lifetime participant stable across listener restarts.
                        val next = if (original is McpConsole) original else built.entry.create(services.copy(options = { id, _ ->
                            check(id == change.id)
                            checkNotNull(saved)
                        })).single { it.id == change.id }
                        (next as TaskFeature).takeUnless { it is UsesDexQueries && !host.resolver.ready(it) }
                    }
                }
                val editPlayback = change.enabled && change.running != null && change.id == KeepAutoPlayOn.ID &&
                    change.changedKeys.all { it == KeepAutoPlayOn.LIVE_SECONDS || it == KeepAutoPlayOn.IMAGES_SECONDS || it == KeepAutoPlayOn.REMEMBER }
                if (change.enabled && !editPlayback && (saved != null || change.id in freshBindings) && original !is LiveRule) {
                    // A new binding gets its own UI, prompts and pending tasks. Shared observations
                    // survive a policy edit, but only this ID installs any subscriptions.
                    val candidate = built.entry.create(services.copy(options = { id, _ ->
                        check(id == change.id) { "Unexpected sibling options for $id" }
                        checkNotNull(saved)
                    })).single { it.id == change.id }
                    if (candidate is UsesDexQueries && !host.resolver.ready(candidate)) {
                        return@FeatureActivationCoordinator ActivationResult.MISSING_TARGET
                    }
                    val applied = manager.replace(candidate, current)
                    return@FeatureActivationCoordinator if (applied) ActivationResult.APPLIED else ActivationResult.FAILED
                }
                if (change.enabled && !editPlayback && original is UsesDexQueries && !host.resolver.ready(original)) {
                    if (saved != null) return@FeatureActivationCoordinator ActivationResult.MISSING_TARGET
                    recorder.report(change.id, FailurePhase.INSTALL, DexQueryUnavailable("Missing cached adaptation for ${change.id}"))
                    return@FeatureActivationCoordinator ActivationResult.RESTART
                }
                var allowed = false
                val status = manager.setEnabled(change.id, change.enabled) {
                    if (!current()) return@setEnabled false
                    allowed = true
                    if (editPlayback) checkNotNull(services.autoPlayState.update).invoke(checkNotNull(saved))
                    if (change.enabled && original is LiveRule) original.update(checkNotNull(saved))
                    true
                }
                if (!allowed) return@FeatureActivationCoordinator ActivationResult.RESTART
                if (status.state == FeatureState.DISABLED && change.id == KeepAutoPlayOn.ID) services.autoPlayState.manual = null
                status.state
            } catch (failure: LinkageError) {
                environment.logger.log("feature=${change.id} activation_failed ${failure.javaClass.simpleName}")
                return@FeatureActivationCoordinator ActivationResult.FAILED
            } catch (failure: Exception) {
                environment.logger.log("feature=${change.id} activation_failed ${failure.javaClass.simpleName}")
                return@FeatureActivationCoordinator ActivationResult.FAILED
            }
            val requested = if (change.enabled) FeatureState.ACTIVE else FeatureState.DISABLED
            when {
                state == requested -> ActivationResult.APPLIED
                state == FeatureState.FAILED -> ActivationResult.FAILED
                else -> ActivationResult.RESTART
            }
        }
        for ((feature, default) in features) {
            manager.register(tasks[feature.id] ?: feature)
            val enabled = !safeMode && switches.read(feature.id, default)
            if (enabled) environment.lifetime.expect(feature.id)
            if (!enabled || feature.id in held) continue
            // Install the initial selection only. Hook callbacks never touch the settings store.
            manager.setEnabled(feature.id, true)
        }
        // A saved long press cannot bind when the profile tab was removed at startup.
        // Keep a reachable shortcut without rewriting the user's selection.
        val active = manager.snapshot().filter { it.state == FeatureState.ACTIVE }.map { it.id }
        if (SettingsProfileEntry.ID in active && HideHomeTabs.BOTTOM_ID in active && SettingsVideoEntry.ID !in held &&
            "homepage_profile" in optionRegistry.features().single { it.featureId == HideHomeTabs.BOTTOM_ID }.initial.multi(HideHomeTabs.HIDDEN)
        ) {
            if (manager.setEnabled(SettingsVideoEntry.ID, true).state == FeatureState.ACTIVE) {
                services.settings.select(features.single { it.feature.id == SettingsProfileEntry.ID }.feature, manager, { true })
            }
        }
        writeMirror(environment, host, features, safeMode, held)
        val scripts = registerScripts(environment, manager, host, loader, paths, safeMode, locked, worker)
        val collector = EnvironmentCollector(
            environment.event.loaderId, environment.event.framework,
            ProcessFacts(environment.event.process.processName, environment.event.process.pid),
            environment.event.build,
        ) { host.resolver.status() }
        // The entry is how switches get changed, so it is always on and not itself switchable.
        val controller = HostSettingsController(
            features.map { (feature, default, entry) -> FeatureDefault(feature.id, default, activationPolicy(feature.id, entry.processes)) },
            switches, optionRegistry.features(), host.options, coordinator, validate = ::validateSettings, snapshot = manager::snapshot,
        )
        // The streak journal is the only activity record a feature keeps so far.
        val streakAccount = CustomCommentStyle.accountUserId(loader)
        val activity = FeatureActivity { id -> if (id == AutoStreak.ID) AutoStreak.history(host.streakDirectory, streakAccount()) else emptyList() }
        val protocol = { tasks["CustomProtocolSender"]?.feature as? ProtocolConsole }
        val pets = tasks["AutoPetFeed"]?.let { binding -> PetConsole { uid -> (binding.feature as PetConsole).foods(uid) } }
        val mcp = features.map { it.feature }.filterIsInstance<McpConsole>().singleOrNull()
        val rescan = ManualRescan(host.resolver, host.diagnostics, requirements = { ids ->
            // Recreate only the affected declarations with saved options. No hooks are installed.
            val saved = servicesFor(host.options::load)
            features.filter { it.feature.id in ids }.map { it.entry }.distinct()
                .flatMap { it.create(saved) }.mapNotNull { feature ->
                    (feature as? UsesDexQueries)?.let { feature.id to it }
                }.toMap()
        }, publish = { entries, locks ->
            publishMirror(host, features, host.diagnostics.safeMode(), locks, entries)
        }, lifetime = environment.lifetime)
        manager.register(SettingsEntry(
            services.settings, controller, host.ui, host.setup, host.diagnostics, host.config, host.resolver, loader, environment.event.build, collector,
            environment.logger, scripts, activity, protocol, File(paths.dataDir, FEATURE_FILES), pets, mcp, rescan, host.directories,
        ))
        manager.setEnabled(SettingsEntry.ID, true)
        environment.lifetime.expect(SettingsEntry.ID)
        return controller
    }

    // Installed scripts run in the main process as features of their own, held by safe mode and failure records like
    // the rest. A broken script store only costs the scripts, never the host's features.
    private fun registerScripts(
        environment: HostEnvironment, manager: FeatureManager, host: TikTokServices, loader: ClassLoader,
        paths: HostPaths, safeMode: Boolean, locked: Set<String>, worker: Executor,
    ): ScriptRuntime? {
        return try {
            val repository = ScriptRepository(host.scriptRoot, HostScope.TIKTOK, SCRIPT_API_VERSION)
            // Resolves its host targets on the first send, so a script that never sends needs none of them.
            val sender = HostContentSender(host.resolver, loader)
            val engine = ScriptEngine()
            environment.lifetime.own { deadline -> engine.close(deadline.remainingMillis()) }
            ScriptRuntime(
                repository, host.scriptStates, ScriptLogs(), manager, loader, engine, worker,
                hold = { id ->
                    when {
                        safeMode -> ScriptHold.SAFE_MODE
                        id in locked -> ScriptHold.LOCKED
                        else -> ScriptHold.NONE
                    }
                },
                // ScriptApiContractTest builds the same list to check it against the SDK's types; keep them in step.
                hostModules = { definition, scope ->
                    val featureId = ScriptManifest.featureIdOf(definition.id)
                    val activities = ResumedActivity().also { it.install(scope, featureId, recoverImmediately = true) }
                    listOf(
                        HttpModule(),
                        FsModule(repository.dataDir(definition.id), File(paths.dataDir)),
                        UiModule(scope.own(AndroidScriptUi(activities))),
                        DouyinAccountModule(DouyinAccountReader(DouyinAccountReader.service(loader)) { error ->
                            environment.logger.log("feature=$featureId account_unavailable ${error.javaClass.simpleName}")
                        }),
                        DouyinImModule(sender, sender::text),
                    )
                },
            ).also { runtime ->
                try { runtime.registerAll() } catch (error: Exception) {
                    engine.close()
                    throw error
                }
                environment.lifetime.participate(engine::pause, engine::resume)
                runtime.entries().filter { it.state.enabled && it.hold == ScriptHold.NONE }
                    .forEach { environment.lifetime.expect(it.script.manifest.featureId) }
            }
        } catch (error: IOException) {
            environment.logger.log("scripts_unavailable ${error.javaClass.simpleName}: ${error.message}")
            null
        } catch (error: RuntimeException) {
            environment.logger.log("scripts_unavailable ${error.javaClass.simpleName}: ${error.message}")
            null
        }
    }

    private data class Built(val feature: RuntimeFeature, val default: Boolean, val entry: TikTokFeature)

    // A feature that cannot work without a query the analysis did not locate is recorded as a Dex failure and held off
    // now, switched on or not, so the settings list shows it failed before anyone turns it on. Unlocking it on the debug
    // page holds it again on the next launch for as long as this host build lacks the query.
    private fun holdUnlocated(
        features: List<Built>, resolver: DexResolver, recorder: FailureRecorder, locked: Set<String>, logger: Logger,
    ): Set<String> {
        val unlocated = resolver.failures()
        if (unlocated.isEmpty()) return emptySet()
        val held = LinkedHashSet<String>()
        for ((feature) in features) {
            val queries = (feature as? UsesDexQueries)?.dexQueries ?: continue
            if (feature.id in locked || !recorder.lockable(feature.id)) continue
            val missing = queries.map(resolver::nameOf).filter { it in unlocated }
            if (missing.isEmpty() || !feature.unusable(queries.filter { resolver.nameOf(it) in unlocated })) continue
            val reasons = missing.joinToString("; ") { "Dex query $it was not located during analysis: ${unlocated.getValue(it)}" }
            recorder.report(feature.id, FailurePhase.INSTALL, DexQueryUnavailable(reasons))
            held += feature.id
        }
        if (held.isNotEmpty()) logger.log("features_held dex_unlocated=${held.size}")
        return held
    }

    // What the child processes read: the switches of the features that run in them, the held-off features, safe mode and
    // the complete Dex results. Only after the Dex analysis, so a child never sees a half-analysed build.
    private fun writeMirror(environment: HostEnvironment, host: TikTokServices, features: List<Built>, safeMode: Boolean, locked: Set<String>) {
        try {
            publishMirror(host, features, safeMode, locked, host.resolver.outcomes())
        } catch (error: java.io.IOException) {
            environment.logger.log("process_mirror_failed ${error.javaClass.simpleName}")
        }
    }

    private fun publishMirror(
        host: TikTokServices, features: List<Built>, safeMode: Boolean, locked: Set<String>, outcomes: Map<String, String>,
    ) = synchronized(host.mirror) {
        val shared = features.filter { it.entry.processes != HostProcess.MAIN_ONLY }
        val switches = shared.associate { it.feature.id to host.switches.read(it.feature.id, it.default) }
        host.mirror.write(MirrorState(host.scope, switches, safeMode, locked, outcomes))
    }

    // A child process of the host: no settings screen, no init and no store of its own. It installs the features that
    // are declared for its kind of process and switched on, from the main process's mirror, and searches no Dex.
    private fun registerChild(environment: HostEnvironment, manager: FeatureManager, paths: HostPaths, process: HostProcess) {
        val logger = environment.logger
        val directory = File(paths.dataDir, "no_backup/nuke")
        val scope = buildScope(paths)
        val state = ProcessMirror(File(directory, MIRROR_FILE)).read(scope)
        if (state == null) return logger.log("child_skipped process=${environment.event.process.processName} no_mirror")
        if (state.safeMode) return logger.log("child_skipped process=${environment.event.process.processName} safe_mode")
        manager.failureSink = FeatureFailureSink { id, phase, error -> logger.log("feature=$id child_failure phase=$phase ${error.javaClass.simpleName}") }
        val resolver = DexResolver(
            object : DexCache {
                override fun get(key: String) = state.dex[key]
                override fun put(key: String, descriptor: String) = Unit
            },
            scope,
            // A query the main process did not locate stays unavailable here; a child never scans the Dex files.
            DexSearch { queries, _, onEach ->
                queries.keys.forEach { onEach(it, Result.failure(DexQueryUnavailable("Dex query $it was not analysed by the main process"))) }
            },
            generatedDexQueries,
        )
        val readOnlyOptions = OptionRegistry(object : OptionStore {
            override fun read(featureId: String, key: String): String? = null
            override fun write(featureId: String, key: String, value: String) = error("Child options are read-only")
            override fun remove(featureId: String, key: String) = error("Child options are read-only")
        })
        val services = featureServices(
            environment, environment.event.hostClassLoader, resolver, readOnlyOptions::values,
            object : FeatureMemory {
                override fun read(featureId: String, key: String): String? = null
                override fun write(featureId: String, key: String, value: String) = Unit
            },
            File(directory, "streak"),
            // A child process has no appearance store of its own; its dialogs take the default appearance.
            { id -> prompts.create(id, environment.event.build, environment.logger) { UiConfig() } },
            process,
        )
        for (entry in generatedHookEntries.filter { process in it.processes }) {
            for (feature in entry.create(services)) {
                manager.register(feature)
                if (state.switches[feature.id] == true) {
                    environment.lifetime.expect(feature.id)
                    if (feature.id !in state.locked) manager.setEnabled(feature.id, true)
                }
            }
        }
        logger.log("child_ready process=${environment.event.process.processName} kind=$process")
    }

    internal companion object {
        const val INIT_ID = "Init"
        const val MIRROR_FILE = "process-mirror.json"
        const val FEATURE_FILES = "no_backup/nuke/feature-files"
    }
}

// The switches the settings screen writes, with the shared state for child processes kept in step with them.
internal class MirroredSwitches(private val inner: FeatureSwitches, private val mirror: ProcessMirror, private val scope: String) : FeatureSwitches {
    var onFailure: (java.io.IOException) -> Unit = {}
    override fun read(featureId: String, default: Boolean) = inner.read(featureId, default)
    override fun write(featureId: String, enabled: Boolean) {
        inner.write(featureId, enabled)
        try { mirror.updateSwitch(scope, featureId, enabled) } catch (error: java.io.IOException) { onFailure(error) }
    }
}

internal fun buildScope(paths: HostPaths): String {
    val apk = File(paths.apkPath)
    return "dex-v1|${apk.length()}|${apk.lastModified()}"
}

// Switch-only features whose UI resources or listeners are single-use.
private val freshBindings = setOf(
    "DownloadPost", "CopyMediaLinks", "ProgressTime", "TransparentNavigationBar", "ReplyBySwipe", "MessageTabMenu",
    "PauseOnCommentOpen", "DanmakuMoreInfo", "RepeatMessage", "SaveCommentAudio", "SaveStickerDetail",
    "SaveFavoriteSticker", "SaveCommentEmoji", "RandomLocationGradient", "SaveOtherAvatar", "PreventMessageRecall2", "ShowVideoFields",
)

// A child process builds the same services, so a feature declared for it behaves as in the main one.
private fun featureServices(
    environment: HostEnvironment,
    loader: ClassLoader,
    resolver: DexResolver,
    options: (String, List<Option>) -> OptionValues,
    memory: FeatureMemory,
    streakDirectory: File,
    prompts: (featureId: String) -> HostPrompts,
    process: HostProcess = HostProcess.MAIN,
    directories: MediaDirectories? = null,
): TikTokFeatureServices {
        val moduleStrings = AndroidModuleStrings(environment.event.build, environment.logger)
        val media by lazy { AndroidMediaFiles(loader, directories, environment.event.build, environment.logger, environment.lifetime) }
        val alphas = FeedAlphas()
        val shareEntries by lazy {
            val paths = checkNotNull(environment.event.hostPaths) { "The host paths are unknown" }
            AndroidSharePanelEntries(resolver, loader, File(paths.dataDir, "code_cache/nuke_share_panel"), moduleStrings, environment.logger)
        }
        val bars = WindowBars()
        return TikTokFeatureServices(
            resolver, loader, options, environment.logger,
            prompts = prompts,
            systemBars = { AndroidSystemBars(bars) }, foreground = ::AndroidForeground, exit = processExit, scheduler = mainThreadScheduler, memory = memory,
            covers = { AndroidCoverDecorator(environment.event.build, environment.logger) },
            cleanScreen = { AndroidCleanScreen(alphas) },
            opacityScreen = { AndroidOpacityScreen(loader, alphas) },
            messageLabels = ::AndroidMessageTimeLabels,
            chatSwipe = ::AndroidChatSwipe,
            repeatMarks = { AndroidRepeatMarks(moduleStrings) },
            sharePanelEntries = { shareEntries },
            friendPrefixes = { AndroidFriendPrefixes(loader, File(checkNotNull(environment.event.hostPaths) { "The host paths are unknown" }.dataDir, "code_cache/nuke_share_groups"), moduleStrings, environment.logger) },
            recallNoticeUi = { AndroidRecallNotice(moduleStrings) },
            recallMarks = ::AndroidRecallMarks,
            rewardAdUi = ::AndroidMiniApps,
            realNameDialogs = ::AndroidMiniApps,
            pickerViews = ::AndroidPickerViews,
            avatarPreviews = ::AndroidAvatarPreviews,
            locationLabels = ::AndroidLocationLabels,
            textCopier = ::AndroidTextCopier,
            mediaFiles = { media },
            notificationPermission = ::AndroidNotificationPermission,
            commentButtons = ::AndroidCommentButtons,
            commentPanelStyle = ::AndroidCommentPanelStyle,
            commentPages = { AndroidCommentPages(environment.logger) },
            commentDetailsRow = { AndroidCommentDetailsRow(environment.event.build, environment.logger) },
            filePicker = { name -> AndroidFilePicker(File(checkNotNull(environment.event.hostPaths) { "The host paths are unknown" }.dataDir, "no_backup/nuke/picked/$name"), environment.logger) },
            audioConverter = ::SilkAudioConverter,
            danmakuMenu = { AndroidDanmakuMenu(environment.event.build, environment.logger) },
            authorRow = { AndroidAuthorRow(environment.event.build, environment.logger) },
            moduleStrings = moduleStrings,
            tabMenu = { AndroidTabMenu(moduleStrings, environment.logger) },
            dislikeButton = { AndroidDislikeButton(environment.event.build, environment.logger) },
            autoPlayButton = { AndroidAutoPlayButton(environment.event.build, environment.logger) },
            progressLabel = { AndroidProgressLabel() },
            bottomInfoLabels = { AndroidBottomInfoLabels() },
            streakDirectory = streakDirectory,
            packetTransport = { PacketHost(resolver, loader, File(checkNotNull(environment.event.hostPaths) { "The host paths are unknown" }.dataDir, "code_cache/nuke_packet")) },
            featureFiles = File(checkNotNull(environment.event.hostPaths) { "The host paths are unknown" }.dataDir, TikTokHostAdapter.FEATURE_FILES),
            process = process,
        )
}

private fun hostServices(paths: HostPaths, lifetime: RuntimeLifetime): TikTokServices {
    val directory = File(paths.dataDir, "no_backup/nuke")
    val scope = buildScope(paths)
    val mirror = ProcessMirror(File(directory, TikTokHostAdapter.MIRROR_FILE))
    // FastKV's default cached executor keeps a thread in each old ClassLoader. The session owns its executor and files.
    val storageWorker = ThreadPoolExecutor(0, Int.MAX_VALUE, 60L, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        lifetime.track(Thread(task, "nuke-fastkv").apply { isDaemon = true })
    }
    io.fastkv.FastKVConfig.setExecutor(storageWorker)
    lifetime.own { deadline ->
        storageWorker.shutdown()
        check(storageWorker.awaitTermination(deadline.remainingMillis(), TimeUnit.MILLISECONDS)) { "FastKV worker is still running" }
        storageWorker.releaseThreadFactory()
    }
    val dexCache = FastKvDexCache(directory, scope)
    lifetime.own { dexCache.close() }
    val resolver = DexResolver(dexCache, scope, DexKitSearch(paths.apkPath), generatedDexQueries)
    mirror.read(scope)?.dex?.takeIf(resolver::complete)?.let(resolver::adopt)
    val store = FastKV.Builder(directory.path, "feature-state").build()
    lifetime.own { store.close() }
    val background = File(directory, "home-background")
    // An absent switch takes the feature's default; the settings entry writes explicit values.
    val switches = MirroredSwitches(object : FeatureSwitches {
        override fun read(featureId: String, default: Boolean) = store.getBoolean("enabled.$featureId", default)
        override fun write(featureId: String, enabled: Boolean) {
            val key = "enabled.$featureId"
            synchronized(store) {
                val previous = if (store.contains(key)) store.getBoolean(key) else null
                try {
                    store.putBoolean(key, enabled)
                    check(store.getBoolean(key, !enabled) == enabled) { "Switch write was not retained" }
                } catch (failure: Exception) {
                    try {
                        if (previous == null) store.remove(key) else store.putBoolean(key, previous)
                        check(if (previous == null) !store.contains(key) else store.getBoolean(key, !previous) == previous)
                    } catch (rollback: Exception) {
                        if (failure !== rollback) failure.addSuppressed(rollback)
                        throw SettingsWriteException(failure, restored = false)
                    }
                    throw SettingsWriteException(failure, restored = true)
                }
            }
        }
    }, mirror, scope)
    val ui = ValuesUiConfigStore(object : UiConfigValues {
        override fun getInt(key: String, default: Int) = store.getInt(key, default)
        override fun getLong(key: String, default: Long) = store.getLong(key, default)
        override fun getFloat(key: String, default: Float) = store.getFloat(key, default)
        override fun getBoolean(key: String, default: Boolean) = store.getBoolean(key, default)
        override fun getString(key: String): String? = store.getString(key, "")?.takeIf { it.isNotEmpty() }
        override fun put(key: String, value: Any?) {
            when (value) {
                null -> store.remove(key)
                is Int -> store.putInt(key, value)
                is Long -> store.putLong(key, value)
                is Float -> store.putFloat(key, value)
                is Boolean -> store.putBoolean(key, value)
                is String -> store.putString(key, value)
                else -> error("Unsupported value type ${value.javaClass.name}")
            }
        }
    }, background)
    // Options share the switch store; a stored empty string is a real value (an emptied list), so absence is checked.
    val options = object : OptionStore {
        override val monitor: Any get() = store
        override fun remove(featureId: String, key: String) { store.remove("option.$featureId.$key") }
        override fun read(featureId: String, key: String): String? =
            "option.$featureId.$key".let { name -> if (store.contains(name)) store.getString(name, "") else null }
        override fun write(featureId: String, key: String, value: String) { store.putString("option.$featureId.$key", value) }
    }
    val memory = object : FeatureMemory {
        override fun read(featureId: String, key: String): String? =
            "memory.$featureId.$key".let { name -> if (store.contains(name)) store.getString(name, "") else null }
        override fun write(featureId: String, key: String, value: String) { store.putString("memory.$featureId.$key", value) }
    }
    // Absent until the init has asked; the host settings change it afterwards.
    val setup = object : SetupStore {
        override fun bugReports(): Boolean? =
            if (store.contains(BUG_REPORTS_KEY)) store.getBoolean(BUG_REPORTS_KEY, false) else null
        override fun setBugReports(enabled: Boolean) { store.putBoolean(BUG_REPORTS_KEY, enabled) }
    }
    // Each record is one value under failure.<feature id>, so the debug page lists them without an index.
    val diagnostics = object : DiagnosticsStore {
        override fun read(): List<FailureRecord> = store.all.mapNotNull { (key, value) ->
            val id = key.removePrefix(FAILURE_PREFIX).takeIf { key.startsWith(FAILURE_PREFIX) } ?: return@mapNotNull null
            (value as? String)?.let { FailureRecord.decode(id, it) }
        }.sortedByDescending { it.timestamp }
        override fun archive(record: FailureRecord): Boolean {
            val key = "$HISTORY_PREFIX${record.timestamp}.${record.featureId}"
            val summary = record.encode()
            store.putString(key, summary)
            return store.getString(key, null) == summary
        }
        override fun history(): List<FailureRecord> = store.all.mapNotNull { (key, value) ->
            if (!key.startsWith(HISTORY_PREFIX) || value !is String) return@mapNotNull null
            FailureRecord.decode(key.removePrefix(HISTORY_PREFIX).substringAfter('.'), value)
        }.sortedByDescending { it.timestamp }
        @Synchronized
        override fun write(record: FailureRecord) { store.putString(FAILURE_PREFIX + record.featureId, record.encode()) }
        @Synchronized
        override fun clear(featureId: String) { store.remove(FAILURE_PREFIX + featureId) }
        override fun safeMode() = store.getBoolean(SAFE_MODE_KEY, false)
        override fun setSafeMode(enabled: Boolean) { store.putBoolean(SAFE_MODE_KEY, enabled) }
    }
    // Only feature-state is handed over as values: the DexKit cache is a store of its own and never reaches a config file,
    // but cleaning forgets it, and removes the mirror the child processes read, so the next start analyses again.
    val values = object : ConfigValues {
        override fun boolean(key: String) = store.getBoolean(key, false)
        override fun string(key: String): String? = store.getString(key, null)
        override fun all(): Map<String, Any?> = store.all
        override fun put(key: String, value: Any) {
            when (value) {
                is Boolean -> store.putBoolean(key, value)
                is Int -> store.putInt(key, value)
                is Long -> store.putLong(key, value)
                is Float -> store.putFloat(key, value)
                is String -> store.putString(key, value)
                else -> error("Unsupported value type ${value.javaClass.name}")
            }
        }
        override fun remove(key: String) { store.remove(key) }
        override fun clear() { store.clear() }
    }
    val config = ModuleConfig(
        HostScope.TIKTOK, values, ::preferenceKind, forgetDex = dexCache::clear,
        normalize = ShortcutSwitches::normalizeConfig,
    ) {
        background.delete()
        mirror.delete()
    }
    // One JSON value per script beside the switches; not a preference, so a config export leaves scripts out.
    val scriptStates = KeyedScriptStates(
        get = { key -> store.getString(key, "")?.takeIf { it.isNotEmpty() } },
        put = { key, value -> if (value == null) store.remove(key) else store.putString(key, value) },
    )
    return TikTokServices(
        resolver, switches, ui, options, memory, setup, diagnostics, config, File(directory, "streak"), mirror, scope,
        File(directory, "scripts"), scriptStates, MediaDirectories(values),
    )
}

// The keys of feature-state that hold the user's choices, with their stored types. Failure records, feature memory,
// safe mode and the background revision, which names a local image file, are not preferences.
internal fun preferenceKind(key: String): ConfigKind? = when {
    key.startsWith("enabled.") -> ConfigKind.BOOLEAN
    key.startsWith("option.") -> ConfigKind.STRING
    MediaCategory.entries.any { key == it.preference } -> ConfigKind.BOOLEAN
    key == BUG_REPORTS_KEY -> ConfigKind.BOOLEAN
    else -> UI_PREFERENCES[key]
}

// Keep in step with ValuesUiConfigStore.
private val UI_PREFERENCES = mapOf(
    "ui.theme" to ConfigKind.INT,
    "ui.language" to ConfigKind.INT,
    "ui.accent" to ConfigKind.STRING,
    "ui.recent_accents" to ConfigKind.STRING,
    "ui.click_haptic" to ConfigKind.BOOLEAN,
    "ui.background_blur" to ConfigKind.FLOAT,
    "ui.background_scrim" to ConfigKind.FLOAT,
    "ui.card_opacity" to ConfigKind.FLOAT,
    "ui.card_blur" to ConfigKind.BOOLEAN,
)

private const val BUG_REPORTS_KEY = "setup.bug_reports"
private const val SAFE_MODE_KEY = "setup.safe_mode"
private const val HISTORY_PREFIX = "recovered."
private const val FAILURE_PREFIX = "failure."
