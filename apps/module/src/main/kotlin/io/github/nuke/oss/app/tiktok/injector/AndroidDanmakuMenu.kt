package io.github.nuke.oss.app.tiktok.injector

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import android.net.Uri
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.view.ancestors
import androidx.core.view.descendants
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Info
import com.adamglin.phosphoricons.regular.User
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.ModulePackage
import io.github.nuke.oss.app.shared.activity.activityOf
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuDetails
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuMenu
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuMoreInfo
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidDanmakuMenu(private val build: BuildIdentity, private val logger: Logger) : DanmakuMenu {
    private val rows = InjectedRows()
    private val skipped = AtomicBoolean()
    override fun close() = rows.close()

    override fun attach(panel: View, details: DanmakuDetails?) {
        if (details == null) return rows.clear(panel)
        if (panel !is ViewGroup) return
        // The panel can finish binding its children after onViewCreated. The quote can also say "复制该弹幕".
        var attempts = 0
        rows.bind(panel, RETRIES, 32) { root ->
            val labels = (root as ViewGroup).descendants.filterIsInstance<TextView>()
            val label = labels.singleOrNull { view ->
                view.text.toString() == COPY_LABEL && view.ancestors.any { it.javaClass.simpleName == ITEM }
            } ?: return@bind if (attempts++ < RETRIES) false else skip("no unique copy row among ${labels.count()} labels")
            val copy = label.ancestors.first { it.javaClass.simpleName == ITEM } as ViewGroup
            val card = copy.parent as? FrameLayout ?: return@bind skip("unknown copy card ${copy.parent.javaClass.name}")
            val params = copy.layoutParams as? FrameLayout.LayoutParams ?: return@bind skip("unknown row layout")
            val column = card.ancestors.filterIsInstance<LinearLayout>().firstOrNull { it.orientation == LinearLayout.VERTICAL }
                ?: return@bind skip("missing panel column")
            if (card.childCount != 1 || params.height <= 0) return@bind skip("copy card children=${card.childCount} height=${params.height}")
            val module = when (val opened = ModulePackage.open(card.context, build)) {
                is ModulePackage.Opened.Ready -> opened.context
                is ModulePackage.Opened.Unavailable -> return@bind skip(opened.reason)
            }
            val divider: View
            val profile: ViewGroup?
            val entry = try {
                divider = copy.javaClass.getMethod("getBottomDivider").invoke(copy) as? View
                    ?: return@bind skip("missing copy divider")
                profile = details.senderId?.let { uid ->
                    val row = nativeRow(
                        copy, module.getString(R.string.host_danmaku_profile), PhosphorIcons.Regular.User, showDivider = true,
                    ) ?: return@bind skip("missing native profile controls")
                    row.setOnClickListener {
                        if (current() && it.isShown) openProfile(it.context, module, uid)
                    }
                    row
                }
                nativeRow(copy, module.getString(R.string.host_feature_danmaku_more_info), PhosphorIcons.Regular.Info, showDivider = false)
            } catch (failure: ReflectiveOperationException) {
                return@bind skip("incompatible row: ${failure.javaClass.simpleName}")
            } ?: return@bind skip("missing native controls")

            var page: WeakReference<DanmakuDetailsPage>? = null
            val originalDivider = divider.visibility
            val line = WeakReference(divider)
            restore = {
                page?.get()?.back()
                line.get()?.visibility = originalDivider
            }
            entry.setOnClickListener {
                if (!current() || !entry.isShown || page?.get()?.parent != null) return@setOnClickListener
                val detailsPage = DanmakuDetailsPage(column, module, label.currentTextColor, details) { current() }
                page = WeakReference(detailsPage)
                detailsPage.show()
            }
            // Use the host's fixed row height even before the frame is remeasured.
            fun appendRow(row: ViewGroup) {
                card.addView(row, FrameLayout.LayoutParams(params).apply { topMargin += height * card.childCount })
                track(row)
            }
            if (profile != null) appendRow(profile)
            appendRow(entry)
            divider.visibility = View.VISIBLE
            true
        }
    }

    private fun nativeRow(copy: ViewGroup, title: String, glyph: ImageVector, showDivider: Boolean): ViewGroup? {
        val type = copy.javaClass
        val row = type.getConstructor(Context::class.java, AttributeSet::class.java).newInstance(copy.context, null)
        fun control(name: String) = type.getMethod(name).invoke(row) as? View
        val label = control("getTitleTextView") as? TextView ?: return null
        val icon = control("getIconImageView") as? ImageView ?: return null
        val arrow = control("getArrowTailImageView") ?: return null
        val divider = control("getBottomDivider") ?: return null
        control("getSwitchTail")?.visibility = View.GONE
        control("getCustomTailContainer")?.visibility = View.GONE
        label.text = title
        icon.setImageDrawable(glyph.danmakuIcon(label.currentTextColor))
        arrow.visibility = View.VISIBLE
        divider.visibility = if (showDivider) View.VISIBLE else View.GONE
        return row
    }

    private fun openProfile(context: Context, module: Context, uid: String) {
        val host = activityOf(context)
        if (host != null && !host.isFinishing && !host.isDestroyed) {
            // Douyin 40.7.0 reads the scheme before the uid extra. Leave the original menu on the back stack.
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

    private fun skip(reason: String): Boolean {
        if (skipped.compareAndSet(false, true)) logger.log("feature=${DanmakuMoreInfo.ID} entry_skipped $reason")
        return true
    }

    private companion object {
        const val RETRIES = 8
        const val ITEM = "DanmakuDetailPanelCommonItemView"
        const val COPY_LABEL = "复制该弹幕"
    }
}

// Adapt the single filled Phosphor glyph to a host ImageView without mounting another Compose lifecycle.
internal fun ImageVector.danmakuIcon(color: Int): ShapeDrawable {
    val glyph = root[0] as VectorPath
    val shape = PathShape(glyph.pathData.toPath().asAndroidPath(), viewportWidth, viewportHeight)
    return ShapeDrawable(shape).apply {
        paint.color = color
        // ImageView skips drawing a ShapeDrawable with zero intrinsic dimensions.
        intrinsicWidth = viewportWidth.toInt()
        intrinsicHeight = viewportHeight.toInt()
    }
}
