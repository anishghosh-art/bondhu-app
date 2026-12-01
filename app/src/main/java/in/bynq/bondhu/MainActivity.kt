package `in`.bynq.bondhu

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import `in`.bynq.bondhu.bench.FailureLog
import `in`.bynq.bondhu.bench.ModelBenchStore
import `in`.bynq.bondhu.bench.ModelsScreen
import `in`.bynq.bondhu.bench.TestScreen
import `in`.bynq.bondhu.chat.VoiceChatScreen
import `in`.bynq.bondhu.ops.OpsScreen
import `in`.bynq.bondhu.upi.UpiScreen
import `in`.bynq.bondhu.update.UpdateScreen
import `in`.bynq.bondhu.yantra.Transport
import `in`.bynq.bondhu.yantra.YantraSettingsScreen
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FailureLog.init(this)
        // Did the last model bench (Diagnostics) die in the middle? Check off the main thread.
        thread { ModelBenchStore.checkLastRunDied(applicationContext) }
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BondhuRoot()
                }
            }
        }
    }
}

private val TABS = listOf("Chat", "Ops", "UPI", "Settings", "Update", "Diagnostics")

@Composable
fun BondhuRoot() {
    val app = LocalContext.current.applicationContext as BondhuApp
    val transport by app.api.transport.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("BonDhu  v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
                Text("বন্ধু — Yantra companion", style = MaterialTheme.typography.bodySmall)
            }
            TransportBadge(transport)
        }
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            TABS.forEachIndexed { index, title ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            when (tab) {
                0 -> VoiceChatScreen()
                1 -> OpsScreen()
                2 -> UpiScreen()
                3 -> YantraSettingsScreen()
                4 -> UpdateScreen()
                else -> DiagnosticsScreen()
            }
        }
    }
}

/** Live road badge: Tailscale (green) / Cloudflare (amber) / Offline (grey). */
@Composable
fun TransportBadge(transport: Transport) {
    val color = when (transport) {
        Transport.PRIMARY -> Color(0xFF2E7D32)
        Transport.BACKUP -> Color(0xFFEF6C00)
        Transport.OFFLINE -> Color(0xFF757575)
    }
    Text(
        transport.label,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .background(color, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

/** The old Bondhu Bench screens, kept intact under one tab. */
@Composable
fun DiagnosticsScreen() {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = sub) {
            listOf("Phone test", "Models").forEachIndexed { i, t ->
                Tab(selected = sub == i, onClick = { sub = i }, text = { Text(t) })
            }
        }
        Spacer(Modifier.padding(2.dp))
        if (sub == 0) TestScreen() else ModelsScreen()
    }
}
