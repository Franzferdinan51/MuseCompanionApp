package dev.musecompanion.muse_companion.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.data.ChatMessage
import dev.musecompanion.muse_companion.data.ChatRole
import dev.musecompanion.muse_companion.data.ChatStatus
import kotlinx.coroutines.launch

/**
 * The chat surface: message history (persisted by ChatStore),
 * streaming replies, voice-note button, new-session control. The
 * Muse link protocol has no per-turn cancel and no profiles — the
 * header carries the agent name and the session control only.
 */
@Composable
fun ChatScreen(app: MuseNativeApp) {
    val messages by app.chatHistory.messagesFlow.collectAsState()
    val working by app.link.workingStatus.collectAsState()
    val agentName by app.link.agentNameFlow.collectAsState()
    var input by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, messages.lastOrNull()?.text) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                agentName ?: "Juno",
                color = MuseMist,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { app.newChatSession() }) {
                Icon(Icons.Filled.Add, contentDescription = "New session", tint = MuseMist)
            }
        }
        if (working.isNotEmpty()) {
            Text(
                working,
                style = MaterialTheme.typography.labelMedium,
                color = MuseLavender,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages, key = { it.id }) { message -> ChatBubble(message) }
        }
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message Muse…") },
                maxLines = 4,
            )
            IconButton(
                onClick = {
                    if (recording) {
                        recording = false
                        scope.launch {
                            val wav = app.recorder.stop()
                            if (wav != null) app.sendVoiceNote(wav)
                        }
                    } else {
                        recording = true
                        app.recorder.start()
                    }
                },
            ) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = "Voice note",
                    tint = if (recording) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(
                onClick = {
                    val text = input.trim()
                    if (text.isNotEmpty()) {
                        input = ""
                        app.sendChat(text)
                    }
                },
            ) {
                Icon(Icons.Filled.Send, contentDescription = "Send")
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessage) {
    val isUser = message.role == ChatRole.USER
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.85f)
                .background(
                    if (isUser) MuseIndigo else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(12.dp),
                )
                .padding(10.dp),
        ) {
            if (message.hasImage) {
                val bitmap = remember(message.attachmentBytes) {
                    message.attachmentBytes?.let {
                        BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                    }
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = message.attachmentName,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
            if (message.hasAudio) {
                Text(
                    "🎙 voice note",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (message.text.isNotEmpty()) {
                if (isUser) {
                    Text(
                        text = message.text,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    MarkdownText(
                        text = message.text + if (message.streaming) " …" else "",
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            message.canvasDocId?.let { docId ->
                Text(
                    "Canvas: ${message.canvasTitle ?: docId}" +
                        if (message.canvasUpdated) " (updated)" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MuseLavender,
                )
            }
            when (message.status) {
                ChatStatus.FAILED -> Text(
                    "failed to send${if (message.error.isNotEmpty()) ": ${message.error}" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                ChatStatus.QUEUED -> Text(
                    "queued — will send when the link is back",
                    style = MaterialTheme.typography.labelSmall,
                )
                ChatStatus.SENDING -> Text(
                    "sending…",
                    style = MaterialTheme.typography.labelSmall,
                )
                ChatStatus.SENT -> Unit
            }
        }
    }
}
