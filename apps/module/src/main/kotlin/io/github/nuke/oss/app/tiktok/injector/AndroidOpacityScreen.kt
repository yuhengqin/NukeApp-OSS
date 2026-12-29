package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Rect
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.app.tiktok.feature.feed.VideoBottomInfo
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressTime
import io.github.nuke.oss.app.tiktok.feature.screen.OpacityLevels
import io.github.nuke.oss.app.tiktok.feature.screen.OpacityScreen
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.WeakHashMap

// The host request, the opacity cap and clean mode have distinct lifetimes. Neither a capped value
// nor clean mode's zero is a new host request.
internal class AlphaState(private var requested: Float) {
    var limit = 1f
    var hidden = false
    var page: WeakReference<View>? = null
    private var applied = requested

    fun request(value: Float): Float {
        requested = value
        applied = if (hidden) 0f else minOf(requested, limit)
        return applied
    }

    fun reconcile(actual: Float): Float = request(if (actual == applied) requested else actual)
}

// Shared by the two screen adapters of one host. View bindings and writes are main-thread only.
internal class FeedAlphas : View.OnAttachStateChangeListener {
    // GONE controls can acquire their first bounds only after clean mode releases them.
    @Volatile var onControlsRestored: (() -> Unit)? = null
    private val states = WeakHashMap<View, AlphaState>()
    private var writing: View? = null
    private class Visibility(val original: Int, val owners: MutableSet<Any> = mutableSetOf())
    private val hiddenControls = WeakHashMap<View, Visibility>()

    // Clean mode and the permanent hide list may select the same control.
    fun visibility(view: View, owner: Any, hide: Boolean) {
        if (hide) {
            hiddenControls.getOrPut(view) { Visibility(view.visibility) }.owners.add(owner)
            view.visibility = View.GONE
        } else {
            val state = hiddenControls[view] ?: return
            if (!state.owners.remove(owner) || state.owners.isNotEmpty()) return
            hiddenControls.remove(view)
            if (view.visibility == View.GONE) view.visibility = state.original
        }
    }

    fun request(view: View, value: Float): Float? =
        if (view === writing) null else states[view]?.request(value)

    fun limit(view: View, cap: Float, page: WeakReference<View>? = null) {
        if (cap < 1f || states.containsKey(view)) update(view) {
            limit = cap
            this.page = page
        }
    }

    fun clearLimits() {
        for (view in states.keys.toList()) limit(view, 1f)
    }

    fun hide(view: View, hidden: Boolean) {
        if (hidden || states.containsKey(view)) update(view) { this.hidden = hidden }
    }

    private fun update(view: View, change: AlphaState.() -> Unit) {
        val state = states.getOrPut(view) {
            view.addOnAttachStateChangeListener(this)
            AlphaState(view.alpha)
        }
        state.change()
        apply(view, state)
        if (!state.hidden && state.limit == 1f) {
            view.removeOnAttachStateChangeListener(this)
            states.remove(view)
        }
    }

    private fun apply(view: View, state: AlphaState) {
        val target = state.reconcile(view.alpha)
        if (view.alpha != target) {
            writing = view
            try { view.alpha = target } finally { writing = null }
        }
    }

    override fun onViewAttachedToWindow(view: View) {
        val page = states[view]?.page ?: return
        if (!view.belongsTo(page.get())) limit(view, 1f)
    }

    // A recycled page keeps its controls. Clean mode, unlike the user's cap, ends on detach.
    override fun onViewDetachedFromWindow(view: View) = update(view) {
        hidden = false
        if (page?.get() == null) limit = 1f
    }
}

private fun View.belongsTo(root: View?): Boolean {
    var current: View? = this
    while (current != null) {
        if (current === root) return true
        current = current.parent as? View
    }
    return false
}

internal class AndroidOpacityScreen(private val loader: ClassLoader, private val alphas: FeedAlphas) : OpacityScreen {
    private val activities = ResumedActivity()
    private val pages = WeakHashMap<View, Page>()
    private val shared = WeakHashMap<View, Float>()

