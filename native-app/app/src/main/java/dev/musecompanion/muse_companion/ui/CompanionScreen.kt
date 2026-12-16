package dev.musecompanion.muse_companion.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.widget.VideoView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import dev.musecompanion.muse_companion.MuseNativeApp
import dev.musecompanion.muse_companion.R
import dev.musecompanion.muse_companion.data.StagePose
import dev.musecompanion.muse_companion.service.LinkState
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.sin

/**
 * The Companion screen, laid out like the original: the round pixel
 * stage with the letter-spaced status above it (tap to pet, hold to
 * talk), the caption bubble beside the stage, a working-status bubble,
 * and the green-dot agent chip under the caption. No profile chip —
 * that was Hermes; Muse shows the agent name only.
 */
@Composable
fun CompanionScreen(app: MuseNativeApp) {
    val stage by app.stage.state.collectAsState()
    val linkState by app.link.linkState.collectAsState()
    val working by app.link.workingStatus.collectAsState()
    val agentName by app.link.agentNameFlow.collectAsState()
    val displayCard by app.displayCards.card.collectAsState()
    val interactiveCard by app.interactiveCards.current.collectAsState()
    val scope = rememberCoroutineScope()
    var talking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val name = agentName ?: "Juno"
    val statusText = when {
        talking -> "LISTENING"
        stage.pose == StagePose.THINKING -> "THINKING"
        stage.pose == StagePose.SPEAKING -> "SPEAKING"
        stage.pose == StagePose.LISTENING -> "LISTENING"
        stage.pose == StagePose.ERROR -> "ERROR"
        stage.pose == StagePose.OFF -> "ASLEEP"
        linkState == LinkState.CONNECTED -> "READY"
        linkState == LinkState.UNPAIRED -> "PAIRING"
        else -> "OFFLINE"
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val landscape = maxWidth > 560.dp
            val stageBlock: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Filled.Mic,
                        contentDescription = null,
                        tint = MuseLavender,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        statusText,
                        color = MuseLavender,
                        fontSize = 15.sp,
                        letterSpacing = 3.sp,
                        fontWeight = FontWeight.W500,
                    )
                    Spacer(Modifier.height(10.dp))
                    val size = if (landscape) 185.dp else 280.dp
                    Box(
                        Modifier
                            .size(size)
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown()
                                    val up = withTimeoutOrNull(220) {
                                        waitForUpOrCancellation()
                                    }
                                    if (up != null) {
                                        // Quick tap: pet.
                                        scope.launch { app.sendChat("🐾") }
                                    } else {
                                        // Hold: talk until release.
                                        talking = true
                                        error = null
                                        try {
                                            app.recorder.start()
                                        } catch (t: Throwable) {
                                            error = t.message
                                        }
                                        waitForUpOrCancellation()
                                        scope.launch {
                                            try {
                                                val wav = app.recorder.stop()
                                                if (wav != null) {
                                                    app.sendVoiceNote(wav)
                                                }
                                            } catch (t: Throwable) {
                                                error = t.message
                                            } finally {
                                                talking = false
                                            }
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        PixelStage(app, stage.characterPath, stage.pose, size)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Tap to pet, hold to talk",
                        color = MuseMist.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            val captionBlock: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (working.isNotEmpty()) {
                        MuseChip {
                            Text(working, color = MuseMist)
                        }
                    }
                    MuseBubble(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .heightIn(min = 72.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(
                                stage.caption,
                                color = MuseMist,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                    MuseChip {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (linkState == LinkState.CONNECTED) {
                                            Color(0xFF4CAF50)
                                        } else {
                                            Color(0xFFE57373)
                                        }
                                    ),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(name, color = MuseMist)
                        }
                    }
                    if (error != null) {
                        Text(
                            error!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (landscape) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.weight(1f)) { stageBlock() }
                    Box(Modifier.weight(1f)) { captionBlock() }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    stageBlock()
                    captionBlock()
                }
            }
        }

        displayCard?.let { card ->
            MuseBubble(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    card.title?.let {
                        Text(
                            it,
                            color = Color.White,
                            fontWeight = FontWeight.W700,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    card.body?.let { Text(it, color = MuseMist) }
                    card.items.forEach { Text("• $it", color = MuseMist) }
                    card.progress?.let {
                        LinearProgressIndicator(progress = { it / 100f })
                    }
                    card.qr?.let { QrImage(it, Modifier.size(160.dp)) }
                    Text(
                        "Dismiss",
                        color = MuseLavender,
                        modifier = Modifier.clickable { app.displayCards.clear() },
                    )
                }
            }
        }
        interactiveCard?.let { card ->
            MuseBubble(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        card.title,
                        color = Color.White,
                        fontWeight = FontWeight.W700,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (card.text.isNotEmpty()) Text(card.text, color = MuseMist)
                    if (card.imageUrl.isNotEmpty()) {
                        AsyncImage(
                            model = card.imageUrl,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        card.buttons.forEach { button ->
                            MuseButton(
                                onClick = { app.interactiveCards.tap(button) },
                            ) { Text(button.label) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * The pixel stage: the character rendered at a chunky 64-pixel grid
 * inside the round bezel, animated with the avatar_motion.dart pose
 * curves (bob / lean / breathing scale), a pulsing listen ring, a
 * speaking waveform, and a thinking spinner. A GLB character falls
 * back to the bundled pose videos (the video stage); a fresh install
 * shows the bundled Juno logo.
 */
@Composable
private fun PixelStage(
    app: MuseNativeApp,
    characterPath: String?,
    pose: StagePose,
    size: androidx.compose.ui.unit.Dp,
) {
    val transition = rememberInfiniteTransition(label = "stage")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 6.2831855f * 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4000, easing = LinearEasing)
        ),
        label = "t",
    )
    val seconds = t / 6.2831855f
    val (bob, lean, scale) = when (pose) {
        StagePose.LISTENING -> Triple(
            0f, 0f, 1f + 0.08f * sin(2.5f * seconds)
        )
        StagePose.THINKING -> Triple(
            0f, 5f * sin(1.3f * seconds), 1f
        )
        StagePose.SPEAKING -> Triple(
            2.5f * sin(6f * seconds), 0f,
            1f + 0.12f * (0.5f + 0.5f * sin(8f * seconds)),
        )
        StagePose.ERROR -> Triple(0f, 1.4f * sin(28f * seconds), 1f)
        StagePose.OFF, StagePose.SHUTDOWN -> Triple(0f, 0f, 0.96f)
        else -> Triple(
            sin(1.8f * seconds), 2f * sin(0.9f * seconds),
            1f + 0.05f * sin(1.2f * seconds),
        )
    }

    val characterFile = characterPath?.let { File(it) }
    val isGlb = remember(characterPath) {
        try {
            val header = ByteArray(4)
            characterFile?.inputStream()?.use { it.read(header) }
            String(header, Charsets.US_ASCII) == "glTF"
        } catch (e: Exception) {
            false
        }
    }
    val pixelBitmap = remember(characterPath, isGlb) {
        if (characterFile == null || isGlb) {
            null
        } else {
            try {
                val full = BitmapFactory.decodeFile(characterFile.absolutePath)
                if (full == null) {
                    null
                } else {
                    val small = Bitmap.createScaledBitmap(full, 64, 64, false)
                    small.asImageBitmap()
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .border(2.dp, Color.White.copy(alpha = 0.25f), CircleShape)
            .background(MuseNight),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isGlb -> PoseVideo(pose, Modifier.fillMaxSize())
            pixelBitmap != null -> Image(
                bitmap = pixelBitmap,
                contentDescription = "Companion",
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = bob * 2f
                        rotationZ = lean * 0.6f
                        scaleX = scale
                        scaleY = scale
                    },
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.None,
            )
            else -> Image(
                painter = painterResource(R.drawable.muse_logo),
                contentDescription = "Companion",
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = bob * 2f
                        rotationZ = lean * 0.6f
                        scaleX = scale
                        scaleY = scale
                    },
                contentScale = ContentScale.Crop,
            )
        }
        if (pose == StagePose.LISTENING) {
            Canvas(Modifier.fillMaxSize()) {
                val pulse = 0.5f + 0.5f * sin(2.5f * seconds)
                drawCircle(
                    color = Color(0xFF1877F2).copy(alpha = 0.35f + 0.3f * pulse),
                    radius = this.size.minDimension / 2f - 4f,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 3f + 3f * pulse
                    ),
                )
            }
        }
        if (pose == StagePose.SPEAKING) {
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 40.dp),
            ) {
                val bars = 12
                val barWidth = this.size.width / (bars * 2)
                for (i in 0 until bars) {
                    val h = (0.3f + 0.7f * kotlin.math.abs(sin(8f * seconds + i * 0.9f))) *
                        this.size.height
                    drawLine(
                        color = Color.White.copy(alpha = 0.85f),
                        start = Offset(barWidth * (2 * i + 0.5f), (this.size.height - h) / 2f),
                        end = Offset(barWidth * (2 * i + 0.5f), (this.size.height + h) / 2f),
                        strokeWidth = barWidth,
                    )
                }
            }
        }
        if (pose == StagePose.THINKING) {
            CircularProgressIndicator(
                color = MuseLavender,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .size(22.dp),
                strokeWidth = 2.5.dp,
            )
        }
    }
}

/** The video stage: bundled pose clips cross-faded by pose. */
@Composable
private fun PoseVideo(pose: StagePose, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val asset = when (pose) {
        StagePose.SPEAKING -> "avatar/juno_talking.mp4"
        StagePose.THINKING -> "avatar/juno_typing.mp4"
        StagePose.LISTENING -> "avatar/juno_orb.mp4"
        else -> "avatar/juno_idle.mp4"
    }
    val videoView = remember {
        VideoView(context).apply {
            setOnPreparedListener { player ->
                player.isLooping = true
                player.setVolume(0f, 0f)
                start()
            }
        }
    }
    DisposableEffect(asset) {
        val file = rememberAssetFile(context, asset)
        if (file != null) {
            videoView.setVideoPath(file.absolutePath)
            videoView.start()
        }
        onDispose { }
    }
    AndroidView(factory = { videoView }, modifier = modifier)
}

private fun rememberAssetFile(context: android.content.Context, asset: String): File? {
    return try {
        val out = File(context.cacheDir, asset.replace('/', '_'))
        if (!out.exists()) {
            context.assets.open(asset).use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
        }
        out
    } catch (e: Exception) {
        null
    }
}
