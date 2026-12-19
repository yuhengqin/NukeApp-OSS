package io.github.nuke.oss.app.shared.settings

import org.junit.Assert.*
import org.junit.Test

class PromptKeywordsTest {
    private class SamplePrompt
    private val store = MemoryOptionStore()
    private val settings = PromptKeywords(store)

    @Test fun linesTrimDeduplicateAndClearWithoutChangingOtherLists() {
        settings.save(listOf(" 朋友推荐 ", "", "通讯录朋友\n朋友推荐", " "))
        assertEquals(listOf("朋友推荐", "通讯录朋友"), settings.read())
        assertEquals("朋友推荐\n通讯录朋友", store.read("PromptKeywords", "words"))
        assertFalse(PromptKeywords.hasSingleCharacter(settings.read()))
        settings.save(listOf("通讯录朋友"))
        assertEquals(listOf("通讯录朋友"), settings.read())
        assertTrue(PromptKeywords.hasSingleCharacter(listOf("友")))
        settings.save(emptyList())
        assertTrue(settings.read().isEmpty())
        assertEquals("", store.read("PromptKeywords", "words"))
        assertEquals(listOf("a", "a"), LinesOption("other").decode("a\na"))
    }

    @Test fun noUnverifiedWindowIsInspected() {
        val denied = PromptDismissal(listOf("分享给", "确认", "刷新"))
        denied.onVisible(SamplePrompt(), { error("No visibility check") }, false,
            { error("No title access") }, { error("No body access") }) { fail() }
        val sampleOnly = PromptDismissal(listOf("确认"), setOf(SamplePrompt::class.java))
        sampleOnly.onVisible(Any(), { true }, false, { error("Wrong window") }, { "确认" }) { fail() }
    }

    @Test fun aSpecializedRuleOwnsTheRestOfItsPresentation() {
        val window = SamplePrompt()
        val rule = PromptDismissal(listOf("确认"), setOf(SamplePrompt::class.java))
        for (claimed in listOf(true, false)) {
            rule.onVisible(window, { true }, claimed, { "确认" }, { null }) { fail() }
        }
    }

    @Test fun onlyShownVerifiedContentCanDismissOnce() {
        fun displayed(
            words: List<String>, title: String? = null, body: String? = null, specific: Boolean = false,
            visible: () -> Boolean = { true },
        ): Int {
            val rule = PromptDismissal(words, setOf(SamplePrompt::class.java))
            val window = SamplePrompt()
            var calls = 0
            repeat(2) { rule.onVisible(window, visible, specific, { title }, { body }) { calls++ } }
            return calls
        }
        val words = listOf("朋友推荐", "通讯录朋友", "确认")
        assertEquals(1, displayed(words, "朋友推荐", "通讯录朋友"))
        assertEquals(1, displayed(words, null, "新的通讯录朋友"))
        assertEquals(0, displayed(words, "其他", null))
        assertEquals(0, displayed(words, "朋友推荐", specific = true))
        assertEquals(0, displayed(emptyList(), "朋友推荐"))
        var showing = true
        assertEquals(0, displayed(words, "朋友推荐") { showing.also { showing = false } })
    }
}
