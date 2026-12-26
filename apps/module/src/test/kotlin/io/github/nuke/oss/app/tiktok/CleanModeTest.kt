package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.injector.AlphaState
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode.Kind
import io.github.nuke.oss.app.tiktok.feature.feed.*
import io.github.nuke.oss.app.tiktok.feature.screen.*
import io.github.nuke.oss.app.tiktok.sdk.screen.*
import org.junit.Assert.*
import org.junit.Test
import java.net.URLClassLoader

// Tests for the clean mode rules on hand-built view snapshots, and for its play and pause handling.
class CleanModeTest : HookHarness() {
    private fun node(
        simple: String, kind: Kind = Kind.OTHER, text: String? = null, hint: String? = null, className: String = "x.$simple", vararg children: CleanNode,
    ): CleanNode = CleanNode(simple, className, text, hint, kind, Any()).also { parent -> children.forEach { parent.add(it) } }

    private fun root(vararg children: CleanNode) = node("DecorView", Kind.FRAME, children = children)
    private val defaults = CleanOptions(keepSeekBar = false, hideDanmaku = false, keepVideoInfo = false)

    @Test fun `an immediate pause that never resumes still restores the controls`() {
        screen.root = root(node("FeedRightScaleView", Kind.LINEAR))
        enable(clean(CleanMode.HIDE_STATUS_BAR))
        val engine = Engine()
        backend.call(play, engine)
        scheduler.advance(10)
        backend.call(pause, engine)
        scheduler.advance(1000)
        assertEquals(1, screen.restores)
        assertEquals(listOf(false, true), bars.visible)
    }

    @Test fun `a retired player cannot restore over the active one`() {
        screen.root = root(node("FeedRightScaleView", Kind.LINEAR))
        enable(clean())
        val old = Engine()
        backend.call(play, old)
        backend.call(play, Engine())
        backend.call(pause, old)
        scheduler.advance(1000)
        assertEquals(0, screen.restores)
        assertTrue(screen.hidden.isNotEmpty())
    }

    @Test fun `known containers fade and unknown layouts stay`() {
        val right = node("FeedRightScaleView", Kind.LINEAR)
        val other = node("SomeLayout", Kind.LINEAR)
        val unknownKindButKnownName = node("EnterBottomLayout", Kind.OTHER)
        val plan = planCleanScreen(root(right, other, unknownKindButKnownName), defaults)
        assertEquals(listOf(right.handle), plan.fade)
        assertTrue(plan.gone.isEmpty())
    }

    @Test fun `the comment panel and what holds it are never hidden`() {
        val panel = node("CommentNestedLayout", Kind.FRAME, className = "com.ss.android.ugc.aweme.comment.widget.CommentNestedLayout")
        val inside = node("MeasureOnceFrameLayout", Kind.FRAME)
        panel.add(inside)
        val holder = node("MeasureOnceRelativeLayout", Kind.RELATIVE, children = arrayOf(panel))
        val sibling = node("FeedRightScaleView", Kind.LINEAR)
        val plan = planCleanScreen(root(holder, sibling), defaults)
        assertEquals(listOf(sibling.handle), plan.fade)
        assertTrue(plan.gone.isEmpty())
    }

    @Test fun `tabs and the sound disc are only hidden`() {
        val tabs = node("MainBottomTabContainer", Kind.LINEAR)
        val disc = node("MusicCoverContainerLayout", Kind.FRAME)
        val relativeA = node("A", Kind.RELATIVE)
        val relativeB = node("B", Kind.RELATIVE)
        val fps = node("FpsControlFrameLayout", Kind.FRAME, children = arrayOf(relativeA, node("C", Kind.LINEAR), relativeB))
        val plan = planCleanScreen(root(tabs, disc, fps), defaults)
        assertTrue(plan.fade.isEmpty())
        assertEquals(listOf(tabs.handle, disc.handle, relativeA.handle, relativeB.handle), plan.gone)
    }

