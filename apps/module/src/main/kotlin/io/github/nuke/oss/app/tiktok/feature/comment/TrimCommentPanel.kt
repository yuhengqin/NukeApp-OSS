package io.github.nuke.oss.app.tiktok.feature.comment

import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.reflect.NamedCall
import io.github.nuke.oss.app.shared.reflect.copyHostModel
import io.github.nuke.oss.app.shared.reflect.declaredMethodsNamed
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.LinesOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.CommentQueries
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

// Removes entries from the menu that opens when a comment is long-pressed. The menu is a list of groups; each group
// keeps its entries in SparseArrays of lists, and every entry has a tag naming it. The tags are only visible in the
// host, so each one is written to the module log the first time it shows up, to be copied into the list of hidden tags.
@HookEntry
internal class TrimCommentPanel(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val logger: Logger,
    options: OptionValues,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    private val hidden = options.lines(HIDDEN).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    private val tag = NamedCall("getTag")
    private val seen: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override val dexQueries = if (hidden.isNotEmpty()) listOf(CommentQueries.LONG_PRESS_PANEL) else emptyList()

    override fun install(scope: FeatureScope) {
        if (hidden.isEmpty()) return
        val anchor = resolver.methods(hostClassLoader, CommentQueries.LONG_PRESS_PANEL).single()
        val builders = anchor.declaringClass.declaredMethodsNamed(anchor.name).filter { List::class.java.isAssignableFrom(it.returnType) }
        check(builders.isNotEmpty()) { "${anchor.declaringClass.name}.${anchor.name} builds no list" }
        builders.forEachIndexed { index, builder ->
            scope.hooks.install(builder, HookSpec(id = "TrimPanel$index", requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE), after = { call ->
                val groups = (call.outcome as? CallOutcome.Returned)?.value as? List<*>
                if (groups != null) call.returnValue(groups.mapTo(ArrayList()) { it?.let(::trim) })
            }))
        }
    }

    private fun trim(group: Any): Any {
        val result = copyHostModel(group)
        for (field in generateSequence(group.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }) {
            if (field.type.simpleName != "SparseArray" || Modifier.isStatic(field.modifiers)) continue
            field.isAccessible = true
            val sparse = field.get(group) ?: continue
            val type = field.type
            val copy = type.getMethod("clone").invoke(sparse)
            val size = type.getMethod("size").invoke(sparse) as Int
            val valueAt = type.getMethod("valueAt", Int::class.javaPrimitiveType)
            val setValueAt = type.getMethod("setValueAt", Int::class.javaPrimitiveType, Any::class.java)
            for (position in 0 until size) {
                val entries = valueAt.invoke(sparse, position) as? List<*> ?: continue
                val kept = entries.filterNotTo(ArrayList()) { entry ->
                    val name = entry?.let { tag.of(it)?.invoke(it) as? String } ?: return@filterNotTo false
                    if (seen.size < MAX_LOGGED && seen.add(name)) logger.log("feature=$ID tag_seen name=$name hidden=${name in hidden}")
                    name in hidden
                }
                setValueAt.invoke(copy, position, kept)
            }
            field.set(result, copy)
        }
        return result
    }

    companion object : TikTokFeature {
        const val ID = "TrimCommentPanel"
        const val HIDDEN = "hidden"
        private const val MAX_LOGGED = 64
        val OPTIONS = listOf(LinesOption(HIDDEN))

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(TrimCommentPanel(resolver, hostClassLoader, logger, options(ID, OPTIONS)))
        }
    }
}
