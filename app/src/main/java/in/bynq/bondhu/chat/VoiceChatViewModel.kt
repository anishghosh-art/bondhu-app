package `in`.bynq.bondhu.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.bench.FailureLog
import `in`.bynq.bondhu.yantra.ChatEvent
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** The four Yantra agents. [wire] is what the server expects in the "agent" field. */
enum class Agent(val label: String, val wire: String) {
    SUTRA("Sutra", "default"),
    BONDHU("Bondhu", "bondhu"),
    KRITI("Kriti", "kriti"),
    BODHI("Bodhi", "bodhi")
}

enum class VoiceLang(val label: String, val tag: String) {
    BN("বাংলা", "bn-IN"),
    EN("English", "en-IN"),
    HI("हिन्दी", "hi-IN")
}

data class ChatLine(val fromUser: Boolean, val text: String)

data class ChatUi(
    val agent: Agent = Agent.SUTRA,
    val lang: VoiceLang = VoiceLang.BN,
    val lines: List<ChatLine> = emptyList(),
    val status: String? = null,
    val streaming: Boolean = false,
    val listening: Boolean = false,
    val speaking: Boolean = false,
    val voiceReplies: Boolean = true,
    val error: String? = null,
    val lastReply: String? = null
)

/**
 * Voice & chat hub. Lifecycle rules (checked in the self-review):
 *  - the SSE stream runs in viewModelScope, so it is cancelled (and the HTTP call closed) in onCleared;
 *  - SpeechRecognizer is destroyed and TextToSpeech is shut down in onCleared;
 *  - chat text lives only in memory; nothing is written to disk or logs. Only session ids are saved.
 */
class VoiceChatViewModel(app: Application) : AndroidViewModel(app) {

    private val bondhu = app as BondhuApp
    private val sessionPrefs = app.getSharedPreferences("chat_sessions", Context.MODE_PRIVATE)

    private val _ui = MutableStateFlow(ChatUi())
    val ui: StateFlow<ChatUi> = _ui

    /** In-memory history per agent, so switching chips does not lose the conversation. */
    private val history = HashMap<Agent, List<ChatLine>>()
    private var streamJob: Job? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null

