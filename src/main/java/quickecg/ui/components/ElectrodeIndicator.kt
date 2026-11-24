package quickecg.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import quickecg.processing.Utils

@Composable
fun ElectrodeStatusRow(status: Utils.ElectrodeAnalysis?, channelCount: Int) {
    when (channelCount) {
        1 -> {
            val ch = status?.channels?.getOrNull(0)
            LeadStatusChip("Lead A", ch)
        }
        2 -> {
            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                LeadStatusChip("Lead A", status?.channels?.getOrNull(0))
                LeadStatusChip("Lead B", status?.channels?.getOrNull(1))
                if (status?.allConnected == true) {
                    Text("All 3 stable", style = MaterialTheme.typography.labelMedium, color = Color.Green)
                }
            }
        }
    }
}

@Composable
fun LeadStatusChip(label: String, status: Utils.ChannelAnalysis?) {
    val stateText = when (status?.state) {
        Utils.ElectrodeState.CONNECTED -> "Connected"
        Utils.ElectrodeState.UNSTABLE -> "Unstable"
        Utils.ElectrodeState.DISCONNECTED -> "Disconnected"
        null -> "Waiting..."
    }
    val dotColor = when (status?.state) {
        Utils.ElectrodeState.CONNECTED -> Color(0xFF4CAF50)
        Utils.ElectrodeState.UNSTABLE -> Color(0xFFFFC107)
        else -> Color(0xFFD32F2F)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Box(modifier = Modifier.size(10.dp)
            .background(dotColor, androidx.compose.foundation.shape.CircleShape))
        Spacer(modifier = Modifier.size(4.dp))
        Text("$label: $stateText", style = MaterialTheme.typography.bodySmall, color = dotColor)
    }
}
