package io.github.nuke.oss.app.tiktok.settings

import android.content.Context
import android.view.View
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.activity.recoverHostViews
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.FeatureHold
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.feature.chat.installTabLongPress
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

// Shared only within this generation. SettingsEntry owns the launch session and can withdraw it
// independently of each shortcut's hooks, including when setup failed or the host is reloading.
internal class SettingsShortcuts {
    class Destination(val module: Context, val launch: (View) -> Boolean)

    @Volatile var resolve: ((Context) -> Destination?)? = null

    @Volatile private var confirmed: String? = null
    @Volatile private var selected: String? = null
    private var retire: ((String) -> Boolean)? = null
    private var preparing: String? = null
    private var ready = false

    // An abandoned selection must never tear down a newer one. The old shortcut remains
    // usable until the new one binds to an attached and visible target.
    @Synchronized fun select(
        feature: RuntimeFeature, manager: FeatureManager, valid: () -> Boolean, current: () -> Boolean = valid,
    ): Boolean {
        val id = feature.id
        if (!current()) return false
        val active = manager.snapshot().filter { it.id in ShortcutSwitches.ids && it.state == FeatureState.ACTIVE }.map { it.id }
        confirmed = confirmed?.takeIf { it in active } ?: active.firstOrNull { it != id } ?: active.firstOrNull()
        selected = null
        retire = null
        active.filter { it != id && it != confirmed }.forEach { manager.setEnabled(it, false, current) }
        preparing = id
        ready = false
        try {
            if (id !in active && !manager.replace(feature, current)) return false
        } finally {
            preparing = null
        }
        selected = id
        if (id != confirmed) {
            retire = { old -> manager.setEnabled(old, false) { valid() && selected == id }.state == FeatureState.DISABLED }
            if (ready) bound(id)
        }
        return true
    }

    @Synchronized fun bound(id: String) {
        if (preparing == id) ready = true
        if (selected != id || confirmed == id) return
        val previous = confirmed
        if (previous != null && retire?.invoke(previous) != true) return
        confirmed = id
        retire = null
    }

    fun hold(id: String): FeatureHold? = when {
        selected == confirmed -> null
        selected == id -> FeatureHold.WAITING_SHORTCUT
        confirmed == id -> FeatureHold.FALLBACK
        else -> null
    }

    fun open(view: View): Boolean {
        if (!view.isAttachedToWindow || !view.isShown) return false
        return resolve?.invoke(view.context)?.launch?.invoke(view) == true
    }
}

@HookEntry
internal class SettingsVideoEntry(private val services: TikTokFeatureServices) : RuntimeFeature {
    override val id = ID
    override fun install(scope: FeatureScope) {
        val lesson = EntryLesson(services.memory)
        val guide = if (lesson.pending) scope.own(EntryGuide(lesson)) else null
        val buttons = scope.own(ShortcutButtons(services.settings, services.logger, guide))
        val type = HideFeedComponents.RIGHT_BAR.toClass(services.hostClassLoader)
        val constructors = type.resolve().optional(silent = true).constructor { isSynthetic = false }.map { it.self }
        check(constructors.isNotEmpty()) { "$type has no constructor" }
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            scope.hooks.install(constructor, HookSpec(
                id = "ShortcutContainer$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    if (call.outcome is CallOutcome.Returned) (call.receiver as? View)?.let(buttons::watch)
                },
            ))
        }
        recoverHostViews(scope, type, buttons::watch)
    }

    companion object : TikTokFeature {
        const val ID = "SettingsVideoEntry"
        override val enabledByDefault = true
        override fun create(services: TikTokFeatureServices) = listOf(SettingsVideoEntry(services))
    }
}

@HookEntry
internal class SettingsSidebarEntry(private val services: TikTokFeatureServices) : RuntimeFeature {
    override val id = ID
    override fun install(scope: FeatureScope) {
        val buttons = scope.own(ShortcutButtons(services.settings, services.logger, sidebar = true))
        val type = SIDEBAR.toClass(services.hostClassLoader)
        // A preloaded panel can survive a reload off-window and attach for the first time later.
        val attach = type.getDeclaredMethod("onAttachedToWindow").apply { isAccessible = true }
        scope.hooks.install(attach, HookSpec(
            id = "SidebarAttached",
            after = { call ->
                if (call.outcome is CallOutcome.Returned) (call.receiver as? View)?.let(buttons::watch)
            },
        ))
        recoverHostViews(scope, type, buttons::watch)
    }

    companion object : TikTokFeature {
        const val ID = "SettingsSidebarEntry"
        private const val SIDEBAR = "com.ss.android.ugc.aweme.sidebar.panel.ui.SideBarNestedScrollView"
        override fun create(services: TikTokFeatureServices) = listOf(SettingsSidebarEntry(services))
    }
}

@HookEntry
internal class SettingsProfileEntry(private val services: TikTokFeatureServices) : RuntimeFeature {
    override val id = ID
    override fun install(scope: FeatureScope) {
        installTabLongPress(scope, services.hostClassLoader, View::class.java, "homepage_profile", services.tabMenu(), id, services.logger,
            onBound = { services.settings.bound(id) }) {
            it is View && services.settings.open(it)
        }
    }

    companion object : TikTokFeature {
        const val ID = "SettingsProfileEntry"
        override fun create(services: TikTokFeatureServices) = listOf(SettingsProfileEntry(services))
    }
}
