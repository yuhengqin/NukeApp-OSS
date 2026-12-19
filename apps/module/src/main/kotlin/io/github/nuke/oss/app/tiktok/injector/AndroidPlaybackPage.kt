package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.app.tiktok.feature.playback.PlaybackPage
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressTime
import io.github.nuke.oss.app.tiktok.feature.playback.SeekAction
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope

internal class AndroidPlaybackPage : PlaybackPage {
    private val activities = ResumedActivity()

    override fun install(scope: FeatureScope, foreground: (Boolean) -> Unit) {
        activities.install(scope, KeepAutoPlayOn.ID, resumedActivity = { foreground(true) }, pausedActivity = { foreground(false) })
    }

    // The seek bar is a sibling of the pager on this host. It receives duplicate, unhandled
    // downs before taking over a drag. Only a handled release can confirm its destination.
    override fun observeSeek(scope: FeatureScope, loader: ClassLoader, listener: (Any, SeekAction) -> Unit) {
        for (name in ProgressTime.SEEK_BARS) {
            val type = try { loader.loadClass(name) } catch (_: ClassNotFoundException) { continue }
            if (!SeekBar::class.java.isAssignableFrom(type)) continue
            val touch = try { type.getDeclaredMethod("onTouchEvent", MotionEvent::class.java) } catch (_: NoSuchMethodException) { continue }
            scope.hooks.install(touch, HookSpec(id = "AutoplaySeek${type.simpleName}", after = { call ->
                val bar = call.receiver as? SeekBar ?: return@HookSpec
                val event = call.argument(0) as? MotionEvent ?: return@HookSpec
                val handled = (call.outcome as? CallOutcome.Returned)?.value == true
                val action = when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> SeekAction.Start
                    MotionEvent.ACTION_UP -> if (handled && bar.max > 0) SeekAction.Release(bar.progress.toDouble() / bar.max) else SeekAction.Cancel
                    MotionEvent.ACTION_CANCEL -> SeekAction.Cancel
                    else -> return@HookSpec
                }
                if (visible(bar)) listener(bar, action)
            }))
        }
    }

    override fun visible(pager: Any): Boolean {
        val view = pager as? View ?: return false
        val window = activities.get()?.window ?: return false
        return view.isAttachedToWindow && view.rootView === window.decorView && view.hasWindowFocus() &&
            view.isShown && view.getGlobalVisibleRect(Rect())
    }
}
