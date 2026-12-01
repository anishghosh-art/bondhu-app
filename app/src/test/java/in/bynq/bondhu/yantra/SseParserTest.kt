package `in`.bynq.bondhu.yantra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SseParserTest {

    private fun parseAll(text: String): List<SseEvent> {
        val p = SseParser()
        val out = text.split("\n").mapNotNull { p.feed(it) }.toMutableList()
        p.finish()?.let { out.add(it) }
        return out
    }

    private fun chat(text: String) = parseAll(text).mapNotNull { ChatEvent.from(it) }

    @Test
    fun statusMessageDone_sequence() {
        val events = chat(
            "event: status\ndata: {\"text\":\"Thinking...\"}\n\n" +
                "event: message\ndata: {\"text\":\"Hello\",\"session_id\":\"abc\"}\n\n" +
                "event: done\ndata: {}\n\n"
        )
        assertEquals(
            listOf(ChatEvent.Status("Thinking..."), ChatEvent.Message("Hello", "abc"), ChatEvent.Done(null)),
            events
        )
    }

    @Test
    fun errorEvent_isMapped() {
        assertEquals(listOf(ChatEvent.Error("agent crashed")), chat("event: error\ndata: {\"error\":\"agent crashed\"}\n\n"))
        assertEquals(listOf(ChatEvent.Error("timeout")), chat("event: error\ndata: {\"message\":\"timeout\"}\n\n"))
        assertEquals(listOf(ChatEvent.Error("plain text failure")), chat("event: error\ndata: plain text failure\n\n"))
    }

    @Test
    fun multiLineData_isJoinedWithNewline() {
        val e = parseAll("event: message\ndata: line one\ndata: line two\n\n").single()
        assertEquals("line one\nline two", e.data)
        assertEquals(ChatEvent.Message("line one\nline two", null), ChatEvent.from(e))
    }

    @Test
    fun crlfLineEndings_andNoSpaceAfterColon() {
        val p = SseParser()
        assertNull(p.feed("event:status\r"))
        assertNull(p.feed("data:{\"text\":\"ok\"}\r"))
        val e = p.feed("\r")!!
        assertEquals("status", e.event)
        assertEquals(ChatEvent.Status("ok"), ChatEvent.from(e))
    }

    @Test
    fun commentsAndKeepAlives_areIgnored() {
        assertTrue(parseAll(": ping\n\n: ping\n\n").isEmpty())
    }

    @Test
    fun malformedLines_doNotCrash_andDoNotBreakNextEvent() {
        val events = parseAll(
            "garbage without colon\n" +
                "retry: 3000\n" +
                "unknownfield: whatever\n" +
                "data: {not json\n\n" +
                "event: message\ndata: {\"text\":\"still works\"}\n\n"
        )
        // The junk block still had a data line, so it is dispatched as a default "message" with raw text.
        assertEquals(2, events.size)
        assertEquals(ChatEvent.Message("{not json", null), ChatEvent.from(events[0]))
        assertEquals(ChatEvent.Message("still works", null), ChatEvent.from(events[1]))
    }

    @Test
    fun streamEndingWithoutBlankLine_isFlushedByFinish() {
        val events = parseAll("event: done\ndata: {\"session_id\":\"s\"}")
        assertEquals(ChatEvent.Done("s"), ChatEvent.from(events.single()))
    }

    @Test
    fun unknownEventNames_areIgnoredByChatMapping() {
        assertEquals(emptyList<ChatEvent>(), chat("event: heartbeat\ndata: 1\n\n"))
    }

    @Test
    fun eventWithoutData_isStillDispatched() {
        val e = parseAll("event: done\n\n").single()
        assertEquals("done", e.event)
        assertEquals(ChatEvent.Done(null), ChatEvent.from(e))
    }

    @Test
    fun emptyStatusData_fallsBackToThinking() {
        assertEquals(listOf(ChatEvent.Status("Thinking...")), chat("event: status\ndata:\n\n"))
    }

    @Test
    fun opsPayload_isParsedTolerantly() {
        val nested = YantraJson.ops("""{"status":{"ram_pct":61.5,"vram_pct":40,"premiere":"running"},"queue":{"running":1,"queued":3},"holds_pending":2}""")
        assertEquals(61.5, nested.ramPct!!, 0.0)
        assertEquals(40.0, nested.vramPct!!, 0.0)
        assertEquals("running", nested.premiere)
        assertEquals(1, nested.queueRunning)
        assertEquals(3, nested.queueQueued)
        assertEquals(2, nested.pendingHolds)
        val flat = YantraJson.ops("""{"ram":70,"vram":10,"premiere":false,"queue_running":0,"queue_queued":0,"pending_holds":0}""")
        assertEquals(70.0, flat.ramPct!!, 0.0)
        assertEquals("stopped", flat.premiere)
        assertEquals(OpsSnapshot(), YantraJson.ops("not json"))
    }

    @Test
    fun upiSummary_isParsed() {
        val s = YantraJson.upiSummary(
            """{"today":{"credit":500,"debit":120.5},"month":{"credit":9000,"debit":4000},
              "events":[{"direction":"credit","amount_inr":500,"payer_or_merchant":"Ramesh","upi_app":"GPay","event_ts":"2026-12-02T10:00:00+05:30"}]}"""
        )
        assertEquals(500.0, s.today.credit, 0.0)
        assertEquals(120.5, s.today.debit, 0.0)
        assertEquals(9000.0, s.month.credit, 0.0)
        assertEquals("Ramesh", s.recent.single().party)
    }

    @Test
    fun config_toString_neverShowsSecrets() {
        val c = YantraConfig("https://a.example", "https://b.example", "tok-secret-value", "cf-id-value", "cf-secret-value")
        val s = c.toString()
        listOf("tok-secret-value", "cf-id-value", "cf-secret-value", "a.example", "b.example").forEach {
            assertTrue("leaked $it", !s.contains(it))
        }
    }

    @Test
    fun urlRules_httpsOnly() {
        assertEquals("https://host.example", UrlRules.normalize(" https://host.example/ "))
        assertEquals("", UrlRules.normalize(""))
        assertNull(UrlRules.normalize("http://host.example"))
        assertNull(UrlRules.normalize("https://host.example/?x=1"))
        assertNull(UrlRules.normalize("https://"))
    }
}
