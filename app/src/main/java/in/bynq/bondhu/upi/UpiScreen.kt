package `in`.bynq.bondhu.upi

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.ui.SectionCard
import `in`.bynq.bondhu.ui.formatInr
import `in`.bynq.bondhu.yantra.UpiSummary
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UpiUi(
    val summary: UpiSummary? = null,
    val loading: Boolean = false,
    val queued: Int = 0,
    val syncEnabled: Boolean = false,
    val message: String? = null
)

class UpiViewModel(app: Application) : AndroidViewModel(app) {
    private val bondhu = app as BondhuApp
    private val _ui = MutableStateFlow(UpiUi())
    val ui: StateFlow<UpiUi> = _ui

    fun refresh() {
        if (_ui.value.loading) return
        _ui.update { it.copy(loading = true, message = null, syncEnabled = bondhu.configStore.current().upiSyncEnabled) }
        viewModelScope.launch {
            val queued = withContext(Dispatchers.IO) { bondhu.upiOutbox.count() }
            try {
                val s = bondhu.api.upiSummary()
                _ui.update { it.copy(summary = s, loading = false, queued = queued) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, queued = queued, message = (e as? YantraException)?.message ?: "Could not load the ledger.") }
            }
        }
    }

    fun syncNow() {
        UpiSync.enqueue(getApplication(), now = true)
        _ui.update { it.copy(message = "Sync started. Pull Refresh in a few seconds.") }
    }
}

/** UPI Ledger card: today + month in/out from the server, recent events, local queue size. */
@Composable
fun UpiScreen(vm: UpiViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("UPI Ledger") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.refresh() }, enabled = !ui.loading) { Text(if (ui.loading) "Loading…" else "Refresh") }
                OutlinedButton(onClick = { vm.syncNow() }) { Text("Sync now") }
            }
            Text(
                "UPI Sync: ${if (ui.syncEnabled) "ON" else "OFF (turn on in Settings)"} · waiting on phone: ${ui.queued}",
                style = MaterialTheme.typography.bodySmall
            )
            ui.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            ui.summary?.let { s ->
                TotalsRow("Today (IST)", s.today.credit, s.today.debit)
                TotalsRow("This month", s.month.credit, s.month.debit)
            }
        }
        ui.summary?.let { s ->
            SectionCard("Recent (${s.recent.size})") {
                if (s.recent.isEmpty()) Text("No events yet.", style = MaterialTheme.typography.bodySmall)
                s.recent.forEach { e ->
                    val sign = when (e.direction) { "credit" -> "+"; "debit" -> "−"; else -> "?" }
                    val color = when (e.direction) { "credit" -> Color(0xFF2E7D32); "debit" -> Color(0xFFC62828); else -> Color.Unspecified }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(e.party.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
                            Text("${e.app} · ${e.eventTs.take(16).replace('T', ' ')}", style = MaterialTheme.typography.labelSmall)
                        }
                        Text("$sign${formatInr(e.amountInr)}", color = color, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun TotalsRow(label: String, credit: Double, debit: Double) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text("In ${formatInr(credit)}", color = Color(0xFF2E7D32), style = MaterialTheme.typography.bodyMedium)
        Text("   Out ${formatInr(debit)}", color = Color(0xFFC62828), style = MaterialTheme.typography.bodyMedium)
    }
}
