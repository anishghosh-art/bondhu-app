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
fun OpsScreen(vm: OpsViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val token by vm.approvalToken.collectAsStateWithLifecycle()

    // Stream only while this tab is on screen; stops when the app goes to the background.
    LifecycleStartEffect(Unit) {
        vm.startOps()
        onStopOrDispose { vm.stopOps() }
    }
    LaunchedEffect(Unit) { vm.refreshHolds() }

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
    }

    token?.let { ApprovalTokenDialog(it) { vm.dismissToken() } }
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
