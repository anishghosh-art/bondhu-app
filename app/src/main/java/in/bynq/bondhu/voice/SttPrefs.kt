package `in`.bynq.bondhu.voice

import android.content.Context

/** Remembers the STT engine choice (plain prefs: it is a setting, not a secret). */
object SttPrefs {
    private const val FILE = "chat_sessions"
    private const val KEY = "stt_engine"

    fun get(context: Context): SttEngine =
        SttEngine.fromWire(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    fun set(context: Context, engine: SttEngine) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, engine.wire).apply()
    }
}
