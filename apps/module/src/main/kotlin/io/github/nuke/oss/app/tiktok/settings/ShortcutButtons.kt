package io.github.nuke.oss.app.tiktok.settings

import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.core.Logger
import java.util.WeakHashMap
import kotlin.math.roundToInt

// The host constructs and preloads containers before their children exist. Observe only the two
// relevant container types, and make changes after the layout pass, never during traversal.
internal class ShortcutButtons(
    private val shortcuts: SettingsShortcuts,
    private val logger: Logger,
    private val guide: EntryGuide? = null,
    private val sidebar: Boolean = false,
) : AutoCloseable, View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val containers = WeakHashMap<View, Unit>()
    private val buttons = WeakHashMap<View, Unit>()
    @Volatile private var closed = false

    fun watch(container: View) {
        main.post {
            if (closed || containers.put(container, Unit) != null) return@post
            container.addOnAttachStateChangeListener(this)
            container.addOnLayoutChangeListener(this)
            insert(container)
        }
    }

    override fun onViewAttachedToWindow(v: View) { main.post { insert(v) } }
    override fun onViewDetachedFromWindow(v: View) = Unit
    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        main.post { insert(v) }
    }

    private fun insert(container: View) {
        if (closed || container !is ViewGroup || !container.isAttachedToWindow) return
        val slot = if (sidebar) sidebarSlot(container) else videoSlot(container)
        if (slot == null) return
        slot.parent.children().firstOrNull { it in buttons }?.let {
            if (it.isShown) shortcuts.bound(if (sidebar) SettingsSidebarEntry.ID else SettingsVideoEntry.ID)
            return
        }
        val module = shortcuts.resolve?.invoke(container.context)?.module ?: return
        val button = try {
            shortcutButton(slot.parent.context, module, slot.label)
        } catch (error: Resources.NotFoundException) {
            logger.log("feature=SettingsEntry shortcut_skipped module_resources_stale ${error.message}")
            return
        }
        button.setOnClickListener { view ->
            if (!closed && shortcuts.open(view)) guide?.learned()
        }
        buttons[button] = Unit
        slot.parent.addView(button, slot.index)
        if (button.isShown) shortcuts.bound(if (sidebar) SettingsSidebarEntry.ID else SettingsVideoEntry.ID)
        guide?.watch(button, module)
    }

    override fun close() {
        closed = true
        onMainForCleanup {
            main.removeCallbacksAndMessages(null)
            for (container in containers.keys) {
                container.removeOnAttachStateChangeListener(this)
                container.removeOnLayoutChangeListener(this)
            }
            for (button in buttons.keys) {
                button.setOnClickListener(null)
                (button.parent as? ViewGroup)?.removeView(button)
            }
            containers.clear()
            buttons.clear()
        }
    }
}

private class ShortcutSlot(val parent: LinearLayout, val index: Int, val label: TextView? = null)

private fun ViewGroup.children() = (0 until childCount).asSequence().map { getChildAt(it) }

// The share wrapper stays in the rail even when the user's cleanup rules hide its icon.
// Inserting immediately after it keeps dislike and autoplay in their own slots.
private fun videoSlot(container: ViewGroup): ShortcutSlot? {
    if (container !is LinearLayout || container.orientation != LinearLayout.VERTICAL) return null
    val share = container.children().singleOrNull {
        it.javaClass.name == "com.ss.android.ugc.aweme.feed.share.long_click.FrameLayoutHoldTouchListener"
    } ?: return null
    return ShortcutSlot(container, container.indexOfChild(share) + 1)
}

// A sidebar can contain a second, nested scroll view. Only the outer panel owns the visible
// top area with a horizontal group of actions. Never add a child to the scroll view itself.
private fun sidebarSlot(container: ViewGroup): ShortcutSlot? {
    val content = container.getChildAt(0) as? LinearLayout ?: return null
    for (header in content.children().filterIsInstance<ViewGroup>()) {
        if (header.visibility != View.VISIBLE) continue
        for (actions in header.children().filterIsInstance<LinearLayout>()) {
            if (actions.orientation != LinearLayout.HORIZONTAL || actions.visibility != View.VISIBLE) continue
            val native = actions.children().filterIsInstance<ViewGroup>().firstOrNull {
                it.javaClass.name.startsWith("com.ss.android.ugc.aweme.sidebar.panel.ui.template.toparea.TopAreaHorizontal")
            } ?: continue
            val label = native.children().filterIsInstance<TextView>().firstOrNull() ?: continue
            return ShortcutSlot(actions, 0, label)
        }
    }
    return null
}

internal fun Context.entryDp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

private fun shortcutButton(host: Context, module: Context, sidebarLabel: TextView?): TextView = TextView(host).apply {
    val icon = requireNotNull(module.getDrawable(R.drawable.ic_settings_entry)).mutate()
    val title = module.getString(R.string.host_entry_settings)
    gravity = Gravity.CENTER
    contentDescription = title
    isFocusable = true
    includeFontPadding = false
    if (sidebarLabel == null) {
        text = module.getString(R.string.host_entry_brand)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setShadowLayer(host.entryDp(2).toFloat(), 0f, 1f, 0x66000000)
        icon.setTint(Color.WHITE)
        icon.setBounds(0, 0, host.entryDp(27), host.entryDp(27))
        setCompoundDrawables(null, icon, null, null)
        compoundDrawablePadding = host.entryDp(3)
        layoutParams = LinearLayout.LayoutParams(host.entryDp(60), host.entryDp(58)).apply { gravity = Gravity.END }
    } else {
        text = title
        setTextColor(sidebarLabel.textColors)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, sidebarLabel.textSize)
        typeface = sidebarLabel.typeface
        icon.setBounds(0, 0, host.entryDp(18), host.entryDp(18))
        setCompoundDrawablesRelative(icon, null, null, null)
        compoundDrawablePadding = host.entryDp(5)
        setPaddingRelative(host.entryDp(6), 0, host.entryDp(12), 0)
        val nativeHeight = (sidebarLabel.parent as? View)?.height ?: 0
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, maxOf(nativeHeight, host.entryDp(36)))
    }
}