    override fun install(scope: FeatureScope, featureId: String, levels: OpacityLevels) {
        if (levels.hasPageLimits) installSelection(scope, levels)
        if (levels.top < 1f) installTitle(scope)
        installInitialControls(scope, levels)

        // A settings change or a return from the background may not select another holder.
        fun refresh() {
            val decor = activities.get()?.window?.decorView ?: return
            decor.post {
                if (scope.isClosed || activities.get()?.window?.decorView !== decor) return@post
                val bounds = Rect()
                val window = snapshotOf(decor) { view ->
                    if (view.javaClass.simpleName != "VideoViewHolderRootView") return@snapshotOf true
                    if (levels.hasPageLimits && view.getGlobalVisibleRect(bounds)) select(view, levels)
                    false
                }
                for ((target, cap) in levels.limits(window)) {
                    if (target is View && target.getGlobalVisibleRect(bounds)) {
                        shared[target] = cap
                        alphas.limit(target, cap)
                    }
                }
            }
        }
        activities.install(scope, featureId, resumedActivity = { refresh() }, pausedActivity = { release() })
        scope.onActivated {
            val restore = ::refresh
            alphas.onControlsRestored = restore
            scope.own(AutoCloseable {
                if (alphas.onControlsRestored === restore) alphas.onControlsRestored = null
                onMainForCleanup(::release)
            })
        }
    }

    private fun installSelection(scope: FeatureScope, levels: OpacityLevels) {
        val holder = loader.loadClass("com.ss.android.ugc.aweme.feed.adapter.VideoViewHolder")
        val selected = holder.getDeclaredMethod("onPageSelected")
        check(selected.returnType == Void.TYPE && !Modifier.isStatic(selected.modifiers)) {
            "Unexpected VideoViewHolder.onPageSelected"
        }
        // On 40.7 the rail and intro are lazy references. The final item View identifies
        // the selected page even while it is still clipped by the pager.
        val item = holder.declaredFields.singleOrNull {
            it.type == View::class.java && Modifier.isFinal(it.modifiers) && !Modifier.isStatic(it.modifiers)
        }?.apply { isAccessible = true } ?: error("Expected one final item View on VideoViewHolder")
        scope.hooks.install(selected, HookSpec(
            id = "OpacityPageSelected",
            after = { call ->
                if (scope.isClosed || call.outcome !is CallOutcome.Returned) return@HookSpec
                val page = item.get(call.receiver) as? ViewGroup ?: return@HookSpec
                select(page, levels)
                for ((view, cap) in shared) if (view.isAttachedToWindow) alphas.limit(view, cap)
            },
        ))
    }

    // The first holder may never receive a selection, and its content can arrive in
    // stages. Observe each new control's first layout only, including late captions.
    private fun installInitialControls(scope: FeatureScope, levels: OpacityLevels) {
        val pending = WeakHashMap<View, Unit>()
        val firstLayout = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                ready(v)
            }

