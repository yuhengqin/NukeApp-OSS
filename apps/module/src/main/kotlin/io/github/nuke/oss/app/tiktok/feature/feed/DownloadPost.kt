package io.github.nuke.oss.app.tiktok.feature.feed

import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.HostPrompts
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.feature.sharing.SharePanelEntries
import io.github.nuke.oss.app.tiktok.feature.sharing.SharePanelEntry
import io.github.nuke.oss.app.tiktok.sdk.feed.VideoFieldsReader
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFiles
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import io.github.nuke.oss.app.tiktok.sdk.media.MediaRequest
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.util.concurrent.atomic.AtomicBoolean

@HookEntry
internal class DownloadPost(
    private val entries: SharePanelEntries,
    private val files: () -> MediaFiles,
    private val prompts: HostPrompts,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = SharePanelEntries.QUERIES

    override fun install(scope: FeatureScope) {
        prompts.install(scope)
        val media = files()
        val stale = { prompts.toast(R.string.host_download_stale) }
        entries.add(scope, ID, SharePanelEntry(ID, R.string.host_download_post, android.R.drawable.stat_sys_download_done,
            binding = VideoFieldsReader::downloads, deferDismiss = true, onStale = stale,
        ) { activity, post, panel ->
            if (scope.isClosed) return@SharePanelEntry
            val bound = VideoFieldsReader.downloads(post) ?: return@SharePanelEntry stale()
            val choices = buildList {
                if (bound.video.isNotEmpty()) add(R.string.host_download_video to MediaRequest(MediaKind.VIDEO, bound.video, bound.postId))
                if (bound.image.isNotEmpty()) add(R.string.host_download_image to MediaRequest(MediaKind.IMAGE, bound.image, bound.postId, bound.imageIndex))
                if (bound.music.isNotEmpty()) add(R.string.host_download_music to MediaRequest(MediaKind.MUSIC, bound.music, bound.postId))
            }
            val title = when {
                bound.imageCount > 0 && bound.imageIndex == null -> R.string.host_download_unknown_page
                bound.imageCount > 0 && bound.image.isEmpty() -> R.string.host_download_no_image
                bound.imageCount == 0 && bound.video.isEmpty() -> R.string.host_download_no_video
                bound.music.isEmpty() -> R.string.host_download_no_music
                else -> R.string.host_download_post
            }
            if (choices.isEmpty()) return@SharePanelEntry prompts.toast(title)
            // Keep the native panel alive behind the chooser so a rebound or dismissed panel invalidates it.
            val pending = AtomicBoolean(true)
            prompts.choose(title, choices.map { it.first }, R.string.home_cancel, stale, { pending.set(false) }) { index ->
                if (scope.isClosed || !pending.compareAndSet(true, false)) return@choose
                val request = choices.getOrNull(index)?.second ?: return@choose stale()
                if (!panel.isCurrent()) return@choose stale()
                panel()
                media.save(activity, request)
            }
        })
    }

    companion object : TikTokFeature {
        const val ID = "DownloadPost"
        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(DownloadPost(sharePanelEntries(), mediaFiles, prompts(ID)))
        }
    }
}