    @Test fun `label text hides the entry that holds it`() {
        val feedbackEntry = node("Entry", Kind.LINEAR)
        val feedback = node("T", Kind.TEXT, text = "反馈")
        feedbackEntry.add(feedback)
        val fullEntry = node("Entry2", Kind.LINEAR)
        fullEntry.add(node("T", Kind.TEXT, text = "全屏观看"))
        val plan = planCleanScreen(root(feedbackEntry, fullEntry), defaults)
        assertEquals(listOf(feedbackEntry.handle, fullEntry.handle), plan.fade)
    }

    @Test fun `the progress bar and the danmaku follow their options`() {
        val seek = node("CustomizedUISeekBar", Kind.SEEK_BAR)
        val danmaku = node("DanmakuView", Kind.FRAME)
        val tree = { root(seek, danmaku) }
        assertEquals(listOf(seek.handle), planCleanScreen(tree(), defaults).fade)
        assertEquals(listOf(seek.handle, danmaku.handle), planCleanScreen(tree(), defaults.copy(hideDanmaku = true)).fade)
        assertTrue(planCleanScreen(tree(), defaults.copy(keepSeekBar = true)).fade.isEmpty())
    }

    @Test fun `the video info is hidden unless it is to stay`() {
        val info = node("AwemeIntroInfoLayout", Kind.FRAME)
        assertEquals(listOf(info.handle), planCleanScreen(root(info), defaults).fade)
        assertTrue(planCleanScreen(root(info), defaults.copy(keepVideoInfo = true)).fade.isEmpty())
    }

    @Test fun `a search bar is found by its hint or label and a message entry by its text`() {
        val constraint = "androidx.constraintlayout.widget.ConstraintLayout"
        val withHint = node("CL", Kind.CONSTRAINT, className = constraint)
        withHint.add(node("E", Kind.EDIT_TEXT, hint = "搜索你感兴趣的内容"))
        val withLabel = node("CL", Kind.CONSTRAINT, className = constraint)
        withLabel.add(node("T", Kind.TEXT, text = "转发到日常"))
        val shortHint = node("CL", Kind.CONSTRAINT, className = constraint)
        shortHint.add(node("E", Kind.EDIT_TEXT, hint = "找找"))
        val noHint = node("CL", Kind.CONSTRAINT, className = constraint)
        noHint.add(node("E", Kind.EDIT_TEXT, hint = null))
        noHint.add(node("T", Kind.TEXT, text = "搜索"))
        val messages = node("QLayout", Kind.RELATIVE)
        messages.add(node("T", Kind.TEXT, text = "发私信"))
        val plan = planCleanScreen(root(withHint, withLabel, shortHint, noHint, messages), defaults)
        assertEquals(listOf(withHint.handle, withLabel.handle, messages.handle), plan.fade)
    }

    private val scheduler = ManualScheduler()
    private val bars = RecordingBars()
    private val screen = RecordingCleanScreen()
    private val foreground = FakeForeground("com.ss.android.ugc.aweme.main.MainActivity")

    private class Engine { fun play() {}; fun pause() {}; fun marker() {} }
    private val play = method(Engine::class.java, "play")
    private val pause = method(Engine::class.java, "pause")

