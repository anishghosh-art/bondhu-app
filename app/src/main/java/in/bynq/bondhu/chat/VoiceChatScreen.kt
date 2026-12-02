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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/** Voice & Chat hub: agent chips, language, mic, text box, streamed replies spoken aloud. */
@Composable
fun VoiceChatScreen(vm: VoiceChatViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening()
    }
    fun onMic() {
        if (ui.listening) {
            vm.stopListening()
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) vm.startListening() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    // v0.3.0 gap: the mic and speech kept going in the background. Stop both when the app is no longer in
    // the foreground and when this tab is left.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopMicAndSpeech() }
    DisposableEffect(Unit) { onDispose { vm.stopMicAndSpeech() } }

    LaunchedEffect(ui.lines.size) {
        if (ui.lines.isNotEmpty()) listState.animateScrollToItem(ui.lines.lastIndex)
    }

    Column(modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Agent.entries.forEach { a ->
                FilterChip(selected = ui.agent == a, onClick = { vm.selectAgent(a) }, enabled = !ui.streaming, label = { Text(a.label) })
            }
            TextButton(onClick = { vm.newChat() }) { Text("New Chat") }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
            items(ui.lines) { line -> Bubble(line) }
        }

        ui.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp)) }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ui.speaking) OutlinedButton(onClick = { vm.stopSpeaking() }) { Text("Stop") }
            else OutlinedButton(onClick = { vm.replay() }, enabled = ui.lastReply != null) { Text("Replay") }
            if (ui.streaming) OutlinedButton(onClick = { vm.stopStreaming() }) { Text("Cancel") }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (ui.listening) {
                // Explicit red pill: the mic stays open through pauses until THIS is tapped.
                Button(
                    onClick = { onMic() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White)
                ) { Text("■ Stop / Done") }
            } else {
                Button(onClick = { onMic() }) { Text("🎤") }
            }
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

@Composable
private fun Bubble(line: ChatLine) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = if (line.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Text(
            line.text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    if (line.fromUser) MaterialTheme.colorScheme.primaryContainer else Color(0x14000000),
                    RoundedCornerShape(12.dp)
                )
                .padding(10.dp)
        )
    }
}
