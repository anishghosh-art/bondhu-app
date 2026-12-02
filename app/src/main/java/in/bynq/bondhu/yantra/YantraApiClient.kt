package `in`.bynq.bondhu.yantra

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Which road a request took. Shown as the badge in the top bar. */
enum class Transport(val label: String) {
    PRIMARY("Tailscale"),
    BACKUP("Cloudflare"),
    OFFLINE("Offline")
}

/** A friendly, secret-free error. [kind] decides what the UI says. */
class YantraException(val kind: Kind, message: String, val httpCode: Int? = null) : IOException(message) {
    enum class Kind { NOT_CONFIGURED, AUTH, FORBIDDEN, UNREACHABLE, SERVER, BAD_REQUEST, BAD_RESPONSE, CONFLICT, BUSY }
}

/** Result of probing one route in the Settings "Test Connection" button. */
enum class ProbeStatus { NOT_SET, OK, AUTH_ERROR, FORBIDDEN, UNREACHABLE, SERVER_ERROR }
data class ProbeResult(val transport: Transport, val health: ProbeStatus, val auth: ProbeStatus) {
    val ok: Boolean get() = health == ProbeStatus.OK && auth == ProbeStatus.OK
}

enum class UpiPostResult { RECORDED, DUPLICATE }

/** All timing numbers in one place (tests shrink them). */
data class YantraTimeouts(
    val primaryConnectMs: Long = 2_500,
    val backupConnectMs: Long = 10_000,
    val readMs: Long = 20_000,
    val chatStreamReadMs: Long = 300_000, // agents may think for minutes between events
    val sttReadMs: Long = 95_000,         // the server's own speech engine limit is 90 s
    val approveReadMs: Long = 90_000,     // a Social Vault approve may run the post at once
    val opsStreamReadMs: Long = 30_000,   // ops events arrive every 3 s
    val failoverCacheMs: Long = 60_000
)

/**
 * Talks to yantra-ui with automatic failover:
 *  1. Try the PRIMARY (Tailscale) URL first, with a short 2.5 s connect timeout.
 *  2. On a network error, timeout or HTTP 5xx, retry the same request on the BACKUP (Cloudflare) URL.
 *     Cloudflare Access headers are attached ONLY to backup requests, never to the primary.
 *  3. After a failover the backup stays the first choice for 60 s, then the primary is tried again.
 *  4. A 401/403 is NOT a reason to fail over (the token is the same on both roads): it is reported.
 *
 * Redirects are never followed, so tokens can never be forwarded to another host.
 * Nothing in this class logs headers, bodies or tokens.
 */
