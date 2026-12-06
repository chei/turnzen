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
 * Signed in to both servers, the two icons overlap, the second one ringed in the surface
 * colour so the two shapes stay apart. A dot in the urgent colour marks [needsAttention]: a
 * server that signed the user out, which is put right behind this button.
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
        when (users.size) {
            0 -> {
                // Signed out everywhere for a moment: the ring with a dot Settings always had.
                val ink2 = colors.ink2
                Canvas(Modifier.size(28.dp)) {
                    drawCircle(ink2, size.minDimension * 0.3f, style = Stroke(1.6.dp.toPx()))
                    drawCircle(ink2, size.minDimension * 0.09f)
                }
            }

            1 -> {
                val (server, user) = users[0]
                PlayerIcon(user.iconUrl.takeIf { showPictures }, user.handle, server, SINGLE)
            }

            else -> {
                Box(Modifier.size(SINGLE)) {
                    val (first, firstUser) = users[0]
                    val (second, secondUser) = users[1]
                    PlayerIcon(
                        firstUser.iconUrl.takeIf { showPictures },
                        firstUser.handle,
                        first,
                        PAIR,
                        Modifier.align(Alignment.TopStart),
                    )
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset(RING, RING)
                            .background(colors.surface, iconShape(second, RING))
                            .padding(RING),
                    ) {
                        PlayerIcon(secondUser.iconUrl.takeIf { showPictures }, secondUser.handle, second, PAIR)
                    }
                }
            }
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

/** The ring's shape follows the icon's: rounded square on OGS, circle on DGS. */
private fun iconShape(
    server: ServerId,
    ring: Dp,
) = if (iconIsSquare(server)) RoundedCornerShape(4.dp + ring) else CircleShape

private val SINGLE = 30.dp
private val PAIR = 20.dp
private val RING = 2.dp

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
