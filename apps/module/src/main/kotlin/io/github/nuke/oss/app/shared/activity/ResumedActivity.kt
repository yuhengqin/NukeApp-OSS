package io.github.nuke.oss.app.shared.activity

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import com.highcapable.kavaref.KavaRef.Companion.resolve
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

// The host Activity the user currently sees, followed through Instrumentation's resume and pause calls, which every
// Activity goes through whatever it overrides. Only a weak reference is kept, and only while the owning feature's
// hooks are installed; a finishing or destroyed Activity reads as none. A feature may hold several of these (its prompts
// and its clipboard each follow the Activity), so every instance names its subscriptions apart.
internal class ResumedActivity {
    @Volatile private var resumed: WeakReference<Activity>? = null
    private val serial = SERIAL.incrementAndGet()

    fun install(
        scope: FeatureScope,
        featureId: String,
        resumedActivity: (Activity) -> Unit = {},
        pausedActivity: (Activity) -> Unit = {},
        recoverImmediately: Boolean = false,
    ) {
        val installed = java.util.concurrent.atomic.AtomicBoolean(true)
        val type = Instrumentation::class.resolve()
        val onResume = type.firstMethod { name = "callActivityOnResume"; parameters(Activity::class) }.self
        val onPause = type.firstMethod { name = "callActivityOnPause"; parameters(Activity::class) }.self
        scope.hooks.install(onResume, HookSpec(id = "$featureId:ActivityResumed#$serial", after = { call ->
            if (!installed.get()) return@HookSpec
            (call.argument(0) as? Activity)?.let {
                resumed = WeakReference(it)
                resumedActivity(it)
            }
        }))
        scope.hooks.install(onPause, HookSpec(id = "$featureId:ActivityPaused#$serial", before = { call ->
            if (!installed.get()) return@HookSpec
            val activity = call.argument(0) as? Activity ?: return@HookSpec
            if (resumed?.get() === activity) {
                resumed = null
                pausedActivity(activity)
            }
        }))
        scope.own(AutoCloseable { installed.set(false); resumed = null })
        fun recover() {
            if (installed.get() && get() == null) {
                focusedHostActivity(scope.lifetime.hostPackage)?.let {
                    resumed = WeakReference(it)
                    resumedActivity(it)
                }
            }
        }
        if (scope.replacing && scope.lifetime.hostPackage != null) {
            scope.onActivated { onMainForCleanup(::recover) }
        } else if (scope.recovering) {
            if (recoverImmediately) onMainAndWait(io.github.nuke.oss.runtime.ReloadDeadline(5_000), ::recover)
            else scope.lifetime.onRecovery(::recover)
        }
    }

    fun get(): Activity? = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    private companion object {
        val SERIAL = AtomicInteger()
    }
}

// WindowInspector is a public API from Android 10. Only a unique attached, focused host Activity is usable.
internal fun focusedHostActivity(packageName: String?): Activity? {
    if (Build.VERSION.SDK_INT < 29 || packageName == null) return null
    fun valid(activity: Activity): Boolean = activity.packageName == packageName &&
        !activity.isFinishing && !activity.isDestroyed && activity.window.decorView.isAttachedToWindow
    val candidates = LinkedHashSet<Activity>()
    for (root in WindowInspector.getGlobalWindowViews()) {
        if (!root.isAttachedToWindow || !root.hasWindowFocus()) continue
        // DecorView can carry a window-only ContextWrapper. Its content Views still expose the owning Activity
        // through public contexts, and their Activity must own this focused window.
        val views = ArrayDeque<View>().apply { add(root) }
        val owned = LinkedHashSet<Activity>()
        while (views.isNotEmpty()) {
            val view = views.removeFirst()
            if (!view.isAttachedToWindow) continue
            val activity = activityOf(view.context)
            if (activity != null && valid(activity) && activity.window.decorView.rootView === root.rootView) owned += activity
            if (view is ViewGroup) for (index in 0 until view.childCount) views.addLast(view.getChildAt(index))
        }
        if (owned.isNotEmpty()) candidates.addAll(owned)
        else activityOf(root.context)?.takeIf(::valid)?.let(candidates::add)
    }
    return candidates.singleOrNull()
}

internal fun activityOf(context: Context): Activity? {
    var current = context
    val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Context, Boolean>())
    while (current is ContextWrapper) {
        if (!visited.add(current)) return null
        if (current is Activity) return current
        val next = current.baseContext
        if (next === current) return null
        current = next
    }
    return current as? Activity
}

// A surviving Activity may not run any constructors after the settings page closes or
// a generation handoff. Look for existing views on resume or recovery, never per frame.
internal fun recoverHostViews(scope: FeatureScope, type: Class<*>, visit: (View) -> Unit) {
    fun scan(activity: Activity) {
        if (scope.isClosed || activity.isFinishing || activity.isDestroyed) return
        fun walk(view: View) {
            if (type.isInstance(view)) visit(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(activity.window.decorView)
    }
    if (scope.replacing && scope.lifetime.hostPackage != null) {
        // Settings occupies its own Activity. The surviving feed is normally paused until the user returns.
        val resumed = ResumedActivity()
        resumed.install(scope, "RecoverViews", resumedActivity = { activity ->
            activity.window.decorView.post {
                if (resumed.get() === activity && activity.window.decorView.isAttachedToWindow) scan(activity)
            }
        })
    } else if (scope.recovering) {
        scope.lifetime.onRecovery { focusedHostActivity(scope.lifetime.hostPackage)?.let(::scan) }
    }
}
