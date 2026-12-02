package `in`.bynq.bondhu.yantra

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.bynq.bondhu.bench.FailureLog
import `in`.bynq.bondhu.ui.PillTone
import `in`.bynq.bondhu.ui.SectionCard
import `in`.bynq.bondhu.ui.StatusPill
import `in`.bynq.bondhu.upi.UpiNotificationListener
import `in`.bynq.bondhu.voice.SttEngine

/** Yantra Settings: server URLs, token, Cloudflare Access service token, Test Connection, UPI Sync. */
@Composable
fun YantraSettingsScreen(vm: YantraSettingsViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshAccess() }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("Yantra server") {
            Text(
                "Typed here, stored only on this phone (encrypted). Nothing is built into the app.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = ui.form.primaryUrl, onValueChange = { v -> vm.edit { it.copy(primaryUrl = v) } },
                label = { Text("Primary URL (Tailscale, https://…)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = ui.form.backupUrl, onValueChange = { v -> vm.edit { it.copy(backupUrl = v) } },
                label = { Text("Backup URL (Cloudflare, https://…)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
            )
            SecretField("YANTRA_UI_TOKEN", ui.form.token) { v -> vm.edit { it.copy(token = v) } }
            Text("Cloudflare Access (sent only to the Backup URL):", style = MaterialTheme.typography.bodySmall)
            SecretField("CF-Access-Client-Id", ui.form.cfClientId) { v -> vm.edit { it.copy(cfClientId = v) } }
            SecretField("CF-Access-Client-Secret", ui.form.cfClientSecret) { v -> vm.edit { it.copy(cfClientSecret = v) } }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.save() }) { Text("Save") }
                Button(onClick = { vm.testConnection() }, enabled = !ui.testing) {
                    Text(if (ui.testing) "Testing…" else "Test Connection")
                }
            }
            ui.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            ui.primaryProbe?.let { ProbeRow("Primary", it) }
            ui.backupProbe?.let { ProbeRow("Backup", it) }
        }

        `in`.bynq.bondhu.voice.AgentVoicesCard()

        SectionCard("UPI Sync (off by default)") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Read GPay / PhonePe / Paytm / BHIM / bank payment notifications and send them to your Yantra ledger.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
                )
                Switch(checked = ui.upiSyncEnabled, onCheckedChange = { vm.setUpiSync(it) })
            }
            if (ui.upiSyncEnabled) {
                StatusPill(
                    if (ui.notificationAccess) "Notification access: granted" else "Notification access: NOT granted",
                    if (ui.notificationAccess) PillTone.GOOD else PillTone.WARN
                )
            }
        }

        SectionCard("Voice input") {
            Text("STT Engine", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Server records a voice note and sends it to your Yantra server for the best Bangla + English text. " +
                    "On-Device uses Android's own recognizer: quick, works offline, saves your Gemini free quota.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SttEngine.entries.forEach { e ->
                    FilterChip(selected = ui.sttEngine == e, onClick = { vm.setSttEngine(e) }, label = { Text(e.label) })
                }
            }
        }

        SectionCard("WhatsApp Assist (OFF by default)") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Show your WhatsApp / WhatsApp Business notifications in the Ops tab so you can have them read aloud, " +
                        "ask Bondhu for a draft reply, and send it with one tap. BonDhu never replies by itself, and message " +
                        "text stays in memory only.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
                )
                Switch(checked = ui.whatsappAssistEnabled, onCheckedChange = { vm.setWhatsappAssist(it) })
            }
            if (ui.whatsappAssistEnabled) {
                StatusPill(
                    if (ui.notificationAccess) "Notification access: granted" else "Notification access: NOT granted (see setup below)",
                    if (ui.notificationAccess) PillTone.GOOD else PillTone.WARN
                )
            }
        }

        SectionCard("Android 13+ sideload setup") {
            Text(
                "Apps installed from an APK (not Play Store) need one extra step before Android lets them read notifications:",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "1. Open App info → tap ⋮ (3 dots, top right) → \"Allow restricted settings\" (Vivo: may be under Permissions).\n" +
                    "2. Open Notification access → BonDhu → Allow.\n" +
                    "Turn UPI Sync or WhatsApp Assist ON above first, otherwise BonDhu will not appear in that list.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { openAppInfo(context) }) { Text("1. App info") }
                OutlinedButton(onClick = { openListenerSettings(context) }) { Text("2. Notification access") }
            }
        }
    }
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ProbeRow(name: String, r: ProbeResult) {
    val (text, tone) = when {
        r.health == ProbeStatus.NOT_SET -> "$name: not set" to PillTone.NEUTRAL
        r.ok -> "${r.transport.label} OK" to PillTone.GOOD
        r.health == ProbeStatus.UNREACHABLE -> "$name: Unreachable" to PillTone.BAD
        r.auth == ProbeStatus.AUTH_ERROR || r.health == ProbeStatus.AUTH_ERROR -> "$name: Auth Error" to PillTone.BAD
        r.auth == ProbeStatus.FORBIDDEN || r.health == ProbeStatus.FORBIDDEN -> "$name: Forbidden (host not allowed?)" to PillTone.BAD
        else -> "$name: Server error" to PillTone.WARN
    }
    StatusPill(text, tone)
}

private fun openAppInfo(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        FailureLog.logError("OPEN_APP_INFO_FAILED", e)
    }
}

private fun openListenerSettings(context: Context) {
    // Android 11+: jump straight to BonDhu's own switch; older phones / some skins: the general list.
    val detail = if (Build.VERSION.SDK_INT >= 30) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            UpiNotificationListener.component(context).flattenToString()
        )
    } else null
    val general = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    for (intent in listOfNotNull(detail, general)) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
            // try the next one
        }
    }
    FailureLog.log("OPEN_LISTENER_SETTINGS_FAILED", "no settings screen found")
}
