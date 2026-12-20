package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Rect
import android.view.View
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.screen.OpacityScreen
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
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

    fun hide(view: View, hidden: Boolean) {
        if (hidden || states.containsKey(view)) update(view) { this.hidden = hidden }
    }

    private fun update(view: View, change: AlphaState.() -> Unit) {
        val state = states.getOrPut(view) {
            view.addOnAttachStateChangeListener(this)
            AlphaState(view.alpha)
        }
        state.change()
        val target = state.reconcile(view.alpha)
        if (view.alpha != target) {
            writing = view
            try { view.alpha = target } finally { writing = null }
        }
        if (!state.hidden && state.limit == 1f) {
            view.removeOnAttachStateChangeListener(this)
            states.remove(view)
        }
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = update(view) { hidden = false; limit = 1f }
}

internal class AndroidOpacityScreen(private val loader: ClassLoader, private val alphas: FeedAlphas) : OpacityScreen {
    private val activities = ResumedActivity()

    override fun install(scope: FeatureScope, featureId: String, capTitle: Boolean, refresh: () -> Unit) {
        activities.install(scope, featureId, resumedActivity = { refresh() }, pausedActivity = { alphas.bind(emptyMap()) })
        scope.onActivated {
            alphas.onControlsRestored = refresh
            scope.own(AutoCloseable {
                if (alphas.onControlsRestored === refresh) alphas.onControlsRestored = null
                onMainForCleanup { alphas.bind(emptyMap()) }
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

    override fun snapshot(): CleanNode? = activities.get()?.window?.decorView?.let(::snapshotOf)

    override fun bind(limits: Map<Any, Float>) {
        val bounds = Rect()
        alphas.bind(buildMap {
            for ((view, limit) in limits) {
                if (view is View && view.isAttachedToWindow && view.getGlobalVisibleRect(bounds)) put(view, limit)
            }
        })
    }
}
