package io.github.nuke.oss.app.shared.settings

// This list is editable before a host has a verified dismissible prompt. It is not a
// switchable runtime feature: an empty set of verified window classes admits nothing.
internal class PromptKeywords(private val store: OptionStore) {
    fun read(): List<String> = normalize(store.load(ID, listOf(option)).lines(option.key))

    fun save(lines: List<String>) {
        store.write(ID, option.key, option.encode(normalize(lines)))
    }

    companion object {
        const val ID = "PromptKeywords"
        val option = LinesOption("words")

        fun normalize(lines: List<String>): List<String> = lines.asSequence()
            .flatMap { it.lineSequence() }.map { it.trim() }.filter { it.isNotEmpty() && '\u0000' !in it }
            .distinct().toList()

        fun hasSingleCharacter(lines: List<String>) = lines.any { it.codePointCount(0, it.length) == 1 }
    }
}

// One instance per presentation, called synchronously on the UI thread. A dedicated
// host adapter must verify a prompt-only window type before reading visible text.
// No generic Dialog, button, view tree or global text listener belongs here.
internal class PromptDismissal(private val words: List<String>, private val verifiedTypes: Set<Class<*>> = emptySet()) {
    private var handled = false

    fun onVisible(
        window: Any,
        showing: () -> Boolean,
        handledBySpecificRule: Boolean,
        title: () -> CharSequence?,
        body: () -> CharSequence?,
        dismiss: () -> Unit,
    ) {
        if (handled || words.isEmpty() || window.javaClass !in verifiedTypes) return
        if (handledBySpecificRule || !showing()) {
            handled = true
            return
        }
        fun matches(text: CharSequence?) = text != null && words.any { it.isNotBlank() && text.contains(it) }
        if (matches(title()) || matches(body())) {
            handled = true
            if (showing()) dismiss()
        }
    }
}
