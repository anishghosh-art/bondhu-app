package `in`.bynq.bondhu.voice

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import `in`.bynq.bondhu.bench.FailureLog

/** Android-side helpers around [TextToSpeech] voices. The decision logic lives in [AgentVoiceProfile]. */
object VoiceCatalog {

    fun toInfo(v: Voice) = VoiceInfo(
        name = v.name,
        localeTag = v.locale.toLanguageTag(),
        quality = v.quality,
        requiresNetwork = v.isNetworkConnectionRequired,
        installed = !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED),
        features = v.features.orEmpty().toSet()
    )

    /** All voices the engine reports. Some engines throw or return null: that means "none". */
    fun list(tts: TextToSpeech): List<VoiceInfo> = try {
        tts.voices.orEmpty().map(::toInfo)
    } catch (e: Exception) {
        FailureLog.log("TTS_VOICES_FAILED", e.javaClass.simpleName)
        emptyList()
    }

    /**
     * Applies the agent's persona (voice, pitch, speed) to [tts]. Call after setLanguage.
     * Never throws: a voice that cannot be set just leaves the engine's default voice.
     */
    fun apply(tts: TextToSpeech, profile: AgentVoiceProfile, localeTag: String, overrideName: String?): VoiceChoice {
        val choice = AgentVoiceProfile.choose(profile, list(tts), localeTag, overrideName)
        try {
            val chosen = choice.voice
            if (chosen != null) {
                tts.voices.orEmpty().firstOrNull { it.name == chosen.name }?.let { tts.voice = it }
            }
            tts.setPitch(profile.pitch)
            tts.setSpeechRate(profile.speechRate)
        } catch (e: Exception) {
            FailureLog.log("TTS_APPLY_VOICE_FAILED", e.javaClass.simpleName)
        }
        return choice
    }

    /** Opens Android's "Text-to-speech output" settings (voice data), falling back to the install-data screen. */
    fun openVoiceDataSettings(context: Context) {
        val intents = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        )
        for (i in intents) {
            try {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
                // try the next one
            }
        }
        FailureLog.log("OPEN_TTS_SETTINGS_FAILED", "no settings screen found")
    }
}

/** The user's chosen voice per agent and language (plain prefs: a voice name is not a secret). */
class AgentVoicePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("agent_voices", Context.MODE_PRIVATE)

    private fun key(wire: String, localeTag: String) = "voice_${wire}_${localeTag}"

    fun get(wire: String, localeTag: String): String? = prefs.getString(key(wire, localeTag), null)

    /** null = automatic (clears the override). */
    fun set(wire: String, localeTag: String, voiceName: String?) {
        prefs.edit().apply {
            if (voiceName == null) remove(key(wire, localeTag)) else putString(key(wire, localeTag), voiceName)
        }.apply()
    }
}
