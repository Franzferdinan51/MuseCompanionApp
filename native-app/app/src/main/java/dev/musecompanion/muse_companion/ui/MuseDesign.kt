package dev.musecompanion.muse_companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.musecompanion.muse_companion.R

/**
 * The Muse visual system in Compose — a direct port of
 * muse_theme.dart: the glossy bubble backdrop over ink, bubble
 * surfaces with a top gloss band and a soft indigo shadow, circular
 * tinted icon buttons, indigo filled buttons (radius 22), and the
 * glossy logo with its blue glow.
 */

/** Full-screen page: ink + the glossy brand backdrop image. */
@Composable
fun MuseBackdrop(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MuseInk)) {
        Image(
            painter = painterResource(R.drawable.muse_backdrop),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        content()
    }
}

/**
 * A rounded control with a top gloss and a soft indigo shadow
 * (MuseBubble in the Flutter theme): gradient base #221650, white
 * 22% border, radius 22, gloss band across the top.
 */
@Composable
fun MuseBubble(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .shadow(
                elevation = 18.dp,
                shape = shape,
                ambientColor = MuseIndigo.copy(alpha = 0.28f),
                spotColor = MuseIndigo.copy(alpha = 0.28f),
            )
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        MuseCardDark.copy(alpha = 0.92f),
                        MuseCardDark.copy(alpha = 0.96f),
                        MuseIndigoDeep.copy(alpha = 0.95f),
                    ),
                )
            )
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)), shape),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.22f),
                            Color.Transparent,
                        ),
                    )
                ),
        )
        content()
    }
}

/** Card replacement with the bubble treatment (padding inside). */
@Composable
fun MuseCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    MuseBubble(modifier) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            content()
        }
    }
}

/** Glossy Muse mark with a blue glow (MuseLogo: circle, zoom 1.26). */
@Composable
fun MuseLogo(size: Int = 40, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size.dp)
            .shadow(
                elevation = (size * 0.28f).dp,
                shape = CircleShape,
                ambientColor = MuseGold.copy(alpha = 0.45f),
                spotColor = MuseGold.copy(alpha = 0.45f),
            )
            .clip(CircleShape),
    ) {
        Image(
            painter = painterResource(R.drawable.muse_logo),
            contentDescription = "Muse Companion",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

/** Circular tinted icon button (the theme's IconButtonTheme). */
@Composable
fun MuseIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(MuseIndigo.copy(alpha = 0.18f))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(onClick = onClick) { content() }
    }
}

/** Indigo filled button, radius 22 (FilledButtonTheme). */
@Composable
fun MuseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(22.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MuseIndigo,
            contentColor = Color.White,
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
    ) { content() }
}

/**
 * The floating bubble top bar of the original screens: menu button,
 * logo, pulse (dashboard) button, centered-left white bold title,
 * theme moon, battery. Rendered inside a MuseBubble.
 */
@Composable
fun MuseTopBar(
    title: String,
    batteryPercent: Int?,
    onMenu: () -> Unit,
    onDashboard: () -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MuseBubble(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MuseIconButton(onClick = onMenu) {
                Icon(Icons.Filled.Menu, contentDescription = "Menu", tint = MuseLavender)
            }
            Spacer(Modifier.width(10.dp))
            MuseLogo(40)
            Spacer(Modifier.width(8.dp))
            MuseIconButton(onClick = onDashboard) {
                Icon(
                    Icons.Filled.MonitorHeart,
                    contentDescription = "Dashboard",
                    tint = MuseLavender,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                title,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.W700,
                modifier = Modifier.weight(1f),
            )
            MuseIconButton(onClick = onToggleTheme) {
                Icon(Icons.Filled.DarkMode, contentDescription = "Theme", tint = MuseLavender)
            }
            if (batteryPercent != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "$batteryPercent%",
                    color = MuseMist,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/** A small outlined chip (profile / agent chips on the Companion screen). */
@Composable
fun MuseChip(content: @Composable () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MuseNight.copy(alpha = 0.72f))
            .border(
                BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) { content() }
}

/** Drawer header + rows live in MuseRoot; this is the row content. */
@Composable
fun MuseDrawerRow(label: String, active: Boolean, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(
            label,
            color = if (active) MuseMist else MuseMist.copy(alpha = 0.75f),
            fontWeight = if (active) FontWeight.W700 else FontWeight.W500,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** Section title used inside secondary screens (white, bold). */
@Composable
fun MuseScreenTitle(text: String) {
    Text(
        text,
        color = Color.White,
        fontSize = 20.sp,
        fontWeight = FontWeight.W700,
    )
}

@Composable
fun MuseSpacer(heightDp: Int) {
    Column { Spacer(Modifier.height(heightDp.dp)) }
}
