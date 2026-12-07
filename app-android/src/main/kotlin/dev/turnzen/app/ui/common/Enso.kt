package dev.turnzen.app.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import dev.turnzen.app.R
import dev.turnzen.app.ui.theme.colors

/**
 * An ensō: the brush circle of Zen calligraphy, painted in one stroke and left open. It stands
 * over "No games waiting for you" — nothing to do, which is the good state.
 *
 * It is a painted image, not a drawn path, so the bristles, the pooled ink at the start and
 * the dry, split tail show as a real brush leaves them. `docs/mockups/generate_enso.py`
 * paints it as white ink on transparency (`drawable-nodpi`, one size for every screen);
 * here it is tinted with the theme's `ink`, so it is dark on light and light on dark.
 */
@Composable
fun Enso(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Image(
        painterResource(R.drawable.enso),
        contentDescription = null,
        modifier = modifier.size(size),
        colorFilter = ColorFilter.tint(colors.ink),
    )
}
