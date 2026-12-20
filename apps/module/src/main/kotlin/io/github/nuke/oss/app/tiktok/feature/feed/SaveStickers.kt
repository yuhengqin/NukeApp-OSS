package io.github.nuke.oss.app.tiktok.feature.feed

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.HostPrompts
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methodLists
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.NamedGetter
import io.github.nuke.oss.app.shared.reflect.callByName
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.DownloadQueries
import io.github.nuke.oss.app.tiktok.sdk.ModuleStrings
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFiles
import io.github.nuke.oss.app.tiktok.sdk.media.MediaKind
import io.github.nuke.oss.app.tiktok.sdk.media.MediaRequest
import io.github.nuke.oss.app.tiktok.sdk.media.mediaUrls
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal object StickerSources {
    private val animated = NamedField("animateUrl")
    private val still = NamedField("staticUrl")
    private val urlList = NamedGetter("getUrlList")
    private val id = NamedGetter("getId")

    fun identified(emoji: Any) = (id.of(emoji)?.invoke(emoji) as? Number)?.toLong()?.let { it > 0 } == true

    fun read(emoji: Any): List<String> {
        fun urls(field: NamedField): List<String> {
            val model = field.of(emoji)?.get(emoji) ?: return emptyList()
            return mediaUrls((urlList.of(model)?.invoke(model) as? List<*>)?.filterIsInstance<String>().orEmpty())
        }
        return urls(animated).ifEmpty { urls(still) }
    }
}

@HookEntry
internal class SaveStickers(
    override val id: String,
    private val resolver: DexResolver,
    private val loader: ClassLoader,
    private val files: () -> MediaFiles,
    private val strings: ModuleStrings,
    private val prompts: HostPrompts,
) : RuntimeFeature, UsesDexQueries {
    override val dexQueries = if (id == FAVORITE) listOf(DownloadQueries.STICKER_MENUS) else emptyList()

    override fun install(scope: FeatureScope) {
        prompts.install(scope)
        val buttons = StickerButtons(scope, files(), strings, prompts)
        if (id == DETAIL) installDetails(scope, buttons) else installFavorites(scope, buttons)
    }

    private fun installDetails(scope: FeatureScope, buttons: StickerButtons) {
        val adapter = loader.loadClass("${SIMILAR}SimilarEmojiAdapter")
        val header = loader.loadClass("${SIMILAR}EmojiSimilarHeadVh")
        val bind = adapter.declaredMethods.single { it.name == "onBindBasicViewHolder" && it.parameterCount == 2 && !it.isBridge }
        val item = header.getField("itemView")
        // Only the header shares the adapter's current model. Suggested emoji cells have a different binding.
        val model = header.declaredFields.single { field ->
            !Modifier.isStatic(field.modifiers) && field.type.declaredFields.any { it.type.name == EMOJI }
        }.apply { isAccessible = true }
        val current = adapter.declaredFields.single { it.type == model.type }.apply { isAccessible = true }
        val emoji = model.type.declaredFields.single { it.type.name == EMOJI }.apply { isAccessible = true }
        scope.hooks.install(bind, HookSpec(id = "Detail", after = { call ->
            val holder = call.argument(0)?.takeIf(header::isInstance) ?: return@HookSpec
            val root = item.get(holder) as? LinearLayout ?: return@HookSpec
            buttons.clear(root)
            val owner = call.receiver ?: return@HookSpec
            if (call.outcome !is CallOutcome.Returned) return@HookSpec
            val data = model.get(holder) ?: return@HookSpec
            if (data !== current.get(owner)) return@HookSpec
            val selected = emoji.get(data) ?: return@HookSpec
            val actions = root.children.filterIsInstance<LinearLayout>().singleOrNull { row ->
                row.orientation == LinearLayout.HORIZONTAL && row.children.count { it is TextView && it.isClickable } >= 2
            } ?: return@HookSpec
            val sample = actions.children.filterIsInstance<TextView>().first()
            buttons.add(root, actions, sample, selected, false) {
                model.get(holder) === data && current.get(owner) === data && emoji.get(data) === selected
            }
        }))
    }

    private fun Class<*>.uniqueInt() = declaredFields.single {
        it.type == Int::class.java && Modifier.isFinal(it.modifiers) && !Modifier.isStatic(it.modifiers)
    }.apply { isAccessible = true }

    private fun installFavorites(scope: FeatureScope, buttons: StickerButtons) {
        val menus = resolver.methodLists(loader, DownloadQueries.STICKER_MENUS).single()
        menus.forEachIndexed { index, bind ->
            val popup = bind.declaringClass.methods.single { it.parameterCount == 0 && PopupWindow::class.java.isAssignableFrom(it.returnType) }
            val params = bind.parameterTypes.single()
            val page = params.uniqueInt()
            val base = params.declaredFields.single { it.type.name == "com.ss.android.ugc.aweme.emoji.base.BaseEmoji" }.apply { isAccessible = true }
            val chooser = params.declaredFields.single { it.type.name == "com.ss.android.ugc.aweme.emoji.emojichoose.EmojiChooseParams" }
                .apply { isAccessible = true }
            val scene = chooser.type.uniqueInt()
            val anchor = params.declaredFields.single { it.type == View::class.java }.apply { isAccessible = true }
            scope.hooks.install(bind, HookSpec(id = "Favorite$index", after = { call ->
                val window = popup.invoke(call.receiver) as? PopupWindow ?: return@HookSpec
                val content = window.contentView as? ViewGroup ?: return@HookSpec
                buttons.clear(content)
                val args = call.argument(0) ?: return@HookSpec
                // SelfPageVM passes 3 only for a real custom sticker. The add tile never supplies a detail.
                if (call.outcome !is CallOutcome.Returned || page.getInt(args) != 3) return@HookSpec
                val settings = chooser.get(args) ?: return@HookSpec
                // The comment input uses scene 1. Other composers must keep their own menu.
                if (scene.getInt(settings) != 1) return@HookSpec
                val cell = anchor.get(args) as? View ?: return@HookSpec
                val sticker = base.get(args) ?: return@HookSpec
                val selected = sticker.callByName("getDetailEmoji") ?: return@HookSpec
                val row = content.descendants().filterIsInstance<LinearLayout>().singleOrNull {
                    it.orientation == LinearLayout.VERTICAL && it.children.any { child -> child is ImageView }
                } ?: return@HookSpec
                val sample = row.descendants().filterIsInstance<TextView>().firstOrNull { it.isClickable && it.visibility == View.VISIBLE } ?: return@HookSpec
                buttons.add(content, row, sample, selected, true) {
                    cell.isAttachedToWindow && window.isShowing && window.contentView === content &&
                        sticker.callByName("getDetailEmoji") === selected
                }
            }))
        }
    }

    companion object : TikTokFeature {
        const val DETAIL = "SaveStickerDetail"
        const val FAVORITE = "SaveFavoriteSticker"
        private const val SIMILAR = "com.ss.android.ugc.aweme.emoji.similaremoji."
        private const val EMOJI = "com.ss.android.ugc.aweme.emoji.model.Emoji"

        fun isDetailHeader(view: View) = generateSequence(view.parent) { it.parent }.any {
            it.javaClass.name == "${SIMILAR}SimilarEmojiContainer"
        }

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(DETAIL, FAVORITE).map { SaveStickers(it, resolver, hostClassLoader, mediaFiles, moduleStrings, prompts(it)) }
        }
    }
}