    init {
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) applyTtsLocale() else FailureLog.log("TTS_INIT_FAILED", "status=$status")
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = _ui.update { it.copy(speaking = true) }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == LAST_CHUNK) _ui.update { it.copy(speaking = false) }
            }
            @Suppress("OVERRIDE_DEPRECATION") // the old one-argument callback is still called on some phones
            override fun onError(utteranceId: String?) {
                _ui.update { it.copy(speaking = false) }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                _ui.update { it.copy(speaking = false) }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) = _ui.update { it.copy(speaking = false) }
        })
    }

    private fun sessionKey(a: Agent) = "session_${a.wire}"
    private fun sessionId(a: Agent): String? = sessionPrefs.getString(sessionKey(a), null)

    fun selectAgent(a: Agent) {
        val current = _ui.value
        if (current.agent == a || current.streaming) return
        history[current.agent] = current.lines
        _ui.update { it.copy(agent = a, lines = history[a].orEmpty(), status = null, error = null) }
    }

    fun selectLang(l: VoiceLang) {
        _ui.update { it.copy(lang = l) }
        applyTtsLocale()
    }

    fun setVoiceReplies(on: Boolean) {
        _ui.update { it.copy(voiceReplies = on) }
        if (!on) stopSpeaking()
    }

    /** "New Chat": forget the server session for this agent and clear the screen. */
    fun newChat() {
        streamJob?.cancel()
        stopSpeaking()
        val a = _ui.value.agent
        sessionPrefs.edit().remove(sessionKey(a)).apply()
        history.remove(a)
        _ui.update { it.copy(lines = emptyList(), status = null, error = null, streaming = false, lastReply = null) }
    }

    fun send(text: String, fromMic: Boolean = false) {
        val prompt = text.trim()
        if (prompt.isEmpty() || _ui.value.streaming) return
        stopSpeaking()
        val agent = _ui.value.agent
        val voiceMode = fromMic || _ui.value.voiceReplies
        _ui.update { it.copy(lines = it.lines + ChatLine(true, prompt), streaming = true, status = "Thinking…", error = null) }

        streamJob = viewModelScope.launch {
            val replyParts = ArrayList<String>()
            try {
                bondhu.api.chatStream(agent.wire, prompt, sessionId(agent), voiceMode).collect { ev ->
                    when (ev) {
                        is ChatEvent.Status -> _ui.update { it.copy(status = ev.text) }
                        is ChatEvent.Message -> {
                            ev.sessionId?.let { saveSession(agent, it) }
                            if (ev.text.isNotBlank()) {
                                replyParts.add(ev.text)
                                _ui.update { it.copy(lines = it.lines + ChatLine(false, ev.text), status = null) }
                            }
                        }
                        is ChatEvent.Done -> ev.sessionId?.let { saveSession(agent, it) }
                        is ChatEvent.Error -> _ui.update { it.copy(error = ev.message) }
                    }
                }
                val reply = replyParts.joinToString("\n\n")
                _ui.update { it.copy(streaming = false, status = null, lastReply = reply.ifBlank { it.lastReply }) }
                if (reply.isNotBlank() && voiceMode) speak(reply)
            } catch (e: CancellationException) {
                _ui.update { it.copy(streaming = false, status = null) }
                throw e
            } catch (e: YantraException) {
                _ui.update { it.copy(streaming = false, status = null, error = e.message) }
            } catch (e: Exception) {
                FailureLog.log("CHAT_STREAM_FAILED", e.javaClass.simpleName)
                _ui.update { it.copy(streaming = false, status = null, error = "Connection lost. Try again.") }
            }
        }
    }

    fun stopStreaming() {
        streamJob?.cancel()
    }

    private fun saveSession(agent: Agent, id: String) {
        if (id.isNotBlank()) sessionPrefs.edit().putString(sessionKey(agent), id).apply()
    }

    // ---------------------------------------------------------------- text to speech

    private fun applyTtsLocale() {
        val t = tts ?: return
        if (!ttsReady) return
        val r = t.setLanguage(Locale.forLanguageTag(_ui.value.lang.tag))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            FailureLog.log("TTS_LANG_MISSING", _ui.value.lang.tag)
        }
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) return
        applyTtsLocale()
        val max = (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtLeast(500)
        val chunks = text.chunked(max)
        chunks.forEachIndexed { i, c ->
            val id = if (i == chunks.lastIndex) LAST_CHUNK else "chunk_$i"
            t.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    fun replay() {
        _ui.value.lastReply?.let { speak(it) }
    }

    fun stopSpeaking() {
        tts?.stop()
        _ui.update { it.copy(speaking = false) }
    }

    // ---------------------------------------------------------------- speech to text

    /** Call only after RECORD_AUDIO was granted. Must run on the main thread (UI click does). */
    fun startListening() {
        val app = getApplication<Application>()
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            _ui.update { it.copy(error = "Speech recognition is not available on this phone.") }
            return
        }
        stopSpeaking()
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(app).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val tag = _ui.value.lang.tag
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        _ui.update { it.copy(listening = true, error = null) }
        r.startListening(intent)
    }

    fun stopListening() {
        recognizer?.stopListening()
        _ui.update { it.copy(listening = false) }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = _ui.update { it.copy(listening = false) }
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        override fun onError(error: Int) {
            FailureLog.log("STT_ERROR", "code=$error") // code only, never audio or text
            _ui.update {
                it.copy(
                    listening = false,
                    error = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Try again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "This language is not available for speech input. Install it in Google voice settings."
                        else -> "Speech input error ($error)."
                    }
                )
            }
        }
        override fun onResults(results: Bundle?) {
            _ui.update { it.copy(listening = false) }
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) send(text, fromMic = true)
        }
    }

    override fun onCleared() {
        streamJob?.cancel()
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onCleared()
    }

    private companion object {
        const val LAST_CHUNK = "bondhu_reply_last"
    }
}
