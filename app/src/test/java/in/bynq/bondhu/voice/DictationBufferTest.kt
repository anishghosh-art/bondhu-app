package `in`.bynq.bondhu.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationBufferTest {
    @Test fun accumulatesAcrossPauses() {
        val b = DictationBuffer()
        b.partial("hello"); assertEquals("hello", b.text())
        b.commit("hello there"); assertEquals("hello there", b.text())
        b.partial("how are"); assertEquals("hello there how are", b.text())
        b.commit("how are you"); assertEquals("hello there how are you", b.text())
    }

    @Test fun keepsTypedBase() {
        val b = DictationBuffer("typed")
        assertFalse(b.hasSpeech())
        b.commit("spoken"); assertEquals("typed spoken", b.text()); assertTrue(b.hasSpeech())
    }

    @Test fun errorKeepsPartial() {
        val b = DictationBuffer()
        b.partial("half sentence"); b.commitPartial()
        assertEquals("half sentence", b.text()); assertFalse(b.hasPartial())
    }

    @Test fun rebaseKeepsDictatingAfterEdit() {
        val b = DictationBuffer()
        b.commit("one"); b.rebase("one edited")
        b.commit("two"); assertEquals("one edited two", b.text())
    }
}
