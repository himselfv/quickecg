package quickecg.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * A two-state sliding switch with a floating background caret.
 *
 * By default it renders text labels from [options]. When [leftContent] or [rightContent] are
 * supplied the switch still keeps the two clickable halves but renders the passed composables
 * instead of the text — this is used to embed live lead-state indicators alongside the labels.
 *
 * @param options Pair of label strings shown when neither custom content lambda is set.
 * @param isRightSelected Which side is currently active (false = left, true = right).
 * @param onSelectionChanged Callback invoked with the new selection on tap.
 * @param enabled Whether the switch accepts taps (dims out when false).
 * @param leftContent Optional composable for the left half. When null, [options].first is shown.
 * @param rightContent Optional composable for the right half. When null, [options].second is shown.
 */
@Composable
fun SlidingSwitch(
    options: Pair<String, String>,
    isRightSelected: Boolean,
    onSelectionChanged: (Boolean) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    leftContent: (@Composable () -> Unit)? = null,
    rightContent: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(24.dp)

    val colors = MaterialTheme.colorScheme
    val trackColor = if (enabled) colors.primaryContainer else colors.surfaceVariant
    val sliderColor = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.38f)
    val offLabelColor = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.5f)
    var onLabelColor = if (enabled) colors.onPrimary else colors.onPrimary.copy(alpha = 0.5f)


    // BoxWithConstraints is needed to precisely calculate the width of the floating background
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp) // Button height
            .clip(shape)
            .background(trackColor) // Container bg
            .padding(4.dp) // Floating background padding
    ) {
        val containerWidth = maxWidth
        val itemWidth = containerWidth / 2

        // Sliding animation (left/right)
        val targetOffset = if (isRightSelected) itemWidth else 0.dp
        val animatedOffset by animateDpAsState(
            targetValue = targetOffset,
            animationSpec = tween(durationMillis = 250), // Sliding speed (left/right)
            label = "SwitchAnimation"
        )

        // 1. Sliding bg (caret)
        Box(
            modifier = Modifier
                .offset(x = animatedOffset)
                .width(itemWidth)
                .fillMaxHeight()
                .clip(shape)
                .background(sliderColor) // Active button color
        )

        // 2. Interactive text areas
        Row(modifier = Modifier.fillMaxSize()) {
            // Left option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null // Disable standard ripple because we have our own animation
                    ) { onSelectionChanged(false) },
                contentAlignment = Alignment.Center
            ) {
                if (leftContent != null) {
                    leftContent()
                } else {
                    Text(
                        text = options.first,
                        color = if (!isRightSelected) onLabelColor else offLabelColor,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Right option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelectionChanged(true) },
                contentAlignment = Alignment.Center
            ) {
                if (rightContent != null) {
                    rightContent()
                } else {
                    Text(
                        text = options.second,
                        color = if (isRightSelected) onLabelColor else offLabelColor,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
