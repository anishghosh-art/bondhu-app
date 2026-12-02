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
import `in`.bynq.bondhu.voice.SttEngine
import `in`.bynq.bondhu.voice.SttPrefs
import `in`.bynq.bondhu.voice.VoiceNote
import `in`.bynq.bondhu.voice.VoiceNoteRecorder
import `in`.bynq.bondhu.whatsapp.WhatsAppInbox
import `in`.bynq.bondhu.whatsapp.WhatsAppPrompt
import `in`.bynq.bondhu.voice.TtsPronunciation
import `in`.bynq.bondhu.voice.VoiceCatalog
import `in`.bynq.bondhu.yantra.ChatEvent
import `in`.bynq.bondhu.yantra.SessionMessage
import `in`.bynq.bondhu.yantra.SessionSummary
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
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

/**
 * One chat bubble. [toolLogs] are the diff/tool blocks the server sent during that turn; they are never bubbles of
 * their own, the screen shows them behind a "Tool & diff log (N)" pill. [id] is the server message id (history only).
 */
data class ChatLine(
    val fromUser: Boolean,
    val text: String,
    val toolLogs: List<String> = emptyList(),
    val id: Long? = null
)

/** Spoken-language guess for text we did not write (a WhatsApp message): by script, else the chat language. */
fun guessLangTag(text: String, fallback: String): String {
    var bn = 0
    var hi = 0
    for (ch in text) {
        when (Character.UnicodeBlock.of(ch)) {
            Character.UnicodeBlock.BENGALI -> bn++
            Character.UnicodeBlock.DEVANAGARI -> hi++
            else -> Unit
        }
    }
    return when {
        bn >= 2 && bn >= hi -> "bn-IN"
        hi >= 2 -> "hi-IN"
        text.any { it.isLetter() && it.code < 128 } && bn == 0 && hi == 0 -> "en-IN"
        else -> fallback
    }
}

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
    // ---- shared session history (drawer) ----
    val activeSessionId: String? = null,
    val sessions: List<SessionSummary> = emptyList(),
    val sessionsHasMore: Boolean = false,
    val sessionsLoading: Boolean = false,
    val sessionsError: String? = null,
    val loadingHistory: Boolean = false,
    val hasOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    // ---- voice note (server STT) ----
    val recording: Boolean = false,
    val recordSeconds: Int = 0,
    val transcribing: Boolean = false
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

    private val _ui = MutableStateFlow(
        ChatUi(
            autoSendVoice = sessionPrefs.getBoolean(K_AUTO_SEND, false),
            activeSessionId = sessionPrefs.getString("session_${Agent.SUTRA.wire}", null)
        )
    )
    val ui: StateFlow<ChatUi> = _ui

    /** In-memory history per agent, so switching chips does not lose the conversation. */
    private val history = HashMap<Agent, List<ChatLine>>()
    private var streamJob: Job? = null
    private var sessionsJob: Job? = null
    private var historyJob: Job? = null
    private var timerJob: Job? = null
    private var transcribeJob: Job? = null
    private val noteRecorder = VoiceNoteRecorder(app)
    /** Set by "Draft with Bondhu": the next reply is stored as the draft for this WhatsApp message id. */
    private var pendingDraftFor: String? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false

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
        sessionsJob?.cancel()
        historyJob?.cancel()
        _ui.update {
            it.copy(
                agent = a, lines = history[a].orEmpty(), status = null, error = null,
                activeSessionId = sessionId(a), sessions = emptyList(), sessionsHasMore = false,
                sessionsLoading = false, sessionsError = null, hasOlder = false, loadingHistory = false, loadingOlder = false
            )
        }
        refreshSessions()
        if (history[a].isNullOrEmpty()) loadActiveHistory()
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
        historyJob?.cancel()
        _ui.update {
            it.copy(
                lines = emptyList(), status = null, error = null, streaming = false,
                activeSessionId = null, hasOlder = false, loadingHistory = false, loadingOlder = false
            )
        }
    }

    // ---------------------------------------------------------------- shared session history (drawer)

    /** Newest 20 sessions of the current agent (Telegram + app + CLI). Called when the drawer opens. */
    fun refreshSessions() = loadSessions(reset = true)

    fun loadMoreSessions() = loadSessions(reset = false)

    private fun loadSessions(reset: Boolean) {
        val agent = _ui.value.agent
        if (_ui.value.sessionsLoading) return
        if (!bondhu.configStore.current().isConfigured) return
        val offset = if (reset) 0 else _ui.value.sessions.size
        _ui.update { it.copy(sessionsLoading = true, sessionsError = null) }
        sessionsJob = viewModelScope.launch {
            try {
                val page = bondhu.api.sessions(agent.wire, SESSION_PAGE, offset)
                _ui.update { s ->
                    if (s.agent != agent) s.copy(sessionsLoading = false)
                    else s.copy(
                        sessions = if (reset) page.sessions else s.sessions + page.sessions.filter { n -> s.sessions.none { it.id == n.id } },
                        sessionsHasMore = page.hasMore,
                        sessionsLoading = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(sessionsLoading = false, sessionsError = (e as? YantraException)?.message ?: "Could not load chats.") }
            }
        }
    }

    /** Opens a session from the drawer and resumes exactly that server session id for the next message. */
    fun openSession(sessionId: String) {
        if (_ui.value.streaming || sessionId.isBlank()) return
        stopSpeaking()
        val agent = _ui.value.agent
        saveSession(agent, sessionId)
        history.remove(agent)
        loadHistory(agent, sessionId)
    }

    /** After a restart the saved session has no lines on screen: fetch its newest messages once. */
    fun loadActiveHistory() {
        val s = _ui.value
        val sid = sessionId(s.agent) ?: return
        if (s.lines.isNotEmpty() || s.loadingHistory || !bondhu.configStore.current().isConfigured) return
        loadHistory(s.agent, sid, quiet = true)
    }

    private fun loadHistory(agent: Agent, sid: String, quiet: Boolean = false) {
        historyJob?.cancel()
        _ui.update { it.copy(lines = emptyList(), activeSessionId = sid, loadingHistory = true, hasOlder = false, error = null) }
        historyJob = viewModelScope.launch {
            try {
                val page = bondhu.api.sessionMessages(agent.wire, sid, MESSAGE_PAGE, null)
                _ui.update { s ->
                    if (s.agent != agent || s.activeSessionId != sid) s
                    // The user may already have sent a message while this loaded: put the history BEFORE what is on screen.
                    else s.copy(lines = page.messages.map(::toLine) + s.lines, hasOlder = page.hasMore, loadingHistory = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { s ->
                    if (s.agent != agent || s.activeSessionId != sid) s
                    else s.copy(loadingHistory = false, error = if (quiet) s.error else ((e as? YantraException)?.message ?: "Could not load that chat."))
                }
            }
        }
    }

    /** "Load older messages": pages backwards with before_id = id of the oldest message we hold. */
    fun loadOlder() {
        val s = _ui.value
        val sid = s.activeSessionId ?: return
        val firstId = s.lines.firstNotNullOfOrNull { it.id } ?: return
        if (s.loadingOlder || !s.hasOlder) return
        val agent = s.agent
        _ui.update { it.copy(loadingOlder = true) }
        viewModelScope.launch {
            try {
                val page = bondhu.api.sessionMessages(agent.wire, sid, MESSAGE_PAGE, firstId)
                _ui.update { cur ->
                    if (cur.agent != agent || cur.activeSessionId != sid) cur.copy(loadingOlder = false)
                    else cur.copy(lines = page.messages.map(::toLine) + cur.lines, hasOlder = page.hasMore, loadingOlder = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loadingOlder = false, error = (e as? YantraException)?.message ?: "Could not load older messages.") }
            }
        }
    }

    private fun toLine(m: SessionMessage) = ChatLine(m.fromUser, m.content, id = m.id)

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

    /** [shownAs] replaces the bubble text when the prompt itself should not be shown (the WhatsApp draft prompt). */
    fun send(text: String, fromMic: Boolean = false, shownAs: String? = null) {
        val prompt = text.trim()
        if (prompt.isEmpty() || _ui.value.streaming) return
        stopSpeaking()
        val agent = _ui.value.agent
        val voiceMode = fromMic || _ui.value.voiceReplies
        val draftFor = pendingDraftFor
        pendingDraftFor = null
        _ui.update { it.copy(lines = it.lines + ChatLine(true, shownAs ?: prompt), streaming = true, status = "Thinking…", error = null) }

        streamJob = viewModelScope.launch {
            val replyParts = ArrayList<String>()
            // tool_log blocks of THIS turn: collected here, attached to the reply bubble, never bubbles themselves.
            val toolLogs = ArrayList<String>()
            try {
                bondhu.api.chatStream(agent.wire, prompt, sessionId(agent), voiceMode).collect { ev ->
                    when (ev) {
                        is ChatEvent.Status -> _ui.update { it.copy(status = ev.text) }
                        is ChatEvent.ToolLog -> if (ev.text.isNotBlank()) toolLogs.add(ev.text)
                        is ChatEvent.Message -> {
                            ev.sessionId?.let { saveSession(agent, it) }
                            if (ev.text.isNotBlank()) {
                                replyParts.add(ev.text)
                                val logs = toolLogs.toList()
                                toolLogs.clear()
                                _ui.update { it.copy(lines = it.lines + ChatLine(false, ev.text, logs), status = null) }
                                draftFor?.let { id -> WhatsAppInbox.setDraft(id, ev.text) }
                            }
                        }
                        is ChatEvent.Done -> ev.sessionId?.let { saveSession(agent, it) }
                        is ChatEvent.Error -> _ui.update { it.copy(error = ev.message) }
                    }
                }
                val reply = replyParts.joinToString("\n\n")
                _ui.update { it.copy(streaming = false, status = null) }
                if (reply.isBlank() && toolLogs.isNotEmpty()) {
                    // Only logs, no reply (for example the run was cut off): keep them reachable behind the pill.
                    val logs = toolLogs.toList()
                    _ui.update { it.copy(lines = it.lines + ChatLine(false, "(no reply)", logs)) }
                }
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
        if (id.isBlank()) return
        sessionPrefs.edit().putString(sessionKey(agent), id).apply()
        _ui.update { if (it.agent == agent) it.copy(activeSessionId = id) else it }
    }

    // ---------------------------------------------------------------- WhatsApp Assist hand-offs (owner-controlled)

    /**
     * "Draft with Bondhu": sends the sanitized sender + text to the Bondhu chat as UNTRUSTED quoted data and asks for a
     * suggested reply. The reply lands in the chat and is stored as the draft for that message; nothing is sent to
     * WhatsApp until the owner reviews it and taps Send.
     */
    fun draftWhatsAppReply(messageId: String, sender: String, text: String) {
        if (_ui.value.streaming) {
            _ui.update { it.copy(error = "Wait for the current reply to finish.") }
            return
        }
        if (_ui.value.agent != Agent.BONDHU) selectAgent(Agent.BONDHU)
        pendingDraftFor = messageId
        send(WhatsAppPrompt.build(sender, text), shownAs = "Draft a reply to ${sender.take(40).ifBlank { "this" }}'s WhatsApp message")
    }

    /** "Read Aloud": speaks any text (a WhatsApp message) in the guessed language of that text. */
    fun readAloud(text: String) {
        val tag = guessLangTag(text, _ui.value.lang.tag)
        speak(text, _ui.value.agent, tag)
    }



    // ---------------------------------------------------------------- text to speech

    /**
     * Speaks [text] in the agent's own voice. The text is cleaned for speech (markdown, URLs, Bengali
     * pronunciation of names); the text on screen is untouched.
     */
    private fun speak(text: String, agent: Agent, tagOverride: String? = null) {
        val t = tts ?: return
        if (!ttsReady) return
        val tag = tagOverride ?: _ui.value.lang.tag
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

    /** The speaker icon inside an assistant bubble: speaks that bubble in the current agent's voice. */
    fun speakLine(text: String) {
        if (text.isBlank()) return
        speak(text, _ui.value.agent)
    }

    fun stopSpeaking() {
        tts?.stop()
        _ui.update { it.copy(speaking = false) }
    }

    // ---------------------------------------------------------------- voice note (server STT)

    /** True when the mic button should record a voice note for the server (the default engine). */
    fun usesServerStt(): Boolean = SttPrefs.get(getApplication()) == SttEngine.SERVER

    /** Mic button, server mode. Call only after RECORD_AUDIO was granted; main thread. */
    fun startVoiceNote() {
        val s = _ui.value
        if (s.recording || s.transcribing || s.listening) return
        stopSpeaking()
        if (!noteRecorder.start()) {
            _ui.update { it.copy(error = "Could not start the microphone.") }
            return
        }
        _ui.update { it.copy(recording = true, recordSeconds = 0, error = null) }
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            var sec = 0
            while (isActive) {
                delay(1_000)
                sec++
                _ui.update { it.copy(recordSeconds = sec) }
                if (VoiceNote.shouldAutoStop(sec)) {
                    stopVoiceNote()
                    break
                }
            }
        }
    }

    /** "■ Stop & Transcribe" (also the 115 s auto-stop and the app going to the background). */
    fun stopVoiceNote() {
        if (!_ui.value.recording) return
        timerJob?.cancel()
        timerJob = null
        val seconds = _ui.value.recordSeconds
        val file = noteRecorder.stop()
        _ui.update { it.copy(recording = false, recordSeconds = 0) }
        if (file == null || seconds < VoiceNote.MIN_SECONDS) {
            file?.delete()
            _ui.update { it.copy(error = "That was too short. Hold the note a little longer.") }
            return
        }
        if (file.length() > VoiceNote.MAX_BYTES) {
            file.delete()
            _ui.update { it.copy(error = "Voice note is too big. Try a shorter one.") }
            return
        }
        _ui.update { it.copy(transcribing = true, error = null) }
        val agentAtStop = _ui.value.agent
        transcribeJob = viewModelScope.launch {
            try {
                val result = bondhu.api.transcribe(file, VoiceNote.CONTENT_TYPE)
                applyTranscript(result.text, agentAtStop)
            } catch (e: CancellationException) {
                throw e
            } catch (e: YantraException) {
                _ui.update { it.copy(error = e.message) }
            } catch (e: Exception) {
                FailureLog.log("STT_UPLOAD_FAILED", e.javaClass.simpleName) // class name only, never audio or text
                _ui.update { it.copy(error = "Could not transcribe. Check the connection and try again.") }
            } finally {
                file.delete() // the recording never stays on the phone
                _ui.update { it.copy(transcribing = false) }
            }
        }
    }

    /** Puts the transcript into the message box, or sends it at once when "Auto-send voice" is ON. */
    private fun applyTranscript(text: String, agentAtStop: Agent) {
        val heard = text.trim()
        if (heard.isEmpty()) {
            _ui.update { it.copy(error = "Didn't catch anything. Tap the mic and try again.") }
            return
        }
        val merged = listOf(_ui.value.input.trim(), heard).filter { it.isNotEmpty() }.joinToString(" ")
        val s = _ui.value
        // Auto-send only into the chat the note was recorded in; if the owner switched agent meanwhile, just fill the box.
        if (s.autoSendVoice && !s.streaming && s.agent == agentAtStop) {
            _ui.update { it.copy(input = "") }
            send(merged, fromMic = true)
        } else {
            _ui.update { it.copy(input = merged) }
        }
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
        if (_ui.value.recording) stopVoiceNote() // ON_STOP: stop recording and transcribe what was said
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
        sessionsJob?.cancel()
        historyJob?.cancel()
        timerJob?.cancel()
        transcribeJob?.cancel()
        noteRecorder.discard()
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
        const val SESSION_PAGE = 20
        const val MESSAGE_PAGE = 50
    }
}
