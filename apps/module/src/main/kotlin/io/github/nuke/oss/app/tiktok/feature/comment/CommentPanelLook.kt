package io.github.nuke.oss.app.tiktok.feature.comment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.FilePicker
import io.github.nuke.oss.app.shared.activity.HostPrompts
import io.github.nuke.oss.app.shared.activity.PickResult
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.TextOption
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.feature.chat.MessageSendTime
import io.github.nuke.oss.app.tiktok.feature.sharing.SharePanelEntries
import io.github.nuke.oss.app.tiktok.feature.sharing.SharePanelEntry
import io.github.nuke.oss.app.tiktok.query.CommentQueries
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal class CommentRoots {
    val views = WeakHashMap<Any, WeakReference<Any>>()
}

// Restyles a comment list page's View tree: transparent clears the backgrounds so the video shows through, textColor
// recolors its text and input fields, and background, when given, becomes the page's own background image. The page
// keeps growing as comments load, so the style is applied again as it lays out, for as long as the page View is attached.
// Main thread only.
internal interface CommentPanelStyle : AutoCloseable {
    fun release(page: Any)
    fun apply(page: Any, transparent: Boolean, textColor: Int?, background: File?)
}

// The host can keep the same page attached across closes and even across posts. Reset is
// the next opportunity to read a changed or removed image on an already created page.
@HookEntry
internal class CommentPanelLook(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val style: () -> CommentPanelStyle,
    options: OptionValues,
    private val backgroundFile: File,
    private val entries: SharePanelEntries,
    private val picker: () -> FilePicker,
    private val prompts: HostPrompts,
    private val logger: Logger,
    private val roots: CommentRoots = CommentRoots(),
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    private val transparent = options.toggle(TRANSPARENT)
    private val colorText = options.text(TEXT_COLOR)
    private val background = options.toggle(BACKGROUND)
    private val customized = transparent || colorText.isNotBlank() || background
    override val dexQueries = if (!customized) emptyList() else listOf(CommentQueries.LIST_PAGE) +
        if (background) SharePanelEntries.QUERIES else emptyList()

    override fun install(scope: FeatureScope) {
        if (!customized) return
        val color = colorText.takeIf { it.isNotBlank() }?.let { MessageSendTime.parseColor(it) ?: error("$it is not a #RRGGBB color") }
        val reset = resolver.methods(hostClassLoader, CommentQueries.LIST_PAGE).single()
        val page = reset.declaringClass
        // 40.7.0 inherits creation from LifecycleDispatchFragment. The same method runs for
        // unrelated fragments, so check the actual receiver before touching the result.
        val create = try {
            page.getMethod("onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java)
        } catch (missing: NoSuchMethodException) {
            throw IllegalStateException("No onCreateView in ${page.name} or its parents", missing)
        }
        val ui = scope.own(style())
        val views = roots.views
        val getView = page.methods.singleOrNull { it.name == "getView" && it.parameterCount == 0 && !it.isSynthetic }
        fun apply(view: Any) = ui.apply(view, transparent, color, backgroundFile.takeIf { background && it.isFile })
        if (background) chooseBackground(scope)
        if (scope.replacing) scope.onActivated {
            fun refresh() {
                if (scope.isClosed) return
                for ((owner, reference) in views.entries.toList()) {
                    val view = reference.get() ?: continue
                    if (view is android.view.View && !view.isAttachedToWindow) continue
                    if (getView == null || getView.invoke(owner) === view) apply(view)
                }
            }
            if (scope.lifetime.hostPackage == null) refresh() else onMainForCleanup(::refresh)
        }
        scope.hooks.install(create, HookSpec(id = "PageView", after = { call ->
            val owner = call.receiver ?: return@HookSpec
            if (scope.isClosed || !page.isInstance(owner)) return@HookSpec
            val view = (call.outcome as? CallOutcome.Returned)?.value ?: return@HookSpec
            views.put(owner, WeakReference(view))?.get()?.let(ui::release)
            apply(view)
        }))
        scope.hooks.install(reset, HookSpec(id = "ResetPage", after = { call ->
            val owner = call.receiver ?: return@HookSpec
            if (scope.isClosed || call.outcome !is CallOutcome.Returned || !page.isInstance(owner)) return@HookSpec
            val view = if (getView == null) views[owner]?.get() else getView.invoke(owner)
            if (view != null) {
                views[owner] = WeakReference(view)
                apply(view)
            }
        }))
        val destroy = page.methods.singleOrNull { it.name == "onDestroyView" && it.parameterCount == 0 && !it.isSynthetic }
        if (destroy != null) scope.hooks.install(destroy, HookSpec(id = "DestroyPage", before = { call ->
            if (!scope.isClosed && page.isInstance(call.receiver)) views.remove(call.receiver)?.get()?.let(ui::release)
        }))
    }

    // "Comment background" in the share panel: choose an image, or remove the one in use.
    private fun chooseBackground(scope: FeatureScope) {
        prompts.install(scope)
        val files = picker()
        files.install(scope, ID)
        entries.add(scope, ID, SharePanelEntry(ID, R.string.host_comment_background_entry, android.R.drawable.ic_menu_gallery) { _, _, dismiss ->
            if (scope.isClosed) return@SharePanelEntry
            dismiss()
            val items = listOf<Any>(R.string.host_comment_background_choose, R.string.host_comment_background_remove)
            prompts.choose(R.string.host_comment_background_entry, items, android.R.string.cancel, onUnavailable = {}, onCancel = {}) { index ->
                if (scope.isClosed) return@choose
                if (index == 1) {
                    val removed = !backgroundFile.exists() || backgroundFile.delete()
                    return@choose prompts.toast(if (removed) R.string.host_comment_background_removed else R.string.host_comment_background_remove_failed)
                }
                files.pick(listOf("image/*"), MAX_IMAGE_BYTES) { picked ->
                    if (scope.isClosed) return@pick
                    when (picked) {
                        is PickResult.Cancelled -> Unit
                        is PickResult.Failed -> prompts.toast(R.string.host_comment_background_failed, picked.reason)
                        is PickResult.Picked -> keep(picked.file)
                    }
                }
            }
        })
    }

    // Runs on the picker's background thread; the picker's copy is moved into place in one step.
    private fun keep(picked: File) {
        val parent = backgroundFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return prompts.toast(R.string.host_comment_background_failed, "no directory")
        val staged = File(backgroundFile.path + ".tmp")
        try {
            picked.copyTo(staged, overwrite = true)
            if (!staged.renameTo(backgroundFile)) throw IOException("Cannot replace the background")
            prompts.toast(R.string.host_comment_background_set)
        } catch (failure: IOException) {
            logger.log("feature=$ID background_failed ${failure.javaClass.simpleName}")
            prompts.toast(R.string.host_comment_background_failed, failure.javaClass.simpleName)
        } finally {
            staged.delete()
            picked.delete()
        }
    }

    companion object : TikTokFeature {
        const val ID = "CommentPanelLook"
        const val TRANSPARENT = "transparent"
        const val TEXT_COLOR = "text-color"
        const val BACKGROUND = "background"
        private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
        val OPTIONS = listOf(ToggleOption(TRANSPARENT, default = true), TextOption(TEXT_COLOR, default = "", maxLength = 9), ToggleOption(BACKGROUND))

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(CommentPanelLook(
                resolver, hostClassLoader, commentPanelStyle, options(ID, OPTIONS), File(streakDirectory.resolveSibling("comments"), "background"),
                sharePanelEntries(), { filePicker("comment-background") }, prompts(ID), logger, commentRoots,
            ))
        }
    }
}
