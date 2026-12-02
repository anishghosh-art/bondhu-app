package `in`.bynq.bondhu.yantra

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Failover engine tests against two local fake servers. All values below are dummies made up for
 * the test; no real URL, token or Cloudflare credential appears in this public repo.
 */
class YantraApiClientTest {

    private lateinit var primary: MockWebServer
    private lateinit var backup: MockWebServer
    private var now = 1_000_000L

    private val token = "test-token-not-real"
    private val cfId = "test-cf-id"
    private val cfSecret = "test-cf-secret"

    private val holdsJson = """[{"id":"h1","created_at":"2026-12-01T10:00:00+05:30","channel":"telegram","circle":"family",
        |"reasons":["money"],"text":"send 500","override_allowed":true}]""".trimMargin()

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

    private fun config(primaryUrl: String = primary.url("/").toString(), backupUrl: String = backup.url("/").toString()) =
        YantraConfig(primaryUrl.trimEnd('/'), backupUrl.trimEnd('/'), token, cfId, cfSecret)

    private fun client(cfg: YantraConfig = config()) = YantraApiClient(
        config = { cfg },
        timeouts = YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, failoverCacheMs = 60_000),
        clockMs = { now }
    )

    @Test
    fun primarySuccess_usesPrimaryOnly_withBothAuthHeaders_andNoCfHeaders() = runBlocking {
        primary.enqueue(MockResponse().setBody(holdsJson))
        val api = client()

        val holds = api.holds()

        assertEquals(1, holds.size)
        assertEquals("h1", holds[0].id)
        assertEquals(listOf("money"), holds[0].reasons)
        assertEquals(Transport.PRIMARY, api.transport.value)
        assertEquals(0, backup.requestCount)
        val req = primary.takeRequest()
        assertEquals("/api/v1/holds", req.path)
        assertEquals("Bearer $token", req.getHeader("Authorization"))
        assertEquals(token, req.getHeader("X-Yantra-Token"))
        assertNull(req.getHeader("CF-Access-Client-Id"))
        assertNull(req.getHeader("CF-Access-Client-Secret"))
    }

    @Test
    fun primaryTimeout_failsOverToBackup_andCfHeadersGoOnlyToBackup() = runBlocking {
        primary.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // read timeout
        backup.enqueue(MockResponse().setBody(holdsJson))
        val api = client()

        val holds = api.holds()

        assertEquals(1, holds.size)
        assertEquals(Transport.BACKUP, api.transport.value)
        val p = primary.takeRequest(2, TimeUnit.SECONDS)!!
        assertNull("CF id leaked to primary", p.getHeader("CF-Access-Client-Id"))
        assertNull("CF secret leaked to primary", p.getHeader("CF-Access-Client-Secret"))
        val b = backup.takeRequest()
        assertEquals(cfId, b.getHeader("CF-Access-Client-Id"))
        assertEquals(cfSecret, b.getHeader("CF-Access-Client-Secret"))
        assertEquals("Bearer $token", b.getHeader("Authorization"))
        assertEquals(token, b.getHeader("X-Yantra-Token"))
    }

    @Test
    fun primaryDown_connectionRefused_failsOverToBackup() = runBlocking {
        val deadUrl = primary.url("/").toString()
        primary.shutdown()
        backup.enqueue(MockResponse().setBody(holdsJson))
        val api = client(config(primaryUrl = deadUrl))

        assertEquals(1, api.holds().size)
        assertEquals(Transport.BACKUP, api.transport.value)
    }

    @Test
    fun primary5xx_failsOverToBackup() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(503))
        backup.enqueue(MockResponse().setBody(holdsJson))
        val api = client()

        assertEquals(1, api.holds().size)
        assertEquals(Transport.BACKUP, api.transport.value)
        assertEquals(1, primary.requestCount)
    }

    @Test
    fun failoverCache_backupFirstFor60s_thenPrimaryReprobed() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(502))
        repeat(3) { backup.enqueue(MockResponse().setBody("[]")) }
        primary.enqueue(MockResponse().setBody("[]"))
        val api = client()

        api.holds() // primary fails -> backup, cache opens
        assertTrue(api.isBackupCached())
        assertEquals(1, primary.requestCount)

        now += 30_000
        api.holds() // inside 60 s: straight to backup, primary untouched
        assertEquals(1, primary.requestCount)
        assertEquals(2, backup.requestCount)
        assertEquals(Transport.BACKUP, api.transport.value)

        now += 31_000 // 61 s after the failover
        assertFalse(api.isBackupCached())
        api.holds() // primary is tried again and works
        assertEquals(2, primary.requestCount)
        assertEquals(Transport.PRIMARY, api.transport.value)
        assertFalse(api.isBackupCached())
    }

    @Test
    fun backupSuccessDuringCache_doesNotExtendCache() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(500))
        repeat(2) { backup.enqueue(MockResponse().setBody("[]")) }
        val api = client()
        api.holds()
        now += 59_000
        api.holds() // served by backup from cache
        now += 2_000 // 61 s after the original failover
        assertFalse("cache must expire 60 s after the failover, not after the last backup call", api.isBackupCached())
    }

    @Test
    fun unauthorized401_isReported_andDoesNotFailOver() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(401))
        val api = client()
        try {
            api.holds()
            fail("expected an auth error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.AUTH, e.kind)
            assertEquals(401, e.httpCode)
        }
        assertEquals(0, backup.requestCount)
        assertEquals(Transport.PRIMARY, api.transport.value) // the road works; only the token is wrong
    }

    @Test
    fun redirects_areNeverFollowed_soTokensCannotLeak() = runBlocking {
        val evil = MockWebServer().apply { start() }
        try {
            primary.enqueue(MockResponse().setResponseCode(302).setHeader("Location", evil.url("/steal").toString()))
            val api = client()
            try {
                api.holds()
                fail("expected an error")
            } catch (e: YantraException) {
                assertEquals(YantraException.Kind.AUTH, e.kind)
            }
            assertEquals(0, evil.requestCount)
        } finally {
            evil.shutdown()
        }
    }

    @Test
    fun bothDown_reportsUnreachable_andOfflineBadge() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(503))
        backup.enqueue(MockResponse().setResponseCode(503))
        val api = client()
        try {
            api.holds()
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.SERVER, e.kind)
        }
        assertEquals(Transport.OFFLINE, api.transport.value)
    }

    @Test
    fun notConfigured_failsFast_withoutNetwork() = runBlocking {
        val api = YantraApiClient(config = { YantraConfig() })
        try {
            api.holds()
            fail("expected NOT_CONFIGURED")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.NOT_CONFIGURED, e.kind)
        }
    }

    @Test
    fun onlyBackupConfigured_goesStraightToBackup() = runBlocking {
        backup.enqueue(MockResponse().setBody("[]"))
        val api = client(config(primaryUrl = ""))
        api.holds()
        assertEquals(0, primary.requestCount)
        assertEquals(Transport.BACKUP, api.transport.value)
    }

    @Test
    fun healthProbe_isUnauthenticated_butApiProbeIsAuthenticated() = runBlocking {
        primary.enqueue(MockResponse().setBody("""{"ok": true, "service": "yantra-ui"}"""))
        primary.enqueue(MockResponse().setBody("[]"))
        val r = client().probe(Transport.PRIMARY)
        assertTrue(r.ok)
        val health = primary.takeRequest()
        assertEquals("/health", health.path)
        assertNull(health.getHeader("Authorization"))
        assertNull(health.getHeader("X-Yantra-Token"))
        val auth = primary.takeRequest()
        assertEquals("Bearer $token", auth.getHeader("Authorization"))
    }

    @Test
    fun probe_reportsAuthErrorAndUnreachable() = runBlocking {
        primary.enqueue(MockResponse().setBody("""{"ok": true}"""))
        primary.enqueue(MockResponse().setResponseCode(401))
        val deadBackup = backup.url("/").toString()
        backup.shutdown()
        val api = client(config(backupUrl = deadBackup))
        val p = api.probe(Transport.PRIMARY)
        assertEquals(ProbeStatus.OK, p.health)
        assertEquals(ProbeStatus.AUTH_ERROR, p.auth)
        assertEquals(ProbeStatus.UNREACHABLE, api.probe(Transport.BACKUP).health)
    }

    @Test
    fun approveHold_returnsOneTimeToken_andEncodesId() = runBlocking {
        primary.enqueue(MockResponse().setBody("""{"status":"approved","approval_token":"one-time-xyz"}"""))
        val token = client().approveHold("a/b")
        assertEquals("one-time-xyz", token)
        assertEquals("/api/v1/holds/a%2Fb/approve", primary.takeRequest().path)
    }

    @Test
    fun upiWebhook_201Recorded_200Duplicate() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(201).setBody("""{"status":"recorded","id":1}"""))
        primary.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"duplicate"}"""))
        val api = client()
        val payload = JSONObject().put("direction", "credit").put("amount_inr", 10.0)
        assertEquals(UpiPostResult.RECORDED, api.postUpiEvent(payload))
        assertEquals(UpiPostResult.DUPLICATE, api.postUpiEvent(payload))
        val req = primary.takeRequest()
        assertEquals("/api/v1/webhooks/upi", req.path)
        assertEquals("POST", req.method)
        assertEquals(10.0, JSONObject(req.body.readUtf8()).getDouble("amount_inr"), 0.0)
    }

    @Test
    fun chatStream_postsContract_andParsesSseEvents() = runBlocking {
        val sse = "event: status\ndata: {\"text\": \"Thinking...\"}\n\n" +
            ": keep-alive\n\n" +
            "event: message\ndata: {\"text\": \"নমস্কার\", \"session_id\": \"s-1\"}\n\n" +
            "event: done\ndata: {\"session_id\": \"s-1\"}\n\n"
        primary.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))

        val events = client().chatStream("bondhu", "hello", null, voiceMode = true).toList()

        assertEquals(
            listOf(ChatEvent.Status("Thinking..."), ChatEvent.Message("নমস্কার", "s-1"), ChatEvent.Done("s-1")),
            events
        )
        val req = primary.takeRequest()
        assertEquals("/api/v1/chat/stream", req.path)
        assertEquals("text/event-stream", req.getHeader("Accept"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("bondhu", body.getString("agent"))
        assertEquals("hello", body.getString("prompt"))
        assertTrue(body.getBoolean("voice_mode"))
        assertFalse(body.has("session_id"))
    }

    @Test
    fun chatStream_failsOverOnConnect() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(502))
        backup.enqueue(MockResponse().setBody("event: message\ndata: {\"text\":\"hi\"}\n\nevent: done\ndata: {}\n\n"))
        val api = client()
        val events = api.chatStream("default", "x", "s-9", false).toList()
        assertEquals(ChatEvent.Message("hi", null), events[0])
        assertEquals(Transport.BACKUP, api.transport.value)
        assertEquals("s-9", JSONObject(backup.takeRequest().body.readUtf8()).getString("session_id"))
    }

    @Test
    fun postApprove_timeoutAfterConnect_isNotResentToBackup() = runBlocking {
        primary.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // server may have processed it
        backup.enqueue(MockResponse().setBody("""{"approval_token":"must-not-be-requested"}"""))
        try {
            client().approveHold("h1")
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.UNREACHABLE, e.kind)
        }
        assertEquals("approve must never be re-sent after a mid-request failure", 0, backup.requestCount)
    }

    @Test
    fun postApprove_connectionRefused_stillFailsOverSafely() = runBlocking {
        val dead = primary.url("/").toString()
        primary.shutdown()
        backup.enqueue(MockResponse().setBody("""{"approval_token":"tok-1"}"""))
        assertEquals("tok-1", client(config(primaryUrl = dead)).approveHold("h1"))
    }

    @Test
    fun post500_isNotRetried_butGateway503Is() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(500))
        try {
            client().rejectHold("h1")
            fail("expected an error")
        } catch (e: YantraException) {
            assertEquals(YantraException.Kind.SERVER, e.kind)
        }
        assertEquals(0, backup.requestCount)

        primary.enqueue(MockResponse().setResponseCode(503))
        backup.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client().rejectHold("h2")
        assertEquals(1, backup.requestCount)
    }

    @Test
    fun backup403_doesNotArmTheFailoverCache() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(503))
        backup.enqueue(MockResponse().setResponseCode(403))
        val api = client()
        try { api.holds(); fail("expected 403") } catch (e: YantraException) {
            assertEquals(YantraException.Kind.FORBIDDEN, e.kind)
        }
        assertFalse("a misconfigured backup must not pin traffic for 60 s", api.isBackupCached())
    }

    @Test
    fun upi_anyOther2xx_countsAsSynced() = runBlocking {
        primary.enqueue(MockResponse().setResponseCode(202))
        assertEquals(UpiPostResult.RECORDED, client().postUpiEvent(JSONObject().put("a", 1)))
    }

    @Test
    fun chatStream_cancelClosesConnectionPromptly() = runBlocking {
        // Server sends one event then stalls with the socket open.
        primary.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("event: status\ndata: {\"text\":\"Thinking...\"}\n\n")
                .setSocketPolicy(SocketPolicy.KEEP_OPEN)
        )
        val api = YantraApiClient(
            config = { config() },
            timeouts = YantraTimeouts(primaryConnectMs = 500, backupConnectMs = 500, readMs = 400, chatStreamReadMs = 60_000)
        )
        val got = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            api.chatStream("default", "x", null, false).collect { got.complete(Unit) }
        }
        kotlinx.coroutines.withTimeout(5_000) { got.await() }
        val t0 = System.nanoTime()
        job.cancel()
        kotlinx.coroutines.withTimeout(5_000) { job.join() } // would take ~60 s if the socket stayed open
        assertTrue("cancel took too long", (System.nanoTime() - t0) / 1_000_000 < 3_000)
    }
}
