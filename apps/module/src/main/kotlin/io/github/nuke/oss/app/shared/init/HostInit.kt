package io.github.nuke.oss.app.shared.init

import io.github.nuke.oss.app.shared.dex.AnalysisStep
import io.github.nuke.oss.app.shared.dex.DexAnalysis
import io.github.nuke.oss.app.shared.settings.LanguageChoice
import io.github.nuke.oss.app.shared.settings.UiConfig
import io.github.nuke.oss.app.shared.settings.UiConfigStore
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import java.util.concurrent.atomic.AtomicBoolean

// What the first-launch setup asked. A null answer means the user has not been asked yet.
interface SetupStore {
    fun bugReports(): Boolean?
    fun setBugReports(enabled: Boolean)
}

// A set of features the first-launch setup can switch on in one go. The host adapter names the templates and their
// features; the dialog labels them by ID.
data class FeatureTemplate(val id: String, val features: Set<String>)

sealed interface InitStage {
    // Asked once, before the first analysis. Bug reports start off: sharing them is opt-in. So does every template:
    // template is the ID of the chosen one, or null to leave the switches as they are.
    data class Choices(val bugReports: Boolean, val template: String? = null) : InitStage
    // The step the search is on; done counts the targets looked up so far out of total.
    data class Analyzing(val step: AnalysisStep, val done: Int, val total: Int) : InitStage
    data class Failed(val reason: String) : InitStage
    // Every target has an outcome; the host restarts so features install from the cache.
    data class Restarting(val searched: Int, val failed: Int) : InitStage
    // Closed after a failure: the host runs without module features and the init runs again next launch.
    data object Closed : InitStage
}

data class InitState(val ui: UiConfig, val stage: InitStage, val templates: List<FeatureTemplate> = emptyList())

// NukeCore's split of the analysis bar: the native library at 2%, the Dex environment at 38%, the targets filling
// 40% to 90%, and 100% once every target has an outcome. Null for a stage that has no bar of its own.
fun InitStage.progress(): Float? = when (this) {
    is InitStage.Analyzing -> when (step) {
        AnalysisStep.LOADING_NATIVE -> 0.02f
        AnalysisStep.OPENING_DEX -> 0.38f
        AnalysisStep.SEARCHING -> 0.40f + done.toFloat() / total.coerceAtLeast(1) * 0.50f
    }
    is InitStage.Restarting -> 1f
    else -> null
}

// Shows a host's init on the host Activity in front. It installs into the init feature's scope, so its hooks and
// any open dialog go away with the feature. Restarting the host is its job, because that needs an Activity.
internal fun interface InitPresenter {
    fun install(scope: FeatureScope, init: HostInit)
}

