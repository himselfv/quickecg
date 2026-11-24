package quickecg.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import quickecg.R

@Composable
fun NavigationDrawer(
    currentScreen: String,
    onNavigate: (String) -> Unit,
    onExit: () -> Unit
) {
    ModalDrawerSheet(
        modifier = Modifier.width(250.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(16.dp)
        ) {
            Text(
                stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(vertical = 16.dp)
            )

            HorizontalDivider()

            Spacer(modifier = Modifier.height(8.dp))

            DrawerItem(
                text = "Capture",
                selected = currentScreen == "capture",
                onClick = { onNavigate("capture") }
            )

            DrawerItem(
                text = "History",
                selected = currentScreen == "records" || currentScreen == "recording_view",
                onClick = { onNavigate("records") }
            )

            DrawerItem(
                text = "Settings",
                selected = currentScreen == "settings",
                onClick = { onNavigate("settings") }
            )

            Spacer(modifier = Modifier.weight(1f))

            HorizontalDivider()

            DrawerItem(
                text = "Exit",
                selected = false,
                onClick = onExit
            )
        }
    }
}

@Composable
private fun DrawerItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val backgroundColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }

    val textColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = textColor,
        modifier = Modifier
            .fillMaxWidth()
            .background(backgroundColor)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 16.dp)
    )
}
