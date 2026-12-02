package `in`.bynq.bondhu.voice

import `in`.bynq.bondhu.ui.TimeFormat

/** Which speech-to-text engine the mic button uses. Stored in plain prefs (it is not a secret). */
enum class SttEngine(val label: String, val wire: String) {
    SERVER("Server (Best Bangla)", "server"),
    ON_DEVICE("On-Device (Quick)", "on_device");

    companion object {
        fun fromWire(s: String?): SttEngine = entries.firstOrNull { it.wire == s } ?: SERVER
    }
}

/** Limits and labels for the voice-note recorder. The server accepts at most 120 s / 10 MB. */
object VoiceNote {
    const val MAX_SECONDS = 115
    const val MIN_SECONDS = 1
    const val MAX_BYTES = 10L * 1024 * 1024
    const val CONTENT_TYPE = "audio/mp4"

    /** "0:04 / 1:55" */
    fun timerLabel(elapsedSeconds: Int): String =
        "${TimeFormat.clock(elapsedSeconds)} / ${TimeFormat.clock(MAX_SECONDS)}"

    /** True once the recorder must stop by itself. */
    fun shouldAutoStop(elapsedSeconds: Int): Boolean = elapsedSeconds >= MAX_SECONDS
}
