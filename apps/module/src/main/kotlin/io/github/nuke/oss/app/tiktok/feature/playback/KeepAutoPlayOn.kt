package io.github.nuke.oss.app.tiktok.feature.playback

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.makeAccessible
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.activity.TaskScheduler
import io.github.nuke.oss.app.shared.activity.Timers
import io.github.nuke.oss.app.shared.activity.recoverHostViews
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.NamedFieldAlias
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.ChoiceOption
import io.github.nuke.oss.app.shared.settings.FeatureMemory
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.app.tiktok.injector.AndroidPlaybackPage
import io.github.nuke.oss.app.tiktok.sdk.feed.CommentDialog
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedPager
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

// One switch per Activity or per attached rail. Every instance reflects the same manual choice.
internal interface AutoPlayButton : AutoCloseable {
    fun install(scope: FeatureScope, embedded: Boolean)
    fun attach(bar: Any, active: () -> Boolean, onClick: () -> Unit)
    fun update(active: Boolean)
    fun unavailable()
}

internal sealed interface SeekAction {
    data object Start : SeekAction
    data object Cancel : SeekAction
    data class Release(val fraction: Double) : SeekAction
}

internal interface PlaybackPage {
    fun observeSeek(scope: FeatureScope, loader: ClassLoader, listener: (bar: Any, action: SeekAction) -> Unit)
    fun install(scope: FeatureScope, foreground: (Boolean) -> Unit)
    fun visible(pager: Any): Boolean
}

// Scoped to one host generation. Button edits must keep the manual choice and the
// already constructed host switch, never the old click listener or dwell timer.
internal class AutoPlayState {
    @Volatile var manual: Boolean? = null
    @Volatile var host: WeakReference<Any>? = null
    @Volatile var update: ((OptionValues) -> Unit)? = null
}

