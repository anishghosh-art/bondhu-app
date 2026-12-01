package `in`.bynq.bondhu.yantra

/** One Server-Sent Event: the "event:" name (default "message") and the joined "data:" lines. */
data class SseEvent(val event: String, val data: String, val id: String? = null)

/**
 * Line-by-line Server-Sent Events parser (WHATWG rules, simplified):
 *  - "event: x"  sets the event name
 *  - "data: y"   adds a data line (several data lines are joined with "\n")
 *  - "id: z"     sets the id
 *  - ": comment" is ignored (servers use it as a keep-alive)
 *  - an empty line ends the event and dispatches it (only if it had data or a name)
 *  - unknown fields and junk lines are ignored instead of crashing
 *
 * Pure Kotlin: no Android, no network, so it is fully unit-tested.
 */
class SseParser {
    private var eventName: String? = null
    private val data = StringBuilder()
    private var hasData = false
    private var id: String? = null

    /** Feed one line WITHOUT its line ending. Returns an event when [line] completes one. */
    fun feed(rawLine: String): SseEvent? {
        val line = rawLine.removeSuffix("\r")
        if (line.isEmpty()) return dispatch()
        if (line.startsWith(":")) return null // comment / keep-alive

        val colon = line.indexOf(':')
        val field: String
        var value: String
        if (colon < 0) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colon)
            value = line.substring(colon + 1)
            if (value.startsWith(" ")) value = value.substring(1)
        }
        when (field) {
            "event" -> eventName = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
            "id" -> if (!value.contains('\u0000')) id = value
            else -> Unit // "retry" and unknown fields: ignored
        }
        // Guard against a broken server sending one endless event.
        if (data.length > MAX_EVENT_CHARS) reset()
        return null
    }

    /** Call when the stream ends: dispatches a final event that had no trailing blank line. */
    fun finish(): SseEvent? = dispatch()

    private fun dispatch(): SseEvent? {
        val name = eventName
        val result = if (hasData || name != null) {
            SseEvent(event = name?.ifBlank { "message" } ?: "message", data = data.toString(), id = id)
        } else null
        reset()
        return result
    }

    private fun reset() {
        eventName = null
        data.setLength(0)
        hasData = false
    }

    companion object {
        const val MAX_EVENT_CHARS = 1_000_000
    }
}
