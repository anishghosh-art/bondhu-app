package `in`.bynq.bondhu.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bynq.bondhu.ui.PillTone
import `in`.bynq.bondhu.ui.StatusPill
import `in`.bynq.bondhu.ui.TimeFormat
import `in`.bynq.bondhu.yantra.SessionSummary

/**
 * Left drawer: the 4 agents, "New Chat", and the selected agent's shared session history (Telegram + app + CLI)
 * from the server, with source pills, a preview, a relative time and "Load more".
 */
@Composable
fun ChatDrawer(
    ui: ChatUi,
    onAgent: (Agent) -> Unit,
    onNewChat: () -> Unit,
    onSession: (SessionSummary) -> Unit,
    onLoadMore: () -> Unit,
    onRefresh: () -> Unit
) {
    ModalDrawerSheet {
        LazyColumn(modifier = Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item { Text("Agents", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp, start = 4.dp)) }
            items(Agent.entries.toList()) { a ->
                NavigationDrawerItem(
                    label = { Text(a.label) },
                    selected = ui.agent == a,
                    onClick = { onAgent(a) }
                )
            }
            item {
                Button(onClick = onNewChat, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("New Chat") }
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${ui.agent.label} chats",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                    )
                    TextButton(onClick = onRefresh, enabled = !ui.sessionsLoading) { Text(if (ui.sessionsLoading) "Loading…" else "Refresh") }
                }
                ui.sessionsError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (ui.sessions.isEmpty() && !ui.sessionsLoading && ui.sessionsError == null) {
                    Text("No chats yet.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
                }
            }
            items(ui.sessions, key = { it.id }) { session -> SessionRow(session, selected = session.id == ui.activeSessionId) { onSession(session) } }
            if (ui.sessionsHasMore) {
                item {
                    TextButton(onClick = onLoadMore, enabled = !ui.sessionsLoading, modifier = Modifier.fillMaxWidth()) {
                        Text(if (ui.sessionsLoading) "Loading…" else "Load more")
                    }
                }
            }
            item { Text("", modifier = Modifier.padding(8.dp)) }
        }
    }
}

@Composable
private fun SessionRow(s: SessionSummary, selected: Boolean, onClick: () -> Unit) {
    val whenText = remember(s.id, s.lastActivity) { TimeFormat.relative(s.lastActivity, System.currentTimeMillis()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(s.sourcePill, if (s.source == "telegram") PillTone.GOOD else if (s.source == "cli") PillTone.NEUTRAL else PillTone.WARN)
            Text(whenText, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            if (s.messageCount > 0) Text("${s.messageCount} msgs", style = MaterialTheme.typography.labelSmall)
        }
        Text(
            s.label,
            style = if (selected) MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary) else MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
