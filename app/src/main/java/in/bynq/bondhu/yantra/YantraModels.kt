package `in`.bynq.bondhu.yantra

import org.json.JSONArray
import org.json.JSONObject

/** What the chat stream tells us. */
sealed class ChatEvent {
    data class Status(val text: String) : ChatEvent()
    /** A diff / tool log block. NEVER shown as a chat bubble: the UI collects these behind a pill. */
    data class ToolLog(val text: String) : ChatEvent()
    data class Message(val text: String, val sessionId: String?) : ChatEvent()
    data class Done(val sessionId: String?) : ChatEvent()
    data class Error(val message: String) : ChatEvent()

    companion object {
        /** The server sends {"state":"thinking"} / {"state":"working"} (a heartbeat every ~10 s). */
        private fun friendlyState(raw: String): String = when (raw.lowercase()) {
            "thinking" -> "Thinking…"
            "working" -> "Working…"
            else -> raw
        }

        /** Maps a raw SSE event to a chat event. Unknown event names return null (ignored). */
        fun from(e: SseEvent): ChatEvent? {
            val json = e.data.asJsonObjectOrNull()
            return when (e.event) {
                "status" -> Status(
                    json?.firstString("text", "status", "message", "state")?.let(::friendlyState)
                        ?: e.data.ifBlank { "Thinking..." }
                )
                "tool_log" -> ToolLog(json?.firstString("text", "message", "content") ?: e.data)
                "message" -> Message(
                    text = json?.firstString("text", "message", "content") ?: e.data,
                    sessionId = json?.firstString("session_id", "sessionId")
                )
                "done" -> Done(json?.firstString("session_id", "sessionId"))
                "error" -> Error(json?.firstString("error", "message", "detail", "text") ?: e.data.ifBlank { "Server error" })
                else -> null
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Phase 4E: shared session history, voice-note STT, Social Vault approvals, P2 digest
// ------------------------------------------------------------------------------------------------

/** One row of GET /api/v1/sessions. Times are Unix epoch seconds (float, UTC). */
data class SessionSummary(
    val id: String,
    val source: String,
    val title: String,
    val preview: String,
    val messageCount: Int,
    val startedAt: Double?,
    val endedAt: Double?
) {
    /** What the drawer shows as the line of text. */
    val label: String get() = title.ifBlank { preview }.ifBlank { "(empty chat)" }
    /** Small pill text: TG / App / CLI. */
    val sourcePill: String get() = sourcePillFor(source)
    val lastActivity: Double? get() = endedAt ?: startedAt

    companion object {
        fun sourcePillFor(source: String): String = when (source.lowercase()) {
            "telegram" -> "TG"
            "tool" -> "App"
            "cli" -> "CLI"
            else -> source.take(4).ifBlank { "?" }
        }
    }
}

data class SessionPage(val hasMore: Boolean, val sessions: List<SessionSummary>)

data class SessionMessage(val id: Long, val role: String, val content: String, val timestamp: Double?) {
    val fromUser: Boolean get() = role == "user"
}

/** Messages come oldest-first; [hasMore] means older ones exist (page back with before_id = first id). */
data class MessagePage(val sessionId: String, val hasMore: Boolean, val messages: List<SessionMessage>)

data class SttResult(val text: String, val durationSeconds: Double)

/** A Social Vault request waiting for the owner. Field names follow the Phase 4E backend report. */
data class SocialPending(
    val id: Long,
    val accountId: String,
    val action: String,
    val risk: String,
    val actor: String,
    val reason: String,
    val runAt: Long?,
    val createdAt: Long?,
    val text: String,
    val imageUrl: String?,
    val carouselCount: Int
)

data class DigestEntry(val ts: String, val source: String, val text: String)

/** A pending Policy HOLD item. */
data class PolicyHold(
    val id: String,
    val createdAt: String,
    val channel: String,
    val circle: String,
    val reasons: List<String>,
    val text: String,
    val overrideAllowed: Boolean
)

/** One live reading from /api/v1/ops/stream. Null = the server did not send that value. */
data class OpsSnapshot(
    val ramPct: Double? = null,
    val cpuPct: Double? = null,
    val vramPct: Double? = null,
    val premiere: String? = null,
    val queueRunning: Int? = null,
    val queueQueued: Int? = null,
    val pendingHolds: Int? = null
)

data class UpiTotals(val credit: Double, val debit: Double)
data class UpiLedgerEvent(
    val direction: String,
    val amountInr: Double,
    val party: String,
    val app: String,
    val eventTs: String
)
data class UpiSummary(val today: UpiTotals, val month: UpiTotals, val recent: List<UpiLedgerEvent>)

/**
 * Parsers for server JSON. The field names below follow the Phase 4B/4D contract; where the exact
 * name is not pinned by the contract we accept a few common spellings so a small server-side rename
 * does not break the phone.
 */
object YantraJson {

    fun holds(body: String): List<PolicyHold> {
        val trimmed = body.trim()
        val arr: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> JSONObject(trimmed).let { o -> o.optJSONArray("holds") ?: o.optJSONArray("items") ?: JSONArray() }
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            val reasons = when (val r = o.opt("reasons")) {
                is JSONArray -> (0 until r.length()).map { r.optString(it) }
                null, JSONObject.NULL -> emptyList()
                else -> listOf(r.toString())
            }
            PolicyHold(
                id = id,
                createdAt = o.optString("created_at"),
                channel = o.optString("channel"),
                circle = o.optString("circle"),
                reasons = reasons,
                text = o.optString("text"),
                overrideAllowed = o.optBoolean("override_allowed", false)
            )
        }
    }

    /** The one-time approval token from an approve response. Never log the result. */
    fun approvalToken(body: String): String? {
        val o = body.asJsonObjectOrNull() ?: return body.trim().takeIf { it.isNotEmpty() && !it.startsWith("<") }
        return o.firstString("approval_token", "one_time_token", "token", "approval")
    }

    fun ops(data: String): OpsSnapshot {
        val o = data.asJsonObjectOrNull() ?: return OpsSnapshot()
        val flat = HashMap<String, Any>()
        flatten("", o, flat)
        fun num(vararg keys: String): Double? = keys.firstNotNullOfOrNull { k -> (flat[k] as? Number)?.toDouble() }
        fun int(vararg keys: String): Int? = num(*keys)?.toInt()
        val premiere = listOf("premiere", "premiere.status", "status.premiere", "premiere_status", "status.premiere_status")
            .firstNotNullOfOrNull { k ->
                when (val v = flat[k]) {
                    is Boolean -> if (v) "running" else "stopped"
                    is String -> v
                    else -> null
                }
            }
        return OpsSnapshot(
            ramPct = num("ram_pct", "ram_percent", "ram", "status.ram_pct", "status.ram_percent", "ram.pct", "ram.percent", "status.ram"),
            cpuPct = num("cpu_pct", "cpu_percent", "cpu", "status.cpu_pct", "status.cpu_percent", "cpu.pct", "status.cpu"),
            vramPct = num("vram_pct", "vram_percent", "gpu_vram_pct", "vram", "status.vram_pct", "status.vram_percent", "vram.pct", "gpu.vram_pct", "status.vram"),
            premiere = premiere,
            queueRunning = int("queue.running", "queue_running", "running"),
            queueQueued = int("queue.queued", "queue_queued", "queued"),
            pendingHolds = int("holds_pending", "pending_holds", "holds.pending", "pending_hold_count", "holds")
        )
    }

    fun sessions(body: String): SessionPage {
        val o = JSONObject(body)
        val arr = o.optJSONArray("sessions") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = e.firstString("id") ?: return@mapNotNull null
            SessionSummary(
                id = id,
                source = e.optString("source"),
                title = e.optStringOrEmpty("title"),
                preview = e.optStringOrEmpty("preview"),
                messageCount = e.optInt("message_count", 0),
                startedAt = e.optDoubleOrNull("started_at"),
                endedAt = e.optDoubleOrNull("ended_at")
            )
        }
        return SessionPage(hasMore = o.optBoolean("has_more", false), sessions = list)
    }

    fun messages(body: String): MessagePage {
        val o = JSONObject(body)
        val arr = o.optJSONArray("messages") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            if (!e.has("id") || e.isNull("id")) return@mapNotNull null
            val role = e.optString("role")
            if (role != "user" && role != "assistant") return@mapNotNull null
            SessionMessage(e.optLong("id"), role, e.optStringOrEmpty("content"), e.optDoubleOrNull("timestamp"))
        }
        return MessagePage(o.optString("session_id"), o.optBoolean("has_more", false), list)
    }

    fun stt(body: String): SttResult {
        val o = JSONObject(body)
        return SttResult(o.optStringOrEmpty("text").trim(), o.optDouble("duration_s", 0.0).takeIf { !it.isNaN() } ?: 0.0)
    }

    fun socialPending(body: String): List<SocialPending> {
        val arr = JSONObject(body).optJSONArray("pending") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            if (!e.has("id") || e.isNull("id")) return@mapNotNull null
            val summary = e.optJSONObject("summary") ?: JSONObject()
            SocialPending(
                id = e.optLong("id"),
                accountId = e.optStringOrEmpty("account_id"),
                action = e.optStringOrEmpty("action"),
                risk = e.optStringOrEmpty("risk"),
                actor = e.optStringOrEmpty("actor"),
                reason = e.optStringOrEmpty("reason"),
                runAt = e.optLongOrNull("run_at"),
                createdAt = e.optLongOrNull("created_at"),
                text = summary.optStringOrEmpty("text"),
                imageUrl = summary.optStringOrEmpty("image_url").ifBlank { null },
                carouselCount = summary.optInt("carousel_count", 0)
            )
        }
    }

