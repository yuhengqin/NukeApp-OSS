package io.github.nuke.oss.app.tiktok.sdk.media

import io.github.nuke.oss.app.shared.settings.MediaCategory
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

internal enum class MediaKind(val category: MediaCategory, val path: String = category.path) {
    VIDEO(MediaCategory.VIDEO), IMAGE(MediaCategory.IMAGE), MUSIC(MediaCategory.AUDIO),
    STICKER(MediaCategory.STICKER), VOICE(MediaCategory.AUDIO, "Music/douyin/audio"),
    AVATAR(MediaCategory.IMAGE, "Pictures/douyin/avatar");

    fun accepts(type: MediaFileType): Boolean = when (category) {
        MediaCategory.VIDEO -> type.mime.startsWith("video/")
        MediaCategory.AUDIO -> type.mime.startsWith("audio/")
        MediaCategory.IMAGE -> type.mime.startsWith("image/")
        MediaCategory.STICKER -> type.mime.startsWith("image/") || type.mime == "video/mp4"
    }
}

// The host model is never passed to a worker. A post key remains stable when its CDN signs a fresh URL.
internal class MediaRequest(
    val kind: MediaKind,
    candidates: List<String>,
    postId: String? = null,
    val imageIndex: Int? = null,
    name: String = kind.name.lowercase(),
) {
    val urls = mediaUrls(candidates).take(3)
    val key = Triple(kind, postId?.takeIf { it.isNotBlank() } ?: urls.firstOrNull(), imageIndex)
    private val stem = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(48)
    init {
        require(!name.contains("..") && name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() })
        require(stem.isNotEmpty())
        require(imageIndex == null || kind == MediaKind.IMAGE && imageIndex > 0)
    }

    fun filename(type: MediaFileType) = "${stem}_${UUID.randomUUID()}.${type.extension}"
}

internal enum class SaveStage { TRANSFER, CONVERT, WRITE, PUBLISH, SAVED }

internal data class SaveProgress(
    val stage: SaveStage = SaveStage.TRANSFER,
    val received: Long = 0,
    val total: Long? = null,
    val attempt: Int = 1,
) {
    val percent: Int? get() = when {
        stage == SaveStage.SAVED -> 100
        stage != SaveStage.TRANSFER || total == null || total <= 0 || received > total -> null
        else -> (received * 100.0 / total).toInt().coerceIn(0, 99)
    }
}

internal class MediaLimit : IOException()
internal class MediaSpace : IOException()
internal class MediaNetwork : IOException()
internal class MediaFormat : IOException()

// Publication and cancellation compete for one terminal state. If cancellation wins even during publication,
// the caller still owns the new record and must roll it back.
internal class MediaTask(val kind: MediaKind) {
    private enum class State { ACTIVE, CANCELLED, SAVED }
    private val state = AtomicReference(State.ACTIVE)
    @Volatile var progress = SaveProgress()
        private set
    @Volatile var abortPending: (() -> Unit)? = null
    val cancelled get() = state.get() == State.CANCELLED

    fun cancel() {
        if (state.compareAndSet(State.ACTIVE, State.CANCELLED)) abortPending?.invoke()
    }

    fun checkActive() {
        if (cancelled) throw CancellationException()
    }

    fun receive(bytes: Long, total: Long?, attempt: Int) {
        checkActive()
        if (kind != MediaKind.VIDEO && (bytes > LIMIT || (total ?: 0) > LIMIT)) throw MediaLimit()
        progress = SaveProgress(SaveStage.TRANSFER, bytes, total, attempt)
    }

    fun stage(next: SaveStage) {
        checkActive()
        require(next != SaveStage.SAVED)
        progress = progress.copy(stage = next)
    }

    fun published() {
        check(progress.stage == SaveStage.PUBLISH)
        if (!state.compareAndSet(State.ACTIVE, State.SAVED)) throw CancellationException()
        progress = progress.copy(stage = SaveStage.SAVED)
    }

    companion object {
        const val LIMIT = 128L * 1024 * 1024
    }
}
