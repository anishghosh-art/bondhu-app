package `in`.bynq.bondhu.upi

import `in`.bynq.bondhu.yantra.UpiPostResult
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException

/** One unsent event waiting in the local queue. */
data class OutboxItem(val id: Long, val localKey: String, val payloadJson: String, val attempts: Int)

/** The local retry queue. The real one is SQLite ([SqliteUpiOutbox]); tests use an in-memory one. */
interface UpiOutboxStore {
    /** Adds an event. Returns false if the same [localKey] is already queued (no duplicate rows). */
    fun insert(localKey: String, payloadJson: String): Boolean
    /** Oldest first. */
    fun pending(limit: Int): List<OutboxItem>
    fun delete(id: Long)
    fun markAttempt(id: Long)
    fun count(): Int
}

data class FlushReport(val synced: Int, val dropped: Int, val remaining: Int, val needsRetry: Boolean, val authProblem: Boolean)

/**
 * Sends queued events to POST /api/v1/webhooks/upi, oldest first.
 *  - 201 (recorded) and 200 (duplicate) both mean "synced": the row is deleted. Re-sending is safe
 *    because the server de-duplicates (UTR, else direction|amount|payer|minute).
 *  - A broken payload (HTTP 400/413/422) can never succeed: the row is dropped.
 *  - Anything else (offline, timeout, 5xx, 401/403): stop and ask WorkManager to retry later
 *    with exponential backoff. Order is kept.
 */
class UpiOutboxFlusher(
    private val store: UpiOutboxStore,
    private val send: suspend (JSONObject) -> UpiPostResult
) {
    suspend fun flush(maxItems: Int = 200): FlushReport {
        var synced = 0
        var dropped = 0
        var needsRetry = false
        var authProblem = false
        for (item in store.pending(maxItems)) {
            val payload = try {
                JSONObject(item.payloadJson)
            } catch (_: Exception) {
                store.delete(item.id) // corrupt row: cannot ever be sent
                dropped++
                continue
            }
            try {
                send(payload)
                store.delete(item.id)
                synced++
            } catch (e: CancellationException) {
                throw e
            } catch (e: YantraException) {
                if ((e.kind == YantraException.Kind.BAD_REQUEST || e.kind == YantraException.Kind.CONFLICT) && e.httpCode in PERMANENT_FAILURES) {
                    store.delete(item.id)
                    dropped++
                    continue
                }
                if (e.kind == YantraException.Kind.AUTH || e.kind == YantraException.Kind.FORBIDDEN ||
                    e.kind == YantraException.Kind.NOT_CONFIGURED) authProblem = true
                store.markAttempt(item.id)
                needsRetry = true
                break
            } catch (e: IOException) {
                store.markAttempt(item.id)
                needsRetry = true
                break
            }
        }
        val remaining = store.count()
        // More rows than one batch and no error: run again soon.
        if (!needsRetry && remaining > 0) needsRetry = true
        return FlushReport(synced, dropped, remaining, needsRetry, authProblem)
    }

    private companion object {
        val PERMANENT_FAILURES = setOf(400, 405, 409, 413, 415, 422)
    }
}
