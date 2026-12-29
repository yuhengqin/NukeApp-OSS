package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.screen.OpacityScreen
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.util.WeakHashMap

// The host request, the opacity cap and clean mode have distinct lifetimes. Neither a capped value
// nor clean mode's zero is a new host request.
internal class AlphaState(private var requested: Float) {
    var limit = 1f
    var hidden = false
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

    fun bind(limits: Map<View, Float>) {
        for (view in states.keys.toList()) {
            if (view !in limits && states[view]?.limit != 1f) update(view) { limit = 1f }
        }
        for ((view, cap) in limits) update(view) { limit = cap }
    }

    // A missing binding means this holder was detached, possibly reattached in the same frame.
    fun reapply(view: View): Boolean {
        val state = states[view] ?: return false
        if (view.alpha > state.limit || state.hidden && view.alpha != 0f) apply(view, state)
        return true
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

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = update(view) { hidden = false; limit = 1f }
}

internal class AndroidOpacityScreen(private val loader: ClassLoader, private val alphas: FeedAlphas) : OpacityScreen {
    private val activities = ResumedActivity()
    private var pages: FeedPages? = null

    private fun release() {
        pages?.close()
        pages = null
        alphas.bind(emptyMap())
    }

    override fun install(scope: FeatureScope, featureId: String, capTitle: Boolean, refresh: () -> Unit, preload: (() -> Unit)?) {
        activities.install(scope, featureId, resumedActivity = { activity ->
            pages?.close()
            pages = preload?.let { FeedPages(activity.window.decorView, alphas, it) }
            refresh()
        }, pausedActivity = { release() })
        scope.onActivated {
            alphas.onControlsRestored = refresh
            scope.own(AutoCloseable {
                if (alphas.onControlsRestored === refresh) alphas.onControlsRestored = null
                onMainForCleanup(::release)
            })
        }
        if (!capTitle) return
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

    override fun snapshot(): CleanNode? {
        val root = activities.get()?.window?.decorView?.let(::snapshotOf) ?: return null
        pages?.remember(root)
        return root
    }

    override fun bind(limits: Map<Any, Float>) {
        val bounds = Rect()
        alphas.bind(buildMap {
            for ((view, limit) in limits) {
                if (view !is View || !view.isAttachedToWindow) continue
                // Adjacent pages are clipped by the pager even though their controls are ready.
                if (pages?.track(view) == true || view.getGlobalVisibleRect(bounds)) put(view, limit)
            }
        })
    }
}

// Remember only feed containers and capped controls from the last plan. Ordinary draws
// never need to traverse the window, including when another Activity is in front.
private class FeedPages(root: View, private val alphas: FeedAlphas, private val preload: () -> Unit) :
    ViewTreeObserver.OnPreDrawListener {
    private val decor = WeakReference(root)
    private val containers = WeakHashMap<ViewGroup, Int>()
    private val captions = WeakHashMap<TextView, Boolean>()
    private val controls = WeakHashMap<View, Unit>()
    private var firstDraw = true

    init {
        root.viewTreeObserver.addOnPreDrawListener(this)
    }

    fun remember(root: CleanNode) {
        controls.clear()
        containers.clear()
        captions.clear()
        fun watch(view: Any?) {
            if (view is ViewGroup && view.isAttachedToWindow) containers[view] = view.childCount
        }
        fun visit(node: CleanNode, inPage: Boolean, inCaption: Boolean) {
            val page = inPage || node.simpleName == "VideoViewHolderRootView"
            val caption = inCaption || node.simpleName == "FeedDescFrameLayout"
            when (node.simpleName) {
                "RTViewPager" -> watch(node.handle)
                "VideoViewHolderRootView", "AwemeIntroInfoLayout", "FeedDescFrameLayout", "FeedRightScaleView" -> if (page) {
                    watch(node.parent?.handle)
                    watch(node.handle)
                }
            }
            // An empty placeholder uses the bottom opacity until the host supplies the caption.
            val body = node.handle
            if (page && caption && node.idName == "desc" && body is TextView && body.isAttachedToWindow) {
                captions[body] = node.text.isNullOrBlank()
            }
            for (child in node.children) visit(child, page, caption)
        }
        visit(root, false, false)
    }

    fun track(view: View): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent.javaClass.simpleName == "VideoViewHolderRootView") {
                controls[view] = Unit
                return true
            }
            parent = parent.parent
        }
        return false
    }

    override fun onPreDraw(): Boolean {
        if (firstDraw || needsPlan()) {
            firstDraw = false
            preload()
        }
        return true
    }

    private fun needsPlan(): Boolean {
        for ((view, count) in containers) if (!view.isAttachedToWindow || view.childCount != count) return true
        for ((body, blank) in captions) if (!body.isAttachedToWindow || body.text.isNullOrBlank() != blank) return true
        for (view in controls.keys) if (!alphas.reapply(view)) return true
        return false
    }

    fun close() {
        decor.get()?.viewTreeObserver?.removeOnPreDrawListener(this)
        containers.clear()
        captions.clear()
        controls.clear()
        decor.clear()
    }
}
