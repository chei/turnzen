package dev.turnzen.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.turnzen.app.R
import dev.turnzen.app.ui.theme.colors

/**
 * The back arrow before a detail screen's title (Settings, Messages): drawn from lines, like
 * the app's other icons, 48dp to tap. The system back gesture does the same.
 */
@Composable
fun BackButton(onClick: () -> Unit) {
    val ink = colors.ink
    val label = stringResource(R.string.settings_back)
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(24.dp)) {
            val stroke = 2.dp.toPx()
            val y = size.height / 2
            val left = size.width * 0.2f
            val right = size.width * 0.8f
            val head = size.width * 0.28f
            drawLine(ink, Offset(left, y), Offset(right, y), stroke, StrokeCap.Round)
            drawLine(ink, Offset(left, y), Offset(left + head, y - head), stroke, StrokeCap.Round)
            drawLine(ink, Offset(left, y), Offset(left + head, y + head), stroke, StrokeCap.Round)
        }
    }
}