            fun ready(view: View) {
                if (pending.remove(view) != null) view.removeOnLayoutChangeListener(this)
                if (scope.isClosed) return
                var root: View = view
                while (root.javaClass.simpleName != "VideoViewHolderRootView") root = root.parent as? View ?: return
                pages.getOrPut(root) { Page(root, levels) }.ready(view)
            }
        }
        scope.own(AutoCloseable {
            onMainForCleanup {
                for (view in pending.keys) view.removeOnLayoutChangeListener(firstLayout)
                pending.clear()
            }
        })
        val pageControls = buildList {
            if (levels.right < 1f) add(HideFeedComponents.RIGHT_BAR)
            if (levels.bottom < 1f || levels.caption < 1f) add(VideoBottomInfo.INTRO_LAYOUT)
            if (levels.caption != levels.bottom) add("com.ss.android.ugc.aweme.feed.desc.ui.FeedDescFrameLayout")
        }
        for (name in pageControls) observeCreation(scope, name) { view ->
            if (view.isLaidOut) firstLayout.ready(view)
            else if (pending.put(view, Unit) == null) view.addOnLayoutChangeListener(firstLayout)
        }
        if (levels.bottom < 1f) {
            val bottom = "com.ss.android.ugc.aweme.homepage.tab.bottom.ui.tabbar.container.MainBottomTabContainer"
            for (name in listOf(bottom) + ProgressTime.SEEK_BARS) observeCreation(scope, name) { view ->
                shared[view] = levels.bottom
                alphas.limit(view, levels.bottom)
            }
        }
    }

    private fun observeCreation(scope: FeatureScope, name: String, created: (View) -> Unit) {
        val type = try { loader.loadClass(name) } catch (_: ClassNotFoundException) { return }
        type.declaredConstructors.filterNot { it.isSynthetic }.forEachIndexed { index, constructor ->
            scope.hooks.install(constructor, HookSpec(
                id = "Opacity${type.simpleName}$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val view = call.receiver as? View ?: return@HookSpec
                    if (call.outcome is CallOutcome.Returned) onMainForCleanup { if (!scope.isClosed) created(view) }
                },
            ))
        }
    }

    private fun select(root: View, levels: OpacityLevels) {
        pages.getOrPut(root) { Page(root, levels) }.applyLimits()
    }

    private fun release() {
        for (page in pages.values) page.close()
        pages.clear()
        shared.clear()
        alphas.clearLimits()
    }

    // Discover the controls once per holder. Reselection writes directly to the same
    // views until the host replaces them or changes which branch owns the caption.
    private inner class Page(root: View, private val levels: OpacityLevels) : TextWatcher {
        private val item = WeakReference(root)
        private val controls = WeakHashMap<View, Float>()
        private val bodies = WeakHashMap<TextView, Boolean>()

        fun ready(view: View) {
            if (controls.keys.none { it.belongsTo(view) } && bodies.keys.none { it.belongsTo(view) }) rebuild()
        }

        fun applyLimits() {
            val root = item.get() ?: return
            if (controls.isEmpty() || controls.keys.any { !it.belongsTo(root) }) rebuild()
            else for ((view, cap) in controls) alphas.limit(view, cap, item)
        }

        private fun rebuild() {
            val root = item.get() ?: return
            val tree = snapshotOf(root)
            val limits = levels.limits(tree)
            for (view in controls.keys) if (view !in limits && view.belongsTo(root)) alphas.limit(view, 1f)
            controls.clear()
            for ((target, cap) in limits) if (target is View) {
                controls[target] = cap
                alphas.limit(target, cap, item)
            }
            if (levels.caption == levels.bottom) return
            for (body in bodies.keys.toList()) if (!body.belongsTo(root)) {
                body.removeTextChangedListener(this)
                bodies.remove(body)
            }
            for (node in tree.descendants()) {
                val body = node.handle
                if (node.idName != "desc" || body !is TextView) continue
                if (body !in bodies) body.addTextChangedListener(this)
                bodies[body] = body.text.isNullOrBlank()
            }
        }

        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            if (bodies.any { (body, empty) -> body.text.isNullOrBlank() != empty }) rebuild()
        }

        fun close() {
            for (body in bodies.keys) body.removeTextChangedListener(this)
            bodies.clear()
            controls.clear()
        }
    }

    private fun installTitle(scope: FeatureScope) {
        val title = loader.loadClass("com.ss.android.ugc.aweme.homepage.tab.top.ui.titlebar.MainTitleBarContainer")
        val setter = title.getDeclaredMethod("setAlpha", Float::class.javaPrimitiveType)
        scope.hooks.install(setter, HookSpec(
            id = "TitleAlpha",
            requiredCapabilities = setOf(HookCapability.ARGUMENT_REWRITE),
            before = { call ->
                val view = call.receiver as? View ?: return@HookSpec
                val value = call.argument(0) as? Float ?: return@HookSpec
                alphas.request(view, value)?.let { if (it != value) call.setArgument(0, it) }
            },
        ))
    }
}
