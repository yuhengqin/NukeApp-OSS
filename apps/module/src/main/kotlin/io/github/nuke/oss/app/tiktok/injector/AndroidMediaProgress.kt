package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.nuke.oss.R
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import io.github.nuke.oss.app.tiktok.sdk.media.MediaTask
import io.github.nuke.oss.app.tiktok.sdk.media.SaveStage

// Each activity gets a non-modal stack in its own window. A paused window permanently drops its observers;
// workers only see the task and the application context, and never navigate back to a new activity.
internal class AndroidMediaProgress(private val owner: Activity, private val strings: Context) :
    Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private val rows = LinearLayout(owner).apply { orientation = LinearLayout.VERTICAL }
    private val tasks = mutableMapOf<MediaTask, Runnable>()
    private val scale = owner.resources.displayMetrics.density
    private var serial = 0
    private var closed = false
    // The comment menu can stay open after its save action. A decor child would be behind that menu.
    private val windowDelegate = lazy {
        Dialog(owner, android.R.style.Theme_Translucent_NoTitleBar).apply {
            setContentView(ScrollView(owner).apply { addView(rows) })
            window?.apply {
                setGravity(Gravity.TOP)
                setBackgroundDrawableResource(android.R.color.transparent)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
                attributes = attributes.apply { y = (48 * scale).toInt() }
                setLayout((owner.resources.displayMetrics.widthPixels - 32 * scale).toInt(), -2)
            }
        }
    }

    private val panel by windowDelegate

    fun observe(task: MediaTask) {
        if (closed) return
        val index = ++serial
        if (tasks.isEmpty()) owner.application.registerActivityLifecycleCallbacks(this)
        val title = strings.getString(when (task.kind) {
            MediaKind.VIDEO -> R.string.host_media_video
            MediaKind.IMAGE -> R.string.host_media_image
            MediaKind.MUSIC -> R.string.host_media_music
            MediaKind.STICKER -> R.string.host_media_sticker
            MediaKind.VOICE -> R.string.host_media_voice
            MediaKind.AVATAR -> R.string.host_media_avatar
        })
        val label = TextView(owner).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        val row = LinearLayout(owner).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(0xee262626.toInt()); cornerRadius = 12 * scale }
            setPadding((14 * scale).toInt(), 0, (6 * scale).toInt(), 0)
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(owner).apply {
                text = strings.getString(android.R.string.cancel)
                setOnClickListener { task.cancel(); isEnabled = false }
            })
        }
        val update = object : Runnable {
            override fun run() {
                if (task !in tasks || owner.isFinishing || owner.isDestroyed) return
                val progress = task.progress
                if (progress.stage == SaveStage.SAVED) return
                if (row.parent == null) rows.addView(row)
                if (!panel.isShowing) {
                    try { panel.show() } catch (_: WindowManager.BadTokenException) { return detach() }
                }
                val status = when (progress.stage) {
                    SaveStage.TRANSFER -> {
                        val amount = progress.percent?.let { "$it%" } ?: Formatter.formatShortFileSize(owner, progress.received)
                        strings.getString(if (progress.attempt > 1) R.string.host_media_retry else R.string.host_media_transfer, amount)
                    }
                    SaveStage.CONVERT -> strings.getString(R.string.host_media_convert)
                    SaveStage.WRITE -> strings.getString(R.string.host_media_write)
                    SaveStage.PUBLISH -> strings.getString(R.string.host_media_publish)
                    SaveStage.SAVED -> return
                }
                label.text = if (tasks.size > 1) "$title #$index  $status" else "$title  $status"
                main.postDelayed(this, 100)
            }
        }
        tasks[task] = update
        main.postDelayed(update, 300)
        // Only the UI owns views. Removing a task also removes its cancel listener.
        row.tag = task
    }

    fun finish(task: MediaTask, message: Int, location: String?) {
        if (closed) return
        main.removeCallbacks(tasks.remove(task) ?: return)
        rows.findViewWithTag<LinearLayout>(task)?.let(rows::removeView)
        if (tasks.isEmpty()) detach()
        if (owner.isFinishing || owner.isDestroyed) return
        val text = if (location == null) strings.getString(message) else strings.getString(message, location)
        Toast.makeText(owner.applicationContext, text, Toast.LENGTH_LONG).show()
    }

    private fun detach() {
        owner.application.unregisterActivityLifecycleCallbacks(this)
        tasks.values.forEach { main.removeCallbacks(it) }
        tasks.clear()
        if (windowDelegate.isInitialized() && panel.isShowing) panel.dismiss()
        rows.removeAllViews()
    }

    fun close() {
        if (closed) return
        closed = true
        detach()
    }

    override fun onActivityPaused(activity: Activity) { if (activity === owner) detach() }
    override fun onActivityDestroyed(activity: Activity) { if (activity === owner) detach() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}