class YantraApiClient(
    private val config: () -> YantraConfig,
    baseClient: OkHttpClient = OkHttpClient(),
    private val timeouts: YantraTimeouts = YantraTimeouts(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val userAgent: String = "BonDhu"
) {
    private val primaryClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(timeouts.primaryConnectMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeouts.readMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val backupClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(timeouts.backupConnectMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeouts.readMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _transport = MutableStateFlow(Transport.OFFLINE)
    /** The road the last successful request used (OFFLINE if the last attempt failed everywhere). */
    val transport: StateFlow<Transport> = _transport

    @Volatile private var backupPreferredUntilMs: Long = 0L

    /** True while the 60 s "use backup first" window is open. Visible for tests. */
    fun isBackupCached(): Boolean = clockMs() < backupPreferredUntilMs

    // ------------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------------

    suspend fun holds(): List<PolicyHold> = withContext(Dispatchers.IO) {
        requestText("GET", listOf("api", "v1", "holds")).let(YantraJson::holds)
    }

    /** Returns the one-time approval token. The caller must keep it in memory only and never log it. */
    suspend fun approveHold(id: String): String = withContext(Dispatchers.IO) {
        val body = requestText("POST", listOf("api", "v1", "holds", id, "approve"), JSONObject())
        YantraJson.approvalToken(body) ?: throw YantraException(YantraException.Kind.BAD_RESPONSE, "Approved, but no token came back")
    }

    suspend fun rejectHold(id: String) {
        withContext(Dispatchers.IO) { requestText("POST", listOf("api", "v1", "holds", id, "reject"), JSONObject()) }
    }

    /** 201 = recorded, 200 = duplicate (already on the server). Both mean "synced". */
    suspend fun postUpiEvent(payload: JSONObject): UpiPostResult = withContext(Dispatchers.IO) {
        val (response, _) = execute { base, route -> buildRequest(base, route, "POST", listOf("api", "v1", "webhooks", "upi"), payload) }
        response.use { r ->
            when (r.code) {
                200 -> UpiPostResult.DUPLICATE
                in 201..299 -> UpiPostResult.RECORDED // any other 2xx: accepted, never resend forever
                else -> throw errorFor(r)
            }
        }
    }

    // ---------------------------------------------------------------- Phase 4E

    /** Shared session history (Telegram + app + CLI) for one agent. Newest activity first. */
    suspend fun sessions(agent: String, limit: Int = 20, offset: Int = 0): SessionPage = withContext(Dispatchers.IO) {
        YantraJson.sessions(
            requestText(
                "GET", listOf("api", "v1", "sessions"),
                query = listOf("agent" to agent, "limit" to limit.toString(), "offset" to offset.toString())
            )
        )
    }

    /** The newest [limit] messages (oldest first). Pass [beforeId] = id of the first message you hold to page back. */
    suspend fun sessionMessages(agent: String, sessionId: String, limit: Int = 50, beforeId: Long? = null): MessagePage =
        withContext(Dispatchers.IO) {
            val q = mutableListOf("agent" to agent, "limit" to limit.toString())
            if (beforeId != null) q.add("before_id" to beforeId.toString())
            YantraJson.messages(requestText("GET", listOf("api", "v1", "sessions", sessionId, "messages"), query = q))
        }

    /**
     * Server-side speech to text. Sends the raw audio with an explicit Content-Length and the given type
     * (audio/mp4 for .m4a). Never fails over after an HTTP answer (the engine already ran; a second run on the
     * other road would double the wait and the Gemini quota). The recording is never logged.
     */
    suspend fun transcribe(audio: java.io.File, contentType: String = "audio/mp4"): SttResult = withContext(Dispatchers.IO) {
        val type = contentType.toMediaType()
        val (response, _) = execute(
            idempotent = false,
            failoverOnServerError = false,
            clientOverride = { route -> clientFor(route).newBuilder().readTimeout(timeouts.sttReadMs, TimeUnit.MILLISECONDS).build() }
        ) { base, route ->
            // Same headers as every API call; the body is the raw audio file (OkHttp sets Content-Length from its size).
            buildRequest(base, route, "POST", listOf("api", "v1", "stt"), null)
                .newBuilder().post(audio.asRequestBody(type)).build()
        }
        response.use { r ->
            if (r.code == 200) YantraJson.stt(r.body?.string().orEmpty()) else throw sttError(r)
        }
    }

    /** Social Vault requests waiting for the owner. */
    suspend fun socialPending(): List<SocialPending> = withContext(Dispatchers.IO) {
        YantraJson.socialPending(requestText("GET", listOf("api", "v1", "social", "pending")))
    }

    /**
     * Approve one Social Vault request. NON-idempotent: it may publish at once, so it is never re-sent on the other
     * road after the first road connected (timeout, 5xx, anything). 90 s read timeout. Returns the new status.
     */
    suspend fun approveSocial(id: Long): String = withContext(Dispatchers.IO) {
        YantraJson.decisionStatus(decideSocial(id, "approve", JSONObject(), timeouts.approveReadMs))
    }

    suspend fun rejectSocial(id: Long, note: String? = null): String = withContext(Dispatchers.IO) {
        val body = JSONObject()
        if (!note.isNullOrBlank()) body.put("note", note.trim().take(500))
        YantraJson.decisionStatus(decideSocial(id, "reject", body, timeouts.approveReadMs))
    }

    private fun decideSocial(id: Long, verb: String, body: JSONObject, readMs: Long): String {
        val (response, _) = execute(
            idempotent = false,
            failoverOnServerError = false,
            clientOverride = { route -> clientFor(route).newBuilder().readTimeout(readMs, TimeUnit.MILLISECONDS).build() }
        ) { base, route -> buildRequest(base, route, "POST", listOf("api", "v1", "social", id.toString(), verb), body) }
        return response.use { r ->
            if (r.code >= 500) {
                // 502 "vault unreachable" / 503 "owner approvals are not configured": the server's words help the owner.
                val msg = r.body?.string()?.let(YantraJson::errorMessage)
                throw YantraException(YantraException.Kind.SERVER, msg ?: "Server error (HTTP ${r.code})", r.code)
            }
            if (r.code !in 200..299) throw errorFor(r)
            r.body?.string().orEmpty()
        }
    }

    /** The last 30 silent (P2) cron / system log entries, newest first. */
    suspend fun digest(): List<DigestEntry> = withContext(Dispatchers.IO) {
        YantraJson.digest(requestText("GET", listOf("api", "v1", "digest")))
    }

    suspend fun upiSummary(): UpiSummary = withContext(Dispatchers.IO) {
        YantraJson.upiSummary(requestText("GET", listOf("api", "v1", "upi", "summary")))
    }

    /** Streams one chat turn. Cancelling the collecting coroutine closes the HTTP connection. */
    fun chatStream(agent: String, prompt: String, sessionId: String?, voiceMode: Boolean): Flow<ChatEvent> {
        val payload = JSONObject()
            .put("agent", agent)
            .put("prompt", prompt)
            .put("voice_mode", voiceMode)
        if (!sessionId.isNullOrBlank()) payload.put("session_id", sessionId)
        return sse(listOf("api", "v1", "chat", "stream"), "POST", payload, timeouts.chatStreamReadMs)
            .mapNotNull { ChatEvent.from(it) }
    }

    /** Live ops meter (one event about every 3 s). */
    fun opsStream(): Flow<OpsSnapshot> =
        sse(listOf("api", "v1", "ops", "stream"), "GET", null, timeouts.opsStreamReadMs)
            .mapNotNull { e -> if (e.event == "error") null else YantraJson.ops(e.data) }

    /** Settings "Test Connection": checks ONE road, no failover. */
    suspend fun probe(route: Transport): ProbeResult = withContext(Dispatchers.IO) {
        val cfg = config()
        val base = baseFor(route, cfg)
        if (base == null) return@withContext ProbeResult(route, ProbeStatus.NOT_SET, ProbeStatus.NOT_SET)
        val client = clientFor(route)
        fun statusOf(request: Request): ProbeStatus = try {
            client.newCall(request).execute().use { r ->
                when {
                    r.code in 200..299 -> ProbeStatus.OK
                    r.code == 401 || r.code in 300..399 -> ProbeStatus.AUTH_ERROR
                    r.code == 403 -> ProbeStatus.FORBIDDEN
                    r.code >= 500 -> ProbeStatus.SERVER_ERROR
                    else -> ProbeStatus.SERVER_ERROR
                }
            }
        } catch (e: IOException) {
            ProbeStatus.UNREACHABLE
        }
        val health = statusOf(buildRequest(base, route, "GET", listOf("health"), null))
        val auth = if (health == ProbeStatus.UNREACHABLE) ProbeStatus.UNREACHABLE
        else statusOf(buildRequest(base, route, "GET", listOf("api", "v1", "holds"), null))
        ProbeResult(route, health, auth)
    }

    // ------------------------------------------------------------------------------------------
    // Failover engine
    // ------------------------------------------------------------------------------------------

    /** Roads to try, in order, for the current config and failover cache. */
    internal fun routesInOrder(cfg: YantraConfig): List<Transport> {
        val hasPrimary = cfg.primaryUrl.isNotBlank()
        val hasBackup = cfg.backupUrl.isNotBlank()
        val order = if (hasBackup && isBackupCached()) listOf(Transport.BACKUP, Transport.PRIMARY)
        else listOf(Transport.PRIMARY, Transport.BACKUP)
        return order.filter { (it == Transport.PRIMARY && hasPrimary) || (it == Transport.BACKUP && hasBackup) }
    }

    /**
     * Runs [build] on each road in order until one answers with a non-5xx response.
     * [onCall] receives the live Call so streaming callers can cancel it.
     * The returned Response is OPEN: the caller must close it.
     */
    internal fun execute(
        idempotent: Boolean = true,
        failoverOnServerError: Boolean = true,
        clientOverride: ((Transport) -> OkHttpClient)? = null,
        onCall: (Call) -> Unit = {},
        build: (base: HttpUrl, route: Transport) -> Request
    ): Pair<Response, Transport> {
        val cfg = config()
        if (!cfg.isConfigured) throw YantraException(YantraException.Kind.NOT_CONFIGURED, "Set the server URL and token in Yantra Settings first")
        val routes = routesInOrder(cfg)
        var lastError: YantraException? = null
        var primaryFailed = false
        for (route in routes) {
            val base = baseFor(route, cfg) ?: continue
            // Tracks whether a connection was ever established: if not, the server cannot have seen the request.
            val connected = java.util.concurrent.atomic.AtomicBoolean(false)
            val client = (clientOverride?.invoke(route) ?: clientFor(route)).newBuilder()
                .eventListener(object : EventListener() {
                    override fun connectionAcquired(call: Call, connection: Connection) { connected.set(true) }
                })
                .build()
            var call: Call? = null
            try {
                call = client.newCall(build(base, route))
                onCall(call)
                val response = call.execute()
                val code = response.code
                if (code >= 500 && !failoverOnServerError) {
                    // The app itself answered (for example "engine failed"): that answer is final. Hand it to the caller.
                    markSuccess(route, primaryFailed, healthy = false)
                    return response to route
                }
                if (code >= 500) {
                    response.close()
                    lastError = YantraException(YantraException.Kind.SERVER, "Server error (HTTP $code)", code)
                    if (route == Transport.PRIMARY) primaryFailed = true
                    // A POST that may already have run (HTTP 500 etc.) must not be re-sent on the other road.
                    // Gateway errors (502/503/504) mean the app behind the proxy never got it: safe to retry.
                    if (!idempotent && code !in GATEWAY_ERRORS) break
                    continue
                }
                markSuccess(route, primaryFailed, healthy = code !in 300..399 && code != 401 && code != 403)
                return response to route
            } catch (e: IOException) {
                if (call?.isCanceled() == true) throw e // the user/coroutine stopped it: no failover
                lastError = YantraException(YantraException.Kind.UNREACHABLE, "Cannot reach the ${route.label} address", null)
                if (route == Transport.PRIMARY) primaryFailed = true
                // Connected, then failed mid-request: a non-idempotent POST may have been processed. Do not re-send.
                if (!idempotent && connected.get()) break
            }
        }
        _transport.value = Transport.OFFLINE
        throw lastError ?: YantraException(YantraException.Kind.NOT_CONFIGURED, "No server address set")
    }

    private fun markSuccess(route: Transport, primaryFailed: Boolean, healthy: Boolean = true) {
        when (route) {
            Transport.PRIMARY -> backupPreferredUntilMs = 0L // primary is healthy again: forget the failover
            Transport.BACKUP -> if (primaryFailed && healthy) backupPreferredUntilMs = clockMs() + timeouts.failoverCacheMs
            Transport.OFFLINE -> Unit
        }
        _transport.value = route
    }

    private fun baseFor(route: Transport, cfg: YantraConfig): HttpUrl? = when (route) {
        Transport.PRIMARY -> cfg.primaryUrl
        Transport.BACKUP -> cfg.backupUrl
        Transport.OFFLINE -> ""
    }.takeIf { it.isNotBlank() }?.toHttpUrlOrNull()

    private fun clientFor(route: Transport): OkHttpClient =
        if (route == Transport.BACKUP) backupClient else primaryClient

    /** Builds a request with exactly the right headers for [route]. */
    internal fun buildRequest(
        base: HttpUrl,
        route: Transport,
        method: String,
        segments: List<String>,
        json: JSONObject?,
        query: List<Pair<String, String>> = emptyList()
    ): Request {
        val cfg = config()
        val url = base.newBuilder().apply {
            segments.forEach { addPathSegment(it) }
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        val isApi = segments.firstOrNull() == "api"
        if (isApi) {
            builder.header("Authorization", "Bearer ${cfg.token}")
            builder.header("X-Yantra-Token", cfg.token)
        }
        // Cloudflare Access service-token headers: backup road ONLY.
        if (route == Transport.BACKUP) {
            if (cfg.cfClientId.isNotBlank()) builder.header("CF-Access-Client-Id", cfg.cfClientId)
            if (cfg.cfClientSecret.isNotBlank()) builder.header("CF-Access-Client-Secret", cfg.cfClientSecret)
        }
        val body = json?.toString()?.toRequestBody(JSON)
        builder.method(method, if (method == "GET") null else (body ?: "{}".toRequestBody(JSON)))
        return builder.build()
    }

    private fun requestText(
        method: String,
        segments: List<String>,
        json: JSONObject? = null,
        query: List<Pair<String, String>> = emptyList()
    ): String {
        val (response, _) = execute(idempotent = method == "GET") { base, route -> buildRequest(base, route, method, segments, json, query) }
        return response.use { r ->
            if (r.code !in 200..299) throw errorFor(r)
            r.body?.string() ?: ""
        }
    }

    /** Friendly messages for the /stt status codes (413/415/422/429/502/504 ...). */
    private fun sttError(r: Response): YantraException = when (r.code) {
        401, 403, in 300..399 -> errorFor(r)
        413 -> YantraException(YantraException.Kind.BAD_REQUEST, "Voice note is too big (max 10 MB).", 413)
        415 -> YantraException(YantraException.Kind.BAD_REQUEST, "The server could not read this audio format.", 415)
        422 -> YantraException(YantraException.Kind.BAD_REQUEST, "Voice note is longer than 2 minutes.", 422)
        429 -> YantraException(YantraException.Kind.BUSY, "The speech engine is busy. Try again in a moment.", 429)
        502 -> YantraException(YantraException.Kind.SERVER, "The speech engine failed. Try again or switch to On-Device in Settings.", 502)
        504 -> YantraException(YantraException.Kind.SERVER, "The speech engine took too long. Try a shorter note.", 504)
        else -> errorFor(r)
    }

    private fun errorFor(r: Response): YantraException = when {
        r.code == 409 -> YantraException(
            YantraException.Kind.CONFLICT,
            (r.body?.string()?.let(YantraJson::errorMessage)) ?: "Already handled or refused by policy (409)",
            409
        )
        r.code == 401 -> YantraException(YantraException.Kind.AUTH, "Token rejected (401). Check YANTRA_UI_TOKEN in Settings.", 401)
        r.code in 300..399 -> YantraException(YantraException.Kind.AUTH, "Cloudflare Access refused (redirect). Check the CF Access ID/secret.", r.code)
        r.code == 403 -> YantraException(YantraException.Kind.FORBIDDEN, "Forbidden (403): host not allowed or access denied.", 403)
        r.code == 404 -> YantraException(YantraException.Kind.BAD_REQUEST, "Not found (404)", 404)
        r.code in 400..499 -> YantraException(YantraException.Kind.BAD_REQUEST, "Request refused (HTTP ${r.code})", r.code)
        else -> YantraException(YantraException.Kind.SERVER, "Server error (HTTP ${r.code})", r.code)
    }

    /**
     * Opens an SSE stream (with failover on connect) and emits parsed events until the server
     * closes it, an `done`/`error` event arrives, or the collector is cancelled.
     */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class) // onCancelling = true: see comment below
    private fun sse(segments: List<String>, method: String, json: JSONObject?, readMs: Long): Flow<SseEvent> = flow {
        val job = currentCoroutineContext()[Job]
        val activeCall = AtomicReference<Call?>(null)
        // onCancelling = true: close the socket the moment cancellation STARTS. The reader thread is blocked in
        // readUtf8Line(), which ignores coroutine cancellation, so waiting for completion would hold the connection.
        val handle = job?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { activeCall.get()?.cancel() }
        try {
            val (response, _) = execute(
                idempotent = method == "GET",
                clientOverride = { route -> clientFor(route).newBuilder().readTimeout(readMs, TimeUnit.MILLISECONDS).build() },
                onCall = { activeCall.set(it) }
            ) { base, route ->
                buildRequest(base, route, method, segments, json).newBuilder()
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .build()
            }
            response.use { r ->
                if (r.code !in 200..299) throw errorFor(r)
                val source = r.body?.source() ?: throw YantraException(YantraException.Kind.BAD_RESPONSE, "Empty stream")
                val parser = SseParser()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val event = parser.feed(line) ?: continue
                    emit(event)
                    if (event.event == "done" || event.event == "error") return@use
                }
                parser.finish()?.let { emit(it) }
            }
        } finally {
            handle?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        val GATEWAY_ERRORS = setOf(502, 503, 504)
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
