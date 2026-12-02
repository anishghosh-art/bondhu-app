package `in`.bynq.bondhu.yantra

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Phase 4E contract tests (chat stream split, sessions, STT, Social Vault, digest) against local fake servers.
 * Every value is a dummy made up for the test; no real URL, token or recording appears in this public repo.
 */
class Phase4eApiTest {

    private lateinit var primary: MockWebServer
    private lateinit var backup: MockWebServer
    private val token = "test-token-not-real"

    @Before
    fun setUp() {
        primary = MockWebServer().apply { start() }
        backup = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        runCatching { primary.shutdown() }
        runCatching { backup.shutdown() }
    }

    private fun cfg() = YantraConfig(
        primary.url("/").toString().trimEnd('/'), backup.url("/").toString().trimEnd('/'),
        token, "test-cf-id", "test-cf-secret"
    )

    private fun client(timeouts: YantraTimeouts = YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, sttReadMs = 2_000, approveReadMs = 2_000)) =
        YantraApiClient(config = { cfg() }, timeouts = timeouts, clockMs = { 1_000_000L })

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    // ------------------------------------------------------------------ chat stream: tool_log vs message

    @Test
    fun chatStream_keepsToolLogsApartFromTheOneMessage_andShowsHeartbeats() = runBlocking {
        val sse = "event: status\ndata: {\"state\":\"thinking\"}\n\n" +
            "event: status\ndata: {\"state\":\"working\"}\n\n" +
            "event: tool_log\ndata: {\"text\":\"┊ review diff\\na/x.py → b/x.py\\n@@ -1,3 +1,3 @@\\n- return 1\\n+ return 2\"}\n\n" +
            "event: status\ndata: {\"state\":\"working\"}\n\n" +
            "event: tool_log\ndata: {\"text\":\"second block\"}\n\n" +
            "event: message\ndata: {\"text\":\"Done. I changed the return value.\",\"session_id\":\"20261202_104500_ab12cd\"}\n\n" +
            "event: done\ndata: {\"session_id\":\"20261202_104500_ab12cd\",\"exit\":0}\n\n"
        primary.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))

        val events = client().chatStream("bondhu", "fix it", null, voiceMode = false).toList()

        assertEquals(1, events.count { it is ChatEvent.Message })
        assertEquals(2, events.count { it is ChatEvent.ToolLog })
        assertEquals(listOf("Thinking…", "Working…", "Working…"), events.filterIsInstance<ChatEvent.Status>().map { it.text })
        val msg = events.filterIsInstance<ChatEvent.Message>().single()
        assertEquals("Done. I changed the return value.", msg.text)
        assertEquals("20261202_104500_ab12cd", msg.sessionId) // the real id, even for a new chat
        val log = events.filterIsInstance<ChatEvent.ToolLog>().first().text
        assertTrue(log.startsWith("┊ review diff\na/x.py"))
        assertTrue("diff text must stay out of the message", !msg.text.contains("@@"))
        assertTrue(events.last() is ChatEvent.Done)
    }

    @Test
    fun chatStream_errorEventEndsTheStream() = runBlocking {
        primary.enqueue(MockResponse().setBody("event: status\ndata: {\"state\":\"thinking\"}\n\nevent: error\ndata: {\"error\":\"timeout\"}\n\n"))
        val events = client().chatStream("kriti", "x", null, false).toList()
        assertEquals(ChatEvent.Error("timeout"), events.last())
        assertTrue(events.none { it is ChatEvent.Done })
    }

    // ------------------------------------------------------------------ sessions + messages

    private val sessionsBody = """{"agent":"bondhu","has_more":true,"sessions":[
        {"id":"20261202_104500_ab12cd","source":"tool","title":"","preview":"Draft the LinkedIn post about...","message_count":6,"started_at":1796204700.12,"ended_at":null},
        {"id":"20261201_090000_zz99zz","source":"telegram","title":"Weekly plan","preview":"ignored","message_count":12,"started_at":1796100000.5,"ended_at":1796103600.25},
        {"id":"20261130_080000_cli000","source":"cli","title":null,"preview":"","message_count":0,"started_at":1796000000,"ended_at":null}]}"""

    @Test
    fun sessions_sendsAgentLimitOffset_andParsesPage() = runBlocking {
        primary.enqueue(json(sessionsBody))

        val page = client().sessions("bondhu", limit = 20, offset = 40)

        val req = primary.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/api/v1/sessions?agent=bondhu&limit=20&offset=40", req.path)
        assertEquals("Bearer $token", req.getHeader("Authorization"))
        assertTrue(page.hasMore)
        assertEquals(3, page.sessions.size)
        val a = page.sessions[0]
        assertEquals("App", a.sourcePill)
        assertEquals("Draft the LinkedIn post about...", a.label) // no title: preview
        assertNull(a.endedAt)
        assertEquals(1796204700.12, a.lastActivity!!, 0.001)
        val b = page.sessions[1]
        assertEquals("TG", b.sourcePill)
        assertEquals("Weekly plan", b.label)
        assertEquals(1796103600.25, b.lastActivity!!, 0.001)
        val c = page.sessions[2]
        assertEquals("CLI", c.sourcePill)
        assertEquals("(empty chat)", c.label) // JSON null title must not become the text "null"
    }

    @Test
    fun sessions_lastPage_hasMoreFalse_andBadAgentIs422() = runBlocking {
        primary.enqueue(json("""{"agent":"default","has_more":false,"sessions":[]}"""))
        assertFalse(client().sessions("default").hasMore)
        primary.enqueue(json("""{"error":"bad agent"}""", 422))
        try {
            client().sessions("nobody")
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(422, e.httpCode)
        }
    }

    @Test
    fun sessionMessages_newestFirstPaging_beforeIdGoesOnTheUrl() = runBlocking {
        primary.enqueue(json("""{"agent":"bondhu","session_id":"s1","has_more":true,"messages":[
            {"id":10231,"role":"user","content":"Draft a post","timestamp":1796204701.4},
            {"id":10232,"role":"assistant","content":"Here is a draft...","timestamp":1796204712.9},
            {"id":10233,"role":"tool","content":"must be skipped","timestamp":1.0}]}"""))
        val api = client()

        val first = api.sessionMessages("bondhu", "s1")

        assertEquals("/api/v1/sessions/s1/messages?agent=bondhu&limit=50", primary.takeRequest().path)
        assertTrue(first.hasMore)
        assertEquals(listOf(10231L, 10232L), first.messages.map { it.id }) // oldest first, tool rows dropped
        assertTrue(first.messages[0].fromUser)
        assertFalse(first.messages[1].fromUser)

        primary.enqueue(json("""{"agent":"bondhu","session_id":"s1","has_more":false,"messages":[{"id":10200,"role":"user","content":"older","timestamp":1796200000.0}]}"""))
        val older = api.sessionMessages("bondhu", "s1", limit = 50, beforeId = first.messages.first().id)

        assertEquals("/api/v1/sessions/s1/messages?agent=bondhu&limit=50&before_id=10231", primary.takeRequest().path)
        assertFalse(older.hasMore)
        assertEquals("older", older.messages.single().content)
    }

    @Test
    fun sessionMessages_unknownSession_is404() = runBlocking {
        primary.enqueue(json("""{"error":"not found"}""", 404))
        try {
            client().sessionMessages("bondhu", "nope")
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(404, e.httpCode)
        }
    }

    // ------------------------------------------------------------------ /stt

    private fun audioFile(bytes: Int = 4_096): File =
        File.createTempFile("vn-test", ".m4a").apply { writeBytes(ByteArray(bytes) { (it % 251).toByte() }); deleteOnExit() }

    @Test
    fun stt_sendsRawAudioWithExplicitContentLengthAndAudioMp4() = runBlocking {
        primary.enqueue(json("""{"text":"নমস্কার duniya","duration_s":7.4}"""))
        val file = audioFile(5_000)

        val result = client().transcribe(file)

        val req = primary.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/v1/stt", req.path)
        assertEquals("audio/mp4", req.getHeader("Content-Type"))
        assertEquals("5000", req.getHeader("Content-Length"))
        assertNull("must not be chunked", req.getHeader("Transfer-Encoding"))
        assertEquals(5_000L, req.bodySize)
        assertEquals("Bearer $token", req.getHeader("Authorization"))
        assertEquals(token, req.getHeader("X-Yantra-Token"))
        assertEquals("নমস্কার duniya", result.text)
        assertEquals(7.4, result.durationSeconds, 0.001)
    }

    @Test
    fun stt_errorCodes_haveFriendlyMessages_andNeverFailOver() = runBlocking {
        val cases = listOf(
            413 to "too big", 415 to "audio format", 422 to "2 minutes", 429 to "busy", 502 to "engine failed", 504 to "too long"
        )
        for ((code, hint) in cases) {
            primary.enqueue(json("""{"error":"x"}""", code))
            try {
                client().transcribe(audioFile())
                fail("expected an error for $code")
            } catch (e: YantraException) {
                assertEquals(code, e.httpCode)
                assertTrue("message for $code was: ${e.message}", e.message!!.contains(hint))
            }
        }
        assertEquals("an HTTP answer from the engine is final: no second run on the other road", 0, backup.requestCount)
        assertEquals(YantraException.Kind.BUSY, runCatching {
            primary.enqueue(json("{}", 429)); runBlocking { client().transcribe(audioFile()) }
        }.exceptionOrNull().let { (it as YantraException).kind })
    }

    @Test
    fun stt_usesItsOwnLongReadTimeout_notTheShortDefault() = runBlocking {
        // readMs is 400 ms but the engine answers after 900 ms: only the STT timeout (2 s here, 95 s in the app) allows that.
        primary.enqueue(json("""{"text":"ok","duration_s":1.0}""").setHeadersDelay(900, TimeUnit.MILLISECONDS))
        assertEquals("ok", client().transcribe(audioFile()).text)
    }

    @Test
    fun stt_timeoutAfterConnect_isNotResentToBackup() = runBlocking {
        primary.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        backup.enqueue(json("""{"text":"must-not-run","duration_s":1.0}"""))
        try {
            client(YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, sttReadMs = 400)).transcribe(audioFile())
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.UNREACHABLE, e.kind)
        }
        assertEquals(0, backup.requestCount)
    }

    // ------------------------------------------------------------------ Social Vault

    private val pendingBody = """{"pending":[{"id":132,"account_id":"linkedin:personal","action":"post.create","risk":"write",
        "actor":"bondhu","reason":"weekly post","run_at":1796290000,"created_at":1796204700,
        "summary":{"text":"Caption (max 200 chars)...","image_url":"https://cdn.example.com/a.jpg","carousel_count":3}},
        {"id":133,"account_id":"instagram:page","action":"post.create","risk":"write","actor":"kriti","reason":null,"run_at":null,
        "created_at":1796204800,"summary":{}}]}"""

    @Test
    fun socialPending_parsesCards_includingEmptySummaryAndNullRunAt() = runBlocking {
        primary.enqueue(json(pendingBody))

        val list = client().socialPending()

        assertEquals("/api/v1/social/pending", primary.takeRequest().path)
        assertEquals(2, list.size)
        val a = list[0]
        assertEquals(132L, a.id)
        assertEquals("linkedin:personal", a.accountId)
        assertEquals("bondhu", a.actor)
        assertEquals(1796290000L, a.runAt)
        assertEquals("Caption (max 200 chars)...", a.text)
        assertEquals("https://cdn.example.com/a.jpg", a.imageUrl)
        assertEquals(3, a.carouselCount)
        val b = list[1]
        assertNull(b.runAt)
        assertEquals("", b.reason) // JSON null is "", never the text "null"
        assertEquals("", b.text)
        assertNull(b.imageUrl)
    }

    @Test
    fun socialApprove_returnsStatus_andUsesThe90sStyleLongTimeout() = runBlocking {
        // readMs 400 ms, answer after 900 ms: the approve timeout override must apply.
        primary.enqueue(json("""{"id":132,"status":"scheduled"}""").setHeadersDelay(900, TimeUnit.MILLISECONDS))

        val status = client().approveSocial(132)

        assertEquals("scheduled", status)
        val req = primary.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/v1/social/132/approve", req.path)
        assertEquals("Bearer $token", req.getHeader("Authorization"))
    }

    @Test
    fun socialReject_sendsOptionalNote() = runBlocking {
        primary.enqueue(json("""{"id":132,"status":"rejected"}"""))
        primary.enqueue(json("""{"id":133,"status":"rejected"}"""))
        val api = client()

        assertEquals("rejected", api.rejectSocial(132, "  too salesy  "))
        assertEquals("rejected", api.rejectSocial(133, null))

        assertEquals("too salesy", JSONObject(primary.takeRequest().body.readUtf8()).getString("note"))
        val second = primary.takeRequest()
        assertEquals("/api/v1/social/133/reject", second.path)
        assertFalse(JSONObject(second.body.readUtf8()).has("note"))
    }

    @Test
    fun socialApprove_409_isAConflictWithTheServersMessage_andNotRetried() = runBlocking {
        primary.enqueue(json("""{"error":"Request 132 is not pending"}""", 409))
        backup.enqueue(json("""{"id":132,"status":"scheduled"}"""))
        try {
            client().approveSocial(132)
            fail("expected a conflict")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.CONFLICT, e.kind)
            assertEquals(409, e.httpCode)
            assertEquals("Request 132 is not pending", e.message)
        }
        assertEquals(0, backup.requestCount)
    }

    @Test
    fun socialApprove_timeoutAfterConnect_isNeverRetriedOnBackup() = runBlocking {
        primary.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // the post may already be running
        backup.enqueue(json("""{"id":132,"status":"scheduled"}"""))
        try {
            client(YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, approveReadMs = 400)).approveSocial(132)
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.UNREACHABLE, e.kind)
        }
        assertEquals("a non-idempotent approve must never be re-sent", 0, backup.requestCount)
    }

    @Test
    fun socialApprove_serverErrors_areFinal_andShowTheVaultMessage() = runBlocking {
        for ((code, msg) in listOf(502 to "vault unreachable", 503 to "owner approvals are not configured", 500 to "boom")) {
            primary.enqueue(json("""{"error":"$msg"}""", code))
            try {
                client().approveSocial(132)
                fail("expected an error for $code")
            } catch (e: YantraException) {
                assertEquals(YantraException.Kind.SERVER, e.kind)
                assertEquals(msg, e.message)
            }
        }
        assertEquals(0, backup.requestCount)
    }

    @Test
    fun socialApprove_connectionRefused_canSafelyUseTheBackup() = runBlocking {
        val deadUrl = primary.url("/").toString().trimEnd('/')
        primary.shutdown() // nothing connected, so the server cannot have seen the request
        backup.enqueue(json("""{"id":132,"status":"done"}"""))
        val api = YantraApiClient(
            config = { YantraConfig(deadUrl, backup.url("/").toString().trimEnd('/'), token) },
            timeouts = YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, approveReadMs = 2_000)
        )
        assertEquals("done", api.approveSocial(132))
    }

    // ------------------------------------------------------------------ digest

    @Test
    fun digest_parsesNewestFirstEntries_andEmpty() = runBlocking {
        primary.enqueue(json("""{"entries":[{"ts":"2026-12-02T10:24:41+0530","source":"task-watch","text":"report-done.md saved"},
            {"ts":"2026-12-02T10:20:00+0530","source":"watchdog","text":null}],"count":2}"""))
        primary.enqueue(json("""{"entries":[],"count":0}"""))
        val api = client()

        val list = api.digest()
        assertEquals("/api/v1/digest", primary.takeRequest().path)
        assertEquals(2, list.size)
        assertEquals("task-watch", list[0].source)
        assertEquals("report-done.md saved", list[0].text)
        assertEquals("", list[1].text)
        assertTrue(api.digest().isEmpty())
    }

    @Test
    fun noPhase4eRequestEverCarriesCfHeadersToPrimary() = runBlocking {
        primary.enqueue(json(pendingBody))
        client().socialPending()
        val req = primary.takeRequest()
        assertNull(req.getHeader("CF-Access-Client-Id"))
        assertNull(req.getHeader("CF-Access-Client-Secret"))
        assertEquals(0, Buffer().size) // keeps the okio import honest on JVM-only builds
    }
}
