package io.github.nuke.oss.app.shared.settings

import io.github.nuke.oss.app.shared.init.ManualRescan
import io.github.nuke.oss.app.shared.script.ScriptRuntime

import android.content.Intent
import java.io.File
import android.os.Binder
import android.os.Bundle
import io.github.nuke.oss.app.shared.diagnostics.DiagnosticsStore
import io.github.nuke.oss.app.shared.environment.EnvironmentInfo
import io.github.nuke.oss.app.shared.environment.ModuleVersion
import io.github.nuke.oss.app.shared.init.SetupStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal class SettingsUpdate(val features: List<HostFeature>, val protection: SettingsProtection)

// What a host adapter hands to the settings Activity that runs inside the same host process.
internal class HostSettingsSession(
    val host: String,
    private val controller: HostSettingsController,
    val ui: UiConfigStore,
    val setup: SetupStore,
    private val readAccount: () -> HostAccount,
    val contacts: HostContacts,
    val diagnostics: DiagnosticsStore,
    val config: ModuleConfig,
    private val readEnvironment: (ModuleVersion) -> EnvironmentInfo,
    // Null when the host's script store could not be opened; the scripts page says so.
    val scripts: ScriptRuntime? = null,
    val activity: FeatureActivity = FeatureActivity { emptyList() },
    // Null when the host has no protocol sender.
    val protocol: () -> ProtocolConsole? = { null },
    // Where a feature's settings keep files, one subdirectory per feature ID; null when the host keeps none.
    val featureFiles: File? = null,
    // Null when the host has no pet feeding.
    val pets: PetConsole? = null,
    // Null when the host has no MCP server.
    val mcp: McpConsole? = null,
    val rescan: ManualRescan? = null,
    val directories: MediaDirectories? = null,
    private val lifetime: io.github.nuke.oss.runtime.RuntimeLifetime? = null,
    val worker: CoroutineDispatcher = Dispatchers.IO,
) {
    private val use = java.util.concurrent.atomic.AtomicReference<AutoCloseable?>()
    fun reserveLaunch(): Boolean {
        val owner = lifetime ?: return true
        val permit = owner.begin("settings_activity") ?: return false
        if (use.compareAndSet(null, permit)) return true
        permit.close()
        return false
    }
    fun attachActivity(): Boolean = use.get() != null || reserveLaunch()
    fun releaseActivity() { use.getAndSet(null)?.close() }
    val updates get() = controller.updates
    val promptKeywords get() = controller.promptKeywords
    fun environment(version: ModuleVersion): EnvironmentInfo = readEnvironment(version)
    fun account(): HostAccount = readAccount()
    fun entries(protection: SettingsProtection = SettingsProtection(diagnostics)) = controller.entries(protection)
    fun set(featureId: String, enabled: Boolean) = update { controller.set(featureId, enabled, it) }
    fun setOptions(featureId: String, values: Map<String, Any>) = update { controller.setOptions(featureId, values, it) }
    fun importConfig(text: String) = controller.importConfig(config, text)

    fun setSafeMode(enabled: Boolean) {
        diagnostics.setSafeMode(enabled)
        controller.protectionChanged()
    }

    fun unlock(id: String) {
        diagnostics.clear(id)
        controller.protectionChanged(id)
    }

    fun cleanConfig(): Boolean {
        rescan?.cancel()
        if (!controller.prepareClean()) return false
        config.clean()
        return true
    }

    // Failure recording may finish during an edit. Use the same holds for the rows and the debug report.
    private inline fun update(write: (SettingsProtection) -> List<HostFeature>): SettingsUpdate {
        val before = SettingsProtection(diagnostics)
        val rows = write(before)
        val after = SettingsProtection(diagnostics)
        val changed = rows.any { before.hold(it.id) != after.hold(it.id) }
        return SettingsUpdate(if (changed) entries(after) else rows, after)
    }
}

// The session travels in the launch Intent as a Binder, which stays a plain object reference inside this process.
// Another app cannot forge one, and after the host process dies the restored Intent carries a dead proxy that
// does not cast, so a recreated screen reads no session instead of a stale one.
private class SessionBinder(val session: HostSettingsSession) : Binder()

internal object HostSettingsHandoff {
    // Named as a string so host adapters never link UI classes.
    const val ACTIVITY = "io.github.nuke.oss.ui.hostsettings.HostSettingsActivity"
    private const val KEY_SESSION = "io.github.nuke.oss.app.shared.settings.SESSION"

    fun intent(stub: Intent, session: HostSettingsSession): Intent =
        stub.putExtras(Bundle().apply { putBinder(KEY_SESSION, SessionBinder(session)) })

    fun sessionOf(intent: Intent?): HostSettingsSession? =
        (intent?.extras?.getBinder(KEY_SESSION) as? SessionBinder)?.session
}
