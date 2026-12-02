package `in`.bynq.bondhu.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.bynq.bondhu.ui.SectionCard

/** Settings section: which installed voice each agent uses, with preview and override. */
@Composable
fun AgentVoicesCard(vm: AgentVoicesViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // After the user installs voice data in Android settings and comes back, re-read the voices.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    SectionCard("Agent Voices") {
        Text(
            "Each agent speaks with its own voice, pitch and speed. Android does not say which voice is male or female, " +
                "so the gender shown is a best guess from the voice name. Tap Change to try the next installed voice.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = ui.localeTag == "bn-IN", onClick = { vm.setLocale("bn-IN") }, label = { Text("বাংলা bn-IN") })
            FilterChip(selected = ui.localeTag == "en-IN", onClick = { vm.setLocale("en-IN") }, label = { Text("English en-IN") })
        }
        if (!ui.ready) {
            Text("Text-to-speech is not ready on this phone.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text(
                if (ui.voices.isEmpty()) "No ${ui.localeTag} voice installed." else
                    "Installed ${ui.localeTag} voices: " + ui.voices.joinToString(", ") { it.label() },
                style = MaterialTheme.typography.bodySmall
            )
            ui.rows.forEach { row ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${row.profile.label} · wants ${row.profile.gender.name.lowercase()}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                (row.voice?.label() ?: "engine default voice") +
                                    (if (row.overridden) " · your choice" else " · auto") +
                                    (if (!row.genderMatched && row.voice != null) " · no ${row.profile.gender.name.lowercase()} voice found" else ""),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        OutlinedButton(onClick = { vm.preview(row.profile) }) { Text("Play") }
                        OutlinedButton(onClick = { vm.cycleVoice(row.profile) }, enabled = ui.voices.isNotEmpty()) { Text("Change") }
                        if (row.overridden) TextButton(onClick = { vm.resetToAuto(row.profile) }) { Text("Auto") }
                    }
                }
            }
            if (ui.suggestMoreBengaliVoices) {
                Text(
                    "Only one Bengali (bn-IN) voice is installed, so every agent shares it (they still differ in pitch and speed). " +
                        "Install more Bengali voice data to get a male voice for Sutra, Bondhu and Bodhi.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            OutlinedButton(onClick = { VoiceCatalog.openVoiceDataSettings(context) }) { Text("Open voice data settings") }
        }
    }
}
