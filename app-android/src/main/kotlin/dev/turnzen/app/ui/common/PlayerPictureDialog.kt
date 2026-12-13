package dev.turnzen.app.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/**
 * A player's picture shown large, over a dimmed screen: what a 36dp icon is too small to
 * show. A tap anywhere, on the picture too, or back closes it; it holds nothing to act on.
 *
 * [url] is the large version ([PlayerIcons.PICTURE_EDGE] px). While it loads, or if it never
 * comes, the icon already drawn ([iconUrl], from memory) stands in, enlarged; the large one
 * takes its place once it arrives.
 */
@Composable
fun PlayerPictureDialog(
    url: String,
    iconUrl: String?,
    name: String,
    onDismiss: () -> Unit,
) {
    val cacheDir = LocalContext.current.cacheDir
    val icon = remember(iconUrl) { iconUrl?.let(PlayerIcons::cached) }
    var picture by remember(url) { mutableStateOf(PlayerIcons.cached(url)) }
    LaunchedEffect(url) {
        if (picture == null) picture = PlayerIcons.load(url, cacheDir, PlayerIcons.PICTURE_EDGE)
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val shown = picture ?: icon
            Box(
                Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(8.dp))
                    // Empty until something can be drawn: a faint square marks where it comes.
                    .then(if (shown == null) Modifier.background(Color.White.copy(alpha = 0.08f)) else Modifier),
            ) {
                shown?.let {
                    Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            // On the dialog's dark scrim in either theme.
            Text(name, style = MaterialTheme.typography.titleMedium, color = Color.White)
        }
    }
}
