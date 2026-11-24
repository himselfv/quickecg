package quickecg.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties

/** Shown on first launch (must be accepted) and in Settings → About. Keep in sync with README.md. */
const val DISCLAIMER_HEADLINE =
    "An ECG from this app can give you a reason to worry. It can never give you a reason not to."
const val DISCLAIMER_TEXT =
    "This is an unofficial hobby app, not a medical device. It is not certified or clinically " +
    "validated, and it may contain bugs. It has no connection to AliveCor or any other device maker.\n\n" +
    "What you see may not be your real heart signal: processing errors can hide real abnormalities " +
    "or create false ones. The heart rate shown is a rough estimate.\n\n" +
    "If you have symptoms (chest pain, shortness of breath, fainting, palpitations), seek medical " +
    "help regardless of what this app shows. In an emergency, call emergency services.\n\n" +
    "Never make medical decisions based on this app."

@Composable
fun DisclaimerDialog(onAccept: () -> Unit, onExit: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Not a medical device") },
        text = { DisclaimerContent(Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onAccept) { Text("I understand") } },
        dismissButton = { TextButton(onClick = onExit) { Text("Exit") } },
    )
}

@Composable
fun DisclaimerContent(modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(DISCLAIMER_HEADLINE, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        Text("\n" + DISCLAIMER_TEXT, style = MaterialTheme.typography.bodyMedium)
    }
}