// A host's first launch after the host or the module changed, the way NukeCore runs it: the user's choices first
// when they were never asked, then one Dex analysis over every target with progress, then a host restart. The
// adapter registers no other feature for that launch, so nothing scans Dex while the host starts.
// Owns the state; the dialog only reads it and sends intents. Intents may come from any thread.
internal class HostInit(
    override val id: String,
    private val ui: UiConfigStore,
    private val setup: SetupStore,
    private val analyze: (onProgress: (step: AnalysisStep, done: Int, total: Int) -> Unit) -> DexAnalysis,
    private val presenter: InitPresenter,
    private val logger: Logger,
    // The templates on offer and the write that stores one feature's switch as on. A template only ever switches
    // features on, and only when the choices are confirmed, so it never touches a switch the user set later.
    templates: List<FeatureTemplate> = emptyList(),
    private val enable: (featureId: String) -> Unit = {},
    private val background: ((Runnable) -> Unit)? = null,
    private val lifetime: io.github.nuke.oss.runtime.RuntimeLifetime = io.github.nuke.oss.runtime.RuntimeLifetime(),
) : RuntimeFeature {
    private val running = AtomicBoolean()
    private val mutableState = MutableStateFlow(InitState(
        ui.read(),
        if (setup.bugReports() == null) InitStage.Choices(bugReports = false) else STARTING,
        templates,
    ))
    val state: StateFlow<InitState> = mutableState.asStateFlow()

    // With the choices already answered, the analysis starts at once and the dialog shows its progress on arrival.
    override fun install(scope: FeatureScope) {
        presenter.install(scope, this)
        if (state.value.stage is InitStage.Analyzing) startAnalysis()
    }

    // Written straight away, so the dialog switches language while it is still open.
    fun setLanguage(language: LanguageChoice) {
        val updated = mutableState.updateAndGet { it.copy(ui = it.ui.copy(language = language)) }
        ui.write(updated.ui)
    }

    fun setBugReports(enabled: Boolean) = mutableState.update { current ->
        val stage = current.stage as? InitStage.Choices ?: return@update current
        current.copy(stage = stage.copy(bugReports = enabled))
    }

    // Null clears the choice. An ID that is not on offer is ignored.
    fun setTemplate(templateId: String?) = mutableState.update { current ->
        val stage = current.stage as? InitStage.Choices ?: return@update current
        if (templateId != null && current.templates.none { it.id == templateId }) return@update current
        current.copy(stage = stage.copy(template = templateId))
    }

    // The switches are stored before the answer that marks the choices as asked, so a template is never half applied
    // and then skipped. They take effect with the restart that follows the analysis.
    fun confirm() {
        val current = state.value
        val stage = current.stage as? InitStage.Choices ?: return
        val template = current.templates.firstOrNull { it.id == stage.template }
        template?.features?.forEach(enable)
        setup.setBugReports(stage.bugReports)
        logger.log("feature=$id init_choices language=${current.ui.language} bug_reports=${stage.bugReports} " +
            "template=${template?.id ?: "none"} enabled=${template?.features?.size ?: 0}")
        startAnalysis()
    }

    // No dialog can be shown, so nothing is asked: the choices stay unanswered for a later init and the analysis
    // runs anyway, taking effect the next time the host starts. Past the choices there is nothing to stand in for.
    fun continueWithoutUi(reason: String) {
        if (state.value.stage !is InitStage.Choices) return
        logger.log("feature=$id init_ui_unavailable $reason")
        startAnalysis()
    }

    fun retry() {
        if (state.value.stage is InitStage.Failed) startAnalysis()
    }

    fun close() = mutableState.update { current ->
        if (current.stage is InitStage.Failed) current.copy(stage = InitStage.Closed) else current
    }

    private fun startAnalysis() {
        val job = lifetime.begin("dex_scan") ?: return
        if (!running.compareAndSet(false, true)) { job.close(); return }
        setStage(STARTING)
        runAnalysis(background ?: { lifetime.startThread("NukeInit", it); Unit }, ::fail, { running.set(false); job.close() }) {
            val analysis = analyze { step, done, total -> setStage(InitStage.Analyzing(step, done, total)) }
            val failed = analysis.failures.keys
            logger.log("feature=$id init_analyzed searched=${analysis.searched} failed=${failed.size} " +
                failed.take(MAX_LOGGED_FAILURES).joinToString(","))
            setStage(InitStage.Restarting(analysis.searched, failed.size))
        }
    }

    private fun fail(error: Throwable) {
        logger.log("feature=$id init_failed $error")
        setStage(InitStage.Failed(error.toString()))
    }

    private fun setStage(stage: InitStage) = mutableState.update { it.copy(stage = stage) }

    private companion object {
        const val MAX_LOGGED_FAILURES = 20
        val STARTING = InitStage.Analyzing(AnalysisStep.LOADING_NATIVE, 0, 0)
    }
}

// First launch and manual scans share DexKit's worker and error boundary. Only first launch
// owns setup choices, template writes and automatic restart.
internal fun analysisThread(work: Runnable) {
    Thread(work, "NukeInit").apply { isDaemon = true }.start()
}

internal fun runAnalysis(
    background: (Runnable) -> Unit,
    fail: (Throwable) -> Unit,
    finish: () -> Unit = {},
    work: () -> Unit,
) = background(Runnable {
    try {
        work()
    } catch (error: Exception) {
        fail(error)
    } catch (error: LinkageError) {
        fail(error)
    } finally {
        finish()
    }
})
