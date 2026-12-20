package io.github.nuke.oss.app.tiktok.settings

import io.github.nuke.oss.app.tiktok.sdk.contact.DouyinAccountReader
import io.github.nuke.oss.app.tiktok.sdk.contact.DouyinContacts
import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Resources
import android.os.Bundle
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.init.ManualRescan
import io.github.nuke.oss.app.shared.activity.ModuleActivityHook
import io.github.nuke.oss.app.shared.activity.ModulePackage
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.diagnostics.DiagnosticsStore
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.init.SetupStore
import io.github.nuke.oss.app.shared.settings.FeatureActivity
import io.github.nuke.oss.app.shared.settings.McpConsole
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.PetConsole
import io.github.nuke.oss.app.shared.settings.ProtocolConsole
import io.github.nuke.oss.app.shared.settings.HostContacts
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.HostSettingsHandoff
import io.github.nuke.oss.app.shared.script.ScriptRuntime
import io.github.nuke.oss.app.shared.settings.HostSettingsSession
import io.github.nuke.oss.app.shared.settings.ModuleConfig
import io.github.nuke.oss.app.shared.settings.UiConfigStore
import io.github.nuke.oss.app.tiktok.query.SettingsQueries
import io.github.nuke.oss.common.fixedWorkerPool
import io.github.nuke.oss.common.releaseThreadFactory
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import io.github.nuke.oss.app.shared.environment.EnvironmentCollector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.TimeUnit

