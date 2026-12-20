package io.github.nuke.oss.runtime

import io.github.nuke.oss.core.*
import io.github.nuke.oss.hook.api.HookBackend

enum class LoadStage { HOST_CLASSLOADER_READY }

// Both paths come from the framework or Application info, so no Application Context is needed at this stage.
data class HostPaths(val dataDir: String, val apkPath: String)

// The framework that delivered the entry, as far as its API says. Every field but the name is optional: an entry reports
// what it can read and leaves the rest null rather than guessing.
data class FrameworkInfo(
    val name: String,
    val version: String? = null,
    val versionCode: Long? = null,
    val apiVersion: Int? = null,
)

data class LoadEvent(
    val process: ProcessIdentity,
    val build: BuildIdentity,
    val loaderId: String,
    val stage: LoadStage,
    val hostClassLoader: ClassLoader,
    val hostPaths: HostPaths? = null,
    // The module APK the running code came from, when the entry knows it and the module loader cannot tell (Zygisk).
    val moduleApkPath: String? = null,
    val framework: FrameworkInfo? = null,
    val reloading: Boolean = false,
)

data class BootstrapServices(val backend: HookBackend, val logger: Logger)

interface RuntimeBootstrap {
    fun accept(event: LoadEvent, services: BootstrapServices): BootstrapResult
}

sealed interface BootstrapResult {
    data class Started(val session: RuntimeSessionView) : BootstrapResult
    data class Ignored(val reason: String) : BootstrapResult
}

interface RuntimeSessionView : AutoCloseable {
    fun snapshot(): RuntimeSnapshot
    fun prepareReload(): String? = null
    fun closeForReload(deadline: ReloadDeadline) = close()
    fun installedResourceMismatch(): String? = null
    fun reloadState(): ReloadState = ReloadState(0, snapshot().features.filter { it.state == FeatureState.ACTIVE }.mapTo(linkedSetOf()) { it.id })
    fun recordReload(observation: ReloadObservation) = Unit
}

data class ReloadState(val pending: Int, val expected: Set<String>, val activityRestored: Boolean? = null)

data class ReloadObservation(
    val generation: Long,
    val status: String,
    val phase: String,
    val state: ReloadState,
    val active: Set<String>,
    val reused: Int = 0,
    val retired: Int = 0,
    val replacementFailures: Int = 0,
    val reason: String? = null,
)

data class HostEnvironment(val event: LoadEvent, val backendId: String, val logger: Logger, val lifetime: RuntimeLifetime = RuntimeLifetime())

interface HostAdapter {
    val descriptor: HostDescriptor
    fun register(environment: HostEnvironment, manager: FeatureManager)
}
