package io.github.nuke.oss.app.shared.activity

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.common.closeAll
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeLifetime
import java.io.File
import java.io.IOException
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

// Starts ACTION_OPEN_DOCUMENT from the Activity in front with a request code of this picker's own and takes the answer
// out of Activity.dispatchActivityResult before the host sees it, whichever host Activity gets it (a recreated one
// included). That method is framework-internal but has kept its name and its (requestCode, resultCode, Intent) order;
// a framework without it fails the install. The chosen file is copied on a background thread into directory, which
// holds only the latest pick.
internal class AndroidFilePicker(
    private val directory: File,
    private val logger: Logger,
    private val background: ((() -> Unit) -> Unit)? = null,
) : FilePicker {
    private val activities = ResumedActivity()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val pending = AtomicReference<Pick?>()
    private val lock = Any()
    private val queued = mutableSetOf<Pick>()
    @Volatile private var closed = true
    @Volatile private var installation: Any? = null
    private lateinit var lifetime: RuntimeLifetime
    private var featureId = "file-picker"
    private var requestCode = BASE_REQUEST
    @Volatile private var maxBytes = 0L

    // Where one overload keeps the request code, the result code and the data.
    private class Delivery(val method: Method, val request: Int, val result: Int, val data: Int)

    private inner class Pick(val done: (PickResult) -> Unit, val permit: AutoCloseable, val owner: Any?) {
        private val completed = AtomicBoolean()
        fun finish(result: PickResult, closing: Boolean = false) {
            if (!completed.compareAndSet(false, true)) return
            try {
                if (closing || (!closed && installation === owner)) done(result)
            } finally {
                permit.close()
            }
        }
    }

    private fun runBackground(action: () -> Unit) {
        if (background != null) background.invoke(action)
        else lifetime.startThread("nuke-file-picker", Runnable(action))
    }

    private fun deliver(pick: Pick, action: () -> PickResult) {
        try {
            runBackground { try { pick.finish(action()) } finally { pick.permit.close() } }
        } catch (failure: Throwable) {
            pick.permit.close()
            throw failure
        }
    }

    override fun install(scope: FeatureScope, featureId: String) {
        lifetime = scope.lifetime
        closed = false
        val owner = Any()
        installation = owner
        this.featureId = featureId
        // Lower 16 bits only: androidx Activities reject larger request codes.
        // A late result from an earlier installation must never answer the new picker.
        requestCode = BASE_REQUEST + (serial.getAndIncrement() and 0x1fff)
        val deliveries = Activity::class.java.declaredMethods.filter { it.name == "dispatchActivityResult" }.mapNotNull { method ->
            val ints = method.parameterTypes.withIndex().filter { it.value == Int::class.javaPrimitiveType }.map { it.index }
            val data = method.parameterTypes.indexOf(Intent::class.java)
            if (ints.size >= 2 && data >= 0) Delivery(method.apply { isAccessible = true }, ints[0], ints[1], data) else null
        }
        check(deliveries.isNotEmpty()) { "Activity.dispatchActivityResult(…, int, int, Intent, …) is unavailable" }
        activities.install(scope, featureId)
        scope.own(AutoCloseable {
            val abandoned = synchronized(lock) {
                if (installation !== owner) return@synchronized emptyList()
                closed = true
                installation = null
                (queued.toList() + listOfNotNull(pending.getAndSet(null))).also { queued.clear() }
            }
            val releases = abandoned.map { pick -> AutoCloseable { pick.finish(PickResult.Failed("closed"), closing = true) } }
            releases.closeAll()
        })
        deliveries.forEachIndexed { index, delivery ->
            scope.hooks.install(delivery.method, HookSpec(
                id = "$featureId:Picked$index",
                requiredCapabilities = setOf(HookCapability.EARLY_RETURN),
                before = { call ->
                    if (call.argument(delivery.request) != requestCode) return@HookSpec
                    val (pick, limit) = synchronized(lock) {
                        (pending.getAndSet(null) ?: return@HookSpec) to maxBytes
                    }
                    call.returnEarly(null)
                    val activity = call.receiver as? Activity
                    val uri = (call.argument(delivery.data) as? Intent)?.data
                    when {
                        call.argument(delivery.result) != Activity.RESULT_OK || uri == null -> deliver(pick) { PickResult.Cancelled }
                        activity == null -> deliver(pick) { PickResult.Failed("no activity") }
                        else -> {
                            val resolver = activity.contentResolver
                            deliver(pick) { copy(resolver, uri, limit, pick.owner) }
                        }
                    }
                },
            ))
        }
    }

    override fun pick(mimeTypes: List<String>, maxBytes: Long, done: (PickResult) -> Unit) {
        val pick = synchronized(lock) {
            val permit = if (closed) null else lifetime.begin("file_picker")
            permit?.let { Pick(done, it, installation).also(queued::add) }
        } ?: return done(PickResult.Failed("closed"))
        val posted = main.post {
            synchronized(lock) {
                if (!queued.remove(pick) || closed) return@post
                val activity = activities.get() ?: return@post deliver(pick) { PickResult.Failed("no activity in front") }
                if (!pending.compareAndSet(null, pick)) return@post deliver(pick) { PickResult.Failed("another pick is open") }
                this.maxBytes = maxBytes
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mimeTypes.singleOrNull() ?: "*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                try {
                    activity.startActivityForResult(intent, requestCode)
                } catch (failure: ActivityNotFoundException) {
                    pending.compareAndSet(pick, null)
                    logger.log("feature=$featureId picker_unavailable ${failure.javaClass.simpleName}")
                    deliver(pick) { PickResult.Failed("no document picker") }
                } catch (failure: Throwable) {
                    pending.compareAndSet(pick, null)
                    pick.permit.close()
                    throw failure
                }
            }
        }
        if (!posted) {
            synchronized(lock) { queued.remove(pick) }
            pick.finish(PickResult.Failed("main thread unavailable"))
        }
    }

    private fun copy(resolver: ContentResolver, uri: Uri, maxBytes: Long, owner: Any?): PickResult = try {
        val name = displayName(resolver, uri)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create the pick directory")
        val previous = directory.listFiles()
        // A provider can answer after re-enabling. Never clean up a later installation's pick.
        if (closed || installation !== owner) throw IOException("File picker closed")
        previous?.forEach { it.delete() }
        val extension = name?.substringAfterLast('.', "")?.filter { it.isLetterOrDigit() }?.take(8).orEmpty()
        val input = resolver.openInputStream(uri) ?: throw IOException("The provider gave no stream")
        input.use useCopy@{ source ->
            val target = File.createTempFile("picked-", if (extension.isEmpty()) "" else ".$extension", directory)
            target.outputStream().use { sink ->
                val buffer = ByteArray(BUFFER)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (closed || installation !== owner) {
                        target.delete()
                        return@useCopy PickResult.Cancelled
                    }
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw IOException("The file is larger than ${maxBytes / 1024 / 1024} MiB")
                    sink.write(buffer, 0, read)
                }
            }
            PickResult.Picked(target, name)
        }
    } catch (failure: IOException) {
        logger.log("feature=$featureId pick_copy_failed ${failure.javaClass.simpleName}")
        PickResult.Failed(failure.message ?: failure.javaClass.simpleName)
    } catch (failure: SecurityException) {
        logger.log("feature=$featureId pick_copy_failed ${failure.javaClass.simpleName}")
        PickResult.Failed(failure.javaClass.simpleName)
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private companion object {
        val serial = java.util.concurrent.atomic.AtomicInteger()
        const val BASE_REQUEST = 0x4E00
        const val BUFFER = 64 * 1024
    }
}
