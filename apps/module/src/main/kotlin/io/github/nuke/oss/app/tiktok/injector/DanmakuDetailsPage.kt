package io.github.nuke.oss.app.tiktok.injector

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.graphics.ColorUtils
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CaretDown
import com.adamglin.phosphoricons.regular.CaretLeft
import com.adamglin.phosphoricons.regular.CaretRight
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.activityOf
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuDetails
import kotlin.math.roundToInt

// Keep Douyin's own scroll container, drag handle, window and dim layer throughout navigation.
internal class DanmakuDetailsPage(
    private val column: LinearLayout,
    private val module: Context,
    private val ink: Int,
    details: DanmakuDetails,
    private val current: () -> Boolean,
) : LinearLayout(column.context) {
    private val menu = (0 until column.childCount).map(column::getChildAt).filter { it.visibility == VISIBLE }
    private val scroll = column.parent as? View
    private val originalY = scroll?.scrollY ?: 0
    private val secondary = ColorUtils.setAlphaComponent(ink, 160)
    private val divider = ColorUtils.setAlphaComponent(ink, 22)
    private val ripple = ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 14))
    private var unregisterBack: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        setPadding(0, 0, 0, dp(24))
        addView(header(), MATCH_PARENT, dp(52))
        val fields = card()
        details.text?.let { fields.field(R.string.host_danmaku_text, it) }
        details.senderId?.let { fields.field(R.string.host_danmaku_sender, it) }
        details.danmakuId?.let { fields.field(R.string.host_danmaku_id, it) }
        if (fields.childCount > 0) addView(fields, MATCH_PARENT, WRAP_CONTENT)
        addView(rawCard(details.raw), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (fields.childCount > 0) topMargin = dp(12)
        })
    }

    fun show() {
        column.addView(this, MATCH_PARENT, WRAP_CONTENT)
        menu.forEach { it.visibility = GONE }
        scroll?.scrollTo(0, 0)
        requestFocus()
    }

    fun back() {
        if (parent !== column) return
        menu.forEach { it.visibility = VISIBLE }
        column.removeView(this)
        scroll?.scrollTo(0, originalY)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) back()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = findOnBackInvokedDispatcher() ?: return
            val callback = OnBackInvokedCallback { back() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            unregisterBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    override fun onDetachedFromWindow() {
        unregisterBack?.invoke()
        unregisterBack = null
        super.onDetachedFromWindow()
    }

    private fun header() = FrameLayout(context).apply {
        val title = label(module.getString(R.string.host_feature_danmaku_more_info), 16).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        addView(title, MATCH_PARENT, MATCH_PARENT)
        val back = label(module.getString(R.string.host_danmaku_back), 15).apply {
            gravity = Gravity.CENTER_VERTICAL
            val arrow = PhosphorIcons.Regular.CaretLeft.danmakuIcon(ink).apply { setBounds(0, 0, dp(18), dp(18)) }
            setCompoundDrawablesRelative(arrow, null, null, null)
            compoundDrawablePadding = dp(3)
            setPadding(0, 0, dp(12), 0)
            background = RippleDrawable(ripple, null, null)
            setOnClickListener { back() }
        }
        addView(back, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.START))
    }

    private fun LinearLayout.field(name: Int, value: String) {
        if (childCount > 0) separate()
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(12), dp(12), dp(12))
            addView(label(module.getString(name), 13, secondary))
            addView(label(value, 16).apply { setPadding(0, dp(4), 0, 0) })
        }
        line.addView(content, LayoutParams(0, WRAP_CONTENT, 1f))
        when (name) {
            R.string.host_danmaku_sender -> line.bindSender(value)
            R.string.host_danmaku_id -> line.addView(copyButton(name, value), WRAP_CONTENT, MATCH_PARENT)
        }
        addView(line, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun LinearLayout.bindSender(uid: String) {
        val profile = label(module.getString(R.string.host_danmaku_profile), 14).apply {
            val arrow = PhosphorIcons.Regular.CaretRight.danmakuIcon(secondary).apply { setBounds(0, 0, dp(14), dp(14)) }
            setCompoundDrawablesRelative(null, null, arrow, null)
            compoundDrawablePadding = dp(4)
            setPadding(0, 0, dp(16), 0)
        }
        addView(profile, WRAP_CONTENT, WRAP_CONTENT)
        foreground = RippleDrawable(ripple, null, null)
        contentDescription = module.getString(R.string.host_danmaku_sender_actions, uid)
        setOnClickListener {
            if (current() && it.isShown) openProfile(uid)
        }
        setOnLongClickListener {
            if (current() && it.isShown) copyValue(module.getString(R.string.host_danmaku_sender), uid)
            true
        }
    }

    private fun openProfile(uid: String) {
        val host = activityOf(context)
        if (host != null && !host.isFinishing && !host.isDestroyed) {
            // Douyin 40.7.0 reads the scheme before the uid extra. Keep the sheet on the current task's back stack.
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("aweme://user/profile"))
                .setClassName(host, "com.ss.android.ugc.aweme.profile.ui.UserProfileActivity")
                .putExtra("uid", uid)
            try {
                host.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // A different host version may not provide this profile activity.
            } catch (_: SecurityException) {
                // The host can disallow navigation from this window.
            }
        }
        Toast.makeText(context.applicationContext, module.getString(R.string.host_danmaku_profile_failed), Toast.LENGTH_SHORT).show()
    }

    private fun rawCard(raw: String) = card().apply {
        val heading = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            foreground = RippleDrawable(ripple, null, null)
        }
        val title = label(module.getString(R.string.host_danmaku_expand), 16)
        val arrow = ImageView(context).apply { setImageDrawable(PhosphorIcons.Regular.CaretDown.danmakuIcon(secondary)) }
        heading.addView(title, LayoutParams(0, WRAP_CONTENT, 1f))
        heading.addView(arrow, dp(16), dp(16))
        addView(heading, MATCH_PARENT, dp(52))
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            separate()
            addView(label(raw, 13).apply {
                typeface = Typeface.MONOSPACE
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setLineSpacing(0f, 1.15f)
            }, MATCH_PARENT, WRAP_CONTENT)
            separate()
            addView(copyButton(R.string.host_danmaku_raw, raw), MATCH_PARENT, dp(48))
        }
        addView(body, MATCH_PARENT, WRAP_CONTENT)
        heading.setOnClickListener {
            val expand = body.visibility != VISIBLE
            body.visibility = if (expand) VISIBLE else GONE
            arrow.rotation = if (expand) 180f else 0f
            title.text = module.getString(if (expand) R.string.host_danmaku_collapse else R.string.host_danmaku_expand)
        }
    }

    private fun copyButton(name: Int, value: String): TextView {
        val field = module.getString(name)
        val action = module.getString(R.string.host_danmaku_copy_field, field)
        return label(if (name == R.string.host_danmaku_raw) action else module.getString(R.string.host_danmaku_copy), 14).apply {
            contentDescription = action
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(48)
            background = RippleDrawable(ripple, null, null)
            setOnClickListener {
                if (current() && it.isShown) copyValue(field, value)
            }
        }
    }

    private fun copyValue(field: String, value: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val copied = try {
            clipboard?.setPrimaryClip(ClipData.newPlainText(field, value))
            clipboard != null
        } catch (_: SecurityException) {
            false
        }
        val feedback = if (copied) module.getString(R.string.host_danmaku_copied, field)
            else module.getString(R.string.host_danmaku_copy_failed)
        Toast.makeText(context.applicationContext, feedback, Toast.LENGTH_SHORT).show()
    }

    private fun card() = LinearLayout(context).apply {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(if (ColorUtils.calculateLuminance(ink) < 0.5) 0xffffffff.toInt() else 0xff25262d.toInt())
            cornerRadius = dp(8).toFloat()
        }
        clipToOutline = true
    }

    private fun LinearLayout.separate() {
        addView(View(context).apply { setBackgroundColor(divider) }, LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(16) })
    }

    private fun label(value: String, size: Int, color: Int = ink) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
        includeFontPadding = false
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
}
