package io.github.nuke.oss.app.shared.init

import io.github.nuke.oss.app.shared.dex.AnalysisStep
import io.github.nuke.oss.app.shared.dex.DexAnalysis
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.diagnostics.DiagnosticsStore
import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.concurrent.CancellationException

internal sealed interface RescanState {
    data object Idle : RescanState
    data class Running(val progress: InitStage.Analyzing, val cancelling: Boolean = false) : RescanState
    data class Failed(val reason: String, val mirror: Boolean) : RescanState
    data class Done(
        val analysis: DexAnalysis,
        val recoverable: List<FailureRecord>,
        val unlocked: Set<String> = emptySet(),
        val archiveFailed: Boolean = false,
        val mirrorFailed: Boolean = false,
    ) : RescanState
}

// One instance per main process, including when the settings Activity is recreated.
internal class ManualRescan(
    private val resolver: DexResolver,
    private val diagnostics: DiagnosticsStore,
    private val requirements: (Set<String>) -> Map<String, UsesDexQueries>,
    private val publish: (Map<String, String>, Set<String>) -> Unit,
    private val background: ((Runnable) -> Unit)? = null,
    private val lifetime: io.github.nuke.oss.runtime.RuntimeLifetime = io.github.nuke.oss.runtime.RuntimeLifetime(),
) {
    private val current = MutableStateFlow<RescanState>(RescanState.Idle)
    val state = current.asStateFlow()

    @Synchronized
    fun start() {
        if (current.value is RescanState.Running) return
        val job = lifetime.begin("manual_dex_scan") ?: return
        current.value = RescanState.Running(InitStage.Analyzing(AnalysisStep.LOADING_NATIVE, 0, 0))
        runAnalysis(background ?: { lifetime.startThread("NukeInit", it); Unit }, { error ->
            current.value = if (error is CancellationException) RescanState.Idle
            else RescanState.Failed(error.javaClass.simpleName, mirror = false)
        }, { job.close() }) {
            val (entries, analysis) = resolver.rescan(::progress)
            synchronized(this) {
                ensureRunning()
                val locks = diagnostics.read()
                val done = RescanState.Done(analysis, candidates(locks, analysis))
                try {
                    publish(entries, locks.mapTo(mutableSetOf()) { it.featureId })
                } catch (error: IOException) {
                    current.value = RescanState.Failed(error.javaClass.simpleName, mirror = true)
                    return@synchronized
                }
                resolver.adopt(entries)
                current.value = done
            }
        }
    }

    @Synchronized
    fun cancel() {
        val running = current.value as? RescanState.Running ?: return
        current.value = running.copy(cancelling = true)
    }

    private fun ensureRunning() {
        if ((current.value as? RescanState.Running)?.cancelling != false) throw CancellationException()
    }

    @Synchronized
    private fun progress(step: AnalysisStep, done: Int, total: Int) {
        ensureRunning()
        current.value = RescanState.Running(InitStage.Analyzing(step, done, total))
    }

    private fun candidates(records: List<FailureRecord>, analysis: DexAnalysis): List<FailureRecord> {
        val dex = records.filter { it.phase == FailurePhases.DEX_FIND }
        if (dex.isEmpty()) return emptyList()
        val features = requirements(dex.mapTo(mutableSetOf()) { it.featureId })
        return dex.filter { record ->
            val feature = features[record.featureId] ?: return@filter false
            val missing = feature.dexQueries.filter { resolver.nameOf(it) in analysis.failures }
            missing.isEmpty() || !feature.unusable(missing)
        }
    }

    // Never clear a later failure or one whose saved options now need an unavailable query.
    @Synchronized
    fun unlock(record: FailureRecord) {
        val result = current.value as? RescanState.Done ?: return
        if (record !in result.recoverable) return
        synchronized(diagnostics) {
            val locks = diagnostics.read()
            val eligible = candidates(locks, result.analysis)
            if (record !in eligible) {
                current.value = result.copy(recoverable = eligible)
                return
            }
            if (!diagnostics.archive(record.copy(stackTrace = ""))) {
                current.value = result.copy(archiveFailed = true)
                return
            }
            diagnostics.clear(record.featureId)
            val remaining = locks.mapTo(mutableSetOf()) { it.featureId } - record.featureId
            val failed = try {
                publish(resolver.outcomes(), remaining)
                false
            } catch (_: IOException) {
                true
            }
            current.value = result.copy(
                recoverable = eligible - record, unlocked = result.unlocked + record.featureId, mirrorFailed = failed, archiveFailed = false,
            )
        }
    }
}
