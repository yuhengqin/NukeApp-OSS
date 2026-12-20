package io.github.nuke.oss.assembly

import io.github.nuke.oss.app.shared.activity.HostPromptsFactory
import io.github.nuke.oss.app.shared.activity.focusedHostActivity
import io.github.nuke.oss.app.shared.activity.onMainAndWait
import io.github.nuke.oss.app.shared.integrity.ModuleSignature
import io.github.nuke.oss.app.tiktok.TikTokHostAdapter
import io.github.nuke.oss.common.closeAll
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.core.RuntimeSnapshot
import io.github.nuke.oss.hook.api.HookBackend
import io.github.nuke.oss.hook.api.HookFailureSink
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.runtime.*
import io.github.nuke.oss.ui.init.InitDialogPresenter
import io.github.nuke.oss.ui.prompts.ComposePrompts
import java.util.concurrent.atomic.AtomicBoolean

// The TikTok init dialog and feature prompts are wired here, so host code never links UI classes. signatureRefusal says
// why the module may not run in this process (its APK is not signed with the release certificate), or null when it may.
class RuntimeAssembly(
    private val adapters: List<HostAdapter> = listOf(TikTokHostAdapter(::InitDialogPresenter, HostPromptsFactory(::ComposePrompts))),
    private val signatureRefusal: (LoadEvent, Logger) -> String? = ::moduleSignatureRefusal,
) : RuntimeBootstrap {
    private val lock = Any()
    private var session: Session? = null

    override fun accept(event: LoadEvent, services: BootstrapServices): BootstrapResult = synchronized(lock) {
        session?.let {
            if (it.closed.get()) return BootstrapResult.Ignored("Runtime closed; restart the host process")
            check(it.event == event && it.backend === services.backend) { "A different runtime is already active" }
            return BootstrapResult.Started(it)
        }
        val adapter = adapters.singleOrNull { it.descriptor.implemented && it.descriptor.packageName == event.process.packageName }
            ?: return BootstrapResult.Ignored("No implemented host adapter")
        if (!HostScope.isTargetProcess(event.process.packageName, event.process.processName)) {
            return BootstrapResult.Ignored("The process is outside the host scope")
        }
        signatureRefusal(event, services.logger)?.let { reason ->
            services.logger.log("module_signature_refused $reason")
            return BootstrapResult.Ignored(reason)
        }
        // The manager is built after the Hook service it needs, so callback failures reach it through this holder.
        var failures: FeatureManager? = null
        val hooks = DefaultHookService(services.backend, HookFailureSink {
            services.logger.log("hook_failure owner=${it.owner.featureId} id=${it.subscriptionId} phase=${it.phase} error=${it.error}")
            val phase = if (it.phase == "before") FailurePhase.BEFORE_CALLBACK else FailurePhase.AFTER_CALLBACK
            failures?.reportFailure(it.owner.featureId, phase, it.error)
        })
        val lifetime = RuntimeLifetime(event.process.packageName)
        val manager = FeatureManager(event.build.generationId, hooks, services.logger, lifetime, event.reloading).also { failures = it }
        try {
            adapter.register(HostEnvironment(event, services.backend.id, services.logger, lifetime), manager)
            if (event.reloading) onMainAndWait(ReloadDeadline(5_000)) {
                if (event.process.processName == event.process.packageName) lifetime.activityRestored = focusedHostActivity(event.process.packageName) != null
                lifetime.recoverCurrentState()
            }
            val created = Session(event, adapter.descriptor.id, services.backend, manager, hooks, lifetime, services.logger)
            session = created
            val active = manager.snapshot().filter { it.state == io.github.nuke.oss.core.FeatureState.ACTIVE }.map { it.id }
            if (!event.reloading) created.recordReload(ReloadObservation(1, "RUNTIME_READY", "cold_start", created.reloadState(), active.toSet()))
            services.logger.log("runtime_ready host=${adapter.descriptor.id} backend=${services.backend.id} pid=${event.process.pid} build=${event.build.buildId} pending=${lifetime.pendingAdaptation} expected=${lifetime.expectedFeatures().sorted().joinToString(",")} active=${active.sorted().joinToString(",")}")
            BootstrapResult.Started(created)
        } catch (error: Throwable) {
            try {
                val deadline = ReloadDeadline(10_000)
                listOf<AutoCloseable>(AutoCloseable { lifetime.close(deadline) }, hooks, AutoCloseable {
                    if (event.reloading) onMainAndWait(deadline) { manager.close() } else manager.close()
                }).asReversed().closeAll()
            } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private class Session(
        val event: LoadEvent,
        private val hostId: String,
        val backend: HookBackend,
        private val manager: FeatureManager,
        private val hooks: DefaultHookService,
        private val lifetime: RuntimeLifetime,
        private val logger: Logger,
    ) : RuntimeSessionView {
        val closed = AtomicBoolean()
        override fun snapshot() = RuntimeSnapshot(event.build, event.process, hostId, backend.id, manager.snapshot())
        override fun reloadState() = ReloadState(lifetime.pendingAdaptation, lifetime.expectedFeatures(), lifetime.activityRestored)
        override fun recordReload(observation: ReloadObservation) {
            if (!io.github.nuke.oss.BuildConfig.DEBUG || event.process.processName != event.process.packageName || event.loaderId != "libxposed102") return
            val directory = java.io.File(event.hostPaths?.dataDir ?: return, "no_backup/nuke")
            val target = java.io.File(directory, "dev-reload.json")
            val temporary = java.io.File(directory, "dev-reload.json.tmp")
            try {
                val json = io.github.nuke.oss.app.shared.data.MiniJson.write(mapOf(
                    "timeMillis" to System.currentTimeMillis(), "pid" to event.process.pid, "process" to event.process.processName,
                    "build" to event.build.buildId, "generation" to observation.generation, "status" to observation.status,
                    "phase" to observation.phase, "pending" to observation.state.pending,
                    "expected" to observation.state.expected.sorted(), "active" to observation.active.sorted(),
                    "activity" to observation.state.activityRestored, "reused" to observation.reused,
                    "retired" to observation.retired, "replacementFailures" to observation.replacementFailures, "reason" to observation.reason,
                ))
                temporary.outputStream().use { output -> output.write(json.toByteArray()); output.fd.sync() }
                if (!temporary.renameTo(target)) throw java.io.IOException("Cannot publish runtime observation")
            } catch (_: java.io.IOException) {
                logger.log("reload_observation_write_failed")
            } finally { temporary.delete() }
        }
        override fun prepareReload(): String? {
            lifetime.prepare()?.let { return it }
            if (!hooks.tryPauseCallbacks()) {
                lifetime.resume()
                return "hook_callbacks_in_flight"
            }
            return null
        }

        override fun installedResourceMismatch(): String? = try {
            val app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? android.app.Application
            val installed = app?.packageManager?.getPackageInfo(event.build.moduleId, 0)?.versionName
            when {
                installed == null -> "compatibility_unknown"
                installed != event.build.buildId -> "degraded(installed=$installed,loaded=${event.build.buildId},reload_or_restart_required)"
                else -> null
            }
        } catch (_: ReflectiveOperationException) {
            "compatibility_unknown"
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            "degraded(module_unavailable,reload_or_restart_required)"
        }

        override fun closeForReload(deadline: ReloadDeadline) {
            if (!closed.compareAndSet(false, true)) return
            listOf<AutoCloseable>(AutoCloseable { lifetime.close(deadline) }, hooks,
                AutoCloseable { onMainAndWait(deadline) { manager.close() } }).asReversed().closeAll()
        }
        override fun close() {
            if (closed.compareAndSet(false, true)) listOf<AutoCloseable>(AutoCloseable { lifetime.close(ReloadDeadline(10_000)) }, hooks, manager).asReversed().closeAll()
        }
    }
}

// The module APK is the one the entry names (Zygisk builds its loader from memory) or the one this class was loaded from.
internal fun moduleSignatureRefusal(event: LoadEvent, logger: Logger): String? {
    val apk = event.moduleApkPath ?: ModuleSignature.apkOf(RuntimeAssembly::class.java.classLoader)
        ?: return null.also { logger.log("module_signature unchecked no module APK") }
    return ModuleSignature.refusal(apk, logger::log)
}
