package io.github.nuke.oss.app.tiktok.settings

import io.github.nuke.oss.app.tiktok.sdk.contact.DouyinAccountReader
import io.github.nuke.oss.app.tiktok.sdk.contact.DouyinContacts
import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Bundle
import android.widget.Toast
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
    private val shortcuts: SettingsShortcuts,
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
    private val protocol: () -> ProtocolConsole? = { null },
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
        val foreground = io.github.nuke.oss.app.shared.activity.ResumedActivity()
        val injected = java.util.WeakHashMap<Activity, Unit>()
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        scope.own(AutoCloseable {
            active.set(false)
            shortcuts.resolve = null
            io.github.nuke.oss.app.shared.activity.onMainForCleanup {
                injected.keys.forEach(layout::removeGroup)
                injected.clear()
            }
        })
        fun injectIfReady(host: Activity) {
            if (!active.get() || host.isFinishing || host.isDestroyed) return
            val type = activities.firstOrNull { it.isInstance(host) } ?: return
            if (layout.isInserted(host)) return
            val target = prepare(host, listOf(host.componentName), activityHook, contacts, scope.lifetime, settingsWorker) ?: return
            inject(host, layout, layout.fieldsOf(type), target)
            if (layout.isInserted(host)) injected[host] = Unit
        }
        foreground.install(scope, ID, resumedActivity = ::injectIfReady)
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
        // The home Activity is not a valid launch stub. Use a declared settings component even
        // when the user has never visited Douyin settings. Never retain the foreground Activity.
        var cached: SettingsShortcuts.Destination? = null
        shortcuts.resolve = { context ->
            cached ?: prepare(
                context.applicationContext, activities.map { ComponentName(context.packageName, it.name) },
                activityHook, contacts, scope.lifetime, settingsWorker,
            )?.let { target ->
                SettingsShortcuts.Destination(target.module) { view ->
                    val host = foreground.get()
                    active.get() && host != null && host.window.decorView.rootView === view.rootView && open(host, target)
                }.also { cached = it }
            }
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

    private class Target(val module: Context, val component: ComponentName, val session: HostSettingsSession)

    private fun prepare(
        context: Context,
        candidates: List<ComponentName>,
        activityHook: ModuleActivityHook,
        contacts: HostContacts,
        lifetime: io.github.nuke.oss.runtime.RuntimeLifetime,
        worker: CoroutineDispatcher,
    ): Target? {
        val module = moduleContext(context) ?: return null
        // Reusing an existing instance would deliver the launch to the host instead of the module.
        val component = candidates.firstOrNull { name ->
            val info = try {
                context.packageManager.getActivityInfo(name, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@firstOrNull false
            }
            info.enabled && info.launchMode == ActivityInfo.LAUNCH_MULTIPLE && info.processName == context.packageName
        } ?: run {
            logger.log("feature=$ID entry_skipped no_usable_stub")
            return null
        }
        // This may install a new hook from a posted layout task. An unavailable backend
        // or stale wrapper must leave the host usable, with no button pointing at a bare stub.
        try {
            activityHook.cover(ModuleActivityHook.currentInstrumentation())
        } catch (error: Exception) {
            logger.log("feature=$ID entry_skipped instrumentation=$error")
            return null
        } catch (error: LinkageError) {
            logger.log("feature=$ID entry_skipped instrumentation=$error")
            return null
        }
        val appContext = context.applicationContext
        val session = HostSettingsSession(
            context.packageName, controller, ui, setup, account::read, contacts, diagnostics, config,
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
        return Target(module, component, session)
    }

    private fun inject(activity: Activity, layout: SettingsLayout, fields: SettingsLayout.Fields, target: Target) {
        val module = target.module
        val list = layout.findList(activity, fields) ?: error("Douyin settings list not found in ${activity.javaClass.name}")
        // A debug build is reinstalled under the same version name, so a host process still running the earlier code can
        // find the installed resources renumbered; the row is skipped then rather than failing the host's screen.
        val (label, icon) = try {
            module.getString(R.string.host_settings_label) to requireNotNull(module.resources.getDrawable(R.drawable.ic_settings_entry, module.theme))
        } catch (error: Resources.NotFoundException) {
            logger.log("feature=$ID entry_skipped module_resources_stale ${error.message}")
            return
        }
        val iconPlaced = layout.insertGroup(list, activity, label, icon) {
            open(activity, target)
        }
        logger.log("feature=$ID entry_injected activity=${activity.javaClass.name} icon=$iconPlaced")
    }

    private fun moduleContext(activity: Context): Context? = when (val opened = ModulePackage.open(activity, build)) {
        is ModulePackage.Opened.Ready -> opened.context
        is ModulePackage.Opened.Unavailable -> {
            logger.log("feature=$ID entry_skipped ${opened.reason}")
            null
        }
    }

    // Runs from a host click listener, outside Hook callback protection, so a failed launch must not escape.
    private fun open(activity: Activity, target: Target): Boolean {
        val session = target.session
        if (!session.reserveLaunch()) return false
        val stub = Intent().setComponent(target.component)
        try {
            activity.startActivity(HostSettingsHandoff.intent(stub, session))
            return true
        } catch (error: ActivityNotFoundException) {
            session.releaseActivity()
            logger.log("feature=$ID open_failed $error")
        } catch (error: SecurityException) {
            session.releaseActivity()
            logger.log("feature=$ID open_failed $error")
        }
        Toast.makeText(activity, target.module.getString(R.string.host_entry_unavailable), Toast.LENGTH_LONG).show()
        return false
    }

    companion object {
        const val ID = "SettingsEntry"
        private val SETTINGS_ACTIVITIES = listOf(
            "com.ss.android.ugc.aweme.setting.ui.DouYinSettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingNewVersionActivity",
        )
    }
}
