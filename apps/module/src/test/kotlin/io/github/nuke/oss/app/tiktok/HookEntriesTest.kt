package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.feature.feed.DisableDoubleTapDigg
import io.github.nuke.oss.app.tiktok.settings.SettingsEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HookEntriesTest : HookHarness() {
    private val features = generatedHookEntries.flatMap { entry -> entry.create(testServices(resolver(), loader)).map { it to entry } }

    @Test fun `every feature class in the host package is built by a generated entry`() {
        // A RuntimeFeature class without @HookEntry would silently never register, so the sources are the reference.
        val sources = File("src/main/kotlin/io/github/nuke/oss/app/tiktok")
        assertTrue(sources.absolutePath, sources.isDirectory)
        val declared = sources.walk().filter { it.extension == "kt" }.flatMap { file ->
            Regex("""(?s)\bclass (\w+)(?:\([^{]*?\))?\s*:\s*(?:RuntimeFeature|TaskFeature)\b""").findAll(file.readText()).map { it.groupValues[1] }
        }.toSet()
        val built = features.map { it.first.javaClass.simpleName }.toSet()
        // The adapter registers its own entries. TaskBinding wraps the generated tasks without adding a feature ID.
        val adapter = setOf(
            SettingsEntry::class.java.simpleName, HotReloadDexCacheGuard::class.java.simpleName, TaskBinding::class.java.simpleName,
        )
        assertEquals(emptySet<String>(), declared - built - adapter)
    }

    @Test fun `entries are ordered by qualified name and only the video shortcut and double tap protection default to on`() {
        val names = generatedHookEntries.map { (it.javaClass.enclosingClass ?: it.javaClass).name }
        assertEquals(names.sorted(), names)
        assertEquals(listOf(DisableDoubleTapDigg.ID, "SettingsVideoEntry"), features.filter { it.second.enabledByDefault }.map { it.first.id })
    }
}
