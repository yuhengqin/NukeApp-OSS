package io.github.nuke.oss.app.shared.process

import io.github.nuke.oss.app.shared.data.MiniJson
import io.github.nuke.oss.core.Logger
import java.io.File
import java.io.IOException

// What a child process of the host may know about the main process's settings. The settings store is not safe for two
// processes, so a child never opens it: the main process leaves this one file, written whole and moved into place, and
// a child only reads it once when it starts. scope identifies the host APK and cache format; a file of another scope
// reads as absent. switches holds shared switches, locked the features held off after a failure, and dex the
// Dex outcomes by cache key, including recorded lookup failures.
internal data class MirrorState(
    val scope: String,
    val switches: Map<String, Boolean>,
    val safeMode: Boolean,
    val locked: Set<String>,
    val dex: Map<String, String>,
)

internal class ProcessMirror(private val file: File) {
    // Written by the main process only. A failure to write is reported to the caller, which logs it: the children then
    // keep what the previous launch left, or nothing.
    @Throws(IOException::class)
    @Synchronized
    fun write(state: MirrorState) {
        val text = MiniJson.write(linkedMapOf(
            "scope" to state.scope,
            "switches" to state.switches,
            "safe" to state.safeMode,
            "locked" to state.locked.sorted(),
            "dex" to state.dex,
        ))
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        try {
            temporary.outputStream().use { output ->
                output.write(text.toByteArray())
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Cannot replace ${file.name}")
        } finally {
            if (temporary.isFile) temporary.delete()
        }
    }

    // A child that finds no file installs nothing, which is right until the main process writes a fresh one.
    @Synchronized
    fun delete(): Boolean {
        if (!file.delete() && file.exists()) return false
        File(file.parentFile, file.name + ".tmp").delete()
        return true
    }

    fun read(scope: String): MirrorState? {
        val text = try { file.takeIf { it.isFile }?.readText() } catch (_: IOException) { null } ?: return null
        val root = MiniJson.obj(MiniJson.parse(text)) ?: return null
        if (root["scope"] != scope) return null
        val safe = root["safe"] as? Boolean ?: return null
        val switches = MiniJson.obj(root["switches"])?.mapValues { it.value as? Boolean ?: return null } ?: return null
        val dex = MiniJson.obj(root["dex"])?.mapValues { it.value as? String ?: return null } ?: return null
        val locked = MiniJson.array(root["locked"])?.mapTo(mutableSetOf()) { it as? String ?: return null } ?: return null
        return MirrorState(scope, switches, safe, locked, dex)
    }
}

// A successful write says nothing about children that are already running.
enum class MirrorStatus { WRITTEN, FAILED }

// One writer per main generation. Always rebuild from the saved switches, even after a missing
// file or a failed edit. Keep the last published Dex generation until a rescan commits its own.
internal class ChildSettings(
    private val mirror: ProcessMirror,
    private val logger: Logger,
) {
    private var snapshot: ((Map<String, String>) -> MirrorState)? = null
    private var dex = emptyMap<String, String>()
    @Volatile var status: MirrorStatus? = null
        private set

    @Synchronized
    fun start(outcomes: Map<String, String>, read: (Map<String, String>) -> MirrorState) {
        snapshot = read
        dex = outcomes
        sync()
    }

    @Synchronized
    fun sync() {
        if (snapshot == null) return
        try {
            publish(dex)
        } catch (failure: IOException) {
            logger.log("process_mirror_failed ${failure.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun publish(outcomes: Map<String, String>) {
        val read = snapshot ?: throw IOException("Child settings unavailable")
        try {
            mirror.write(read(outcomes))
            dex = outcomes
            status = MirrorStatus.WRITTEN
        } catch (failure: IOException) {
            status = MirrorStatus.FAILED
            throw failure
        }
    }

    // A late diagnostics write must not recreate a cleaned mirror or its Dex cache.
    @Synchronized
    fun clear(): Boolean {
        if (!mirror.delete()) return false
        snapshot = null
        status = null
        return true
    }
}