    /** `{"id":132,"status":"scheduled"}` -> "scheduled" (blank when missing). */
    fun decisionStatus(body: String): String = body.asJsonObjectOrNull()?.optStringOrEmpty("status").orEmpty()

    fun digest(body: String): List<DigestEntry> {
        val arr = JSONObject(body).optJSONArray("entries") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            DigestEntry(e.optStringOrEmpty("ts"), e.optStringOrEmpty("source"), e.optStringOrEmpty("text"))
        }
    }

    /** The server's `{"error":"..."}` message, trimmed for the screen. Null when there is none. */
    fun errorMessage(body: String): String? =
        body.asJsonObjectOrNull()?.firstString("error")?.take(160)

    fun upiSummary(body: String): UpiSummary {
        val o = JSONObject(body)
        fun totals(key: String): UpiTotals {
            val t = o.optJSONObject(key) ?: return UpiTotals(0.0, 0.0)
            return UpiTotals(
                credit = t.firstNumber("credit", "credit_inr", "in", "in_inr", "credits"),
                debit = t.firstNumber("debit", "debit_inr", "out", "out_inr", "debits")
            )
        }
        val arr = o.optJSONArray("events") ?: o.optJSONArray("recent") ?: o.optJSONArray("last_20") ?: JSONArray()
        val events = (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            UpiLedgerEvent(
                direction = e.optString("direction", "unknown"),
                amountInr = e.firstNumber("amount_inr", "amount"),
                party = e.optString("payer_or_merchant"),
                app = e.optString("upi_app"),
                eventTs = e.optString("event_ts")
            )
        }
        return UpiSummary(today = totals("today"), month = totals("month"), recent = events)
    }

    private fun flatten(prefix: String, o: JSONObject, out: MutableMap<String, Any>) {
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val full = if (prefix.isEmpty()) k else "$prefix.$k"
            when (val v = o.opt(k)) {
                is JSONObject -> flatten(full, v, out)
                null, JSONObject.NULL -> Unit
                else -> out[full] = v
            }
        }
    }
}

internal fun String.asJsonObjectOrNull(): JSONObject? {
    val t = trim()
    if (!t.startsWith("{")) return null
    return try { JSONObject(t) } catch (_: Exception) { null }
}

internal fun JSONObject.firstString(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k ->
        if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null
    }

internal fun JSONObject.firstNumber(vararg keys: String): Double =
    keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null } ?: 0.0

// JSON null must read as "missing", never as the text "null".
internal fun JSONObject.optStringOrEmpty(key: String): String =
    if (has(key) && !isNull(key)) optString(key) else ""

internal fun JSONObject.optDoubleOrNull(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

internal fun JSONObject.optLongOrNull(key: String): Long? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() }?.toLong() else null
