package `in`.bynq.bondhu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** A titled card used by every screen. */
@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

enum class PillTone { GOOD, WARN, BAD, NEUTRAL }

@Composable
fun StatusPill(text: String, tone: PillTone) {
    val color = when (tone) {
        PillTone.GOOD -> Color(0xFF2E7D32)
        PillTone.WARN -> Color(0xFFEF6C00)
        PillTone.BAD -> Color(0xFFC62828)
        PillTone.NEUTRAL -> Color(0xFF757575)
    }
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(color, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

/** "₹1,234.50" in Indian digit grouping. */
fun formatInr(amount: Double): String {
    val nf = java.text.NumberFormat.getNumberInstance(java.util.Locale("en", "IN"))
    nf.minimumFractionDigits = 0
    nf.maximumFractionDigits = 2
    return "₹" + nf.format(amount)
}