// Autoplay, in one of two schemes. Douyin's scheme turns the host's own autoplay on every time its view model is
// created; the view model exposes the setting as its only no-argument getter of the host's live data type. The module
// scheme moves the feed on itself: when the panel confirms completion, and after a set time on live rooms and image posts. The
// optional button controls either scheme, with persistence only by explicit choice.
@HookEntry
internal class KeepAutoPlayOn(
    private val hostClassLoader: ClassLoader,
    private val events: FeedEvents,
    private val scheduler: TaskScheduler,
    private val button: () -> AutoPlayButton,
    options: OptionValues,
    private val memory: FeatureMemory,
    private val viewModelName: String = VIEW_MODEL,
    private val liveDataName: String = LIVE_DATA,
    private val rightBarName: String = HideFeedComponents.RIGHT_BAR,
    private val page: PlaybackPage = AndroidPlaybackPage(),
    private val presenterName: String = CommentDialog.PRESENTER,
    private val state: AutoPlayState = AutoPlayState(),
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    private val scheme = options.choice(SCHEME)
    override val dexQueries = if (scheme == MODULE) {
        FeedEvents.VIDEO_CHANGED + FeedEvents.PLAYBACK + FeedEvents.PROGRESS + FeedEvents.PANEL_COMPLETION
    } else emptyList()
    private val showButton = options.toggle(BUTTON)
    private val embedded = options.choice(STYLE) == EMBEDDED
    @Volatile private var policy = options
    private val remember get() = showButton && policy.toggle(REMEMBER)
    private var update: (OptionValues) -> Unit = { policy = it }
    private val awemeId = NamedFieldAlias("aid", "aweme_id")
    private val awemeType = NamedFieldAlias("awemeType", "aweme_type")
    private val images = NamedField("images")
    // An invisible switch must never leave the feature stuck off.
    @Volatile private var switchedOn = true
    @Volatile private var hostPost: Method? = null

    override fun install(scope: FeatureScope) {
        switchedOn = !showButton || (state.manual ?: (!remember || memory.read(ID, ACTIVE)?.toBooleanStrictOrNull() != false))
        if (scheme == MODULE) {
            installModuleScheme(scope)
        } else {
            installHostScheme(scope)
            if (showButton) installButton(scope, ::postToHost)
        }
        scope.onActivated {
            val previous = state.manual
            switchedOn = !showButton || (previous ?: switchedOn)
            state.manual = switchedOn
            state.update = update
            scope.own(AutoCloseable { if (state.update === update) state.update = null })
            if (scheme == HOST && previous == false && !showButton) postToHost(true)
        }
    }

    // The switch only acts while the feature is installed; a button the host keeps after that does nothing.
    private fun installButton(scope: FeatureScope, onToggle: (Boolean) -> Unit) {
        val ui = scope.own(button())
        ui.install(scope, embedded)
        val open = AtomicBoolean(true)
        scope.own(AutoCloseable { open.set(false) })
        val bar = try {
            hostClassLoader.loadClass(rightBarName)
        } catch (_: ClassNotFoundException) {
            return ui.unavailable()
        }
        val constructors = bar.resolve().optional(silent = true).constructor { isSynthetic = false }.map { it.self }
        if (constructors.isEmpty()) return ui.unavailable()
        fun attach(view: Any) {
            ui.attach(view, { switchedOn }) {
                if (open.get() && !scope.isClosed) {
                    switchedOn = !switchedOn
                    state.manual = switchedOn
                    onToggle(switchedOn)
                    ui.update(switchedOn)
                    if (remember) memory.write(ID, ACTIVE, switchedOn.toString())
                }
            }
        }
        recoverHostViews(scope, bar, ::attach)
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            scope.hooks.install(constructor, HookSpec(
                id = "RightBar$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val view = call.receiver
                    if (call.outcome is CallOutcome.Returned && view != null) {
                        attach(view)
                    }
                },
            ))
        }
    }

    // Douyin's scheme keeps its own setting; the module scheme reads the switch itself.
    private fun postToHost(value: Boolean) {
        val target = state.host?.get() ?: return
        hostPost?.invoke(target, value)
    }

    private fun installHostScheme(scope: FeatureScope) {
        val viewModel = viewModelName.toClass(hostClassLoader)
        val liveData = liveDataName.toClass(hostClassLoader)
        val members = viewModel.resolve().optional(silent = true)
        val getters = members.method {
            emptyParameters()
            returnType = liveData
            isSynthetic = false
            isBridge = false
        }
        check(getters.size == 1) { "Expected one ${liveData.simpleName} getter in ${viewModel.name}, found ${getters.size}" }
        val getter = getters.single().self.apply { isAccessible = true }
        val post = postValueOf(liveData)
        hostPost = post
        val constructors = members.constructor { isSynthetic = false }.map { it.self }
        check(constructors.isNotEmpty()) { "${viewModel.name} declares no constructor" }
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            scope.hooks.install(constructor, HookSpec(
                id = "AutoplayOn$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val model = call.receiver
                    if (call.outcome is CallOutcome.Returned && model != null) {
                        getter.invoke(model)?.let {
                            if (scope.isClosed) return@HookSpec
                            state.host = WeakReference(it)
                            post.invoke(it, switchedOn)
                        }
                    }
                },
            ))
        }
    }

    private fun installModuleScheme(scope: FeatureScope) {
        val timers = scope.own(Timers(scheduler))
        val pager = events.pager(scope, ID)
        val lock = Any()
        var current: String? = null
        var playing = false
        var foreground = false
        var comments = false
        var dwell: Long? = null
        var dwellKey: String? = null
        var advanced = false
        class Sample(val page: FeedPager.Page, val position: Long, val duration: Long) {
            fun atTail() = duration - position <= minOf(duration / 2, SAMPLE_SLACK_MS)
        }
        class Drag(val bar: WeakReference<Any>, val sample: Sample)
        var progress: Sample? = null
        var drag: Drag? = null
        var generation = 0L

        fun invalidate() {
            generation++
            progress = null
            drag = null
            timers.cancel(SEEK)
            timers.cancel(NEXT)
        }

        // Capture the page for a video. A live or photo timer can start before the pager is attached.
        fun scheduleMove(delay: Long, expected: FeedPager.Page? = null, panelId: (() -> String?)? = null) {
            val target = current ?: return
            val ticket = generation
            timers.replace(NEXT, delay) {
                val selected = expected ?: pager.page ?: return@replace
                if (panelId != null && panelId() != target) return@replace
                synchronized(lock) {
                    if (scope.isClosed || ticket != generation || !foreground || !switchedOn || comments || advanced || current != target) return@replace
                    if (dwell == null && !playing) return@replace
                    // The host can synchronously report a new page inside next().
                    advanced = true
                }
                if (!pager.next(selected, target, page::visible)) synchronized(lock) {
                    if (current == target) advanced = false
                }
            }
        }

        fun resetTimer() {
            invalidate()
            val delay = dwell
            if (foreground && !comments && switchedOn && !advanced && delay != null && delay > 0) scheduleMove(delay)
        }

        // Dwell and memory edits keep the player, page and button. Only a change to
        // this post's timer cancels it, and the new interval begins on the next post.
        update = { next ->
            synchronized(lock) {
                val key = dwellKey
                if (key != null && policy.number(key) != next.number(key)) {
                    invalidate()
                    dwell = 0L
                }
                policy = next
            }
        }
        page.install(scope) { active ->
            synchronized(lock) {
                foreground = active
                resetTimer()
            }
        }
        CommentDialog.observe(scope, hostClassLoader, presenterName) { opened ->
            synchronized(lock) {
                if (comments != opened) {
                    comments = opened
                    resetTimer()
                }
            }
        }
        val previousId = if (scope.replacing) events.idOf(events.currentVideo) else null
        var lastId = previousId
        events.onVideoChanged(scope, ID, onUnknown = {
            synchronized(lock) {
                lastId = null
                current = null
                dwell = null
                dwellKey = null
                playing = false
                invalidate()
            }
        }) { aweme ->
            val videoId = awemeId.of(aweme)?.get(aweme) as? String
            val key = when {
                awemeType.of(aweme)?.get(aweme) == LIVE_TYPE -> LIVE_SECONDS
                (images.of(aweme)?.get(aweme) as? List<*>)?.isNotEmpty() == true -> IMAGES_SECONDS
                else -> null
            }
            synchronized(lock) {
                current = videoId?.takeIf { it.isNotBlank() }
                dwellKey = key
                dwell = key?.let { if (lastId == videoId) 0L else policy.number(it) * 1000 }
                lastId = videoId
                advanced = false
                resetTimer()
            }
        }
        events.onPlayback(scope, ID, onPlay = { synchronized(lock) { playing = true } }, onPause = {
            synchronized(lock) {
                playing = false
                if (dwell == null) invalidate()
            }
        })
        // Only a drag on the current pager with identified playback can replace a missing
        // last progress sample. It never replaces the panel completion or initiates a move.
        page.observeSeek(scope, hostClassLoader) { source, action ->
            synchronized(lock) {
                val started = drag?.takeIf { it.bar.get() === source }
                val sample = started?.sample ?: progress
                invalidate()
                val id = current ?: return@observeSeek
                if (sample == null || !foreground || comments || !playing || advanced || dwell != null || !switchedOn) return@observeSeek
                if (!pager.matches(sample.page, id, page::visible)) return@observeSeek
                val timeout = when (action) {
                    SeekAction.Start -> {
                        drag = Drag(WeakReference(source), sample)
                        DRAG_TIMEOUT_MS
                    }
                    is SeekAction.Release -> {
                        // The thumb may stop just short of max. Accept only a forward seek
                        // within the existing progress tolerance and the final 1% of the track.
                        if (started == null || action.fraction !in 0.99..1.0) return@observeSeek
                        val target = (sample.duration * action.fraction).toLong()
                        if (target <= sample.position) return@observeSeek
                        progress = Sample(sample.page, target, sample.duration).takeIf { it.atTail() }
                        SAMPLE_SLACK_MS
                    }
                    SeekAction.Cancel -> return@observeSeek
                }
                val ticket = generation
                timers.replace(SEEK, timeout) { synchronized(lock) { if (ticket == generation) invalidate() } }
            }
        }
        events.onProgress(scope, ID) { videoId, position, duration ->
            synchronized(lock) {
                if (drag != null || !foreground || dwell != null || advanced || !switchedOn || comments || current != videoId) return@onProgress
                // Progress can veto a stale completion after a seek or loop, but never initiates a move.
                // Allow one missed final sample at high playback rates.
                invalidate()
                if (playing && position in 1..duration) {
                    progress = pager.page?.let { Sample(it, position, duration) }
                }
            }
        }
        // Pause and autoplay must decide from the same invocation, including a switch during the host call.
        events.onPanelCompletion(scope, PauseOnPlaybackCompleted.ID) { id, reservedForPause, panelId ->
            synchronized(lock) {
                val expected = progress?.takeIf { it.atTail() }?.page ?: return@onPanelCompletion
                if (id != current || expected !== pager.page || advanced || !playing || comments || !switchedOn) return@onPanelCompletion
                invalidate()
                if (!reservedForPause) scheduleMove(0, expected, panelId)
            }
        }
        if (showButton) installButton(scope) { synchronized(lock) { resetTimer() } }
    }

    private fun postValueOf(liveData: Class<*>): Method =
        liveData.resolve().optional(silent = true).firstMethodOrNull { name = "postValue"; parameterCount = 1; superclass() }
            ?.self?.apply { makeAccessible() }
            ?: error("${liveData.name} has no postValue")

    companion object : TikTokFeature {
        const val ID = "KeepAutoplayOn"
        const val SCHEME = "scheme"
        const val HOST = "host"
        const val MODULE = "module"
        const val BUTTON = "button"
        const val STYLE = "button-style"
        const val EMBEDDED = "embedded"
        const val REMEMBER = "remember"
        private const val ACTIVE = "active"
        const val LIVE_SECONDS = "live-seconds"
        const val IMAGES_SECONDS = "images-seconds"
        const val VIEW_MODEL = "com.ss.android.ugc.aweme.feed.plato.business.contentconsumption.autoplay.AutoPlayViewModel"
        const val LIVE_DATA = "com.ss.android.ugc.aweme.kiwi.viewmodel.QLiveData"
        private const val DRAG_TIMEOUT_MS = 15_000L
        private const val SEEK = "seek"
        private const val NEXT = "next"
        private const val LIVE_TYPE = 101
        private const val SAMPLE_SLACK_MS = 1500L
        val OPTIONS = listOf(
            ChoiceOption(SCHEME, listOf(HOST, MODULE)),
            ToggleOption(BUTTON),
            ChoiceOption(STYLE, listOf("floating", EMBEDDED)),
            ToggleOption(REMEMBER),
            NumberOption(LIVE_SECONDS, default = 15, min = 0, max = 3600),
            NumberOption(IMAGES_SECONDS, default = 15, min = 0, max = 3600),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(KeepAutoPlayOn(hostClassLoader, events, scheduler, autoPlayButton, options(ID, OPTIONS), memory, state = autoPlayState))
        }
    }
}
