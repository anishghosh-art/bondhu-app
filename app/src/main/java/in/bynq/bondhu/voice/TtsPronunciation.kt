package `in`.bynq.bondhu.voice

/**
 * Makes text sound natural for Android TextToSpeech. Used ONLY for the spoken audio; the chat text on
 * screen is never changed. Pure Kotlin (no Android) so it is unit-tested.
 *
 *  - strips markdown symbols and URLs (a TTS engine would read "asterisk asterisk" or a whole link)
 *  - for the Bengali locale, replaces product/agent names with Bengali script so the Bengali voice says
 *    them properly (BYNQ is spelled letter by letter, never read as a word)
 */
object TtsPronunciation {

    /** Longest names first so "EditMyDay" is not partly matched by a shorter entry. */
    private val BENGALI_MAP: List<Pair<String, String>> = listOf(
        "EditMyDay" to "এডিট মাই ডে",
        "BYNQ" to "বি ওয়াই এন কিউ",
        "Claude" to "ক্লড",
        "Yantra" to "যন্ত্র",
        "Hermes" to "হার্মিস",
        "Sutra" to "সূত্র",
        "BonDhu" to "বন্ধু",
        "Bondhu" to "বন্ধু",
        "Kriti" to "কৃতি",
        "Bodhi" to "বোধি"
    )

    /** Non-Bengali voices: only make sure BYNQ is spelled out and EditMyDay is split. */
    private val OTHER_MAP: List<Pair<String, String>> = listOf(
        "EditMyDay" to "Edit My Day",
        "BYNQ" to "B Y N Q"
    )

    private val BENGALI_RULES = compile(BENGALI_MAP)
    private val OTHER_RULES = compile(OTHER_MAP)

    private fun compile(map: List<Pair<String, String>>): List<Pair<Regex, String>> = map.map { (word, spoken) ->
        // Whole word only (not inside another word), case-insensitive.
        Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(word) + "(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE) to spoken
    }

    /** Text to hand to TextToSpeech for [localeTag] (for example "bn-IN"). */
    fun forSpeech(text: String, localeTag: String): String {
        val clean = stripMarkdown(text)
        val rules = if (localeTag.startsWith("bn", ignoreCase = true)) BENGALI_RULES else OTHER_RULES
        var out = clean
        for ((regex, spoken) in rules) out = regex.replace(out) { spoken }
        return out
    }

    private val FENCE = Regex("```[A-Za-z0-9_+-]*")
    private val IMAGE = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val URL = Regex("(?:https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
    private val EMPHASIS_UNDERSCORE = Regex("(?<![\\p{L}\\p{N}])_+([^_\\n]+?)_+(?![\\p{L}\\p{N}])")
    private val HEADING_OR_QUOTE = Regex("(?m)^\\s*(?:#{1,6}|>)\\s*")
    private val BULLET = Regex("(?m)^\\s*[-*+•]\\s+")
    private val SPACES = Regex("[ \\t]{2,}")
    private val BLANK_LINES = Regex("\\n{3,}")

    /** Removes markdown symbols and URLs; keeps the words. */
    fun stripMarkdown(text: String): String {
        var s = text
        s = FENCE.replace(s, "")
        s = IMAGE.replace(s) { it.groupValues[1] }
        s = LINK.replace(s) { it.groupValues[1] }
        s = URL.replace(s, "")
        s = HEADING_OR_QUOTE.replace(s, "")
        s = BULLET.replace(s, "")
        s = EMPHASIS_UNDERSCORE.replace(s) { it.groupValues[1] }
        s = s.replace("**", "").replace("__", "").replace("~~", "")
            .replace("`", "").replace("*", "").replace("#", "")
        s = SPACES.replace(s, " ")
        s = BLANK_LINES.replace(s, "\n\n")
        return s.trim()
    }
}
