package io.github.nuke.oss.loader.libxposed102

import android.app.Application
import android.os.Process
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.nuke.oss.common.ProcessEntryGate
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.core.ProcessIdentity
import io.github.nuke.oss.backend.libxposed102.Libxposed102Backend
import io.github.nuke.oss.loader.LoaderProfile
import io.github.nuke.oss.loader.LoaderProfiles
import io.github.nuke.oss.runtime.*
import java.util.UUID

// Only the framework attaches this entry. Initialization starts at onModuleLoaded or onHotReloaded.
class Libxposed102Entry internal constructor(
    private val profile: LoaderProfile,
    private val processIds: () -> Pair<Int, Int>,
    bootstrapFactory: () -> RuntimeBootstrap,
    private val claim: () -> Boolean,
    private val handoff: (String) -> Boolean,
    private val ownerToken: () -> String,
    private val hostClassLoaderProvider: (List<XposedInterface.HookHandle>) -> ClassLoader? = ::resolveHostClassLoader,
) : XposedModule() {
    constructor() : this(LoaderProfiles.application(), ProcessEntryGate())

    internal constructor(
        profile: LoaderProfile,
        processIds: () -> Pair<Int, Int>,
        bootstrapFactory: () -> RuntimeBootstrap,
        claim: () -> Boolean,
    ) : this(profile, processIds, bootstrapFactory, claim, { false }, { "" }, ::resolveHostClassLoader)

    private constructor(profile: LoaderProfile, gate: ProcessEntryGate) : this(
        profile,
        { Process.myPid() to Process.myUid() },
        profile::createBootstrap,
        { gate.claim("libxposed102") },
        { expected -> gate.handoff("libxposed102", expected) },
        { gate.token },
    )

    private val bootstrap by lazy(bootstrapFactory)
    private var processName: String? = null
    private var packageName: String? = null
    private var hostPaths: HostPaths? = null
    private var identity: BuildIdentity? = null
    private var services: BootstrapServices? = null
    private var backend: Libxposed102Backend? = null
    private var session: RuntimeSessionView? = null
    private var generation: Long = 0L
    private var moduleAttempted = false
    private var packageAttempted = false
    private var reloadingOut = false

    @Synchronized override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (param.isSystemServer || !profile.isTargetProcess(param.processName.substringBefore(':'), param.processName)) {
            detach()
            return
        }
        if (moduleAttempted) return
        check(apiVersion >= 102) { "libxposed API 102 is required" }
        if (!claim()) {
            log(Log.INFO, "NukeApp-OSS", "libxposed102_skipped entry already claimed")
            detach()
            return
        }
        // Retain both the claim and attempt after failures; partial hooks must not start another runtime.
        moduleAttempted = true
        val createdBackend = Libxposed102Backend(this)
        identity = BuildIdentity(profile.applicationId, profile.buildId, UUID.randomUUID().toString())
        backend = createdBackend
        services = BootstrapServices(createdBackend, Logger { log(Log.INFO, "NukeApp-OSS", it) })
        processName = param.processName
        generation = 1L
    }

    @Synchronized override fun onPackageReady(param: PackageReadyParam) {
        val name = processName ?: return
        if (!param.isFirstPackage || !profile.isTargetProcess(param.packageName, name)) return
        if (packageAttempted) return
        packageAttempted = true
        packageName = param.packageName
        val paths = HostPaths(param.applicationInfo.dataDir, param.applicationInfo.sourceDir)
        hostPaths = paths
        val (pid, uid) = processIds()
        val result = bootstrap.accept(
            LoadEvent(
                ProcessIdentity(pid, uid, name, param.packageName), requireNotNull(identity),
                "libxposed102", LoadStage.HOST_CLASSLOADER_READY, param.classLoader,
                paths,
                moduleApkPath = moduleApkPath(),
                framework = frameworkInfo(),
            ),
            requireNotNull(services),
        )
        session = (result as? BootstrapResult.Started)?.session
    }

    @Synchronized override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (reloadingOut || !packageAttempted) return false
        val token = ownerToken()
        val pkg = packageName ?: return false
        val name = processName ?: return false
        val paths = hostPaths ?: return false
        if (token.isBlank()) return false
        reloadingOut = true
        // Preserve underlying HookHandles so the incoming generation can atomically replace them.
        backend?.prepareHotReload()
        try {
            session?.close()
        } catch (error: Throwable) {
            log(Log.WARN, "NukeApp-OSS", "libxposed102_hot_reload_close_failed ${error.javaClass.name}: ${error.message}")
        } finally {
            session = null
        }
        // Only boot JDK types cross the module ClassLoader boundary between generations.
        val state = HashMap<String, String>(6).apply {
            put(STATE_OWNER_TOKEN, token)
            put(STATE_GENERATION, (generation + 1L).toString())
            put(STATE_PROCESS_NAME, name)
            put(STATE_PACKAGE_NAME, pkg)
            put(STATE_DATA_DIR, paths.dataDir)
            put(STATE_APK_PATH, paths.apkPath)
        }
        param.setSavedInstanceState(state)
        log(Log.INFO, "NukeApp-OSS", "libxposed102_hot_reloading gen=$generation next=${generation + 1L}")
        return true
    }

    @Synchronized override fun onHotReloaded(param: HotReloadedParam) {
        val oldHandles = param.oldHookHandles.orEmpty()
        fun retireAll() {
            oldHandles.forEach { handle ->
                try {
                    handle.unhook()
                } catch (_: Throwable) {
                    // Best-effort cleanup after a rejected or failed reload.
                }
            }
        }
        if (param.isSystemServer || !profile.isTargetProcess(param.processName.substringBefore(':'), param.processName)) {
            retireAll()
            detach()
            return
        }
        if (moduleAttempted) return
        check(apiVersion >= 102) { "libxposed API 102 is required" }
        @Suppress("UNCHECKED_CAST")
        val state = param.savedInstanceState as? Map<*, *>
        val previousToken = state?.get(STATE_OWNER_TOKEN) as? String
        val pkg = state?.get(STATE_PACKAGE_NAME) as? String
        val savedProcess = state?.get(STATE_PROCESS_NAME) as? String
        val dataDir = state?.get(STATE_DATA_DIR) as? String
        val apkPath = state?.get(STATE_APK_PATH) as? String
        val nextGeneration = (state?.get(STATE_GENERATION) as? String)?.toLongOrNull() ?: 0L
        if (previousToken.isNullOrBlank() || pkg.isNullOrBlank() || savedProcess != param.processName ||
            dataDir.isNullOrBlank() || apkPath.isNullOrBlank() || nextGeneration <= 1L
        ) {
            log(Log.WARN, "NukeApp-OSS", "libxposed102_hot_reload_rejected invalid saved state")
            retireAll()
            detach()
            return
        }
        if (!handoff(previousToken)) {
            log(Log.WARN, "NukeApp-OSS", "libxposed102_hot_reload_rejected ownership handoff denied")
            retireAll()
            detach()
            return
        }
        moduleAttempted = true
        packageAttempted = true
        val createdBackend = Libxposed102Backend(this, oldHandles)
        val createdServices = BootstrapServices(createdBackend, Logger { log(Log.INFO, "NukeApp-OSS", it) })
        val createdIdentity = BuildIdentity(profile.applicationId, profile.buildId, "reload-$nextGeneration-${UUID.randomUUID()}")
        val paths = HostPaths(dataDir, apkPath)
        backend = createdBackend
        services = createdServices
        identity = createdIdentity
        processName = param.processName
        packageName = pkg
        hostPaths = paths
        generation = nextGeneration
        val hostLoader = hostClassLoaderProvider(oldHandles)
        if (hostLoader == null) {
            val stale = createdBackend.retireUnusedOldHandles()
            log(Log.ERROR, "NukeApp-OSS", "libxposed102_hot_reload_failed missing host ClassLoader retired=$stale")
            return
        }
        try {
            val (pid, uid) = processIds()
            val result = bootstrap.accept(
                LoadEvent(
                    ProcessIdentity(pid, uid, param.processName, pkg),
                    createdIdentity,
                    "libxposed102",
                    LoadStage.HOST_CLASSLOADER_READY,
                    hostLoader,
                    paths,
                    moduleApkPath = moduleApkPath(),
                    framework = frameworkInfo(),
                ),
                createdServices,
            )
            session = (result as? BootstrapResult.Started)?.session
            val retired = createdBackend.retireUnusedOldHandles()
            log(Log.INFO, "NukeApp-OSS", "libxposed102_hot_reloaded gen=$nextGeneration reused=${oldHandles.size - retired} retired=$retired")
        } catch (error: Throwable) {
            val retired = createdBackend.retireUnusedOldHandles()
            log(Log.ERROR, "NukeApp-OSS", "libxposed102_hot_reload_failed gen=$nextGeneration retired=$retired ${error.javaClass.name}: ${error.message}")
        }
    }

    // Where the module's own APK is, as the framework knows it. The module's class loader cannot tell: under a patch
    // (LSPatch) it delegates to the host's, so its AndroidManifest.xml resolves to the patched host APK, which another
    // certificate signed. A framework that does not implement this reads as unknown, and the loader decides then.
    private fun moduleApkPath(): String? = known { moduleApplicationInfo.sourceDir }?.takeIf { it.isNotBlank() }

    // What the framework says about itself. A member an older framework does not implement reads as unknown.
    private fun frameworkInfo() = FrameworkInfo(
        name = known { frameworkName } ?: "libxposed",
        version = known { frameworkVersion },
        versionCode = known { frameworkVersionCode },
        apiVersion = known { apiVersion },
    )

    private inline fun <T> known(read: () -> T): T? = try {
        read()
    } catch (_: LinkageError) {
        null
    }

    companion object {
        internal const val STATE_OWNER_TOKEN = "ownerToken"
        internal const val STATE_GENERATION = "generation"
        internal const val STATE_PROCESS_NAME = "processName"
        internal const val STATE_PACKAGE_NAME = "packageName"
        internal const val STATE_DATA_DIR = "dataDir"
        internal const val STATE_APK_PATH = "apkPath"

        private fun resolveHostClassLoader(oldHandles: List<XposedInterface.HookHandle>): ClassLoader? {
            val bootLoader = Any::class.java.classLoader
            val fromHandle = oldHandles.asSequence()
                .mapNotNull { it.executable.declaringClass.classLoader }
                .firstOrNull { it !== bootLoader && it !== Libxposed102Entry::class.java.classLoader }
            if (fromHandle != null) return fromHandle
            return try {
                val activityThread = Class.forName("android.app.ActivityThread")
                val app = activityThread.getMethod("currentApplication").invoke(null) as? Application
                app?.classLoader
            } catch (_: Throwable) {
                null
            }
        }
    }
}
