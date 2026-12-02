package `in`.bynq.bondhu.voice

import android.app.Application
import android.speech.tts.TextToSpeech
import androidx.lifecycle.AndroidViewModel
import `in`.bynq.bondhu.bench.FailureLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/** One agent row in the Agent Voices card. */
data class AgentVoiceRow(
    val profile: AgentVoiceProfile,
    /** The voice that will really be used (override, or the automatic pick). null = engine default. */
    val voice: VoiceInfo?,
    val overridden: Boolean,
    /** false = no installed voice of the wanted gender; the persona differs only by pitch/speed. */
    val genderMatched: Boolean
)

data class AgentVoicesUi(
    val localeTag: String = "bn-IN",
    val ready: Boolean = false,
    val voices: List<VoiceInfo> = emptyList(),   // installed voices for [localeTag]
    val rows: List<AgentVoiceRow> = emptyList(),
    /** Only one (female) bn-IN voice installed: suggest installing more voice data. */
    val suggestMoreBengaliVoices: Boolean = false
)

/**
 * Lists the installed bn-IN / en-IN voices, lets Anish preview each agent's voice and override it
 * (saved in [AgentVoicePrefs]; "Auto" removes the override). Owns a TextToSpeech that is released in onCleared.
 */
class AgentVoicesViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = AgentVoicePrefs(app)
    private var tts: TextToSpeech? = null
    private var ready = false

    private val _ui = MutableStateFlow(AgentVoicesUi())
    val ui: StateFlow<AgentVoicesUi> = _ui

    init {
        tts = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) FailureLog.log("TTS_INIT_FAILED", "settings status=$status")
            refresh()
        }
    }

    fun setLocale(tag: String) {
        _ui.update { it.copy(localeTag = tag) }
        refresh()
    }

    /** Re-reads the installed voices (also call when the screen resumes after the user installed voice data). */
    fun refresh() {
        val t = tts
        if (!ready || t == null) {
            _ui.update { it.copy(ready = false) }
            return
        }
        val tag = _ui.value.localeTag
        val all = VoiceCatalog.list(t)
        val installed = all.filter { it.installed && it.localeTag.replace('_', '-').equals(tag, ignoreCase = true) }
            .sortedBy { it.name }
        val rows = AgentVoiceProfile.ALL.map { p ->
            val c = AgentVoiceProfile.choose(p, all, tag, prefs.get(p.wire, tag))
            AgentVoiceRow(p, c.voice, c.overridden, c.genderMatched)
        }
        val bnInstalled = all.filter { it.installed && it.localeTag.replace('_', '-').equals("bn-IN", ignoreCase = true) }
        val suggest = bnInstalled.size <= 1 && (bnInstalled.isEmpty() || bnInstalled.single().gender != Gender.MALE)
        _ui.update { it.copy(ready = true, voices = installed, rows = rows, suggestMoreBengaliVoices = suggest) }
    }

    /** Next voice in the list for this agent; after the last one it goes back to Auto. */
    fun cycleVoice(profile: AgentVoiceProfile) {
        val s = _ui.value
        val tag = s.localeTag
        val current = prefs.get(profile.wire, tag)
        val names = s.voices.map { it.name }
        val next: String? = when {
            names.isEmpty() -> null
            current == null -> names.first()
            else -> names.getOrNull(names.indexOf(current) + 1) // past the end (or unknown) -> null = Auto
        }
        prefs.set(profile.wire, tag, next)
        refresh()
        preview(profile)
    }

    fun resetToAuto(profile: AgentVoiceProfile) {
        prefs.set(profile.wire, _ui.value.localeTag, null)
        refresh()
    }

    /** Speaks a short sample in this agent's voice, pitch and speed. */
    fun preview(profile: AgentVoiceProfile) {
        val t = tts ?: return
        if (!ready) return
        val tag = _ui.value.localeTag
        t.setLanguage(Locale.forLanguageTag(tag))
        VoiceCatalog.apply(t, profile, tag, prefs.get(profile.wire, tag))
        val sample = if (tag.startsWith("bn", ignoreCase = true)) "নমস্কার, আমি ${profile.label}।" else "Hello, I am ${profile.label}."
        t.speak(TtsPronunciation.forSpeech(sample, tag), TextToSpeech.QUEUE_FLUSH, null, "preview_${profile.wire}")
    }

    override fun onCleared() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onCleared()
    }
}
