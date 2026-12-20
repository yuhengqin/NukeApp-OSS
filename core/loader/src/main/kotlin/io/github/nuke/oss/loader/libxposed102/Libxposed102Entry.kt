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
    private val bootstrapFactory: () -> RuntimeBootstrap,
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

    private var runtimeBootstrap: RuntimeBootstrap? = null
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

    private fun bootstrap(): RuntimeBootstrap = runtimeBootstrap ?: bootstrapFactory().also { runtimeBootstrap = it }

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
        val result = bootstrap().accept(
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

    private fun reloadLog(status: String, phase: String, details: String = "", level: Int = Log.INFO) {
        log(level, "NukeApp-OSS", "libxposed102_reload status=$status phase=$phase pid=${processIds().first} process=${processName.orEmpty()} gen=$generation $details")
    }

    private fun reject(reason: String): Boolean {
        val mismatch = try { if (session == null) "compatibility_unknown" else session?.installedResourceMismatch() } catch (_: Exception) { "compatibility_unknown" }
        try {
            session?.let { current ->
                current.recordReload(ReloadObservation(generation, "REJECTED", "preflight", current.reloadState(),
                    current.snapshot().features.filter { it.state == io.github.nuke.oss.core.FeatureState.ACTIVE }.mapTo(linkedSetOf()) { it.id },
                    reason = "$reason resources=${mismatch ?: "compatible"}"))
            }
        } catch (_: Exception) {
            reloadLog("REJECTED", "observation", "reason=diagnostic_unavailable", Log.WARN)
        }
        reloadLog("REJECTED", "preflight", "reason=$reason resources=${mismatch ?: "compatible"}", Log.WARN)
        return false
    }

    @Synchronized override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (!profile.hotReloadEnabled) return reject("disabled_build")
        if (reloadingOut || !packageAttempted) return reject("not_ready_or_already_reloading")
        val token = ownerToken()
        val pkg = packageName ?: return reject("missing_package")
        val name = processName ?: return reject("missing_process")
        val paths = hostPaths ?: return reject("missing_paths")
        val outgoing = session ?: return reject("no_runtime")
        if (token.isBlank()) return reject("missing_owner")
        val active: List<String>
        try {
            active = outgoing.snapshot().features.filter { it.state == io.github.nuke.oss.core.FeatureState.ACTIVE }.map { it.id }
            outgoing.prepareReload()?.let { return reject(it) }
        } catch (error: Throwable) {
            reloadLog("RESTART_REQUIRED", "preflight", "reason=${error.javaClass.simpleName}", Log.ERROR)
            return false
        }
        reloadingOut = true
        val closingAt = System.nanoTime()
        // Preserve underlying HookHandles so the incoming generation can atomically replace them.
        backend?.prepareHotReload()
        try {
            outgoing.closeForReload(ReloadDeadline(10_000))
            // Only boot JDK types cross the module ClassLoader boundary between generations.
            val state = HashMap<String, String>(7).apply {
                put(STATE_OWNER_TOKEN, token)
                put(STATE_GENERATION, (generation + 1L).toString())
                put(STATE_PROCESS_NAME, name)
                put(STATE_PACKAGE_NAME, pkg)
                put(STATE_DATA_DIR, paths.dataDir)
                put(STATE_APK_PATH, paths.apkPath)
                put(STATE_ACTIVE, active.joinToString(","))
            }
            param.setSavedInstanceState(state)
        } catch (error: Throwable) {
            reloadLog("RESTART_REQUIRED", "close", "reason=${error.javaClass.simpleName} detail=${error.message.orEmpty().take(200)}", Log.ERROR)
            return false
        } finally {
            session = null
            // A framework may keep the outgoing entry alive while it replaces old physical handles.
            // Release the closed runtime graph even if that entry is still reachable.
            runtimeBootstrap = null
            services = null
            backend = null
            identity = null
        }
        reloadLog("HANDOFF", "closed", "next=${generation + 1L} closeMillis=${(System.nanoTime() - closingAt) / 1_000_000} previousActive=${active.joinToString(",")}")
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
        if (!profile.hotReloadEnabled || previousToken.isNullOrBlank() || pkg.isNullOrBlank() || savedProcess != param.processName ||
            dataDir.isNullOrBlank() || apkPath.isNullOrBlank() || nextGeneration <= 1L
        ) {
            reloadLog("RESTART_REQUIRED", "incoming_preflight", "reason=invalid_state_or_disabled_build", Log.WARN)
            retireAll()
            detach()
            return
        }
        if (!handoff(previousToken)) {
            reloadLog("RESTART_REQUIRED", "ownership", "reason=handoff_denied", Log.WARN)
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
            try { createdBackend.retireUnusedOldHandles() } finally {
                reloadLog("RESTART_REQUIRED", "classloader", "reason=host_loader_unavailable", Log.ERROR)
            }
            return
        }
        try {
            val (pid, uid) = processIds()
            val result = bootstrap().accept(
                LoadEvent(
                    ProcessIdentity(pid, uid, param.processName, pkg),
                    createdIdentity,
                    "libxposed102",
                    LoadStage.HOST_CLASSLOADER_READY,
                    hostLoader,
                    paths,
                    moduleApkPath = moduleApkPath(),
                    framework = frameworkInfo(),
                    reloading = true,
                ),
                createdServices,
            )
            session = (result as? BootstrapResult.Started)?.session
            val retired = createdBackend.retireUnusedOldHandles()
            if (result is BootstrapResult.Ignored) {
                reloadLog("RESTART_REQUIRED", "bootstrap", "reason=ignored detail=${result.reason.take(160)} retired=$retired", Log.ERROR)
                return
            }
            val current = requireNotNull(session)
            val stateNow = current.reloadState()
            val active = current.snapshot().features.filter { it.state == io.github.nuke.oss.core.FeatureState.ACTIVE }.mapTo(linkedSetOf()) { it.id }
            val previous = (state?.get(STATE_ACTIVE) as? String).orEmpty().split(',').filter { it.isNotBlank() && it != "Init" }.toSet()
            val missing = stateNow.expected - active
            val status = when {
                stateNow.pending > 0 -> "PENDING_ADAPTATION"
                missing.isNotEmpty() || createdBackend.replacementFailures.get() != 0 || stateNow.activityRestored == false -> "PARTIAL"
                else -> "READY_FOR_VERIFICATION"
            }
            current.recordReload(ReloadObservation(generation, status, "initialized", stateNow, active,
                createdBackend.replacements.get(), retired, createdBackend.replacementFailures.get()))
            reloadLog(status, "initialized", "pending=${stateNow.pending} expected=${stateNow.expected.sorted().joinToString(",")} active=${active.sorted().joinToString(",")} missing=${missing.sorted().joinToString(",")} previousMissing=${(previous - active).sorted().joinToString(",")} activity=${stateNow.activityRestored} reused=${createdBackend.replacements.get()} retired=$retired replacementFailures=${createdBackend.replacementFailures.get()}")
        } catch (error: Throwable) {
            try { createdBackend.retireUnusedOldHandles() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            reloadLog("RESTART_REQUIRED", "bootstrap_or_retire", "reason=${error.javaClass.simpleName} detail=${error.message.orEmpty().take(200)}", Log.ERROR)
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
        internal const val STATE_ACTIVE = "active"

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