// Adds a NukeApp-OSS row to Douyin's settings screen. The row starts the host settings Activity again as a stub and
// ModuleActivityHook swaps in the module's settings Activity, which then runs inside the host process and reads and
// writes the switches directly. Douyin wraps Instrumentation in subclasses that build Activities without reaching the
// base method, so before a row is added the live instance's overrides are hooked too. The row's label and icon come
// from the module package through the host's PackageManager, so no row is added if the module is not installed, is
// hidden by package visibility, or differs from the code this process loaded (its resource IDs would not match).
// Only the two known settings Activities are hooked: finding a renamed one needs the host's manifest, and no
// Application Context exists yet when features install.
internal class SettingsEntry(
    private val controller: HostSettingsController,
    private val ui: UiConfigStore,
    private val setup: SetupStore,
    private val diagnostics: DiagnosticsStore,
    private val config: ModuleConfig,
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val build: BuildIdentity,
    private val environment: EnvironmentCollector,
    private val logger: Logger,
    private val scripts: ScriptRuntime? = null,
    private val records: FeatureActivity = FeatureActivity { emptyList() },
    private val protocol: ProtocolConsole? = null,
    private val featureFiles: java.io.File? = null,
    private val pets: PetConsole? = null,
    private val mcp: McpConsole? = null,
    private val rescan: ManualRescan? = null,
    private val directories: MediaDirectories? = null,
) : RuntimeFeature {
    override val id = ID

    private val account = DouyinAccountReader(DouyinAccountReader.service(hostClassLoader)) { error ->
        logger.log("feature=$ID account_unavailable $error")
    }

    override fun install(scope: FeatureScope) {
        val activities = SETTINGS_ACTIVITIES.mapNotNull { name ->
            try { name.toClass(hostClassLoader) } catch (_: ClassNotFoundException) { null }
        }
        check(activities.isNotEmpty()) { "No known Douyin settings Activity: ${SETTINGS_ACTIVITIES.joinToString()}" }
        val settingsExecutor = fixedWorkerPool(4) { task ->
            scope.lifetime.track(Thread(task, "nuke-settings-io").apply { isDaemon = true })
        }
        val settingsWorker = settingsExecutor.asCoroutineDispatcher()
        scope.lifetime.own { deadline ->
            settingsWorker.close()
            check(settingsExecutor.awaitTermination(deadline.remainingMillis(), TimeUnit.MILLISECONDS)) { "Settings I/O workers did not terminate" }
            settingsExecutor.releaseThreadFactory()
        }
        // Mira would rewire the module Activity's Resources to the host's AssetManager, so module IDs would resolve
        // against the host's table. Without this guard the screen cannot run, so a missing target fails the install.
        val miraResources = resolver.methods(hostClassLoader, SettingsQueries.MIRA_ACTIVITY_RESOURCES).single()
        scope.hooks.install(miraResources, HookSpec(
            id = "KeepModuleResources",
            before = { call -> if (call.argument(0)?.javaClass?.name == HostSettingsHandoff.ACTIVITY) call.returnEarly(null) },
        ))
        val contacts = DouyinContacts.open(resolver, hostClassLoader, logger, ID)
        val layout = SettingsLayout(hostClassLoader)
        val newActivity = Instrumentation::class.java.getDeclaredMethod(
            "newActivity", ClassLoader::class.java, String::class.java, Intent::class.java,
        )
        val activityHook = ModuleActivityHook(newActivity, ::createSettingsActivity, logger, ID).also { it.install(scope) }
        val injected = java.util.WeakHashMap<Activity, Unit>()
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        scope.own(AutoCloseable {
            active.set(false)
            io.github.nuke.oss.app.shared.activity.onMainForCleanup {
                injected.keys.toList().forEach(layout::removeGroup)
                injected.clear()
            }
        })
        fun injectIfReady(host: Activity) {
            if (!active.get() || host.isFinishing || host.isDestroyed) return
            val type = activities.firstOrNull { it.isInstance(host) } ?: return
            inject(host, layout, layout.fieldsOf(type), activityHook, contacts, scope.lifetime, settingsWorker)
            if (layout.isInserted(host)) injected[host] = Unit
        }
        io.github.nuke.oss.app.shared.activity.ResumedActivity().install(scope, ID, resumedActivity = ::injectIfReady)
        for (activity in activities) {
            val onCreate = activity.resolve().firstMethod { name = "onCreate"; parameters(Bundle::class) }.self
            scope.hooks.install(onCreate, HookSpec(
                id = "InjectEntry:${activity.simpleName}",
                after = { call ->
                    val host = call.receiver as? Activity
                    if (call.outcome is CallOutcome.Returned && host != null && !host.isFinishing && !host.isDestroyed) {
                        injectIfReady(host)
                    }
                },
            ))
        }
    }

    // Only a launch that carries this process's session becomes the module Activity; any other start of the stub
    // is the host's own screen.
    private fun createSettingsActivity(launchIntent: Any?): Any? {
        val session = HostSettingsHandoff.sessionOf(launchIntent as? Intent) ?: return null
        return try {
            HostSettingsHandoff.ACTIVITY.toClass(SettingsEntry::class.java.classLoader, initialize = true).resolve()
                .firstConstructor { emptyParameters() }.create()
        } catch (error: Throwable) {
            session.releaseActivity()
            throw error
        }
    }

    private fun inject(
        activity: Activity,
        layout: SettingsLayout,
        fields: SettingsLayout.Fields,
        activityHook: ModuleActivityHook,
        contacts: HostContacts,
        lifetime: io.github.nuke.oss.runtime.RuntimeLifetime,
        worker: CoroutineDispatcher,
    ) {
        if (layout.isInserted(activity)) return
        val module = moduleContext(activity) ?: return
        // A stub that reuses an existing instance would deliver the launch to the host's screen, not to the module.
        val stub = activity.packageManager.getActivityInfo(activity.componentName, 0)
        if (stub.launchMode != ActivityInfo.LAUNCH_MULTIPLE) {
            logger.log("feature=$ID entry_skipped stub=${stub.name} launchMode=${stub.launchMode}")
            return
        }
        // A row whose launch cannot be intercepted would only reopen the host's own settings.
        val instrumentation = try {
            ModuleActivityHook.currentInstrumentation()
        } catch (error: ReflectiveOperationException) {
            logger.log("feature=$ID entry_skipped instrumentation=$error")
            return
        }
        activityHook.cover(instrumentation)
        val list = layout.findList(activity, fields) ?: error("Douyin settings list not found in ${activity.javaClass.name}")
        // The session outlives this Activity, so it keeps the application context for the report, not the Activity.
        val appContext = activity.applicationContext
        val session = HostSettingsSession(
            activity.packageName, controller, ui, setup, account::read, contacts, diagnostics, config,
            readEnvironment = { version -> environment.collect(appContext, version) },
            scripts = scripts,
            activity = records,
            protocol = protocol,
            featureFiles = featureFiles,
            pets = pets,
            mcp = mcp,
            rescan = rescan,
            directories = directories,
            lifetime = lifetime,
            worker = worker,
        )
        // A debug build is reinstalled under the same version name, so a host process still running the earlier code can
        // find the installed resources renumbered; the row is skipped then rather than failing the host's screen.
        val (label, icon) = try {
            module.getString(R.string.host_settings_label) to requireNotNull(module.resources.getDrawable(R.drawable.ic_settings_entry, module.theme))
        } catch (error: Resources.NotFoundException) {
            logger.log("feature=$ID entry_skipped module_resources_stale ${error.message}")
            return
        }
        val iconPlaced = layout.insertGroup(list, activity, label, icon) {
            open(activity, session)
        }
        logger.log("feature=$ID entry_injected activity=${activity.javaClass.name} icon=$iconPlaced")
    }

    private fun moduleContext(activity: Activity): Context? = when (val opened = ModulePackage.open(activity, build)) {
        is ModulePackage.Opened.Ready -> opened.context
        is ModulePackage.Opened.Unavailable -> {
            logger.log("feature=$ID entry_skipped ${opened.reason}")
            null
        }
    }

    // Runs from a host click listener, outside Hook callback protection, so a failed launch must not escape.
    private fun open(activity: Activity, session: HostSettingsSession) {
        if (!session.reserveLaunch()) return
        val stub = Intent().setComponent(activity.componentName)
        try {
            activity.startActivity(HostSettingsHandoff.intent(stub, session))
        } catch (error: ActivityNotFoundException) {
            session.releaseActivity()
            logger.log("feature=$ID open_failed $error")
        } catch (error: SecurityException) {
            session.releaseActivity()
            logger.log("feature=$ID open_failed $error")
        }
    }

    companion object {
        const val ID = "SettingsEntry"
        private val SETTINGS_ACTIVITIES = listOf(
            "com.ss.android.ugc.aweme.setting.ui.DouYinSettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingNewVersionActivity",
        )
    }
}
