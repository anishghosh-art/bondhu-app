package `in`.bynq.bondhu.ui

import `in`.bynq.bondhu.voice.SttEngine
import `in`.bynq.bondhu.voice.VoiceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class TimeFormatTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val now = 1_796_204_700_000L // ms

    private fun ago(seconds: Long) = now / 1000.0 - seconds

    @Test
    fun relativeTimes() {
        assertEquals("just now", TimeFormat.relative(ago(10), now, utc))
        assertEquals("just now", TimeFormat.relative(ago(-30), now, utc)) // server clock slightly ahead
        assertEquals("1 min ago", TimeFormat.relative(ago(60), now, utc))
        assertEquals("5 min ago", TimeFormat.relative(ago(5 * 60), now, utc))
        assertEquals("2 h ago", TimeFormat.relative(ago(2 * 3600), now, utc))
        assertEquals("3 d ago", TimeFormat.relative(ago(3 * 86400), now, utc))
        assertEquals("", TimeFormat.relative(null, now, utc))
        assertEquals("", TimeFormat.relative(0.0, now, utc))
    }

    @Test
    fun oldSessionsShowADate() {
        // 30+ days before "now": shows the date (2 Nov 2026, 06:00 UTC)
        assertEquals("2 Nov 2026", TimeFormat.relative(1_793_599_200.0, now, utc))
    }

    @Test
    fun clockAndVoiceNoteTimer() {
        assertEquals("0:04", TimeFormat.clock(4))
        assertEquals("1:55", TimeFormat.clock(115))
        assertEquals("0:00", TimeFormat.clock(-3))
        assertEquals("0:04 / 1:55", VoiceNote.timerLabel(4))
        assertEquals("1:55 / 1:55", VoiceNote.timerLabel(115))
    }

    @Test
    fun voiceNoteAutoStopsAt115s_withinTheServersLimits() {
        assertFalse(VoiceNote.shouldAutoStop(114))
        assertTrue(VoiceNote.shouldAutoStop(115))
        assertTrue("server max is 120 s", VoiceNote.MAX_SECONDS < 120)
        assertEquals("audio/mp4", VoiceNote.CONTENT_TYPE)
        assertEquals(10L * 1024 * 1024, VoiceNote.MAX_BYTES)
    }

    @Test
    fun sttEngine_defaultsToServer() {
        assertEquals(SttEngine.SERVER, SttEngine.fromWire(null))
        assertEquals(SttEngine.SERVER, SttEngine.fromWire("garbage"))
        assertEquals(SttEngine.ON_DEVICE, SttEngine.fromWire("on_device"))
    }
}
