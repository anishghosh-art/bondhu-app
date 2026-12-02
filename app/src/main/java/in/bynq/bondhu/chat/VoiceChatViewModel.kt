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
import `in`.bynq.bondhu.voice.AgentVoicePrefs
import `in`.bynq.bondhu.voice.AgentVoiceProfile
import `in`.bynq.bondhu.voice.DictationBuffer
import `in`.bynq.bondhu.voice.TtsPronunciation
import `in`.bynq.bondhu.voice.VoiceCatalog
import `in`.bynq.bondhu.yantra.ChatEvent
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    /** The message box. Dictation streams into it; the user reviews and taps Send. */
    val input: String = "",
    val status: String? = null,
    val streaming: Boolean = false,
    val listening: Boolean = false,
    val speaking: Boolean = false,
    val voiceReplies: Boolean = true,
    /** OFF by default: after you tap Stop the text stays in the box for review. */
    val autoSendVoice: Boolean = false,
    val error: String? = null,
    val lastReply: String? = null
)

/**
 * Voice & chat hub. Lifecycle rules:
 *  - the SSE stream runs in viewModelScope: cancelled (and the HTTP call closed) in onCleared;
 *  - SpeechRecognizer is destroyed and TextToSpeech is shut down in onCleared;
 *  - the mic and TTS also stop when the screen leaves the foreground ([stopMicAndSpeech]);
 *  - chat text lives only in memory; nothing is written to disk or logs. Only session ids are saved.
 *
 * Dictation is TAP-TO-START / TAP-TO-STOP. Android's recognizer ends by itself after a short silence, so
 * while the user has not tapped Stop we simply start it again and keep appending to the same text
 * ([DictationBuffer]); a long message with pauses is never cut off.
 */
class VoiceChatViewModel(app: Application) : AndroidViewModel(app) {

    private val bondhu = app as BondhuApp
    private val sessionPrefs = app.getSharedPreferences("chat_sessions", Context.MODE_PRIVATE)
    private val voicePrefs = AgentVoicePrefs(app)

    private val _ui = MutableStateFlow(ChatUi(autoSendVoice = sessionPrefs.getBoolean(K_AUTO_SEND, false)))
    val ui: StateFlow<ChatUi> = _ui

    /** In-memory history per agent, so switching chips does not lose the conversation. */
    private val history = HashMap<Agent, List<ChatLine>>()
    private var streamJob: Job? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastReplyAgent: Agent = Agent.SUTRA

    private var recognizer: SpeechRecognizer? = null
    private enum class Phase { IDLE, LISTENING, FINALIZING }
    private var phase = Phase.IDLE
    private var dictation = DictationBuffer()
    private var emptyCycles = 0
    private var busyRetries = 0

    init {
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (!ttsReady) FailureLog.log("TTS_INIT_FAILED", "status=$status")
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
    }

    fun setVoiceReplies(on: Boolean) {
        _ui.update { it.copy(voiceReplies = on) }
        if (!on) stopSpeaking()
    }

