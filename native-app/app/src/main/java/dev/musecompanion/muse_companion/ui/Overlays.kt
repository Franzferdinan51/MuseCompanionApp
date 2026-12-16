package dev.musecompanion.muse_companion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.service.ApprovalChoice

/**
 * The global approval prompt: gateway `prompt` messages surface here
 * when the app is in the foreground (a high-priority notification
 * covers the background case). Choices mirror the Flutter build:
 * allow once / always allow / deny.
 */
@Composable
fun ApprovalOverlay(app: MuseNativeApp) {
    val pending by app.approvals.pending.collectAsState()
    val request = pending ?: return
    AlertDialog(
        onDismissRequest = { app.approvals.answer(ApprovalChoice.DENY) },
        title = { Text(request.title.ifEmpty { "Approval requested" }) },
        text = { Text(request.text) },
        confirmButton = {
            Button(onClick = { app.approvals.answer(ApprovalChoice.ONCE) }) {
                Text("Allow once")
            }
        },
        dismissButton = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (request.toolName != null) {
                    TextButton(onClick = { app.approvals.answer(ApprovalChoice.ALWAYS) }) {
                        Text("Always allow")
                    }
                }
                TextButton(onClick = { app.approvals.answer(ApprovalChoice.DENY) }) {
                    Text("Deny")
                }
            }
        },
    )
}