    private fun clean(vararg on: String) = CleanMode(
        FeedEvents(resolver(FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker"))), loader),
        screen, foreground, bars, scheduler,
        values(CleanMode.ID, CleanMode.OPTIONS, *on.map { it to true }.toTypedArray()), scheduler::now,
    )

    @Test fun `playing hides the controls and a settled pause brings them back`() {
        screen.root = root(node("FeedRightScaleView", Kind.LINEAR))
        enable(clean(CleanMode.HIDE_STATUS_BAR, CleanMode.KEEP_CLICKABLE))
        val engine = Engine()
        backend.call(play, engine)
        scheduler.advance(10)
        assertEquals(1, screen.hidden.size)
        assertTrue(screen.hidden[0].second)
        assertEquals(listOf(false), bars.visible)
        backend.call(pause, engine)
        scheduler.advance(100)
        backend.call(play, engine)
        scheduler.advance(1000)
        assertEquals(0, screen.restores)
        backend.call(pause, engine)
        scheduler.advance(1000)
        assertEquals(1, screen.restores)
        assertEquals(listOf(false, false, true), bars.visible)
    }

    @Test fun `late controls are hidden and no pending rebind survives pause`() {
        screen.root = root()
        enable(clean(CleanMode.KEEP_CLICKABLE))
        val engine = Engine()
        backend.call(play, engine)
        scheduler.advance(100)
        val rail = node("FeedRightScaleView", Kind.LINEAR)
        screen.root = root(rail)
        scheduler.advance(350)
        assertEquals(listOf(rail.handle), screen.hidden.last().first.fade)
        backend.call(pause, engine)
        scheduler.advance(2000)
        assertEquals(1, screen.restores)
        assertEquals(2, screen.hidden.size)
    }

    @Test fun `screens that do not play the feed and a missing screen are left alone`() {
        screen.root = root(node("FeedRightScaleView", Kind.LINEAR))
        foreground.name = "com.ss.android.ugc.aweme.search.SearchResultActivity"
        enable(clean())
        backend.call(play, Engine())
        scheduler.advance(10)
        foreground.name = "com.ss.android.ugc.aweme.main.MainActivity"
        screen.root = null
        backend.call(play, Engine())
        scheduler.advance(10)
        assertTrue(screen.hidden.isEmpty())
    }

    @Test fun `turning the mode off cancels a pending hide`() {
        screen.root = root(node("FeedRightScaleView", Kind.LINEAR))
        val feature = clean()
        enable(feature)
        backend.call(play, Engine())
        disable(feature)
        scheduler.advance(1000)
        assertTrue(screen.hidden.isEmpty())
    }

    @Test fun `each opacity region gets its own views and the bottom setting wins on the tab bar`() {
        val tabs = node("MainBottomTabContainer", Kind.LINEAR)
        val title = node("MainTitleBar", Kind.FRAME)
        val right = node("FeedRightScaleView", Kind.LINEAR)
        val intro = node("AwemeIntroInfoLayout", Kind.FRAME)
        val seek = node("S", Kind.SEEK_BAR)
        val fullEntry = node("Entry", Kind.LINEAR).also { it.add(node("T", Kind.TEXT, text = "全屏观看")) }
        val fps = node("FpsControlFrameLayout", Kind.FRAME)
        val sameStyle = node("T", Kind.TEXT, text = "拍同款")
        fps.add(sameStyle)
        fps.add(node("T", Kind.TEXT, text = "别的"))
        val plan = planOpacity(root(tabs, title, right, intro, seek, fullEntry, fps))
        assertEquals(listOf(tabs.handle, intro.handle, seek.handle, fullEntry.handle), plan.bottom)
        assertEquals(listOf(title.handle), plan.top)
        assertEquals(listOf(right.handle, fps.handle), plan.right)
    }

    @Test fun `the comment panel and what holds it keep their opacity`() {
        val panel = node("CommentNestedLayout", Kind.FRAME, className = "com.ss.android.ugc.aweme.comment.widget.CommentNestedLayout")
        panel.add(node("MeasureOnceRelativeLayout2", Kind.RELATIVE))
        val holder = node("MeasureOnceRelativeLayout2", Kind.RELATIVE, children = arrayOf(panel))
        val right = node("FeedRightScaleView", Kind.LINEAR)
        val plan = planOpacity(root(holder, right))
        assertEquals(listOf(right.handle), plan.right)
        assertTrue(plan.bottom.isEmpty() && plan.top.isEmpty())
    }

    @Test fun `each visible path has one cap and sibling rails and covers stay independent`() {
        val title = node("MainTitleBarContainer").add(node("MainTitleBar").add(node("MainTabStripNew")))
        val rail = node("FeedRightScaleView").add(node("MeasureOnceRelativeLayout2"))
        val music = node("FpsControlFrameLayout").add(node("MusicCoverContainerLayout")).add(node("T", Kind.TEXT, text = "听抖音"))
        val other = node("MusicCoverContainerLayout")
        val plan = planOpacity(root(title, rail, music, other))
        assertEquals(listOf(title.handle), plan.top)
        assertEquals(listOf(rail.handle, music.handle, other.handle), plan.right)
    }

    @Test fun `the latest host value survives both orders of clean mode and opacity`() {
        val state = AlphaState(0.7f)
        state.limit = 0.4f
        assertEquals(listOf(0.4f, 0.2f, 0f, 0.4f), listOf(1f, 0.2f, 0f, 1f).map(state::request))
        state.hidden = true
        assertEquals(0f, state.reconcile(0.4f))
        assertEquals(0f, state.request(0.65f))
        state.limit = 1f
        assertEquals(0f, state.reconcile(0f))
        state.limit = 0.4f
        state.hidden = false
        assertEquals(0.4f, state.reconcile(0f))
        state.limit = 1f
        assertEquals(0.65f, state.reconcile(0.4f))
        state.limit = 0f
        assertEquals(0f, state.reconcile(0.65f))
        state.limit = 1f
        assertEquals(0.3f, state.reconcile(0.3f))
    }

    private fun caption(text: String) = node("FeedDescFrameLayout").add(
        CleanNode("ScrollMentionTextView", "x.ScrollMentionTextView", text, null, Kind.TEXT, Any(), "desc"),
    )

    @Test fun `split the caption path once and leave the other bottom groups together`() {
        val body = caption("body")
        val author = node("Author")
        val tag = node("Tag")
        val intro = node("AwemeIntroInfoLayout").add(author).add(node("FeedDescRootLayout").add(tag).add(body))
        val container = node("MeasureOnceFrameLayout").add(intro)
        val nav = node("MainBottomTabContainer")
        val tree = root(container, nav)
        assertEquals(listOf(container.handle, nav.handle), planOpacity(tree).bottom)
        val split = planOpacity(tree, separateCaption = true)
        assertEquals(listOf(author.handle, tag.handle, nav.handle), split.bottom)
        assertEquals(listOf(body.handle), split.caption)
    }

    @Test fun `unidentified empty or conflicting captions preserve the original group`() {
        val empty = node("AwemeIntroInfoLayout").add(caption(" "))
        val ambiguous = node("AwemeIntroInfoLayout").add(caption("a")).add(caption("b"))
        val other = node("AwemeIntroInfoLayout").add(node("FeedDescFrameLayout").add(node("Title", Kind.TEXT, text = "x")))
        val plan = planOpacity(root(empty, ambiguous, other, caption("outside")), separateCaption = true)
        assertEquals(listOf(empty.handle, ambiguous.handle, other.handle), plan.bottom)
        assertTrue(plan.caption.isEmpty())
    }

    @Test fun `only the caption and right controls allow zero`() {
        val ranges = ControlOpacity.OPTIONS.filterIsInstance<io.github.nuke.oss.app.shared.settings.NumberOption>().associate { it.key to it.min }
        assertEquals(mapOf("bottom" to 1L, "top" to 1L, "right" to 0L, "caption" to 0L), ranges)
        opacity.root = root(node("FeedRightScaleView", Kind.LINEAR))
        enable(opacity(right = 0))
        backend.call(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java), Changer(), com.ss.android.ugc.aweme.feed.model.Aweme("a"), "")
        scheduler.advance(0)
        assertEquals(0f, opacity.applied.single().second)
    }

    private val opacity = RecordingOpacityScreen()

    private fun opacity(bottom: Long = 100, top: Long = 100, right: Long = 100) = ControlOpacity(
        FeedEvents(resolver(FeedQueries.AWEME_CHANGED to listOf(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java)),
            FeedQueries.PAGER_SELECT to listOf(method(PagerStub::class.java, "select", Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!))), loader),
        opacity, scheduler, values(ControlOpacity.ID, ControlOpacity.OPTIONS, "bottom" to bottom, "top" to top, "right" to right),
    )

