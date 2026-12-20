package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.ModulePackage
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.playback.AutoPlayButton
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.runtime.FeatureScope
import java.util.Collections
import java.util.WeakHashMap

// Main-thread only. A detached column can return with the same instance. Keep the listener
// on the column, but release its switch and click target until it attaches again.
internal class AndroidAutoPlayButton(private val build: BuildIdentity, private val logger: Logger) :
    AutoPlayButton, View.OnAttachStateChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val bars: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
    private val switches: MutableSet<SwitchImage> = Collections.newSetFromMap(WeakHashMap())
    private var embedded = false
    private var reported = false
    private var active: () -> Boolean = { false }
    private var onClick: () -> Unit = {}
    @Volatile private var closed = false
    private var fromLeft = START_LEFT
    private var fromTop = START_TOP

    override fun install(scope: FeatureScope, embedded: Boolean) {
        this.embedded = embedded
        if (!embedded) return
        val activities = ResumedActivity()
        activities.install(scope, KeepAutoPlayOn.ID, resumedActivity = { activity ->
            if (activity.javaClass.simpleName == "MainActivity") main.postDelayed({
                if (!closed && !reported && activities.get() === activity && switches.isEmpty()) {
                    reported = true
                    val opened = ModulePackage.open(activity, build)
                    if (opened is ModulePackage.Opened.Ready) {
                        Toast.makeText(activity, opened.context.getString(R.string.host_autoplay_unavailable), Toast.LENGTH_LONG).show()
                    }
                    unavailable()
                }
            }, 5000L)
        })
    }

    override fun unavailable() = logger.log("feature=${KeepAutoPlayOn.ID} button_unavailable embedded=$embedded")

    override fun attach(bar: Any, active: () -> Boolean, onClick: () -> Unit) {
        val view = bar as? View ?: return unavailable()
        main.post {
            if (closed || !bars.add(view)) return@post
            this.active = active
            this.onClick = onClick
            view.addOnAttachStateChangeListener(this)
            if (view.isAttachedToWindow) onViewAttachedToWindow(view)
        }
    }

    override fun onViewAttachedToWindow(bar: View) {
        // Wait until the host has finished dispatching attach to the column's existing children.
        main.post {
            if (closed || !bar.isAttachedToWindow || bar !in bars) return@post
            val activity = activityOf(bar.context) ?: return@post unavailable()
            val parent = if (embedded) {
                (bar as? LinearLayout)?.takeIf { it.orientation == LinearLayout.VERTICAL }
            } else activity.findViewById<ViewGroup>(android.R.id.content)
            if (parent == null) return@post unavailable()
            switches.firstOrNull { it.parent === parent && it.bars.isNotEmpty() }?.let {
                it.bars += bar
                it.show(active())
                return@post
            }
            val opened = ModulePackage.open(activity, build)
            if (opened !is ModulePackage.Opened.Ready) return@post unavailable()
            val module = opened.context
            val view = if (embedded) {
                val density = activity.resources.displayMetrics.density
                SwitchImage(activity, module).apply {
                    layoutParams = LinearLayout.LayoutParams((60 * density).toInt(), (48 * density).toInt()).apply {
                        gravity = Gravity.END
                    }
                    val padding = (10 * density).toInt()
                    setPadding(padding, padding, padding, padding)
                }
            } else FloatingSwitch(activity, module, fromLeft, fromTop) { left, top ->
                fromLeft = left
                fromTop = top
            }
            view.tag = TAG
            view.bars += bar
            view.setOnClickListener { if (!closed) onClick() }
            view.show(active())
            switches += view
            parent.addView(view)
        }
    }

    override fun onViewDetachedFromWindow(bar: View) {
        // Modifying the child list during detach can break the host's traversal.
        for (view in switches.toList()) if (view.bars.remove(bar) && view.bars.isEmpty()) {
            view.setOnClickListener(null)
            main.post {
                (view.parent as? ViewGroup)?.removeView(view)
                switches.remove(view)
            }
        }
    }

    override fun update(active: Boolean) {
        main.post { if (!closed) switches.forEach { it.show(active) } }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        onMainForCleanup {
            bars.forEach { it.removeOnAttachStateChangeListener(this) }
            bars.clear()
            switches.toList().forEach {
                it.setOnClickListener(null)
                (it.parent as? ViewGroup)?.removeView(it)
            }
            switches.clear()
            onClick = {}
            active = { false }
        }
    }

    private open class SwitchImage(context: Context, module: Context) : ImageView(context) {
        val bars: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
        private val onText = module.getString(R.string.host_autoplay_on_description)
        private val offText = module.getString(R.string.host_autoplay_off_description)

        init { setImageDrawable(module.getDrawable(R.drawable.ic_host_autoplay)) }

        fun show(on: Boolean) {
            isSelected = on
            imageAlpha = if (on) 255 else 115
            contentDescription = if (on) onText else offText
        }
    }

    private fun activityOf(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    // The round button. A touch that moves past the touch slop drags it within its parent; one that does not is a click.
    private class FloatingSwitch(
        context: Context,
        module: Context,
        private var fromLeft: Float,
        private var fromTop: Float,
        private val moved: (left: Float, top: Float) -> Unit,
    ) : SwitchImage(context, module) {
        private val size = (SIZE_DP * context.resources.displayMetrics.density).toInt()
        private val margin = MARGIN_DP * context.resources.displayMetrics.density
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var placedWidth = 0
        private var placedHeight = 0
        private var dragging = false
        private var touchX = 0f
        private var touchY = 0f
        private var startX = 0f
        private var startY = 0f
        private val sync = ViewTreeObserver.OnGlobalLayoutListener {
            place()
            val wanted = if (bars.any { it.isShown && it.width > 0 }) VISIBLE else GONE
            if (visibility != wanted) visibility = wanted
        }

        init {
            setPadding(size / 4, size / 4, size / 4, size / 4)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(0x66, 0, 0, 0))
            }
            elevation = ELEVATION
            visibility = GONE
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnGlobalLayoutListener(sync)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnGlobalLayoutListener(sync)
            super.onDetachedFromWindow()
        }

        // The window's size is only known after its first layout, so the first position waits for it.
        private fun place() {
            val box = parent as? View ?: return
            if (box.width <= 0 || box.height <= 0 || (placedWidth == box.width && placedHeight == box.height)) return
            placedWidth = box.width
            placedHeight = box.height
            moveTo(fromLeft * (box.width - size), fromTop * (box.height - size))
        }

        private fun moveTo(left: Float, top: Float) {
            val box = parent as? View ?: return
            x = left.coerceIn(margin, (box.width - size - margin).coerceAtLeast(margin))
            y = top.coerceIn(margin, (box.height - size - margin).coerceAtLeast(margin))
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    touchX = event.rawX
                    touchY = event.rawY
                    startX = x
                    startY = y
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!dragging && dx * dx + dy * dy > slop * slop) dragging = true
                    if (dragging) moveTo(startX + dx, startY + dy)
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) remember() else performClick()
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) remember()
                    dragging = false
                }
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()

        private fun remember() {
            val box = parent as? View ?: return
            val freeWidth = (box.width - size).coerceAtLeast(1)
            val freeHeight = (box.height - size).coerceAtLeast(1)
            fromLeft = (x / freeWidth).coerceIn(0f, 1f)
            fromTop = (y / freeHeight).coerceIn(0f, 1f)
            moved(fromLeft, fromTop)
        }
    }

    companion object {
        const val TAG = "nuke-autoplay"
        private const val START_LEFT = 1f
        private const val START_TOP = 0.45f
        private const val SIZE_DP = 44
        private const val MARGIN_DP = 8
        private const val ELEVATION = 8f
    }
}
