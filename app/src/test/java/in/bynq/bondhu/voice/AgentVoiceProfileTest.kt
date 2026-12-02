package `in`.bynq.bondhu.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentVoiceProfileTest {
    private fun v(name: String, tag: String = "bn-IN", q: Int = 400, installed: Boolean = true) =
        VoiceInfo(name, tag, q, false, installed)

    @Test fun fourDistinctProfiles() {
        val all = AgentVoiceProfile.ALL
        assertEquals(4, all.size)
        assertEquals(4, all.map { it.wire }.toSet().size)
        assertEquals(4, all.map { Triple(it.gender, it.pitch, it.speechRate) }.toSet().size)
        assertEquals(0.85f, AgentVoiceProfile.SUTRA.pitch); assertEquals(0.94f, AgentVoiceProfile.SUTRA.speechRate)
        assertEquals(1.06f, AgentVoiceProfile.BONDHU.pitch); assertEquals(1.04f, AgentVoiceProfile.BONDHU.speechRate)
        assertEquals(1.02f, AgentVoiceProfile.KRITI.pitch); assertEquals(1.00f, AgentVoiceProfile.KRITI.speechRate)
        assertEquals(1.00f, AgentVoiceProfile.BODHI.pitch); assertEquals(1.12f, AgentVoiceProfile.BODHI.speechRate)
        assertEquals(Gender.FEMALE, AgentVoiceProfile.KRITI.gender)
        assertEquals("default", AgentVoiceProfile.SUTRA.wire)
        assertEquals(AgentVoiceProfile.SUTRA, AgentVoiceProfile.forAgent("nope"))
    }

    @Test fun genderGuess() {
        assertEquals(Gender.FEMALE, v("bn-in-x-bnf-network").gender)
        assertEquals(Gender.MALE, v("bn-in-x-bnm-local").gender)
        assertEquals(Gender.FEMALE, v("x", ).copy(features = setOf("Female")).gender)
        assertEquals(Gender.UNKNOWN, v("mystery").gender)
    }

    @Test fun picksMatchingGender() {
        val voices = listOf(v("bn-in-x-bnf-local"), v("bn-in-x-bnm-local"))
        val k = AgentVoiceProfile.choose(AgentVoiceProfile.KRITI, voices, "bn-IN")
        val s = AgentVoiceProfile.choose(AgentVoiceProfile.SUTRA, voices, "bn-IN")
        assertEquals("bn-in-x-bnf-local", k.voice?.name); assertTrue(k.genderMatched)
        assertEquals("bn-in-x-bnm-local", s.voice?.name); assertTrue(s.genderMatched)
    }

    @Test fun singleFemaleVoiceFallsBackForMaleAgents() {
        val voices = listOf(v("bn-in-x-bnf-local"))
        val s = AgentVoiceProfile.choose(AgentVoiceProfile.SUTRA, voices, "bn-IN")
        assertEquals("bn-in-x-bnf-local", s.voice?.name)
        assertFalse(s.genderMatched)
    }

    @Test fun noVoiceForLocaleMeansEngineDefault() {
        val c = AgentVoiceProfile.choose(AgentVoiceProfile.BONDHU, listOf(v("en-x", "en-IN")), "bn-IN")
        assertNull(c.voice)
        assertNull(AgentVoiceProfile.choose(AgentVoiceProfile.BONDHU, emptyList(), "bn-IN").voice)
    }

    @Test fun uninstalledVoicesAreIgnored() {
        val c = AgentVoiceProfile.choose(AgentVoiceProfile.KRITI, listOf(v("bn-in-x-bnf-local", installed = false)), "bn-IN")
        assertNull(c.voice)
    }

    @Test fun overrideWinsAndStaleOverrideIsIgnored() {
        val voices = listOf(v("bn-in-x-bnf-local"), v("bn-in-x-bnm-local"))
        val o = AgentVoiceProfile.choose(AgentVoiceProfile.SUTRA, voices, "bn-IN", "bn-in-x-bnf-local")
        assertTrue(o.overridden); assertEquals("bn-in-x-bnf-local", o.voice?.name)
        val stale = AgentVoiceProfile.choose(AgentVoiceProfile.SUTRA, voices, "bn-IN", "gone")
        assertFalse(stale.overridden); assertEquals("bn-in-x-bnm-local", stale.voice?.name)
    }

    @Test fun maleAgentsSpreadOverSeveralMaleVoices() {
        val voices = listOf(v("bn-in-x-bnm-a"), v("bn-in-x-bnm-b", q = 300), v("bn-in-x-bnm-c", q = 200))
        val s = AgentVoiceProfile.choose(AgentVoiceProfile.SUTRA, voices, "bn-IN").voice?.name
        val b = AgentVoiceProfile.choose(AgentVoiceProfile.BONDHU, voices, "bn-IN").voice?.name
        assertNotEquals(s, b)
    }
}
