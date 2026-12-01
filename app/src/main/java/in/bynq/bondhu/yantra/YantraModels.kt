package `in`.bynq.bondhu.yantra

import org.json.JSONArray
import org.json.JSONObject

/** What the chat stream tells us. */
sealed class ChatEvent {
    data class Status(val text: String) : ChatEvent()
    data class Message(val text: String, val sessionId: String?) : ChatEvent()
    data class Done(val sessionId: String?) : ChatEvent()
    data class Error(val message: String) : ChatEvent()

    companion object {
        /** Maps a raw SSE event to a chat event. Unknown event names return null (ignored). */
        fun from(e: SseEvent): ChatEvent? {
            val json = e.data.asJsonObjectOrNull()
            return when (e.event) {
                "status" -> Status(
                    json?.firstString("text", "status", "message", "state") ?: e.data.ifBlank { "Thinking..." }
                )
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
