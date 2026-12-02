package `in`.bynq.bondhu.voice

/**
 * Builds the text shown in the message box while the user dictates.
 * Text already typed ([base]) stays; each finished phrase is appended ([commit]); the phrase still being
 * recognised ([partial]) is shown live and replaced by the next partial. Pauses never lose text.
 */
class DictationBuffer(base: String = "") {
    private var base: String = base.trimEnd()
    private val committed = StringBuilder()
    private var partial: String = ""

    /** The recognizer's current best guess for the phrase in progress. */
    fun partial(text: String) { partial = text.trim() }

    /** A phrase is final: keep it and clear the partial. Empty text is ignored. */
    fun commit(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) {
            if (committed.isNotEmpty()) committed.append(' ')
            committed.append(t)
        }
        partial = ""
    }

    /** The phrase ended without a final result (silence/error): keep the words already shown. */
    fun commitPartial() = commit(partial)

    /** The user edited the box by hand: continue dictation after their text. */
    fun rebase(newBase: String) {
        base = newBase.trimEnd()
        committed.setLength(0)
        partial = ""
    }

    /** True while a phrase is in progress (words were heard since the last final result). */
    fun hasPartial(): Boolean = partial.isNotEmpty()

    fun hasSpeech(): Boolean = committed.isNotEmpty() || partial.isNotEmpty()

    fun text(): String = listOf(base, committed.toString(), partial).filter { it.isNotEmpty() }.joinToString(" ")
}
