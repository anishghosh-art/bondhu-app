package `in`.bynq.bondhu.whatsapp

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the Messages card shows. No PendingIntent, no RemoteInput: those stay private in [WhatsAppInbox]. */
data class WaMessage(val id: String, val sender: String, val text: String, val postedAt: Long, val canReply: Boolean, val draft: String? = null)

/**
 * In-memory list of the WhatsApp notifications that are currently on screen, plus the reply handle (RemoteInput +
 * PendingIntent) of each. Memory only: nothing is written to disk or logs, entries go away when the notification is
 * dismissed or answered, and everything is cleared when the process dies. The reply is fired ONLY by [sendReply],
 * which the UI calls after the owner reviewed the text and tapped Send.
 */
object WhatsAppInbox {
    private class Handle(val pending: PendingIntent, val inputs: Array<RemoteInput>)

    private val handles = HashMap<String, Handle>()
    private val _messages = MutableStateFlow<List<WaMessage>>(emptyList())
    val messages: StateFlow<List<WaMessage>> = _messages

    val dedupe = NotificationDedupe()
    val echo = EchoGuard()

    private const val MAX_MESSAGES = 30

    @Synchronized
    fun put(id: String, sender: String, text: String, postedAt: Long, pending: PendingIntent?, inputs: Array<RemoteInput>?) {
        val canReply = pending != null && !inputs.isNullOrEmpty()
        if (canReply) handles[id] = Handle(pending!!, inputs!!) else handles.remove(id)
        val old = _messages.value.firstOrNull { it.id == id }
        val msg = WaMessage(id, sender, text, postedAt, canReply, old?.draft)
        _messages.value = (listOf(msg) + _messages.value.filterNot { it.id == id }).take(MAX_MESSAGES).also { keep ->
            handles.keys.retainAll(keep.map { it.id }.toSet())
        }
    }

    @Synchronized
    fun remove(id: String) {
        handles.remove(id)
        _messages.value = _messages.value.filterNot { it.id == id }
    }

    @Synchronized
    fun clear() {
        handles.clear()
        _messages.value = emptyList()
    }

    /** Stores Bondhu's suggested reply so the Send dialog can pre-fill it (still editable, still needs a tap). */
    @Synchronized
    fun setDraft(id: String, draft: String) {
        _messages.value = _messages.value.map { if (it.id == id) it.copy(draft = WhatsAppRules.clean(draft, WhatsAppRules.MAX_REPLY)) else it }
    }

    /**
     * Fires the cached RemoteInput. Returns false when the notification is gone or the reply is empty.
     * The caller must have shown the text to the owner and got an explicit tap: this never runs on its own.
     */
    @Synchronized
    fun sendReply(context: Context, id: String, replyText: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val reply = WhatsAppRules.clean(replyText, WhatsAppRules.MAX_REPLY)
        if (reply.isEmpty()) return false
        val h = handles[id] ?: return false
        val results = Bundle()
        h.inputs.forEach { results.putCharSequence(it.resultKey, reply) }
        val intent = Intent()
        RemoteInput.addResultsToIntent(h.inputs, intent, results)
        return try {
            echo.markSent(reply, nowMs) // before sending, so WhatsApp's "You: ..." update is ignored
            h.pending.send(context, 0, intent)
            remove(id) // replied: the cached handle is cleared
            true
        } catch (e: PendingIntent.CanceledException) {
            echo.forget(reply) // nothing was sent, so no echo is coming
            remove(id)
            false
        }
    }
}
