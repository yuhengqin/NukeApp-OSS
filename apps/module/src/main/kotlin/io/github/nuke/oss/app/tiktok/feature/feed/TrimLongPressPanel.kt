package io.github.nuke.oss.app.tiktok.feature.feed

import com.highcapable.kavaref.KavaRef.Companion.resolve
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methodLists
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.copyHostModel
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.MultiOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Modifier

// Constructors are observe-only. Replace the new configuration's list, leaving the source groups and
// their item lists intact for other panels and subsequent configuration builds.
@HookEntry
internal class TrimLongPressPanel(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    options: OptionValues,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    private val hiddenModules = options.multi(HIDDEN_MODULES)
    private val hiddenItems = options.multi(HIDDEN_ITEMS)
    private val moduleId = NamedField("moduleId")
    private val moduleItems = NamedField("moduleItems")
    private val itemId = NamedField("itemId")

    override val dexQueries = if (hiddenModules.isNotEmpty() || hiddenItems.isNotEmpty()) listOf(OptionQueries.LONG_PRESS_CONFIG) else emptyList()

    override fun install(scope: FeatureScope) {
        if (hiddenModules.isEmpty() && hiddenItems.isEmpty()) return
        val constructors = resolver.methodLists(hostClassLoader, OptionQueries.LONG_PRESS_CONFIG).single().map { it.declaringClass }.distinct().flatMap { owner ->
            val found = owner.resolve().optional(silent = true).constructor {
                isSynthetic = false
                parameters { it.size >= 2 && it[1] == List::class.java }
            }.map { it.self }
            check(found.isNotEmpty()) { "No constructor taking a module list in ${owner.name}" }
            found
        }
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            val lists = generateSequence<Class<*>>(constructor.declaringClass) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type) && it.type.isAssignableFrom(ArrayList::class.java) }
                .onEach { it.isAccessible = true }.toList()
            check(lists.isNotEmpty()) { "No module list field in ${constructor.declaringClass.name}" }
            scope.hooks.install(constructor, HookSpec(
                id = "TrimPanel$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val config = call.receiver ?: return@HookSpec
                    val groups = call.argument(1) as? List<*> ?: return@HookSpec
                    if (groups.isEmpty()) return@HookSpec
                    val field = lists.singleOrNull { it.get(config) === groups } ?: lists.singleOrNull {
                        val stored = it.get(config) as? List<*>
                        stored != null && stored.size == groups.size && groups.indices.all { i -> stored[i] === groups[i] }
                    } ?: error("Cannot identify the module list in ${config.javaClass.name}")
                    field.set(config, trim(groups))
                },
            ))
        }
    }

    private fun trim(groups: List<*>): List<Any?> {
        val kept = ArrayList<Any?>(groups.size)
        for (group in groups) {
            if (group != null && (moduleId.of(group)?.get(group) as? String) in hiddenModules) continue
            val field = if (group == null || hiddenItems.isEmpty()) null else moduleItems.of(group)
            val items = field?.get(group) as? List<*>
            if (items == null || group == null) {
                kept.add(group)
                continue
            }
            val shown = items.filterNotTo(ArrayList()) { item ->
                item != null && (itemId.of(item)?.get(item) as? String) in hiddenItems
            }
            kept.add(copyHostModel(group).also { field.set(it, shown) })
        }
        return kept
    }

    companion object : TikTokFeature {
        const val ID = "TrimLongPressPanel"
        const val HIDDEN_MODULES = "hidden-modules"
        const val HIDDEN_ITEMS = "hidden-items"
        val MODULES = listOf("share", "feedback_control", "play_control", "play_function", "auth", "story", "listen")
        val ITEMS = listOf(
            "familiar_recommend", "2_story", "duet", "dislike", "report", "speed", "clean_mode", "video_picture_search", "watch_later",
            "listen_later", "subtitle_and_translation", "save", "download", "cache_video", "cast", "video_syncplay",
            "long_press_panel_ai_note", "homepagehot_shortcut", "danmaku_switch", "danmaku_setting", "timing_close", "auto_feed",
            "speech_control", "auto_feed_pad", "bg_play_audio", "phonepip", "padpip", "feed_share_bg_play_settings", "auth", "bubble",
            "block_post", "bg_play",
        )
        val OPTIONS = listOf(MultiOption(HIDDEN_MODULES, MODULES), MultiOption(HIDDEN_ITEMS, ITEMS))

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(TrimLongPressPanel(resolver, hostClassLoader, options(ID, OPTIONS)))
        }
    }
}
