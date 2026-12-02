package `in`.bynq.bondhu.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import `in`.bynq.bondhu.voice.VoiceNote
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Voice & Chat hub: clean bubbles (one per reply), tool/diff logs behind a pill, a red Stop button while a reply is
 * streaming, a voice-note mic (server STT) with a live timer, and a speaker icon inside each assistant bubble.
 * Agent switching, New Chat and session history live in the left drawer (see ChatDrawer).
 */
@Composable
fun VoiceChatScreen(vm: VoiceChatViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    fun startMic() {
        if (vm.usesServerStt()) vm.startVoiceNote() else vm.startListening()
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMic()
    }
    fun onMic() {
        when {
            ui.recording -> vm.stopVoiceNote()
            ui.listening -> vm.stopListening()
            ui.transcribing -> Unit
            else -> {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted) startMic() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    // v0.3.0 gap: the mic and speech kept going in the background. Stop both when the app is no longer in
    // the foreground and when this tab is left. A running voice note is stopped AND transcribed.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopMicAndSpeech() }
    DisposableEffect(Unit) { onDispose { vm.stopMicAndSpeech() } }
    // After an app restart the saved server session has no lines on screen yet: fetch its newest messages.
    LaunchedEffect(Unit) { vm.loadActiveHistory() }

    // Follow the newest bubble, but do NOT jump when older messages are prepended.
    val lastLine = ui.lines.lastOrNull()
    LaunchedEffect(lastLine, ui.lines.isEmpty()) {
        val count = ui.lines.size + (if (ui.hasOlder) 1 else 0)
        if (ui.lines.isNotEmpty()) listState.animateScrollToItem(count - 1)
    }

    var logSheet by remember { mutableStateOf<List<String>?>(null) }

    Column(modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Chat with ${ui.agent.label}", style = MaterialTheme.typography.titleSmall)
            VoiceLang.entries.forEach { l ->
                FilterChip(selected = ui.lang == l, onClick = { vm.selectLang(l) }, label = { Text(l.label) })
            }
            Text("Speak replies", style = MaterialTheme.typography.bodySmall)
            Switch(checked = ui.voiceReplies, onCheckedChange = { vm.setVoiceReplies(it) })
            Text("Auto-send voice", style = MaterialTheme.typography.bodySmall)
            Switch(checked = ui.autoSendVoice, onCheckedChange = { vm.setAutoSendVoice(it) })
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (ui.loadingHistory) item { Text("Loading chat…", style = MaterialTheme.typography.bodySmall) }
            if (ui.hasOlder) {
                item {
                    TextButton(onClick = { vm.loadOlder() }, enabled = !ui.loadingOlder, modifier = Modifier.fillMaxWidth()) {
                        Text(if (ui.loadingOlder) "Loading…" else "Load older messages")
                    }
                }
            }
            items(ui.lines) { line ->
                Bubble(line, onSpeak = { vm.speakLine(line.text) }, onLogs = { logSheet = line.toolLogs })
            }
        }

        ui.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp)) }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ui.speaking) OutlinedButton(onClick = { vm.stopSpeaking() }) { Text("Stop speaking") }
            if (ui.streaming) {
                // Clear red Stop: cancels the stream, which also stops the run on the server.
                Button(
                    onClick = { vm.stopStreaming() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White)
                ) { Text("■ Stop") }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                ui.recording -> Button(
                    onClick = { onMic() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White)
                ) { Text("■ Stop & Transcribe  ${VoiceNote.timerLabel(ui.recordSeconds)}") }
                ui.transcribing -> Button(onClick = {}, enabled = false) { Text("Transcribing…") }
                ui.listening -> Button(
                    onClick = { onMic() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White)
                ) { Text("■ Stop / Done") }
                else -> Button(onClick = { onMic() }) { Text("🎤") }
            }
            if (!ui.recording) {
                OutlinedTextField(
                    value = ui.input, onValueChange = { vm.setInput(it) },
                    placeholder = { Text(if (ui.listening) "Listening… tap Stop when done" else "Message ${ui.agent.label}…") },
                    modifier = Modifier.weight(1f), maxLines = 6
                )
                Button(
                    onClick = { vm.sendInput() },
                    enabled = ui.input.isNotBlank() && !ui.streaming
                ) { Text("Send") }
            }
        }
    }

    logSheet?.let { logs -> ToolLogSheet(logs) { logSheet = null } }
}

/** Material 3 bottom sheet with the monospace, scrollable tool and diff log of one turn. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolLogSheet(logs: List<String>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Tool & diff log (${logs.size})", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Column(modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(logs.joinToString("\n\n———\n\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun Bubble(line: ChatLine, onSpeak: () -> Unit, onLogs: () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = if (line.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    if (line.fromUser) MaterialTheme.colorScheme.primaryContainer else Color(0x14000000),
                    RoundedCornerShape(12.dp)
                )
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!line.fromUser && line.toolLogs.isNotEmpty()) {
                Text(
                    "Tool & diff log (${line.toolLogs.size})",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .background(Color(0x22000000), RoundedCornerShape(10.dp))
                        .clickable(onClick = onLogs)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            Text(line.text, style = MaterialTheme.typography.bodyMedium)
            if (!line.fromUser && line.text.isNotBlank()) {
                // Replay lives here now, not in the bottom bar.
                Text(
                    "🔊",
                    modifier = Modifier.clickable(onClick = onSpeak).padding(top = 2.dp)
                )
            }
        }
    }
}
