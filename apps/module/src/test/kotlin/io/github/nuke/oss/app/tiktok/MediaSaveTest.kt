package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.settings.MediaCategory
import io.github.nuke.oss.app.shared.settings.MediaDirectories
import io.github.nuke.oss.app.shared.settings.MediaDirectory
import io.github.nuke.oss.app.shared.settings.MemoryConfigValues
import io.github.nuke.oss.app.shared.settings.ModuleConfig
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFileType
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import io.github.nuke.oss.app.tiktok.sdk.media.MediaLimit
import io.github.nuke.oss.app.tiktok.sdk.media.MediaRequest
import io.github.nuke.oss.app.tiktok.sdk.media.MediaTask
import io.github.nuke.oss.app.tiktok.sdk.media.SaveStage
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSaveTest {
    @Test fun `only category choices travel to another device and an unbound custom folder remains custom`() {
        val source = MemoryConfigValues()
        val directories = MediaDirectories(source)
        fun config(values: MemoryConfigValues) = ModuleConfig("host", values, ::preferenceKind, {}) {}
        MediaCategory.entries.forEach { directories.select(it, "content://example/tree/" + it.name) }
        val snapshot = directories.read(MediaCategory.AUDIO)
        val exported = config(source).export()
        assertFalse(exported.contains("content:"))
        assertFalse(exported.contains("local.media"))
        val target = MemoryConfigValues()
        assertEquals(4, config(target).import(exported))
        MediaCategory.entries.forEach { assertEquals(MediaDirectory.Custom(null), MediaDirectories(target).read(it)) }
        directories.reset(MediaCategory.AUDIO)
        assertEquals(MediaDirectory.Default, directories.read(MediaCategory.AUDIO))
        assertEquals(MediaDirectory.Custom("content://example/tree/AUDIO"), snapshot)
        assertEquals(MediaDirectory.Custom("content://example/tree/IMAGE"), directories.read(MediaCategory.IMAGE))
    }

    @Test fun `the six intents have four destinations and only stickers accept either images or video`() {
        assertEquals(listOf("Movies/douyin", "Pictures/douyin", "Music/douyin", "Pictures/douyin/comment",
            "Music/douyin/audio", "Pictures/douyin/avatar"), MediaKind.entries.map { it.path })
        assertEquals(MediaKind.IMAGE.category, MediaKind.AVATAR.category)
        assertEquals(MediaKind.MUSIC.category, MediaKind.VOICE.category)
        val mp4 = MediaFileType("video/mp4", "mp4")
        assertEquals(listOf(MediaKind.VIDEO, MediaKind.STICKER), MediaKind.entries.filter { it.accepts(mp4) })
        val png = MediaFileType("image/png", "png")
        assertEquals(listOf(MediaKind.IMAGE, MediaKind.STICKER, MediaKind.AVATAR), MediaKind.entries.filter { it.accepts(png) })
    }

    @Test fun `a request freezes the selected image and bounded sources without accepting a path`() {
        val candidates = mutableListOf("https://a/a", "https://a/a", "https://", "//b/b", "https://c/c", "https://d/d")
        val first = MediaRequest(MediaKind.IMAGE, candidates, "post", 1)
        candidates.clear()
        assertEquals(listOf("https://a/a", "https://b/b", "https://c/c"), first.urls)
        val urls = listOf("https://cdn/other")
        assertEquals(first.key, MediaRequest(MediaKind.IMAGE, urls, "post", 1).key)
        assertNotEquals(first.key, MediaRequest(MediaKind.IMAGE, urls, "post", 2).key)
        assertNotEquals(first.key, MediaRequest(MediaKind.IMAGE, urls, "other", 1).key)
        listOf("/absolute", "../parent", "a\\b", "a\u0000b", "D:drive", ".").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { MediaRequest(MediaKind.IMAGE, urls, name = name) }
        }
        val png = MediaFileType("image/png", "png")
        assertNotEquals(first.filename(png), first.filename(png))
    }

    @Test fun `ordinary video streams past the sticker limit even when the size is unknown`() {
        val limit = 128L * 1024 * 1024
        for (n in listOf(limit - 1, limit, limit + 1)) {
            val video = MediaTask(MediaKind.VIDEO)
            video.receive(n, null, 1)
            assertNull(video.progress.percent)
            video.receive(n, n, 1)
            assertEquals(99, video.progress.percent)
            val sticker = MediaTask(MediaKind.STICKER)
            if (n <= limit) sticker.receive(n, n, 1) else {
                assertThrows(MediaLimit::class.java) { sticker.receive(0, n, 1) }
                assertThrows(MediaLimit::class.java) { sticker.receive(n, null, 1) }
            }
        }
    }

    @Test fun `retry resets received bytes and only successful publication reaches 100`() {
        val task = MediaTask(MediaKind.STICKER)
        task.receive(7, 10, 1)
        assertEquals(70, task.progress.percent)
        task.receive(0, null, 2)
        assertEquals(0L, task.progress.received)
        assertNull(task.progress.percent)
        task.receive(4, 3, 2)
        assertNull(task.progress.percent)
        task.receive(8, 8, 2)
        for (stage in listOf(SaveStage.CONVERT, SaveStage.WRITE, SaveStage.PUBLISH)) {
            task.stage(stage)
            assertNull(task.progress.percent)
        }
        task.published()
        task.cancel()
        assertFalse(task.cancelled)
        assertEquals(100, task.progress.percent)
    }

    @Test fun `cancelling one task even during publication leaves the other active`() {
        for (stage in SaveStage.entries - SaveStage.SAVED) {
            val first = MediaTask(MediaKind.STICKER)
            val second = MediaTask(MediaKind.STICKER)
            first.stage(stage)
            var interrupted = 0
            first.abortPending = { interrupted++ }
            first.cancel()
            first.cancel()
            assertTrue(first.cancelled)
            assertEquals(1, interrupted)
            assertThrows(CancellationException::class.java) { first.stage(SaveStage.WRITE) }
            if (stage == SaveStage.PUBLISH) assertThrows(CancellationException::class.java) { first.published() }
            second.receive(3, 4, 1)
            assertEquals(75, second.progress.percent)
        }
    }
}
