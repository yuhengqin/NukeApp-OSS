package io.github.nuke.oss.app.tiktok.feature.playback

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.reflect.ClassCache
import io.github.nuke.oss.app.shared.reflect.NamedCall
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.copyHostModel
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.ChoiceOption
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.LiveRule
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Modifier

// One playable rendition of a video: its pixel size and file size.
internal data class Rendition(val width: Int, val height: Int, val size: Long)

// Picks the rendition for a level. Sizes are ranked by pixel area, then width, then height; the largest file of the
// chosen size wins.
internal fun chooseRendition(renditions: List<Rendition>, level: String): Rendition? {
    val sizes = renditions.distinctBy { it.width to it.height }
        .sortedWith(compareBy<Rendition>({ it.width.toLong() * it.height }, { it.width }, { it.height }))
    if (sizes.isEmpty()) return null
    val picked = when (level) {
        SetVideoQuality.LOWEST -> sizes.first()
        SetVideoQuality.MEDIUM -> sizes[sizes.size / 2]
        else -> sizes.last()
    }
    return renditions.filter { it.width == picked.width && it.height == picked.height }.maxByOrNull { it.size }
}

// Chooses which bitrate every feed video plays. Each address the video carries is pointed at the chosen rendition's
// URLs and size, so whichever one the player takes it plays that rendition. Videos longer or larger than the limits
// keep the host's choice.
@HookEntry
internal class SetVideoQuality(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    options: OptionValues,
    private val awemeName: String = AWEME,
    private val itemListName: String = FEED_ITEM_LIST,
) : RuntimeFeature, UsesDexQueries, LiveRule {
    override val id = ID
    override val dexQueries = listOf(OptionQueries.FEED_ADAPTER_CHANGED, OptionQueries.FEED_RESULT)
    private class Policy(options: OptionValues) {
        val level = options.choice(LEVEL)
        val maxSeconds = options.number(SKIP_LONGER_THAN)
        val maxBytes = options.number(SKIP_LARGER_THAN) * 1024 * 1024
    }

    @Volatile private var policy = Policy(options)

    override fun update(options: OptionValues) {
        policy = Policy(options)
    }

    private val getVideo = NamedCall("getVideo")
    private val getItems = NamedCall("getItems")
    private val duration = NamedField("duration")
    private val bitRate = NamedField("bit_rate")
    private val addresses = listOf("play_addr_265", "play_addr_h264", "play_addr").map(::NamedField)
    private val entryAddresses = listOf("play_addr", "play_addr_265", "play_addr_264").map(::NamedField)
    private val urlList = NamedField("url_list")
    private val width = NamedField("width")
    private val height = NamedField("height")
    private val dataSize = NamedField("data_size")

    private class Address(val urls: List<*>, val rendition: Rendition)

    // Host models can have mutable, value-based equality. Never keep a feed alive or share a
    // saved list between two distinct videos with equal contents.
    private class Owner(owner: Any, queue: ReferenceQueue<Any>? = null) : WeakReference<Any>(owner, queue) {
        private val hash = System.identityHashCode(owner)
        override fun hashCode() = hash
        override fun equals(other: Any?) = this === other ||
            (other is Owner && get()?.let { it === other.get() } == true)
    }

    private class RateChange(val field: Field, val original: List<*>, val selected: List<*>) {
        fun restore(owner: Any) {
            if (field.get(owner) === selected) field.set(owner, original)
        }
    }

    override fun install(scope: FeatureScope) {
        val aweme = awemeName.toClass(hostClassLoader)
        val itemList = itemListName.toClass(hostClassLoader)
        val setItems = itemList.resolve().firstMethod { name = "setItems"; parameters(List::class) }.self.apply { isAccessible = true }
        val (adapterChanged, feedResult) = resolver.methods(hostClassLoader, OptionQueries.FEED_ADAPTER_CHANGED, OptionQueries.FEED_RESULT)
        val resultMethods = feedResult.declaringClass.resolve().optional(silent = true).method {
            name = feedResult.name
            parameterCount { it >= 1 }
            isSynthetic = false
        }.map { it.self }
        for (method in listOf(adapterChanged) + resultMethods) method.isAccessible = true
        val selection = scope.own(Selection())
        scope.hooks.install(setItems, HookSpec(id = "QualitySetItems", before = { call -> selection.applyAll(call.argument(0), aweme, policy) }))
        scope.hooks.install(adapterChanged, HookSpec(id = "QualityAdapter", after = { call ->
            val rules = policy
            val adapter = call.receiver
            if (call.outcome is CallOutcome.Returned && adapter != null) selection.applyAll(getItems.of(adapter)?.invoke(adapter), aweme, rules)
        }))
        resultMethods.forEachIndexed { index, method ->
            scope.hooks.install(method, HookSpec(id = "QualityResult$index", after = { call ->
                if (call.outcome !is CallOutcome.Returned) return@HookSpec
                val rules = policy
                val list = findItemList(call.argument(0), itemList, HashSet(), 0)
                if (list != null) for (field in publicListFields(list.javaClass)) selection.applyAll(field.get(list), aweme, rules)
            }))
        }
    }

    private inner class Selection : AutoCloseable {
        private val expired = ReferenceQueue<Any>()
        private val overrides = HashMap<Owner, RateChange>()
        private var closed = false

        fun applyAll(items: Any?, aweme: Class<*>, rules: Policy) {
            if (items !is List<*>) return
            for (item in items.toList()) {
                if (item == null || !aweme.isInstance(item)) continue
                val seconds = (duration.of(item)?.get(item) as? Int)?.div(1000L)
                val video = getVideo.of(item)?.invoke(item) ?: continue
                apply(video, seconds, rules)
            }
        }

        @Synchronized
        private fun apply(video: Any, seconds: Long?, rules: Policy) {
            if (closed) return
            while (true) overrides.remove(expired.poll() as? Owner ?: break)
            val owners = listOf(video) + addresses.mapNotNull { it.of(video)?.get(video) }
            // Restore only our own lists. A host refresh can replace any one of them independently.
            for (owner in owners) overrides.remove(Owner(owner))?.restore(owner)
            if (rules.maxSeconds > 0 && (seconds == null || seconds > rules.maxSeconds)) return
            val lists = owners.mapNotNull { owner ->
                val field = bitRate.of(owner) ?: return@mapNotNull null
                val entries = field.get(owner) as? List<*> ?: return@mapNotNull null
                Triple(owner, field, entries)
            }
            val found = lists.flatMap { (_, _, entries) ->
                entries.filterNotNull().flatMap { entry -> entryAddresses.mapNotNull { it.of(entry)?.get(entry)?.let(::address) } }
            }
            val chosen = chooseRendition(found.map { it.rendition }, rules.level) ?: return
            if (rules.maxBytes > 0 && chosen.size > rules.maxBytes) return
            val source = found.first { it.rendition == chosen }
            val changes = lists.mapNotNull { (owner, field, entries) ->
                if (entries.isEmpty()) return@mapNotNull null
                val selected = entries.mapTo(ArrayList()) { entry -> entry?.let { selectRate(it, source) } }
                owner to RateChange(field, entries, selected)
            }
            for ((owner, change) in changes) {
                if (change.field.get(owner) !== change.original) continue
                change.field.set(owner, change.selected)
                overrides[Owner(owner, expired)] = change
            }
        }

        @Synchronized
        override fun close() {
            closed = true
            for ((owner, change) in overrides) owner.get()?.let(change::restore)
            overrides.clear()
        }
    }

    // Preserve per-address host metadata, isolating both the models and their URL lists.
    private fun selectRate(entry: Any, source: Address): Any {
        var copy: Any? = null
        for (name in entryAddresses) {
            val slot = name.of(entry) ?: continue
            val model = slot.get(entry) ?: continue
            if (address(model) == null) continue
            val selected = copyHostModel(model)
            checkNotNull(width.of(model)).setInt(selected, source.rendition.width)
            checkNotNull(height.of(model)).setInt(selected, source.rendition.height)
            checkNotNull(dataSize.of(model)).setLong(selected, source.rendition.size)
            checkNotNull(urlList.of(model)).set(selected, ArrayList(source.urls))
            if (copy == null) copy = copyHostModel(entry)
            slot.set(copy, selected)
        }
        return copy ?: entry
    }

    private fun address(model: Any): Address? {
        val urls = (urlList.of(model)?.get(model) as? List<*>)?.takeIf { it.isNotEmpty() } ?: return null
        val w = width.of(model)?.takeIf { it.type == Int::class.javaPrimitiveType } ?: return null
        val h = height.of(model)?.takeIf { it.type == Int::class.javaPrimitiveType } ?: return null
        val size = dataSize.of(model)?.takeIf { it.type == Long::class.javaPrimitiveType } ?: return null
        return Address(urls, Rendition(w.getInt(model), h.getInt(model), size.getLong(model)))
    }

    // The coroutine result holds the feed list somewhere in its public fields; the search is bounded and never revisits.
    private fun findItemList(value: Any?, type: Class<*>, seen: MutableSet<Any>, depth: Int): Any? {
        if (value == null || depth > MAX_DEPTH || !seen.add(value)) return null
        if (type.isInstance(value)) return value
        if (value.javaClass.name.startsWith("java.")) return null
        for (field in publicFields(value.javaClass)) {
            findItemList(field.get(value), type, seen, depth + 1)?.let { return it }
        }
        return null
    }

    private val publicFieldCache = object : ClassCache<List<java.lang.reflect.Field>>() {
        override fun computeValue(type: Class<*>) = type.fields.filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
            .onEach { it.isAccessible = true }
    }

    private fun publicFields(type: Class<*>) = publicFieldCache.get(type)
    private fun publicListFields(type: Class<*>) = publicFields(type).filter { it.type == List::class.java }

    companion object : TikTokFeature {
        const val ID = "SetVideoQuality"
        const val LEVEL = "level"
        const val SKIP_LONGER_THAN = "skip-longer-than"
        const val SKIP_LARGER_THAN = "skip-larger-than"
        const val HIGHEST = "highest"
        const val MEDIUM = "medium"
        const val LOWEST = "lowest"
        const val AWEME = "com.ss.android.ugc.aweme.feed.model.Aweme"
        const val FEED_ITEM_LIST = "com.ss.android.ugc.aweme.feed.model.FeedItemList"
        private const val MAX_DEPTH = 4
        val OPTIONS = listOf(
            ChoiceOption(LEVEL, listOf(HIGHEST, MEDIUM, LOWEST)),
            NumberOption(SKIP_LONGER_THAN, default = 0, min = 0, max = 86_400),
            NumberOption(SKIP_LARGER_THAN, default = 0, min = 0, max = 10_240),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(SetVideoQuality(resolver, hostClassLoader, options(ID, OPTIONS)))
        }
    }
}
