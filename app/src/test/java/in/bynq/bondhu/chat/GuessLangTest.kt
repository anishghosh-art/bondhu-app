package `in`.bynq.bondhu.chat

import `in`.bynq.bondhu.yantra.SessionSummary
import `in`.bynq.bondhu.yantra.YantraConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuessLangTest {
    @Test
    fun picksTheSpokenLanguageByScript() {
        assertEquals("bn-IN", guessLangTag("কেমন আছো?", "en-IN"))
        assertEquals("hi-IN", guessLangTag("आप कैसे हैं", "en-IN"))
        assertEquals("en-IN", guessLangTag("see you at 5", "bn-IN"))
        assertEquals("bn-IN", guessLangTag("12345 ??", "bn-IN")) // nothing to go on: keep the chat language
    }

    @Test
    fun sourcePills() {
        assertEquals("TG", SessionSummary.sourcePillFor("telegram"))
        assertEquals("App", SessionSummary.sourcePillFor("tool"))
        assertEquals("CLI", SessionSummary.sourcePillFor("cli"))
    }

    @Test
    fun configNeverPrintsSecrets_andWhatsAppAssistIsOffByDefault() {
        val c = YantraConfig("https://a.example", "https://b.example", "secret-token-value", "cf-id-value", "cf-secret-value")
        assertFalse(c.whatsappAssistEnabled)
        val s = c.toString()
        assertFalse(s.contains("secret-token-value"))
        assertFalse(s.contains("cf-id-value"))
        assertTrue(s.contains("whatsappAssist=false"))
    }
}
