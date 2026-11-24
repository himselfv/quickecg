package quickecg.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import quickecg.processing.Utils

/**
 * A compact lead-state indicator for use inside a [SlidingSwitch].
 *
 * When the device is connected (electrodeStatus != null) shows a colored dot alongside the label,
 * using the electrode state color (green/amber/red).
 * When disconnected, the active (selected) side shows white text, inactive shows gray.
 *
 * @param modeLabel Human-readable label ("1-lead", "6-lead", etc.).
 * @param electrodeStatus Live electrode analysis from the BLE stack; null when disconnected.
 * @param channelCount Number of channels for the current mode (1 or 2).
 * @param isSelected Whether this side is currently the active/selected one (matches the slider caret position).
 */
@Composable
fun LeadStateIndicator(
    modeLabel: String,
    electrodeStatus: Utils.ElectrodeAnalysis?,
    channelCount: Int,
    isSelected: Boolean,
) {
    val stateColor = computeLeadStateColor(electrodeStatus, channelCount)
    val isConnected = electrodeStatus != null
    val colors = MaterialTheme.colorScheme

    val textAndDotColor = when {
        // Connected: always show electrode state color with dot
        isConnected -> stateColor
        // Disconnected: active side gets onPrimary (white), inactive gets onSurfaceVariant (gray)
        isSelected -> colors.onPrimary
        else -> colors.onSurfaceVariant
    }

    if (isConnected) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(10.dp)
                    .background(textAndDotColor, androidx.compose.foundation.shape.CircleShape)
            )
            Spacer(modifier = Modifier.size(4.dp))
            Text(
                text = modeLabel,
                style = MaterialTheme.typography.bodySmall,
                color = textAndDotColor,
            )
        }
    } else {
        Text(
            text = modeLabel,
            style = MaterialTheme.typography.bodySmall,
            color = textAndDotColor,
        )
    }
}

/**
 * Derive a single color reflecting the overall connection state for the given mode.
 *
 * - Disconnected / no data → neutral gray
 * - All connected → green
 * - Any unstable → amber
 * - Any disconnected → red
 */
fun computeLeadStateColor(
    status: Utils.ElectrodeAnalysis?,
    channelCount: Int,
): Color {
    if (status == null) return Color.Gray

    // Collect the worst state across all channels for this mode.
    val worst = (0 until channelCount).mapNotNull { status.channels?.getOrNull(it)?.state }.maxWithOrNull(
        compareBy {
            when (it) {
                Utils.ElectrodeState.CONNECTED -> 0
                Utils.ElectrodeState.UNSTABLE -> 1
                else -> 2 // DISCONNECTED and unknown
            }
        }
    )

    return when (worst) {
        Utils.ElectrodeState.CONNECTED -> Color(0xFF4CAF50)  // green
        Utils.ElectrodeState.UNSTABLE -> Color(0xFFFFC107)   // amber
        else -> Color(0xFFD32F2F)                             // red
    }
}
