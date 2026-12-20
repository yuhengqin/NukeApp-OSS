package io.github.nuke.oss.app.shared.activity

import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal interface SystemBars {
    fun onResume(refresh: () -> Unit) = Unit
    fun install(scope: FeatureScope, featureId: String)
    fun setStatusBarVisible(visible: Boolean)
    fun setNavigationBarTransparent()
}

// Reconstruct the host's flags from the live value and just the bits we changed. An already set
// layout bit belongs to the host even when both features also need it.
internal class FlagChanges {
    private var added = 0
    private var removed = 0

    fun merge(current: Int, set: Int, clear: Int = 0): Int {
        val host = (current and added.inv()) or removed
        added = set and host.inv()
        removed = clear and host
        return (host or set) and clear.inv()
    }
}

@Suppress("DEPRECATION")
internal fun layoutFlags(hidden: Boolean, navigation: Boolean): Int {
    var flags = 0
    if (hidden || navigation) flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    if (hidden) flags = flags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    if (navigation) flags = flags or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    return flags
}

// One coordinator per host, one owner per feature and one set of changes per actual window.
internal class WindowBars {
    private val windows = WeakHashMap<Window, Changes>()

    fun update(window: Window, owner: AndroidSystemBars, hidden: Boolean, navigation: Boolean) {
        val changes = windows[window] ?: if (hidden || navigation) Changes().also { windows[window] = it } else return
        if (hidden) changes.hiding.add(owner) else changes.hiding.remove(owner)
        val hadNavigation = changes.navigation.isNotEmpty()
        if (navigation) changes.navigation.add(owner) else changes.navigation.remove(owner)
        changes.apply(window, navigation || hadNavigation)
        if (changes.hiding.isEmpty() && changes.navigation.isEmpty()) windows.remove(window)
    }

    private class Changes {
        val hiding = mutableSetOf<AndroidSystemBars>()
        val navigation = mutableSetOf<AndroidSystemBars>()
        private val layout = FlagChanges()
        private val flags = FlagChanges()
        private var color: Int? = null
        private var contrast = false
        private var previousBehavior: Int? = null

        @Suppress("DEPRECATION")
        fun apply(window: Window, updateNavigation: Boolean) {
            val decor = window.decorView
            val hide = hiding.isNotEmpty()
            val transparent = navigation.isNotEmpty()
            val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            // The layout flags are reversible even on windows where the host already opted out
            // of decor fitting. Window.setDecorFitsSystemWindows has no corresponding getter.
            val current = decor.systemUiVisibility
            val next = layout.merge(current, layoutFlags(hide && !modern, transparent))
            if (current != next) decor.systemUiVisibility = next
            if (updateNavigation) applyNavigation(window, transparent)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            val controller = window.insetsController ?: return
            val type = WindowInsets.Type.statusBars()
            val transient = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hide) {
                if (decor.rootWindowInsets?.isVisible(type) != true) return
                if (previousBehavior == null) previousBehavior = controller.systemBarsBehavior
                controller.hide(type)
                controller.systemBarsBehavior = transient
            } else {
                val original = previousBehavior ?: return
                if (controller.systemBarsBehavior == transient) controller.systemBarsBehavior = original
                controller.show(type)
                previousBehavior = null
            }
        }

        @Suppress("DEPRECATION")
        private fun applyNavigation(window: Window, transparent: Boolean) {
            val current = window.attributes.flags
            val next = flags.merge(
                current,
                if (transparent) WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS else 0,
                if (transparent) WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION else 0,
            )
            if (current != next) window.setFlags(next, current xor next)
            if (transparent) {
                if (window.navigationBarColor != Color.TRANSPARENT) {
                    color = window.navigationBarColor
                    window.navigationBarColor = Color.TRANSPARENT
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && window.isNavigationBarContrastEnforced) {
                    contrast = true
                    window.isNavigationBarContrastEnforced = false
                }
            } else {
                if (window.navigationBarColor == Color.TRANSPARENT) color?.let { window.navigationBarColor = it }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && contrast) window.isNavigationBarContrastEnforced = true
                color = null
                contrast = false
            }
        }
    }
}

internal class AndroidSystemBars(private val bars: WindowBars) : SystemBars {
    private val activities = ResumedActivity()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var bound = WeakReference<Window>(null)
    @Volatile private var installed = false

    override fun install(scope: FeatureScope, featureId: String) {
        activities.install(scope, featureId, resumedActivity = { activity ->
            if (activity.javaClass.simpleName in FEED_ACTIVITIES) refresh?.invoke()
        }, pausedActivity = { if (it.window === bound.get()) release() })
        installed = true
        scope.own(AutoCloseable {
            installed = false
            onMainForCleanup { release() }
        })
    }

    private var refresh: (() -> Unit)? = null
    override fun onResume(refresh: () -> Unit) { this.refresh = refresh }

    override fun setStatusBarVisible(visible: Boolean) = request(hidden = !visible)
    override fun setNavigationBarTransparent() = request(navigation = true)

    private fun request(hidden: Boolean = false, navigation: Boolean = false) {
        val activity = activities.get()?.takeIf { it.javaClass.simpleName in FEED_ACTIVITIES } ?: return
        main.post {
            if (!installed || activities.get() !== activity) return@post
            val window = activity.window
            if (bound.get() !== window) release()
            bound = WeakReference(window)
            bars.update(window, this, hidden, navigation)
        }
    }

    private companion object {
        val FEED_ACTIVITIES = setOf("MainActivity", "DetailActivity", "UltraDetailActivity")
    }

    private fun release() {
        bound.get()?.let { bars.update(it, this, false, false) }
        bound.clear()
    }
}
