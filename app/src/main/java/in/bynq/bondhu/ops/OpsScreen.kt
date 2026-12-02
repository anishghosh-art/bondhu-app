package `in`.bynq.bondhu.ops

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.fillMaxWidth
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.ui.TimeFormat
import `in`.bynq.bondhu.whatsapp.WaMessage
import `in`.bynq.bondhu.whatsapp.WhatsAppInbox
import `in`.bynq.bondhu.yantra.SocialPending
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.bynq.bondhu.ui.PillTone
import `in`.bynq.bondhu.ui.SectionCard
import `in`.bynq.bondhu.ui.StatusPill
import `in`.bynq.bondhu.yantra.OpsSnapshot

/** Ops monitor (live meters) + pending Policy HOLD approvals. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpsScreen(
    onReadAloud: (String) -> Unit = {},
    onDraft: (WaMessage) -> Unit = {},
    vm: OpsViewModel = viewModel()
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val token by vm.approvalToken.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as BondhuApp
    val config by app.configStore.config.collectAsStateWithLifecycle()
    val waMessages by WhatsAppInbox.messages.collectAsStateWithLifecycle()
    var rejectTarget by remember { mutableStateOf<SocialPending?>(null) }
    var approveTarget by remember { mutableStateOf<SocialPending?>(null) }
    var replyTarget by remember { mutableStateOf<WaMessage?>(null) }
    var digestOpen by remember { mutableStateOf(false) }

    // Stream only while this tab is on screen; stops when the app goes to the background.
    LifecycleStartEffect(Unit) {
        vm.startOps()
        onStopOrDispose { vm.stopOps() }
    }
    LaunchedEffect(Unit) {
        vm.refreshHolds()
        vm.refreshSocial()
        vm.refreshDigest()
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("Live ops") {
            StatusPill(if (ui.opsLive) "Live" else "Not connected", if (ui.opsLive) PillTone.GOOD else PillTone.NEUTRAL)
            ui.opsError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            ui.ops?.let { OpsStrip(it) }
        }

        SectionCard("Pending Policy HOLDs (${ui.holds.size})") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.refreshHolds() }, enabled = !ui.loadingHolds) {
                    Text(if (ui.loadingHolds) "Loading…" else "Refresh")
                }
            }
            ui.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (ui.holds.isEmpty() && !ui.loadingHolds) Text("Nothing waiting.", style = MaterialTheme.typography.bodySmall)
            ui.holds.forEach { h ->
                SectionCard("${h.channel.ifBlank { "hold" }} · ${h.circle.ifBlank { "—" }}") {
                    Text(h.createdAt, style = MaterialTheme.typography.labelSmall)
                    if (h.reasons.isNotEmpty()) Text("Why: " + h.reasons.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    Text(h.text, style = MaterialTheme.typography.bodyMedium)
                    if (!h.overrideAllowed) Text("Server marks this as not overridable; approving may be refused.", style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.approve(h.id) }, enabled = ui.busyHoldId == null) { Text("Approve") }
                        OutlinedButton(onClick = { vm.reject(h.id) }, enabled = ui.busyHoldId == null) { Text("Reject") }
                    }
                }
            }
        }

        SocialVaultSection(ui, onRefresh = { vm.refreshSocial() }, onApprove = { approveTarget = it }, onReject = { rejectTarget = it })

        SectionCard("Quiet Digest (P2) — ${ui.digest.size}") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { digestOpen = !digestOpen }) { Text(if (digestOpen) "Hide" else "Show") }
                OutlinedButton(onClick = { vm.refreshDigest() }, enabled = !ui.loadingDigest) { Text(if (ui.loadingDigest) "Loading…" else "Refresh") }
            }
            ui.digestError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (digestOpen) {
                if (ui.digest.isEmpty() && ui.digestLoaded) Text("Nothing in the quiet digest.", style = MaterialTheme.typography.bodySmall)
                ui.digest.forEach { e ->
                    Column {
                        Text("${e.source.ifBlank { "system" }} · ${e.ts}", style = MaterialTheme.typography.labelSmall)
                        Text(e.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (config.whatsappAssistEnabled) {
            MessagesCard(waMessages, onReadAloud = onReadAloud, onDraft = onDraft, onReply = { replyTarget = it })
        }
    }

    approveTarget?.let { target ->
        // One accidental tap could publish at once, so approving needs a second, explicit tap.
        AlertDialog(
            onDismissRequest = { approveTarget = null },
            title = { Text("Approve and publish?") },
            text = { Text("${target.accountId} · ${target.action}\n\n${target.text.take(200)}") },
            confirmButton = { Button(onClick = { vm.approveSocial(target.id); approveTarget = null }) { Text("Approve") } },
            dismissButton = { TextButton(onClick = { approveTarget = null }) { Text("Cancel") } }
        )
    }
    rejectTarget?.let { target ->
        RejectDialog(target, onDismiss = { rejectTarget = null }) { note -> vm.rejectSocial(target.id, note); rejectTarget = null }
    }
    replyTarget?.let { target ->
        ReplyDialog(target, onDismiss = { replyTarget = null }) { text ->
            // The owner reviewed the text and tapped Send: only now is the cached RemoteInput fired.
            val sent = WhatsAppInbox.sendReply(context, target.id, text)
            replyTarget = null
            if (!sent) android.widget.Toast.makeText(context, "Could not send. Reply in WhatsApp instead.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    token?.let { ApprovalTokenDialog(it) { vm.dismissToken() } }
}

@Composable
private fun SocialVaultSection(ui: OpsUi, onRefresh: () -> Unit, onApprove: (SocialPending) -> Unit, onReject: (SocialPending) -> Unit) {
    SectionCard("Social Vault Approvals (${ui.social.size})") {
        OutlinedButton(onClick = onRefresh, enabled = !ui.loadingSocial) { Text(if (ui.loadingSocial) "Loading…" else "Refresh") }
        ui.socialMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (ui.social.isEmpty() && !ui.loadingSocial) Text("Nothing waiting.", style = MaterialTheme.typography.bodySmall)
        ui.social.forEach { p ->
            SectionCard("${p.accountId.ifBlank { "account" }} · ${p.action.ifBlank { "action" }}") {
                Text("By ${p.actor.ifBlank { "?" }} · risk ${p.risk.ifBlank { "?" }}", style = MaterialTheme.typography.labelSmall)
                p.runAt?.let { Text("Runs: " + TimeFormat.absolute(it.toDouble()), style = MaterialTheme.typography.labelSmall) }
                    ?: Text("Runs as soon as you approve.", style = MaterialTheme.typography.labelSmall)
                if (p.reason.isNotBlank()) Text("Why: ${p.reason}", style = MaterialTheme.typography.bodySmall)
                if (p.text.isNotBlank()) Text(p.text, style = MaterialTheme.typography.bodyMedium)
                if (p.imageUrl != null) Text("Image attached", style = MaterialTheme.typography.labelSmall)
                if (p.carouselCount > 0) Text("Carousel: ${p.carouselCount} items", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onApprove(p) }, enabled = ui.busySocialId == null) {
                        Text(if (ui.busySocialId == p.id) "Working…" else "Approve")
                    }
                    OutlinedButton(onClick = { onReject(p) }, enabled = ui.busySocialId == null) { Text("Reject") }
                }
            }
        }
    }
}

@Composable
private fun RejectDialog(p: SocialPending, onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reject this request?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${p.accountId} · ${p.action}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = note, onValueChange = { note = it.take(500) }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { Button(onClick = { onConfirm(note.ifBlank { null }) }) { Text("Reject") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** WhatsApp Assist: the notifications currently on screen, with three owner-controlled buttons each. */
@Composable
private fun MessagesCard(
    messages: List<WaMessage>,
    onReadAloud: (String) -> Unit,
    onDraft: (WaMessage) -> Unit,
    onReply: (WaMessage) -> Unit
) {
    SectionCard("Messages (WhatsApp) — ${messages.size}") {
        if (messages.isEmpty()) Text("No WhatsApp notifications right now.", style = MaterialTheme.typography.bodySmall)
        messages.forEach { m ->
            SectionCard(m.sender.ifBlank { "WhatsApp" }) {
                Text(m.text, style = MaterialTheme.typography.bodyMedium)
                if (!m.draft.isNullOrBlank()) Text("Draft ready: tap Send Reply to review it.", style = MaterialTheme.typography.labelSmall)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onReadAloud("${m.sender}. ${m.text}") }) { Text("Read Aloud") }
                    OutlinedButton(onClick = { onDraft(m) }) { Text("Draft with Bondhu") }
                    Button(onClick = { onReply(m) }, enabled = m.canReply) { Text("Send Reply") }
                }
                if (!m.canReply) Text("This notification has no reply button (answer in WhatsApp).", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** The reply is shown here, editable, and only leaves the phone when the owner taps Send. */
@Composable
private fun ReplyDialog(m: WaMessage, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember(m.id) { mutableStateOf(m.draft.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reply to ${m.sender.ifBlank { "WhatsApp" }}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(m.text, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = text, onValueChange = { text = it.take(1000) }, label = { Text("Your reply") }, modifier = Modifier.fillMaxWidth())
                Text("Nothing is sent until you tap Send.", style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { Button(onClick = { onSend(text) }, enabled = text.isNotBlank()) { Text("Send") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpsStrip(s: OpsSnapshot) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        fun tone(p: Double?) = when {
            p == null -> PillTone.NEUTRAL
            p >= 90 -> PillTone.BAD
            p >= 75 -> PillTone.WARN
            else -> PillTone.GOOD
        }
        StatusPill("RAM ${s.ramPct?.let { "%.0f%%".format(it) } ?: "?"}", tone(s.ramPct))
        s.cpuPct?.let { StatusPill("CPU ${"%.0f%%".format(it)}", tone(it)) }
        StatusPill("VRAM ${s.vramPct?.let { "%.0f%%".format(it) } ?: "?"}", tone(s.vramPct))
        StatusPill("Premiere: ${s.premiere ?: "?"}", PillTone.NEUTRAL)
        StatusPill("Queue ${s.queueRunning ?: "?"} running / ${s.queueQueued ?: "?"} queued", PillTone.NEUTRAL)
        StatusPill("Holds ${s.pendingHolds ?: "?"}", if ((s.pendingHolds ?: 0) > 0) PillTone.WARN else PillTone.GOOD)
    }
}

/**
 * Shows the one-time approval token. Copy works ONCE, the clip is marked sensitive (Android 13+
 * hides it from the clipboard preview), screenshots are blocked while the dialog is open, and the
 * token is dropped from memory as soon as the dialog closes.
 */
@Composable
private fun ApprovalTokenDialog(token: String, onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val onDismiss = { clearApprovalClip(context); onDismissRequest() }

    AlertDialog(
        onDismissRequest = onDismiss,
        // FLAG_SECURE on the dialog's own window: no screenshots / screen recording / recents preview.
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("One-time approval token") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Copy it now. It is not stored anywhere and disappears when you close this.", style = MaterialTheme.typography.bodySmall)
                DisableSelection { Text(token, fontFamily = FontFamily.Monospace) }
            }
        },
        confirmButton = {
            Button(onClick = { copySensitive(context, token); copied = true }, enabled = !copied) {
                Text(if (copied) "Copied" else "Copy once")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

/** Removes the approval token from the clipboard, but only if it is still OUR clip (never clears the user's own copy). */
private fun clearApprovalClip(context: Context) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    if (cm.primaryClipDescription?.label == CLIP_LABEL) {
        cm.clearPrimaryClip()
    }
}

private const val CLIP_LABEL = "approval"

private fun copySensitive(context: Context, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(CLIP_LABEL, value)
    val extras = PersistableBundle()
    if (Build.VERSION.SDK_INT >= 33) extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    else extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
    clip.description.extras = extras
    cm.setPrimaryClip(clip)
    // Best effort: also wipe it after 45 s even if the user never closes the dialog.
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ clearApprovalClip(context.applicationContext) }, 45_000)
}
