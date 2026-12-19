package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.R
import io.github.nuke.oss.app.tiktok.VideoFieldsTest.Aweme
import io.github.nuke.oss.app.tiktok.VideoFieldsTest.Music
import io.github.nuke.oss.app.tiktok.VideoFieldsTest.Url
import io.github.nuke.oss.app.tiktok.feature.feed.DownloadPost
import io.github.nuke.oss.app.tiktok.feature.feed.StickerSources
import io.github.nuke.oss.app.tiktok.feature.sharing.SharePanel
import io.github.nuke.oss.app.tiktok.sdk.feed.VideoFieldsReader
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFileType
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPostTest : HookHarness() {
    class Photo(index: Int) {
        @JvmField val watermarkFreeDownloadUrlList = listOf("file:///x", "//img/original$index")
        @JvmField val downloadUrlList = listOf("//img/download$index")
        @JvmField val urlList = listOf("//img/display$index")
    }

    class Album {
        @JvmField var aid = "post"
        @JvmField var photosCurPos: Int? = null
        @JvmField var images = List(3) { Photo(it) }
    }

    private val entries = RecordingSharePanelEntries()
    private val files = RecordingMediaFiles()
    private val prompts = RecordingPrompts()
    private var dismissed = 0
    private var current: Any? = null

    private fun open(post: Any) {
        val entry = entries.added.single()
        assertTrue(entry.deferDismiss)
        val binding = checkNotNull(entry.binding)
        val expected = checkNotNull(binding(post))
        current = post
        entry.onClick("activity", post, object : SharePanel {
            override fun invoke() { dismissed++ }
            override fun isCurrent() = current?.let(binding) == expected
        })
    }

    @Test fun `video and music choices use the same sources as quick copy and submit once`() {
        enable(DownloadPost(entries, { files }, prompts))
        val post = Aweme(music = Music(Url(listOf("//cdn/music", "https://cdn/backup"))))
        open(post)
        val choice = prompts.choices.single()
        assertEquals(listOf(R.string.host_download_video, R.string.host_download_music), choice.items)
        assertEquals(0, dismissed)
        choice.onChosen(0)
        choice.onChosen(1)
        assertEquals(MediaKind.VIDEO, files.saved.single().kind)
        assertEquals(VideoFieldsReader.videoSources(post), files.saved.single().urls)
        open(post)
        prompts.choices.last().onChosen(1)
        assertEquals(MediaKind.MUSIC, files.saved.last().kind)
        assertEquals(VideoFieldsReader.musicSources(post), files.saved.last().urls)
        assertEquals(2, dismissed)
    }

    @Test fun `unavailable media is omitted and empty or cancelled choices do not save`() {
        enable(DownloadPost(entries, { files }, prompts))
        val post = Aweme(video = null)
        open(post)
        assertEquals(R.string.host_download_no_video, prompts.toasts.single().first)
        assertTrue(prompts.choices.isEmpty())
        open(Aweme())
        val choice = prompts.choices.single()
        assertEquals(R.string.host_download_no_music, choice.title)
        assertEquals(listOf(R.string.host_download_video), choice.items)
        choice.onCancel()
        choice.onChosen(0)
        assertTrue(files.saved.isEmpty())
        assertNull(entries.added.single().binding!!(Aweme(aweme_id = "0")))
    }

    @Test fun `the three zero based pages become distinct frozen one based requests`() {
        enable(DownloadPost(entries, { files }, prompts))
        val album = Album()
        for (index in album.images.indices) {
            album.photosCurPos = index
            open(album)
            val choice = prompts.choices.last()
            assertEquals(listOf(R.string.host_download_image), choice.items)
            choice.onChosen(0)
        }
        album.images = emptyList()
        assertEquals(listOf(1, 2, 3), files.saved.map { it.imageIndex })
        assertEquals(3, files.saved.distinctBy { it.key }.size)
        files.saved.forEachIndexed { index, saved ->
            assertEquals(MediaKind.IMAGE, saved.kind)
            assertEquals(listOf("https://img/original$index", "https://img/download$index", "https://img/display$index"), saved.urls)
        }
    }

    @Test fun `a missing or invalid album position never selects the first photo implicitly`() {
        enable(DownloadPost(entries, { files }, prompts))
        val album = Album()
        for (index in listOf(null, -1, 3, Int.MAX_VALUE)) {
            album.photosCurPos = index
            open(album)
            assertEquals(R.string.host_download_unknown_page, prompts.toasts.last().first)
        }
        assertTrue(prompts.choices.isEmpty())
        album.photosCurPos = null
        album.images = listOf(Photo(0))
        open(album)
        prompts.choices.single().onChosen(0)
        assertEquals(1, files.saved.single().imageIndex)
    }

    @Test fun `panel reuse, page changes, replacement and changed addresses require a fresh choice`() {
        enable(DownloadPost(entries, { files }, prompts))
        val album = Album().apply { photosCurPos = 1 }
        for (change in listOf<() -> Unit>(
            { album.photosCurPos = 2 }, { album.images = List(3) { Photo(it + 3) } },
            { album.aid = "other" }, { current = Aweme() }, { current = null },
        )) {
            open(album)
            change()
            prompts.choices.last().onChosen(0)
            assertEquals(R.string.host_download_stale, prompts.toasts.last().first)
        }
        assertEquals(5, prompts.toasts.size)
        assertTrue(files.saved.isEmpty())
        assertEquals(0, dismissed)
    }

    @Test fun `a rebound sticker never inherits the previous address and HEIC remains a still image`() {
        val emoji = MediaFeaturesTest.Emoji(MediaFeaturesTest.Url(listOf("//cdn/animated")), MediaFeaturesTest.Url(listOf("//cdn/static")))
        assertEquals(listOf("https://cdn/animated"), StickerSources.read(emoji))
        emoji.animateUrl = MediaFeaturesTest.Url(listOf("file:///invalid"))
        assertEquals(listOf("https://cdn/static"), StickerSources.read(emoji))
        emoji.staticUrl = null
        assertTrue(StickerSources.read(emoji).isEmpty())
        val type = MediaFileType.detect(byteArrayOf(0, 0, 0, 24) + "ftypheic".toByteArray())
        assertEquals(MediaFileType("image/heic", "heic"), type)
        assertTrue(MediaKind.STICKER.accepts(type))
    }
}
