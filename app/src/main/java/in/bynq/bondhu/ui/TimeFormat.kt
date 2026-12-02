package `in`.bynq.bondhu.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Pure formatting helpers (no Android), so they are unit-tested. */
object TimeFormat {

    /**
     * "just now", "5 min ago", "2 h ago", "3 d ago", then a short date. [epochSeconds] is Unix seconds (float, UTC),
     * which is what the Yantra session API sends. Null/zero gives an empty string.
     */
    fun relative(epochSeconds: Double?, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        if (epochSeconds == null || epochSeconds <= 0.0) return ""
        val diffSec = (nowMs / 1000.0 - epochSeconds).toLong()
        return when {
            diffSec < 45 -> "just now" // also covers small clock differences between phone and server
            diffSec < 90 * 60 -> "${(diffSec / 60).coerceAtLeast(1)} min ago"
            diffSec < 36 * 3600 -> "${(diffSec + 1800) / 3600} h ago"
            diffSec < 14 * 86400 -> "${diffSec / 86400} d ago"
            else -> SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).apply { timeZone = zone }.format(Date((epochSeconds * 1000).toLong()))
        }
    }

    /** "3 Dec, 14:30" in the phone's time zone. */
    fun absolute(epochSeconds: Double, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("d MMM, HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date((epochSeconds * 1000).toLong()))

    /** "0:04" style clock for the voice-note timer. */
    fun clock(totalSeconds: Int): String {
        val s = totalSeconds.coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
