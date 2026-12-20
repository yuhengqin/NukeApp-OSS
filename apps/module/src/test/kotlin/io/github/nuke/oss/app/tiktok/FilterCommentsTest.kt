package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.feature.comment.FilterComments
import io.github.nuke.oss.app.tiktok.query.CommentQueries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Contract tests for the comment word filter across the host's older and newer comment steps, with stand-ins for the
// page of comments and the steps that receive it.
class FilterCommentsTest : HookHarness() {
    class Comment(@JvmField val text: String)
    class Page(@JvmField val items: MutableList<Any?>)
    class Old { fun handle(page: Page?, flag: Boolean) = page }
    class New { fun handle(source: Any?, page: Page?) = page; fun handle(other: String?) {} }
    class Reply { fun handle(page: Any?) = page }
    class Bare { fun handle(text: String?) {} }

    private fun page(vararg texts: String) = Page(texts.map { Comment(it) }.toMutableList<Any?>())
    private fun texts(page: Page) = page.items.map { (it as Comment).text }

    private fun feature(vararg steps: java.lang.reflect.Method, words: String = "spam\nads") = FilterComments(
        resolver(CommentQueries.LOADED_PAGES to steps.toList()), loader,
        values(FilterComments.ID, FilterComments.OPTIONS, "words" to words.split("\n")), pageName = Page::class.java.name,
    )

    private val old = method(Old::class.java, "handle", Page::class.java, Boolean::class.javaPrimitiveType!!)
    private val newer = method(New::class.java, "handle", Any::class.java, Page::class.java)
    private val reply = method(Reply::class.java, "handle", Any::class.java)

    @Test fun `comments with a blocked word are removed on every kind of step`() {
        enable(feature(old, newer, reply))
        val a = page("nice", "buy spam now", "ads", "ok")
        assertEquals(listOf("nice", "ok"), texts(backend.call(old, Old(), a, true) as Page))
        assertTrue(texts(a).any { "spam" in it || "ads" in it })
        val b = page("x ads", "fine")
        assertEquals(listOf("fine"), texts(backend.call(newer, New(), Any(), b) as Page))
        assertTrue(texts(b).any { "spam" in it || "ads" in it })
        val c = page("spam", "keep")
        assertEquals(listOf("keep"), texts(backend.call(reply, Reply(), c) as Page))
        assertTrue(texts(c).any { "spam" in it || "ads" in it })
    }

    @Test fun `an untyped step leaves arguments that are not pages alone`() {
        enable(feature(reply))
        backend.call(reply, Reply(), "spam")
        backend.call(reply, Reply(), null)
    }

    @Test fun `a step that takes no page fails the install`() {
        failsToInstall(feature(method(Bare::class.java, "handle", String::class.java)), "None of the")
    }

    @Test fun `a reused page follows the next complete word list and clearing restores all rows`() {
        val source = page("first", "second", "both")
        fun delivered() = texts(backend.call(old, Old(), source, true) as Page)
        enable(feature(old, words = ""))
        assertEquals(texts(source), delivered())
        assertTrue(manager.replace(feature(old, words = "first")))
        assertEquals(listOf("second", "both"), delivered())
        assertTrue(manager.replace(feature(old, words = "second")))
        assertEquals(listOf("first", "both"), delivered())
        assertTrue(manager.replace(feature(old, words = "")))
        assertEquals(listOf("first", "second", "both"), delivered())
        assertTrue(failures.isEmpty())
    }

    @Test fun `without words nothing is hooked`() {
        enable(feature(old, words = ""))
        assertEquals(0, backend.attachments.get())
    }

    @Test fun `turning the feature off stops the filtering`() {
        val feature = feature(old)
        enable(feature)
        disable(feature)
        val p = page("spam")
        backend.call(old, Old(), p, true)
        assertTrue(texts(p).isNotEmpty())
    }
}
