package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import com.shakster.gifkt.GifEncoder
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.ModulePackage
import io.github.nuke.oss.app.shared.activity.onMainAndWait
import io.github.nuke.oss.app.shared.reflect.callByName
import io.github.nuke.oss.app.shared.settings.DirectoryUnavailable
import io.github.nuke.oss.app.shared.settings.MediaCategory
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.MediaDirectory
import io.github.nuke.oss.app.shared.settings.MediaTrees
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFileType
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFiles
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFormat
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import io.github.nuke.oss.app.tiktok.sdk.media.MediaLimit
import io.github.nuke.oss.app.tiktok.sdk.media.MediaNetwork
import io.github.nuke.oss.app.tiktok.sdk.media.MediaRequest
import io.github.nuke.oss.app.tiktok.sdk.media.MediaSpace
import io.github.nuke.oss.app.tiktok.sdk.media.MediaTask
import io.github.nuke.oss.app.tiktok.sdk.media.SaveStage
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.runtime.RuntimeLifetime
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

internal class AndroidMediaFiles(
    private val hostClassLoader: ClassLoader,
    private val directories: MediaDirectories?,
    private val build: BuildIdentity,
    private val logger: Logger,
    private val lifetime: RuntimeLifetime = RuntimeLifetime(),
) : MediaFiles {
    private val observers = WeakHashMap<Activity, WeakReference<AndroidMediaProgress>>()
    private val pending = ConcurrentHashMap.newKeySet<Triple<MediaKind, String?, Int?>>()

    init {
        lifetime.own { deadline ->
            onMainAndWait(deadline) {
                observers.values.forEach { it.get()?.close() }
                observers.clear()
            }
        }
    }

    override fun save(activity: Any, request: MediaRequest) {
        val owner = activity as? Activity ?: return
        if (owner.isFinishing || owner.isDestroyed) return
        val host = owner.applicationContext
        val strings = (ModulePackage.open(host, build) as? ModulePackage.Opened.Ready)?.context
            ?: return logger.log("media=${request.kind} stage=start reason=resources")
        fun notify(message: Int) = Toast.makeText(host, strings.getString(message), Toast.LENGTH_LONG).show()
        if (request.urls.isEmpty()) return notify(R.string.host_media_no_source)
        val directory = directories?.read(request.kind.category) ?: return notify(R.string.host_media_reselect)
        if (directory == MediaDirectory.Default && Build.VERSION.SDK_INT < 29 &&
            host.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            owner.requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_CODE)
            return notify(R.string.host_notice_media_permission)
        }
        val permit = lifetime.begin("media_write") ?: return logger.log("media=${request.kind} stage=start reason=runtime_closed")
        if (!pending.add(request.key)) {
            permit.close()
            return notify(R.string.host_media_pending)
        }
        var observed: Pair<AndroidMediaProgress, MediaTask>? = null
        try {
            val observer = observers[owner]?.get() ?: AndroidMediaProgress(owner, strings).also { observers[owner] = WeakReference(it) }
            val task = MediaTask(request.kind)
            observed = observer to task
            observer.observe(task)
            val feedback = WeakReference(observer)
            val main = Handler(Looper.getMainLooper())
            lifetime.startThread("nuke-media", Runnable {
                try {
                    var location: String? = null
                    val message = try {
                        val (saved, type) = saveFile(host, request, directory, task)
                        location = saved
                        if (task.kind == MediaKind.STICKER && type.mime in setOf("image/heic", "image/jpeg", "image/png")) {
                            R.string.host_sticker_static
                        } else R.string.host_media_saved
                    } catch (failure: Exception) {
                        val reason = failureReason(task, failure)
                        logger.log("media=${task.kind} stage=${task.progress.stage} reason=${failure.javaClass.simpleName}")
                        reason
                    } finally {
                        pending.remove(request.key)
                    }
                    main.post { feedback.get()?.finish(task, message, location) }
                } finally {
                    permit.close()
                }
            })
        } catch (failure: Throwable) {
            pending.remove(request.key)
            permit.close()
            observed?.let { (observer, task) -> observer.finish(task, R.string.host_media_write_failed, null) }
            throw failure
        }
    }

    private fun failureReason(task: MediaTask, failure: Exception): Int = when {
        task.cancelled -> R.string.host_media_cancelled
        failure is MediaSpace || generateSequence<Throwable>(failure) { it.cause }.take(6).any {
            (it as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC ||
                it.message?.contains("ENOSPC") == true
        } -> R.string.host_media_space
        failure is DirectoryUnavailable || failure is SecurityException -> R.string.host_media_reselect
        failure is MediaLimit -> R.string.host_media_limit
        failure is MediaNetwork -> R.string.host_media_network
        failure is MediaFormat || task.progress.stage == SaveStage.CONVERT -> R.string.host_media_invalid
        else -> R.string.host_media_write_failed
    }

    private fun saveFile(host: Context, request: MediaRequest, directory: MediaDirectory, task: MediaTask): Pair<String, MediaFileType> {
        if (directory is MediaDirectory.Custom) MediaTrees.open(host.contentResolver, directory.tree)
        val source = File.createTempFile("nuke-media-", ".media", host.cacheDir)
        var converted: File? = null
        try {
            var type = downloadFirst(request, source, task)
            var output = source
            if (request.kind == MediaKind.STICKER && type.mime == "video/mp4") {
                task.stage(SaveStage.CONVERT)
                converted = File.createTempFile("nuke-sticker-", ".gif", host.cacheDir)
                toGif(source, converted, task)
                output = converted
                type = MediaFileType("image/gif", "gif")
            } else if (type.mime == "image/vvic") {
                task.stage(SaveStage.CONVERT)
                convertVvic(source)
                type = MediaFileType("image/png", "png")
            }
            task.stage(SaveStage.WRITE)
            val name = request.filename(type)
            return when {
                directory is MediaDirectory.Custom -> saveTree(host, output, type, name, directory, task)
                Build.VERSION.SDK_INT < 29 -> saveLegacy(host, output, type, name, task)
                else -> saveScoped(host, output, type, name, task)
            } to type
        } finally {
            remove(source)
            converted?.let(::remove)
        }
    }

    private fun remove(file: File) {
        if (!file.delete() && file.exists()) logger.log("component=media stage=cleanup reason=delete")
    }

    override fun saveText(context: Any, name: String, text: String): String {
        val permit = lifetime.begin("media_write") ?: error("Media writes are unavailable while the runtime is closing")
        return permit.use { saveTextAdmitted(context, name, text) }
    }

    private fun saveTextAdmitted(context: Any, name: String, text: String): String {
        val host = (context as? Context)?.applicationContext ?: error("No host Context to save with")
        val filename = name.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(100).ifEmpty { "details.txt" }
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = host.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Nuke")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "Unable to create the file" }
            try {
                checkNotNull(resolver.openOutputStream(uri)) { "Unable to open the file" }.writer(Charsets.UTF_8).use { it.write(text) }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1) { "Unable to publish the file" }
                return "${Environment.DIRECTORY_DOWNLOADS}/Nuke/$filename"
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        }
        val directory = File(checkNotNull(host.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)) { "No documents folder" }, "Nuke")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create ${directory.name}" }
        val file = File(directory, filename)
        try {
            file.writeText(text, Charsets.UTF_8)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        return file.absolutePath
    }

    private fun write(output: File, target: java.io.OutputStream, task: MediaTask) {
        target.use { stream ->
            output.inputStream().use { input ->
                val buffer = ByteArray(BUFFER)
                var written = 0L
                while (true) {
                    task.checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    stream.write(buffer, 0, count)
                    written += count
                }
                check(written > 0 && written == output.length())
            }
        }
        task.stage(SaveStage.PUBLISH)
    }

    private fun saveLegacy(host: Context, output: File, type: MediaFileType, name: String, task: MediaTask): String {
        val path = task.kind.path
        val directory = File(Environment.getExternalStoragePublicDirectory(path.substringBefore('/')), path.substringAfter('/'))
        check(directory.isDirectory || directory.mkdirs())
        val destination = File(directory, name)
        check(destination.createNewFile())
        val scanned = CompletableFuture<Uri?>()
        fun discard(uri: Uri) = cleanup { host.contentResolver.delete(uri, null, null) == 1 }
        try {
            write(output, destination.outputStream(), task)
            task.abortPending = { scanned.cancel(false) }
            task.checkActive()
            MediaScannerConnection.scanFile(host, arrayOf(destination.path), arrayOf(type.mime)) { _, uri ->
                // A cancelled or timed out scan may still add a row after the worker has returned.
                if (!scanned.complete(uri) && uri != null) discard(uri)
            }
            checkNotNull(scanned.get(TIMEOUT.toLong(), TimeUnit.MILLISECONDS))
            task.published()
            return "$path/$name"
        } finally {
            task.abortPending = null
            if (task.progress.stage != SaveStage.SAVED) {
                if (!scanned.cancel(false)) scanned.getNow(null)?.let(::discard)
                remove(destination)
            }
        }
    }

    private fun saveScoped(host: Context, output: File, type: MediaFileType, name: String, task: MediaTask): String {
        val collection = when (task.kind.category) {
            MediaCategory.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            MediaCategory.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, task.kind.path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = host.contentResolver
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            write(output, checkNotNull(resolver.openOutputStream(uri)), task)
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1)
            task.published()
            return "${task.kind.path}/$name"
        } finally {
            if (task.progress.stage != SaveStage.SAVED) cleanup { resolver.delete(uri, null, null) == 1 }
        }
    }

    private fun saveTree(
        host: Context, output: File, type: MediaFileType, name: String, directory: MediaDirectory.Custom, task: MediaTask,
    ): String {
        val resolver = host.contentResolver
        val tree = MediaTrees.open(resolver, directory.tree)
        val uri = DocumentsContract.createDocument(resolver, tree.root, type.mime, name) ?: throw DirectoryUnavailable()
        try {
            write(output, checkNotNull(resolver.openOutputStream(uri)), task)
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val actual = resolver.query(uri, columns, null, null, null)?.use {
                check(it.moveToFirst() && (it.isNull(1) || it.getLong(1) == output.length()))
                it.getString(0)
            } ?: throw DirectoryUnavailable()
            task.published()
            return "${tree.name}/$actual"
        } finally {
            if (task.progress.stage != SaveStage.SAVED) cleanup { DocumentsContract.deleteDocument(resolver, uri) }
        }
    }

    private fun cleanup(delete: () -> Boolean) {
        try {
            if (!delete()) logger.log("component=media stage=cleanup reason=not_removed")
        } catch (failure: Exception) {
            logger.log("component=media stage=cleanup reason=${failure.javaClass.simpleName}")
        }
    }

    private fun downloadFirst(request: MediaRequest, source: File, task: MediaTask): MediaFileType {
        request.urls.forEachIndexed { index, url ->
            task.receive(0, null, index + 1)
            try {
                download(url, source, task, index + 1)
                task.checkActive()
                return identify(source, task.kind)
            } catch (failure: MediaNetwork) {
                task.checkActive()
                if (index == request.urls.lastIndex) throw failure
            } catch (failure: MediaFormat) {
                if (index == request.urls.lastIndex) throw failure
            }
        }
        throw MediaNetwork()
    }

    private fun identify(file: File, kind: MediaKind): MediaFileType {
        val header = file.inputStream().use(::header)
        val type = try { MediaFileType.detect(header) } catch (_: IllegalStateException) { throw MediaFormat() }
        if (type.mime == "video/mp4" || type.mime == "audio/mp4") {
            // The same ISO BMFF header may contain audio only, video, or both. Never relabel a video as a voice.
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.path)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString("mime").orEmpty() }
                val actual = when {
                    tracks.any { it.startsWith("video/") } -> MediaFileType("video/mp4", "mp4")
                    tracks.any { it.startsWith("audio/") } -> MediaFileType("audio/mp4", "m4a")
                    else -> throw MediaFormat()
                }
                return actual.takeIf(kind::accepts) ?: throw MediaFormat()
            } catch (_: java.io.IOException) {
                throw MediaFormat()
            } finally {
                extractor.release()
            }
        }
        if (!kind.accepts(type)) throw MediaFormat()
        if (type.mime.startsWith("image/") && type.mime != "image/vvic") {
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) throw MediaFormat()
        }
        return type
    }

    // Use the host's existing Android URLConnection stack. Read errors may retry; disk errors never do.
    private inline fun <T> network(block: () -> T): T = try {
        block()
    } catch (_: java.io.IOException) {
        throw MediaNetwork()
    }

    private fun download(url: String, target: File, task: MediaTask, attempt: Int) {
        val connection = network { URL(url).openConnection() as HttpURLConnection }
        task.abortPending = { lifetime.track(Thread({ connection.disconnect() }, "nuke-disconnect")).start() }
        try {
            task.checkActive()
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (network { connection.responseCode } != HttpURLConnection.HTTP_OK) throw MediaNetwork()
            val expected = connection.contentLengthLong.takeIf {
                it > 0 && connection.getHeaderField("Transfer-Encoding") == null &&
                    (connection.contentEncoding == null || connection.contentEncoding.equals("identity", true))
            }
            task.receive(0, expected, attempt)
            target.outputStream().use { output ->
                if (expected != null && expected > target.usableSpace) throw MediaSpace()
                network { connection.inputStream }.use { input ->
                    val buffer = ByteArray(BUFFER)
                    var total = 0L
                    while (true) {
                        task.checkActive()
                        val count = network { input.read(buffer) }
                        if (count < 0) break
                        total += count
                        task.receive(total, expected, attempt)
                        output.write(buffer, 0, count)
                    }
                    if (total == 0L || expected != null && total != expected) throw MediaNetwork()
                }
            }
        } finally {
            task.abortPending = null
            connection.disconnect()
        }
    }

    // Frames are read one at a time so a long sticker never sits in memory whole.
    private fun toGif(source: File, destination: File, task: MediaTask) {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                val mime = extractor.getTrackFormat(it).getString("mime").orEmpty()
                mime.startsWith("video/") || mime.startsWith("image/")
            } ?: error("No visual track")
            extractor.selectTrack(track)
            val timestamps = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                task.checkActive()
                require(timestamps.size < MAX_FRAMES) { "The sticker has too many frames" }
                timestamps += extractor.sampleTime
                extractor.advance()
            }
            require(timestamps.isNotEmpty()) { "No video frames" }
            retriever.setDataSource(source.path)
            SystemFileSystem.sink(Path(destination.path)).buffered().use { sink ->
                GifEncoder(sink).use { encoder ->
                    timestamps.forEachIndexed { index, time ->
                        task.checkActive()
                        val bitmap = (if (Build.VERSION.SDK_INT >= 28) runCatching { retriever.getFrameAtIndex(index) }.getOrNull() else null)
                            ?: retriever.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST)
                            ?: error("Unable to decode sticker frame $index")
                        try {
                            require(bitmap.width.toLong() * bitmap.height <= MAX_PIXELS) { "A sticker frame is too large" }
                            val pixels = IntArray(bitmap.width * bitmap.height)
                            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                            val next = timestamps.getOrNull(index + 1) ?: (time + if (index > 0) time - timestamps[index - 1] else DEFAULT_FRAME_MICROS)
                            encoder.writeFrame(pixels, bitmap.width, bitmap.height, ((next - time) / 1000).coerceAtLeast(10).milliseconds)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } finally {
            try { extractor.release() } finally { retriever.release() }
        }
    }

    // The host's own native decoder produces the bitmap; its reference is closed whether or not encoding worked, and
    // the source is only replaced after the PNG is complete.
    override fun convertVvic(file: File) {
        if (runCatching { MediaFileType.detect(file.inputStream().use(::header)).mime }.getOrNull() != "image/vvic") return
        require(file.length() <= MediaTask.LIMIT) { "VVIC image too large" }
        val bytes = file.readBytes()
        val decoder = "com.bytedance.fresco.nativeheif.Heif".toClass(hostClassLoader).resolve().optional(silent = true)
            .method { name = "toRgba"; parameterCount = 15 }.singleOrNull()
            ?: error("The VVIC decoder is unavailable")
        val data = decoder.invoke(bytes, true, bytes.size, true, 0, true, 1, true, 1, 1, -1, -1, -1, -1, true) ?: error("VVIC decoder returned null")
        val reference = data.callByName("newBitmap", null, Bitmap.Config.ARGB_8888) ?: error("VVIC bitmap unavailable")
        val temporary = File.createTempFile("nuke-vvic-", ".png", file.parentFile)
        try {
            val bitmap = reference.callByName("get") as? Bitmap ?: error("VVIC bitmap type mismatch")
            temporary.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Cannot encode the VVIC image" } }
            check(temporary.renameTo(file)) { "Cannot replace the VVIC image" }
        } finally {
            remove(temporary)
            reference.callByName("close")
        }
    }

    private fun header(input: InputStream): ByteArray {
        val bytes = ByteArray(64)
        var offset = 0
        while (offset < bytes.size) {
            val count = input.read(bytes, offset, bytes.size - offset)
            if (count <= 0) break
            offset += count
        }
        return bytes.copyOf(offset)
    }

    private companion object {
        const val REQUEST_CODE = 0x4d45
        const val TIMEOUT = 15_000
        const val BUFFER = 64 * 1024
        const val MAX_FRAMES = 3000
        const val MAX_PIXELS = 16_000_000L
        const val DEFAULT_FRAME_MICROS = 100_000L
    }
}