    class Changer { fun change(aweme: com.ss.android.ugc.aweme.feed.model.Aweme?, from: String?) {} }
    class PagerStub { fun select(a: Int, b: Boolean, c: Boolean, d: Int) {} }

    @Test fun `the chosen opacities are applied after each video change and again later`() {
        opacity.root = root(node("MainTitleBar", Kind.FRAME), node("FeedRightScaleView", Kind.LINEAR), node("S", Kind.SEEK_BAR))
        enable(opacity(bottom = 40, right = 70))
        backend.call(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java), Changer(), com.ss.android.ugc.aweme.feed.model.Aweme("a"), "")
        scheduler.advance(2000)
        // Four sweeps, each applying the bottom and right regions only: the top one is left at 100.
        assertEquals(8, opacity.applied.size)
        assertEquals(listOf(0.4f, 0.7f), opacity.applied.take(2).map { it.second })
    }

    @Test fun `all regions at 100 hook nothing`() {
        enable(opacity())
        assertEquals(0, backend.attachments.get())
    }

    @Test fun `chosen video controls are found by label, name and the order of the title bar icons`() {
        val feedbackEntry = node("Entry", Kind.LINEAR).also { it.add(node("T", Kind.TEXT, text = "反馈")) }
        val fullEntry = node("Entry2", Kind.LINEAR).also { it.add(node("T", Kind.TEXT, text = "全屏观看")) }
        val danmaku = node("DanmakuVisibilityFrameLayout", Kind.FRAME)
        val search = node("AntiBurnSmartImageView")
        val menuA = node("AntiBurnSmartImageView")
        val menuB = node("AntiBurnSmartImageView")
        val title = node("MainTitleBar", Kind.FRAME, children = arrayOf(search, node("Other"), menuA, menuB))
        val tree = { root(feedbackEntry, fullEntry, danmaku, title) }
        assertEquals(listOf(search.handle), planVideoControls(tree(), setOf(VideoControls.SEARCH)))
        assertEquals(listOf(menuA.handle, menuB.handle), planVideoControls(tree(), setOf(VideoControls.MENU)))
        assertEquals(
            listOf(feedbackEntry.handle, fullEntry.handle, danmaku.handle),
            planVideoControls(tree(), setOf(VideoControls.FEEDBACK, VideoControls.FULL_SCREEN, VideoControls.DANMAKU)),
        )
        assertTrue(planVideoControls(tree(), emptySet()).isEmpty())
    }

    class QuickSharePresenter {
        var shown = 0
        fun show() { shown++ }
        fun show(flag: Boolean) { shown++ }
        // A nullable Unit keeps the boxed return type in the JVM signature.
        fun show(index: Int): Unit? { shown++; return Unit }
    }
    class ValueShare { fun show(): Boolean = true }
    class FollowAuthor(@JvmField var follow_status: Int)
    class FollowVideo(@JvmField var author: Any?)
    open class FollowPresenterBase { @JvmField var current: FollowVideo? = null }
    class FollowPresenter : FollowPresenterBase() {
        var seen: Int? = null
        fun setup() { seen = (current?.author as? FollowAuthor)?.follow_status }
    }

    private fun hideControls(
        hidden: Set<String> = emptySet(), quickShare: Boolean = false, follow: Boolean = false,
        share: java.lang.reflect.Method = method(QuickSharePresenter::class.java, "show"),
    ) = HideVideoControls(
        resolver(
            FeedQueries.QUICK_SHARE to listOf(share), OptionQueries.LIVE_RING to listOf(method(FollowPresenter::class.java, "setup")),
            FeedQueries.AWEME_CHANGED to listOf(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java)),
            FeedQueries.PAGER_SELECT to listOf(method(PagerStub::class.java, "select", Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)),
        ),
        checkNotNull(share.declaringClass.classLoader), FeedEvents(resolver(
            FeedQueries.AWEME_CHANGED to listOf(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java)),
            FeedQueries.PAGER_SELECT to listOf(method(PagerStub::class.java, "select", Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)),
        ), loader),
        screen, scheduler,
        values(HideVideoControls.ID, HideVideoControls.OPTIONS, "hidden" to hidden, "quick-share" to quickShare, "follow-button" to follow),
        FollowPresenterBase::class.java.name, FollowVideo::class.java.name,
    )

    @Test fun `chosen controls are hidden after a video change`() {
        screen.root = root(node("DanmakuVisibilityFrameLayout", Kind.FRAME))
        enable(hideControls(hidden = setOf(VideoControls.DANMAKU)))
        backend.call(method(Changer::class.java, "change", com.ss.android.ugc.aweme.feed.model.Aweme::class.java, String::class.java), Changer(), com.ss.android.ugc.aweme.feed.model.Aweme("v"), "")
        scheduler.advance(2000)
        assertEquals(3, screen.hidden.size)
        assertFalse(screen.hidden[0].second)
        assertEquals(1, screen.hidden[0].first.gone.size)
    }

    @Test fun `the quick share presenter shows nothing in any overload`() {
        enable(hideControls(quickShare = true))
        val host = QuickSharePresenter()
        backend.call(method(QuickSharePresenter::class.java, "show"), host)
        backend.call(method(QuickSharePresenter::class.java, "show", Boolean::class.javaPrimitiveType!!), host, true)
        assertEquals(0, host.shown)
    }

    @Test fun `quick share skips both overload types and returns the host's own Unit`() {
        val classes = listOf(QuickSharePresenter::class.java, Unit::class.java)
        val urls = classes.map { checkNotNull(it.protectionDomain).codeSource.location }
        URLClassLoader(urls.toTypedArray(), null).use { host ->
            val presenter = host.loadClass(QuickSharePresenter::class.java.name)
            val receiver = presenter.getConstructor().newInstance()
            val show = method(presenter, "show", Int::class.javaPrimitiveType!!)
            val hostUnit = show.returnType.getField("INSTANCE").get(null)
            assertNotSame(Unit, hostUnit)
            enable(hideControls(quickShare = true, share = show))
            assertSame(hostUnit, backend.call(show, receiver, 1))
            assertNull(backend.call(method(presenter, "show"), receiver))
            assertEquals(0, method(presenter, "getShown").invoke(receiver))
        }
    }

    @Test fun `a quick share method that returns a value fails the install`() {
        failsToInstall(hideControls(quickShare = true, share = method(ValueShare::class.java, "show")), "not void")
    }

    @Test fun `the author is marked followed on screen`() {
        enable(hideControls(follow = true))
        val author = FollowAuthor(0)
        val presenter = FollowPresenter().also { it.current = FollowVideo(author) }
        backend.call(method(FollowPresenter::class.java, "setup"), presenter)
        assertEquals(1, presenter.seen)
        assertEquals(0, author.follow_status)
        backend.call(method(FollowPresenter::class.java, "setup"), FollowPresenter())
    }

    @Test fun `nothing chosen hooks nothing for the controls`() {
        enable(hideControls())
        assertEquals(0, backend.attachments.get())
    }

    class Component(private val name: String) { override fun toString() = name }
    class ComponentAction(@JvmField val components: MutableSet<Any>, val label: String)
    class CopyingAction(components: MutableSet<Any>) { @JvmField val held: MutableSet<Any> = components.toMutableSet() }
    class StepAction { @JvmField val items: MutableSet<Any> = mutableSetOf(Component("a")); @JvmField val other: List<Any> = emptyList() }
    class Lifecycle { fun step(action: StepAction?, continuation: Any?) {} }
    class OneParamLifecycle { fun step(action: StepAction?) {} }
    class RightBar { fun built() {} }

    private val logged = ArrayList<String>()

    private val rightButtons = object : RightButtons {
        val attached = ArrayList<Pair<Boolean, Boolean>>()
        var closed = false
        override fun attach(bar: Any, comment: Boolean, share: Boolean) { attached += comment to share }
        override fun close() { closed = true }
    }

    private fun components(
        names: List<String> = emptyList(), comment: Boolean = false, share: Boolean = false, presets: Boolean = false,
        step: java.lang.reflect.Method = method(Lifecycle::class.java, "step", StepAction::class.java, Any::class.java),
    ) = HideFeedComponents(
        resolver(FeedQueries.COMPONENT_LIFECYCLE to listOf(step)), loader,
        values(HideFeedComponents.ID, HideFeedComponents.OPTIONS, "components" to names, "comment" to comment, "share" to share,
            "like" to presets, "favorite" to presets, "music" to presets),
        { rightButtons }, scheduler, io.github.nuke.oss.core.Logger { logged += it },
        listOf("missing.Action", ComponentAction::class.java.name), RightBar::class.java.name,
    )

    @Test fun `chosen components are removed from the set the host passes and every name is logged once`() {
        enable(components(names = listOf("like", "comment")))
        val set = mutableSetOf<Any>(Component("like"), Component("collect"), Component("comment"))
        val constructor = ComponentAction::class.java.getDeclaredConstructor(MutableSet::class.java, String::class.java)
        backend.call(constructor, null, set, "x")
        assertEquals(setOf("collect", "comment"), set.map { it.toString() }.toSet())
        backend.call(constructor, null, mutableSetOf<Any>(Component("like")), "y")
        assertEquals(3, logged.size)
        assertTrue(logged[0].contains("component_seen name=like chosen=true"))
    }

    @Test fun `a set the action copied is trimmed too`() {
        val feature = HideFeedComponents(
            resolver(FeedQueries.COMPONENT_LIFECYCLE to listOf(method(Lifecycle::class.java, "step", StepAction::class.java, Any::class.java))), loader,
            values(HideFeedComponents.ID, HideFeedComponents.OPTIONS, "components" to listOf("like")),
            { rightButtons }, scheduler, io.github.nuke.oss.core.Logger { logged += it }, listOf(CopyingAction::class.java.name), RightBar::class.java.name,
        )
        enable(feature)
        val action = backend.call(CopyingAction::class.java.getDeclaredConstructor(MutableSet::class.java), null, mutableSetOf<Any>(Component("like"), Component("keep")))
        assertNull(action)
    }

    @Test fun `the lifecycle step trims the set its action carries`() {
        val step = method(Lifecycle::class.java, "step", StepAction::class.java, Any::class.java)
        enable(components(names = listOf("a"), step = step))
        val action = StepAction()
        backend.call(step, Lifecycle(), action, null)
        assertTrue(action.items.isEmpty())
        backend.call(step, Lifecycle(), null, null)
    }

    @Test fun `a lifecycle step with another shape fails the install`() {
        failsToInstall(components(names = listOf("a"), step = method(OneParamLifecycle::class.java, "step", StepAction::class.java)), "does not take two parameters")
    }

    @Test fun `presets merge with custom choices without removing related actions`() {
        enable(components(names = listOf("other"), presets = true))
        val set = listOf("other", "digg", "like", "collect", "music_cover", "music_cover_block", "avatar", "comment", "share")
            .mapTo(mutableSetOf<Any>()) { Component(it) }
        val constructor = ComponentAction::class.java.getDeclaredConstructor(MutableSet::class.java, String::class.java)
        backend.call(constructor, null, set, "x")
        assertEquals(setOf("like", "music_cover_block", "avatar", "comment", "share"), set.map { it.toString() }.toSet())
        scheduler.advance(10_000)
        assertFalse(logged.any { "not_seen" in it })
    }

    @Test fun `a missing preset is diagnosed without guessing another component`() {
        enable(components(presets = true))
        val set = mutableSetOf<Any>(Component("music"), Component("digg"))
        backend.call(ComponentAction::class.java.declaredConstructors.single(), null, set, "x")
        scheduler.advance(10_000)
        assertEquals("music", set.single().toString())
        assertEquals(2, logged.count { "component_not_seen" in it })
    }

    @Test fun `only confirmed direct actions include the icon and count`() {
        val comment = CleanNode("HPFrameLayout", "x.HPFrameLayout", null, null, Kind.FRAME, Any(), "comment_layout")
        val unrelated = node("FrameLayoutHoldTouchListener")
        val touch = CleanNode("FrameLayoutHoldTouchListener", "x.Touch", null, null, Kind.FRAME, Any(), "share_container")
        val share = node("FrameLayoutHoldTouchListener").add(node("Column").add(touch.add(node("FeedShareImageView"))).add(node("Count")))
        val bar = node("FeedRightScaleView").add(unrelated).add(comment).add(share)
        assertEquals(listOf(comment.handle), planRightButtons(bar, comment = true, share = false))
        assertEquals(listOf(share.handle), planRightButtons(bar, comment = false, share = true))
        assertEquals(listOf(comment.handle, share.handle), planRightButtons(bar, comment = true, share = true))
        assertTrue(planRightButtons(root(comment, share), true, true).isEmpty())
    }

    @Test fun `each bar receives the legacy options and the binding closes with the feature`() {
        val feature = components(comment = true)
        enable(feature)
        repeat(2) { backend.call(RightBar::class.java.getDeclaredConstructor()) }
        assertEquals(List(2) { true to false }, rightButtons.attached)
        disable(feature)
        assertTrue(rightButtons.closed)
    }
}
