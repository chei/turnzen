package dev.turnzen.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.turnzen.app.R
import dev.turnzen.app.ui.theme.colors
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.SignedInUser

/**
 * The way to Settings: the user's own icon at the end of the games list's tab row, as the
 * Google apps put the account in the corner. Settings is mostly the accounts, so the icon says
 * what is behind it better than a gear would, and it took the place of a bottom bar whose
 * second tab was all it held (December 2026).
 *
 * Signed in to both servers, it is the OGS icon alone (December 2026; the two overlapped
 * before). A dot in the urgent colour marks [needsAttention]: a server that signed the user
 * out, either of them, which is put right behind this button.
 */
@Composable
fun AccountButton(
    users: List<Pair<ServerId, SignedInUser>>,
    needsAttention: Boolean,
    /** Off when the user hid player icons: the initials stay, the pictures go. */
    showPictures: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label =
        if (needsAttention) {
            stringResource(R.string.account_button_attention)
        } else {
            stringResource(R.string.account_button)
        }
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // One icon, never two. A server that has pictures (OGS) wins: a DGS account has no
        // picture at all, only a letter made up here, which beside a real picture said
        // nothing and crowded the corner. Signed in to DGS alone, its letter it is.
        val shown = users.firstOrNull { (server, _) -> iconIsSquare(server) } ?: users.firstOrNull()
        if (shown == null) {
            // Signed out everywhere for a moment: the ring with a dot Settings always had.
            val ink2 = colors.ink2
            Canvas(Modifier.size(28.dp)) {
                drawCircle(ink2, size.minDimension * 0.3f, style = Stroke(1.6.dp.toPx()))
                drawCircle(ink2, size.minDimension * 0.09f)
            }
        } else {
            val (server, user) = shown
            PlayerIcon(user.iconUrl.takeIf { showPictures }, user.handle, server, SINGLE)
        }
        if (needsAttention) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 8.dp)
                    .size(12.dp)
                    .background(colors.surface, CircleShape)
                    .padding(2.dp)
                    .background(colors.urgent, CircleShape),
            )
        }
    }
}

private val SINGLE = 30.dp

/**
 * The way to Messages, beside the account button: an envelope drawn from lines, and the
 * number of unread messages from players on it — the ones that may want an answer. The
 * server's own messages do not count: the games list already shows what they say.
 */
@Composable
fun MessagesButton(
    unread: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label =
        if (unread > 0) {
            stringResource(R.string.messages_button_unread, unread)
        } else {
            stringResource(R.string.messages_button)
        }
    val ink2 = colors.ink2
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(24.dp)) {
            val stroke = 1.6.dp.toPx()
            val left = size.width * 0.12f
            val right = size.width * 0.88f
            val top = size.height * 0.24f
            val bottom = size.height * 0.76f
            drawRoundRect(
                ink2,
                topLeft = Offset(left, top),
                size = Size(right - left, bottom - top),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(stroke),
            )
            val fold =
                Path().apply {
                    moveTo(left, top)
                    lineTo(size.width / 2, size.height * 0.52f)
                    lineTo(right, top)
                }
            drawPath(fold, ink2, style = Stroke(stroke, join = StrokeJoin.Round))
        }
        if (unread > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 4.dp)
                    .background(colors.surface, CircleShape)
                    .padding(2.dp)
                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                    .background(colors.accent, CircleShape)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (unread > 99) "99+" else unread.toString(),
                    color = colors.onAccent,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