    fun setAutoSendVoice(on: Boolean) {
        sessionPrefs.edit().putBoolean(K_AUTO_SEND, on).apply()
        _ui.update { it.copy(autoSendVoice = on) }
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

    // ---------------------------------------------------------------- message box

    /** The user typed or edited the message box by hand. */
    fun setInput(text: String) {
        if (phase == Phase.LISTENING) dictation.rebase(text) // keep dictating after what they typed
        _ui.update { it.copy(input = text) }
    }

    /** Send button: sends the message box. */
    fun sendInput() {
        val text = _ui.value.input
        if (text.isBlank() || _ui.value.streaming) return
        if (phase != Phase.IDLE) cancelDictation()
        _ui.update { it.copy(input = "") }
        send(text)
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
                if (reply.isNotBlank()) lastReplyAgent = agent
                if (reply.isNotBlank() && voiceMode) speak(reply, agent)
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

    /**
     * Speaks [text] in the agent's own voice. The text is cleaned for speech (markdown, URLs, Bengali
     * pronunciation of names); the text on screen is untouched.
     */
    private fun speak(text: String, agent: Agent) {
        val t = tts ?: return
        if (!ttsReady) return
        val tag = _ui.value.lang.tag
        val r = t.setLanguage(Locale.forLanguageTag(tag))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            FailureLog.log("TTS_LANG_MISSING", tag)
        }
        val profile = AgentVoiceProfile.forAgent(agent.wire)
        VoiceCatalog.apply(t, profile, tag, voicePrefs.get(agent.wire, tag))

        val spoken = TtsPronunciation.forSpeech(text, tag)
        if (spoken.isBlank()) return
        val max = (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtLeast(500)
        val chunks = spoken.chunked(max)
        chunks.forEachIndexed { i, c ->
            val id = if (i == chunks.lastIndex) LAST_CHUNK else "chunk_$i"
            t.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    fun replay() {
        _ui.value.lastReply?.let { speak(it, lastReplyAgent) }
    }

    fun stopSpeaking() {
        tts?.stop()
        _ui.update { it.copy(speaking = false) }
    }

    // ---------------------------------------------------------------- speech to text (tap start / tap stop)

    /** Mic button. Call only after RECORD_AUDIO was granted; must run on the main thread (UI click does). */
    fun startListening() {
        val app = getApplication<Application>()
        if (phase != Phase.IDLE) return
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            _ui.update { it.copy(error = "Speech recognition is not available on this phone.") }
            return
        }
        stopSpeaking()
        dictation = DictationBuffer(_ui.value.input)
        emptyCycles = 0
        busyRetries = 0
        phase = Phase.LISTENING
        _ui.update { it.copy(listening = true, error = null) }
        beginRecognition()
    }

    /** Stop / Done pill. The recognizer delivers its last words, then we finish. */
    fun stopListening() {
        if (phase != Phase.LISTENING) return
        phase = Phase.FINALIZING
        _ui.update { it.copy(listening = false) }
        recognizer?.stopListening()
        // Safety net: some engines never call back after stopListening() with no speech.
        viewModelScope.launch {
            delay(2_000)
            if (phase == Phase.FINALIZING) {
                recognizer?.cancel()
                finishDictation()
            }
        }
    }

    private fun beginRecognition() {
        val app = getApplication<Application>()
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
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Ask for long pauses. Not every recognizer obeys these, which is why we also restart it
            // ourselves until the user taps Stop.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 5000L)
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            FailureLog.log("STT_START_FAILED", e.javaClass.simpleName)
            _ui.update { it.copy(error = "Could not start the microphone.") }
            finishDictation()
        }
    }

    private fun restartSoon(delayMs: Long = 250) {
        viewModelScope.launch {
            delay(delayMs)
            if (phase == Phase.LISTENING) beginRecognition()
        }
    }

    private fun pushText() {
        _ui.update { it.copy(input = dictation.text()) }
    }

    /** Ends dictation. Auto-send (if the user turned it on) sends the text; otherwise it stays in the box. */
    private fun finishDictation() {
        if (phase == Phase.IDLE) return
        phase = Phase.IDLE
        _ui.update { it.copy(listening = false) }
        pushText()
        val s = _ui.value
        if (s.autoSendVoice && s.input.isNotBlank() && !s.streaming && dictation.hasSpeech()) {
            _ui.update { it.copy(input = "") }
            send(s.input, fromMic = true)
        }
    }

    /** Throws the current dictation session away without sending (keeps the words already in the box). */
    private fun cancelDictation() {
        if (phase == Phase.IDLE) return
        phase = Phase.IDLE
        recognizer?.cancel()
        _ui.update { it.copy(listening = false) }
    }

    /**
     * The screen went to the background or was left: stop the mic and any speech. Words already captured stay
     * in the box for review; nothing is auto-sent from here.
     */
    fun stopMicAndSpeech() {
        if (phase != Phase.IDLE) {
            pushText()
            cancelDictation()
        }
        stopSpeaking()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            if (phase == Phase.IDLE) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) {
                dictation.partial(text)
                pushText()
            }
        }

        override fun onResults(results: Bundle?) {
            if (phase == Phase.IDLE) return
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) {
                emptyCycles = 0
                busyRetries = 0
            }
            dictation.commit(text)
            pushText()
            if (phase == Phase.LISTENING) restartSoon() else finishDictation()
        }

        override fun onError(error: Int) {
            if (phase == Phase.IDLE) return
            FailureLog.log("STT_ERROR", "code=$error") // code only, never audio or text
            when {
                phase == Phase.FINALIZING -> {
                    dictation.commitPartial()
                    finishDictation()
                }
                error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // Silence or unclear speech: keep what we have and listen again, but not forever.
                    if (dictation.hasPartial()) emptyCycles = 0 else emptyCycles++
                    dictation.commitPartial()
                    pushText()
                    if (emptyCycles >= MAX_EMPTY_CYCLES) {
                        _ui.update { it.copy(error = "Didn't hear anything. Tap the mic to try again.") }
                        finishDictation()
                    } else restartSoon()
                }
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && busyRetries < 1 -> {
                    busyRetries++
                    recognizer?.destroy()
                    recognizer = null
                    restartSoon(400)
                }
                else -> {
                    _ui.update {
                        it.copy(
                            error = when (error) {
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed."
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                    "This language is not available for speech input. Install it in Google voice settings."
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                                    "Speech input needs a network connection or an offline language pack."
                                else -> "Speech input error ($error)."
                            }
                        )
                    }
                    finishDictation()
                }
            }
        }
    }

    override fun onCleared() {
        phase = Phase.IDLE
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
        const val K_AUTO_SEND = "auto_send_voice"
        const val MAX_EMPTY_CYCLES = 3
    }
}
