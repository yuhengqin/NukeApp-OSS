package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Rect
import android.view.View
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.app.tiktok.feature.playback.PlaybackPage
import io.github.nuke.oss.runtime.FeatureScope

internal class AndroidPlaybackPage : PlaybackPage {
    private val activities = ResumedActivity()

    override fun install(scope: FeatureScope, foreground: (Boolean) -> Unit) {
        activities.install(scope, KeepAutoPlayOn.ID, resumedActivity = { foreground(true) }, pausedActivity = { foreground(false) })
    }

    override fun visible(pager: Any): Boolean {
        val view = pager as? View ?: return false
        val window = activities.get()?.window ?: return false
        return view.isAttachedToWindow && view.rootView === window.decorView && view.hasWindowFocus() &&
            view.isShown && view.getGlobalVisibleRect(Rect())
    }
}