private val ViewGroup.children get() = (0 until childCount).asSequence().map { getChildAt(it) }
private fun ViewGroup.descendants(): Sequence<View> = sequence {
    for (child in children) {
        yield(child)
        if (child is ViewGroup) yieldAll(child.descendants())
    }
}

private class StickerButtons(
    scope: FeatureScope,
    private val media: MediaFiles,
    private val strings: ModuleStrings,
    private val prompts: HostPrompts,
) {
    private val active = AtomicBoolean(true)
    private class Action(context: Context) : TextView(context) {
        var restore: (() -> Unit)? = null
        var onPopupClosed: (() -> Unit)? = null

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            // A RecyclerView holder is bound before attachment. Only show the action inside a detail panel.
            if (onPopupClosed == null) visibility = if (SaveStickers.isDetailHeader(this)) VISIBLE else GONE
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            onPopupClosed?.invoke()
        }
    }
    private val buttons = WeakHashMap<View, WeakReference<Action>>()

    init {
        scope.own(AutoCloseable {
            active.set(false)
            onMainForCleanup { buttons.keys.toList().forEach(::clear) }
        })
    }

    fun clear(root: View) {
        val button = buttons.remove(root)?.get() ?: return
        button.onPopupClosed = null
        button.restore?.invoke()
        button.setOnClickListener(null)
        button.setOnLongClickListener(null)
        (button.parent as? ViewGroup)?.removeView(button)
    }

    fun add(root: ViewGroup, row: LinearLayout, sample: TextView, emoji: Any, hold: Boolean, current: () -> Boolean) {
        if (!active.get()) return
        val urls = StickerSources.read(emoji)
        if (urls.isEmpty() && !StickerSources.identified(emoji)) return
        val label = strings.get(root.context, if (hold) R.string.host_sticker_hold else R.string.host_sticker_save) ?: return
        val button = Action(row.context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(sample.textColors)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.textSize)
            setBackgroundResource(android.R.drawable.list_selector_background)
        }
        fun save() {
            if (!active.get() || !button.isShown || buttons[root]?.get() !== button) return
            if (!current() || StickerSources.read(emoji) != urls) return prompts.toast(R.string.host_sticker_stale)
            if (urls.isEmpty()) return prompts.toast(R.string.host_media_no_source)
            val activity = generateSequence<Context>(root.context) { (it as? ContextWrapper)?.baseContext }
                .take(16).filterIsInstance<Activity>().firstOrNull() ?: return prompts.toast(R.string.host_media_write_failed)
            media.save(activity, MediaRequest(MediaKind.STICKER, urls))
        }
        if (hold) {
            button.setOnClickListener { if (active.get()) prompts.toast(R.string.host_sticker_hint) }
            button.setOnLongClickListener { save(); true }
            // The popup has a fixed height. Reserve a row from the preview so the remove action stays intact.
            val preview = row.children.filterIsInstance<ImageView>().singleOrNull() ?: return
            val original = preview.layoutParams as? LinearLayout.LayoutParams ?: return
            val height = (40 * row.resources.displayMetrics.density).toInt()
            if (original.height <= height) return
            val shortened = LinearLayout.LayoutParams(original).also { it.height -= height }
            preview.layoutParams = shortened
            button.restore = { if (preview.layoutParams === shortened) preview.layoutParams = original }
            // A popup can retain and reuse its content after dismissal. Do not hold its last cell or sticker.
            button.onPopupClosed = {
                Handler(Looper.getMainLooper()).post {
                    if (active.get() && buttons[root]?.get() === button && !button.isAttachedToWindow) clear(root)
                }
            }
            row.addView(button, LinearLayout.LayoutParams(-1, height))
        } else {
            button.setOnClickListener { save() }
            row.addView(button, LinearLayout.LayoutParams(0, -1, 1f))
        }
        buttons[root] = WeakReference(button)
    }
}
