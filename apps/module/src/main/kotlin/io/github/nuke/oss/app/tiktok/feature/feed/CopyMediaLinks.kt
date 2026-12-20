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
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

@HookEntry
internal class CopyMediaLinks(
    private val entries: SharePanelEntries,
    private val prompts: HostPrompts,
    private val clipboard: LinkClipboard = androidClipboard,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = SharePanelEntries.QUERIES

    override fun install(scope: FeatureScope) {
        prompts.install(scope)
        fun add(key: String, title: Int, icon: Int, sources: (Any) -> List<String>) {
            val stale = { prompts.toast(R.string.host_copy_media_stale) }
            entries.add(scope, id, SharePanelEntry(key, title, icon,
                binding = { post -> VideoFieldsReader.postId(post)?.takeIf { sources(post).isNotEmpty() } },
                onStale = stale,
            ) { activity, post, dismiss ->
                if (scope.isClosed) return@SharePanelEntry
                val source = sources(post).firstOrNull() ?: return@SharePanelEntry stale()
                val copied = try {
                    clipboard.copy(activity, source)
                } catch (_: RuntimeException) {
                    false
                }
                if (copied) dismiss()
                prompts.toast(if (copied) R.string.host_sheet_copied else R.string.host_copy_media_failed)
            })
        }
        add("CopyMusicUrl", R.string.host_copy_music_url, android.R.drawable.ic_media_play, VideoFieldsReader::musicSources)
        add("CopyVideoUrl", R.string.host_copy_video_url, android.R.drawable.ic_menu_slideshow, VideoFieldsReader::videoSources)
    }

    companion object : TikTokFeature {
        const val ID = "CopyMediaLinks"
        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(CopyMediaLinks(sharePanelEntries(), prompts(ID)))
        }
    }
}
