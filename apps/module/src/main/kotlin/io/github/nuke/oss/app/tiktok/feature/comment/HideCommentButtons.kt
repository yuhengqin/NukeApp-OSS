package io.github.nuke.oss.app.tiktok.feature.comment

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.condition.type.Modifiers
import io.github.nuke.oss.app.shared.activity.recoverHostViews
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.CommentQueries
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Constructor
import java.lang.reflect.Field

// Whether the button group under a comment row, found by its content description, is the like or the dislike one.
// The host marks the dislike as a FrameLayout described with "踩" and the like as a LinearLayout described with "赞";
// the group is the view's parent, unless that is the list itself.
internal fun commentButtonToHide(description: String?, frame: Boolean, linear: Boolean, parentName: String, like: Boolean, dislike: Boolean): Boolean {
    if (description == null || parentName == "CommentRecyclerView") return false
    return (dislike && frame && "踩" in description) || (like && linear && "赞" in description)
}

// Hides the buttons of one older-panel comment row.
internal interface CommentButtons : AutoCloseable {
    override fun close() = Unit
    fun hide(row: Any, like: Boolean, dislike: Boolean)
}

// Hides the like and the dislike buttons under comments. The newer panel builds them from a state class whose nine
// constructor values include one flag each for showing them, so after the state is built those two flags are cleared
// in the object (the constructor cannot be rewritten before it runs). The older panel's rows are hidden by looking
// for the buttons in each row after it is bound. Whichever panel the host has is handled.
@HookEntry
internal class HideCommentButtons(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val buttons: () -> CommentButtons,
    private val logger: Logger,
    options: OptionValues,
    private val holderName: String = HOLDER,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = if (options.toggle(LIKE) || options.toggle(DISLIKE)) listOf(CommentQueries.BUTTONS_STATE, CommentQueries.COMMENT_ADAPTER) else emptyList()
    // Either panel is enough; the feature only fails when the host has neither.
    override fun unusable(missing: List<DexQuery>) = missing.size == dexQueries.size
    private val like = options.toggle(LIKE)
    private val dislike = options.toggle(DISLIKE)
    private val itemView = NamedField("itemView")

    override fun install(scope: FeatureScope) {
        if (!like && !dislike) return
        val installed = listOf(installState(scope), installAdapter(scope)).count { it }
        check(installed > 0) { "Neither comment panel has a place to hide the buttons" }
    }

    // A panel the host does not have is not an error as long as the other one is there.
    private fun located(query: DexQuery) = try {
        resolver.methods(hostClassLoader, query).single()
    } catch (failure: IllegalStateException) {
        null.also { logger.log("feature=$ID panel_skipped ${resolver.nameOf(query)}") }
    }

    // Reflection order need not match the constructor. Find the assignments on isolated
    // instances of the matched UI state without assuming obfuscated field names.
    private fun buttonFields(constructor: Constructor<*>, fields: List<Field>): Map<Int, Field>? {
        val flags = fields.filter { it.type == Boolean::class.javaPrimitiveType }
        if (flags.size != 8 || fields.size != 9 || fields.none { it.type == Int::class.javaPrimitiveType }) return null
        flags.forEach { it.isAccessible = true }
        fun sample(index: Int): List<Field> {
            val args = Array<Any>(9) { if (it == 4) 0 else it == index }
            val state = constructor.newInstance(*args)
            return flags.filter { it.getBoolean(state) }
        }
        // A previous installation is still serving calls during a settings change.
        probing.set(true)
        try {
            if (sample(-1).isNotEmpty()) return null
            val like = sample(LIKE_FLAG).singleOrNull() ?: return null
            val dislike = sample(DISLIKE_FLAG).singleOrNull() ?: return null
            if (like == dislike) return null
            return mapOf(LIKE_FLAG to like, DISLIKE_FLAG to dislike)
        } catch (error: ReflectiveOperationException) {
            logger.log("feature=$ID state_probe_failed ${error.javaClass.simpleName}")
            return null
        } finally {
            probing.remove()
        }
    }

    private fun installState(scope: FeatureScope): Boolean {
        val type = located(CommentQueries.BUTTONS_STATE)?.declaringClass ?: return false
        val bool = Boolean::class.javaPrimitiveType
        val shape = listOf(bool, bool, bool, bool, Int::class.javaPrimitiveType, bool, bool, bool, bool)
        val members = type.resolve().optional(silent = true)
        val constructor = members.firstConstructorOrNull { parameters { it == shape } }?.self ?: return false
        val fields = members.field { modifiersNot(Modifiers.STATIC) }.map { it.self }
        constructor.isAccessible = true
        val buttons = buttonFields(constructor, fields)
            ?: return false.also { logger.log("feature=$ID state_skipped ambiguous button fields") }
        val changed = java.util.ArrayList<Pair<java.lang.ref.WeakReference<Any>, Field>>()
        scope.own(AutoCloseable {
            synchronized(changed) {
                for ((reference, field) in changed) reference.get()?.let { field.setBoolean(it, true) }
                changed.clear()
            }
        })
        scope.hooks.install(constructor, HookSpec(
            id = "ButtonsState",
            requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
            after = { call ->
                if (probing.get() == true) return@HookSpec
                val state = call.receiver
                if (call.outcome is CallOutcome.Returned && state != null) {
                    synchronized(changed) {
                        if (scope.isClosed) return@HookSpec
                        if (changed.size % 128 == 0) changed.removeAll { it.first.get() == null }
                        fun hide(index: Int) {
                            val field = buttons.getValue(index)
                            if (field.getBoolean(state)) {
                                changed += java.lang.ref.WeakReference(state) to field
                                field.setBoolean(state, false)
                            }
                        }
                        if (dislike) hide(DISLIKE_FLAG)
                        if (like) hide(LIKE_FLAG)
                    }
                }
            },
        ))
        return true
    }

    private fun installAdapter(scope: FeatureScope): Boolean {
        val adapter = located(CommentQueries.COMMENT_ADAPTER)?.declaringClass ?: return false
        val local = adapter.resolve().optional(silent = true).method {
            parameters { it.size == 1 && it[0].name == holderName }
            isSynthetic = false
        }.map { it.self }.filterNot { it.name == "onViewRecycled" || it.name == "onViewDetachedFromWindow" }
        // Some versions implement row callbacks on a shared comment adapter superclass.
        val lifecycle = adapter.methods.filter { method ->
            val args = method.parameterTypes
            !method.isSynthetic && !method.declaringClass.name.startsWith("androidx.") &&
                args.firstOrNull()?.name == holderName && when (method.name) {
                    "onViewAttachedToWindow" -> args.size == 1
                    "onBindViewHolder" -> args.getOrNull(1) == Int::class.javaPrimitiveType &&
                        (args.size == 2 || args.size == 3 && args[2] == List::class.java)
                    else -> false
                }
        }
        val steps = (local + lifecycle).distinct()
        if (steps.isEmpty()) return false
        val ui = scope.own(buttons())
        // Closing a comment sheet can keep its entire list bound to the same video.
        if (scope.replacing || scope.recovering) {
            val list = try {
                hostClassLoader.loadClass("com.ss.android.ugc.aweme.comment.widget.CommentRecyclerView")
            } catch (_: ClassNotFoundException) {
                null
            }
            if (list != null) recoverHostViews(scope, list) { ui.hide(it, like, dislike) }
        }
        steps.forEachIndexed { index, step ->
            step.isAccessible = true
            scope.hooks.install(step, HookSpec(id = "CommentRow$index", after = { call ->
                if (scope.isClosed || !adapter.isInstance(call.receiver)) return@HookSpec
                val row = call.argument(0)?.let { holder -> itemView.of(holder)?.get(holder) }
                if (call.outcome is CallOutcome.Returned && row != null) ui.hide(row, like, dislike)
            }))
        }
        return true
    }

    companion object : TikTokFeature {
        const val ID = "HideCommentButtons"
        const val LIKE = "like"
        const val DISLIKE = "dislike"
        const val HOLDER = "androidx.recyclerview.widget.RecyclerView\$ViewHolder"
        private const val LIKE_FLAG = 5
        private const val DISLIKE_FLAG = 7
        private val probing = ThreadLocal<Boolean>()
        val OPTIONS = listOf(ToggleOption(LIKE), ToggleOption(DISLIKE))

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(HideCommentButtons(resolver, hostClassLoader, commentButtons, logger, options(ID, OPTIONS)))
        }
    }
}
