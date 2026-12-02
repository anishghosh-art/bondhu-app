package `in`.bynq.bondhu.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPronunciationTest {
    private val bn = "bn-IN"

    @Test fun bynqIsSpelledLetterByLetter() {
        assertEquals("বি ওয়াই এন কিউ", TtsPronunciation.forSpeech("BYNQ", bn))
        assertEquals("বি ওয়াই এন কিউ", TtsPronunciation.forSpeech("bynq", bn))
    }

    @Test fun claudeAndAgentNames() {
        assertEquals("ক্লড", TtsPronunciation.forSpeech("Claude", bn))
        assertEquals("যন্ত্র", TtsPronunciation.forSpeech("Yantra", bn))
        assertEquals("হার্মিস", TtsPronunciation.forSpeech("Hermes", bn))
        assertEquals("এডিট মাই ডে", TtsPronunciation.forSpeech("EditMyDay", bn))
        assertEquals("সূত্র", TtsPronunciation.forSpeech("Sutra", bn))
        assertEquals("বন্ধু", TtsPronunciation.forSpeech("Bondhu", bn))
        assertEquals("বন্ধু", TtsPronunciation.forSpeech("BonDhu", bn))
        assertEquals("কৃতি", TtsPronunciation.forSpeech("Kriti", bn))
        assertEquals("বোধি", TtsPronunciation.forSpeech("Bodhi", bn))
    }

    @Test fun wholeWordOnly() {
        assertEquals("Claudette", TtsPronunciation.forSpeech("Claudette", bn))
        assertEquals("হ্যালো ক্লড!", TtsPronunciation.forSpeech("হ্যালো Claude!", bn))
    }

    @Test fun nonBengaliOnlySpellsBynq() {
        assertEquals("B Y N Q and Claude", TtsPronunciation.forSpeech("BYNQ and Claude", "en-IN"))
        assertEquals("Edit My Day", TtsPronunciation.forSpeech("EditMyDay", "en-IN"))
    }

    @Test fun stripsMarkdownAndUrls() {
        val out = TtsPronunciation.stripMarkdown("# Title\n**bold** `code` see https://example.com/x now\n- item")
        assertFalse(out.contains("*"))
        assertFalse(out.contains("`"))
        assertFalse(out.contains("#"))
        assertFalse(out.contains("http"))
        assertTrue(out.contains("bold"))
        assertTrue(out.contains("code"))
        assertTrue(out.contains("item"))
    }

    @Test fun linkKeepsText() {
        assertEquals("open site", TtsPronunciation.stripMarkdown("open [site](https://example.com)"))
    }
}
