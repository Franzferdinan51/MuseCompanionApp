package dev.musecompanion.muse_companion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Renders a QR code for a display-card payload (zxing, on-device). */
@Composable
fun QrImage(payload: String, modifier: Modifier = Modifier) {
    val bitmap = remember(payload) {
        try {
            val size = 512
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(
                        x, y,
                        if (matrix.get(x, y)) android.graphics.Color.BLACK
                        else android.graphics.Color.WHITE,
                    )
                }
            }
            bmp.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = "QR code", modifier = modifier)
    } else {
        Text(payload, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Minimal markdown rendering for chat replies: fenced code blocks,
 * headers, bullet lists, and inline **bold**, *italic*, `code`, and
 * [links](url). (The Flutter build's full markdown stack — KaTeX,
 * Mermaid, tables — is not reproduced; see PORTING.md.)
 */
@Composable
fun MarkdownText(text: String, color: androidx.compose.ui.graphics.Color) {
    // Parse into blocks first (plain code), then render.
    data class Block(val kind: String, val text: String)
    val blocks = mutableListOf<Block>()
    var inFence = false
    val fence = StringBuilder()
    for (rawLine in text.split("\n")) {
        val line = rawLine.trimEnd()
        when {
            line.startsWith("```") -> {
                if (inFence) {
                    blocks += Block("code", fence.toString())
                    fence.clear()
                    inFence = false
                } else {
                    inFence = true
                }
            }
            inFence -> fence.appendLine(line)
            line.startsWith("### ") -> blocks += Block("h3", line.drop(4))
            line.startsWith("## ") -> blocks += Block("h2", line.drop(3))
            line.startsWith("# ") -> blocks += Block("h1", line.drop(2))
            line.startsWith("- ") || line.startsWith("• ") ->
                blocks += Block("bullet", line.drop(2))
            line.isBlank() -> blocks += Block("blank", "")
            else -> blocks += Block("p", line)
        }
    }
    if (inFence && fence.isNotEmpty()) blocks += Block("code", fence.toString())
    Column {
        for (block in blocks) {
            when (block.kind) {
                "code" -> Text(
                    block.text,
                    color = color,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier
                        .background(
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.25f),
                            androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                        )
                        .padding(8.dp),
                )
                "h3" -> Text(
                    inlineMarkdown(block.text),
                    color = color,
                    style = MaterialTheme.typography.titleSmall,
                )
                "h2" -> Text(
                    inlineMarkdown(block.text),
                    color = color,
                    style = MaterialTheme.typography.titleMedium,
                )
                "h1" -> Text(
                    inlineMarkdown(block.text),
                    color = color,
                    style = MaterialTheme.typography.titleLarge,
                )
                "bullet" -> Text("• " + inlineMarkdown(block.text), color = color)
                "blank" -> Text("", style = MaterialTheme.typography.bodySmall)
                else -> Text(inlineMarkdown(block.text), color = color)
            }
        }
    }
}

private fun inlineMarkdown(line: String): androidx.compose.ui.text.AnnotatedString {
    val builder = androidx.compose.ui.text.AnnotatedString.Builder()
    var i = 0
    while (i < line.length) {
        when {
            line.startsWith("**", i) -> {
                val end = line.indexOf("**", i + 2)
                if (end > i) {
                    builder.pushStyle(
                        androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    )
                    builder.append(line.substring(i + 2, end))
                    builder.pop()
                    i = end + 2
                } else {
                    builder.append("**")
                    i += 2
                }
            }
            line[i] == '`' -> {
                val end = line.indexOf('`', i + 1)
                if (end > i) {
                    builder.pushStyle(
                        androidx.compose.ui.text.SpanStyle(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )
                    )
                    builder.append(line.substring(i + 1, end))
                    builder.pop()
                    i = end + 1
                } else {
                    builder.append('`')
                    i += 1
                }
            }
            line[i] == '[' -> {
                val close = line.indexOf("](", i)
                val end = if (close > i) line.indexOf(')', close) else -1
                if (close > i && end > close) {
                    builder.append(line.substring(i + 1, close))
                    i = end + 1
                } else {
                    builder.append('[')
                    i += 1
                }
            }
            line[i] == '*' || line[i] == '_' -> {
                val marker = line[i]
                val end = line.indexOf(marker, i + 1)
                if (end > i + 1) {
                    builder.pushStyle(
                        androidx.compose.ui.text.SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                    )
                    builder.append(line.substring(i + 1, end))
                    builder.pop()
                    i = end + 1
                } else {
                    builder.append(marker)
                    i += 1
                }
            }
            else -> {
                builder.append(line[i])
                i += 1
            }
        }
    }
    return builder.toAnnotatedString()
}

/** The round hold-to-talk button: press starts, release sends. */
@Composable
fun HoldToTalkButton(onStart: () -> Unit, onRelease: () -> Unit) {
    Surface(
        modifier = Modifier
            .size(84.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        onStart()
                        tryAwaitRelease()
                        onRelease()
                    },
                )
            },
        shape = CircleShape,
        color = MuseGold,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("Hold\nto talk", style = MaterialTheme.typography.labelLarge)
        }
    }
}
