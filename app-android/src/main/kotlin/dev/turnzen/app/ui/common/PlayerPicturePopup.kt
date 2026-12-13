package dev.turnzen.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.turnzen.app.ui.theme.colors

/**
 * A player's picture shown large, on a card right under the line it was opened from (declare
 * it inside that line's layout: the line is its anchor). Always under it, never over or above,
 * so the name stays readable just above the picture; where there is little room below — the
 * line scrolled near the bottom of the screen — the picture is smaller rather than moved.
 *
 * A tap anywhere, on the card too, or back closes it; it holds nothing to act on. Nothing is
 * dimmed: the sheet it covers part of stays as it was.
 *
 * The card is the theme's surface with a margin round the picture, so it stands apart from
 * whatever is behind; the picture itself gets a faint inner line, for the picture whose own
 * background is the card's colour (a white one on a light card, a black one on a dark card).
 *
 * [url] is the large version ([PlayerIcons.PICTURE_EDGE] px). While it loads, or if it never
 * comes, the icon already drawn ([iconUrl], from memory) stands in, enlarged.
 *
 * [anchorBottom] is the bottom of the anchor line in its window, in pixels: what the room
 * below it is measured from.
 */
@Composable
fun PlayerPicturePopup(
    url: String,
    iconUrl: String?,
    anchorBottom: Float,
    onDismiss: () -> Unit,
) {
    val cacheDir = LocalContext.current.cacheDir
    val icon = remember(iconUrl) { iconUrl?.let(PlayerIcons::cached) }
    var picture by remember(url) { mutableStateOf(PlayerIcons.cached(url)) }
    LaunchedEffect(url) {
        if (picture == null) picture = PlayerIcons.load(url, cacheDir, PlayerIcons.PICTURE_EDGE)
    }

    val density = LocalDensity.current
    val root = LocalView.current.rootView
    val navigationBar = WindowInsets.navigationBars.getBottom(density)
    val side: Dp =
        with(density) {
            val below = (root.height - navigationBar - anchorBottom).toDp() - EDGE_GAP - MARGIN * 2
            val across = root.width.toDp() - SIDE_GAP * 2 - MARGIN * 2
            min(MAX_SIDE, min(across, below)).coerceAtLeast(MIN_SIDE)
        }

    Popup(
        popupPositionProvider = UnderAnchor,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
            shape = RoundedCornerShape(12.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.line),
            shadowElevation = 8.dp,
        ) {
            val frame = RoundedCornerShape(6.dp)
            Box(
                Modifier
                    .padding(MARGIN)
                    .size(side)
                    .clip(frame)
                    // Drawn over the picture: the faint line that marks its edge.
                    .border(1.dp, colors.ink.copy(alpha = 0.12f), frame),
            ) {
                (picture ?: icon)?.let {
                    Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
    }
}

/** Centred across the window, its top on the anchor's bottom. */
private object UnderAnchor : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset((windowSize.width - popupContentSize.width) / 2, anchorBounds.bottom)
}

/** The picture's largest side: 512 px fills it on a 1.5× screen, and it is never wider than a phone. */
private val MAX_SIDE = 336.dp

/** Below this a picture is not worth opening; it is drawn at this size even where it does not fit. */
private val MIN_SIDE = 120.dp

/** The card's margin round the picture. */
private val MARGIN = 12.dp

/** Clear of the screen's sides, as the sheet's own content is. */
private val SIDE_GAP = 20.dp

/** Clear of the screen's bottom (above the navigation bar). */
private val EDGE_GAP = 12.dp
