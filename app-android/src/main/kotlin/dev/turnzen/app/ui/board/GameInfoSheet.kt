package dev.turnzen.app.ui.board

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.turnzen.app.R
import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.app.ui.common.Hairline
import dev.turnzen.app.ui.common.PlayerIcon
import dev.turnzen.app.ui.common.PlayerPicturePopup
import dev.turnzen.app.ui.common.RemainingTimeLabel
import dev.turnzen.app.ui.common.ServerDot
import dev.turnzen.app.ui.common.iconIsSquare
import dev.turnzen.app.ui.common.outcomeDetail
import dev.turnzen.app.ui.theme.colors
import dev.turnzen.game.GameResult
import dev.turnzen.game.ResultReason
import dev.turnzen.game.StoneColor
import dev.turnzen.goserver.GameInfo
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.LadderStanding
import dev.turnzen.goserver.PlayerDetail
import dev.turnzen.goserver.ServerId

/**
 * What the board behind the sheet cannot say for itself: who is playing and how they stand,
 * how long the game has been running, what it is being played for, and the rare actions —
 * pass and resign. Not everything the server sent: settings fixed when the game was created
 * are answered once and then only take up room.
 *
 * A sheet rather than a screen: it is reading material *about* the board behind it, which
 * stays visible, and dismissing it is a swipe. It also keeps the hand-rolled navigation at
 * two destinations plus an open game.
 *
 * Resign lives here because it is irreversible and wants to be hard to reach by accident.
 * Pass lives here too, but unlike resign it is a move, so it is also promoted into the action
 * row when the opponent has passed — see [BoardUiState.passPromoted].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameInfoSheet(
    state: BoardUiState,
    serverName: String,
    gameUrl: String?,
    /** The web page of the tournament the game is played for; its row links there. */
    tournamentUrl: String?,
    /** Each player's icon after their stone (the Player icons setting). */
    showPlayerIcons: Boolean,
    /** The user's own picture; the opponent's comes with the game. */
    ownIconUrl: String?,
    /** The large version of an icon, where the server has one: the opponent's then opens on a tap. */
    largeIconUrl: (String) -> String?,
    onPass: () -> Unit,
    onResign: () -> Unit,
    onOpenWeb: (String) -> Unit,
    /** Null until there is a record on the board to share. */
    onShareSgf: (() -> Unit)?,
    /** Null under the same condition as [onShareSgf], and where the share sheet saves too. */
    onSaveSgf: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val summary = state.headerSummary ?: return
    val info = state.detail?.info
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // How much of the top of the screen the status bar (and any cutout) takes.
    val topInset =
        WindowInsets.safeDrawing
            .only(WindowInsetsSides.Top)
            .asPaddingValues()
            .calculateTopPadding()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.ink,
        // Material's default content insets pad the top by the status bar *minus the sheet's
        // own offset*, which makes the content's height depend on where the sheet sits. The
        // sheet derives its drag anchors from that height, so a fling up — which overshoots
        // past the top anchor — moves the anchors, and moving the anchors restarts the
        // settling animation with the original fling velocity. That never converges: the sheet
        // oscillates until the next touch cancels it. So take no insets from the sheet, pad
        // the bottom ourselves, and keep the sheet clear of the status bar by height instead.
        contentWindowInsets = { WindowInsets(0) },
    ) {
        BoxWithConstraints {
            Column(
                Modifier
                    .heightIn(max = maxHeight - topInset)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
            ) {
                Text(
                    stringResource(R.string.info_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                // The one place on the board screen where the server is named, not only marked.
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ServerDot(summary.id.server, Modifier.padding(end = 8.dp))
                    Text(
                        stringResource(R.string.info_server_game, serverName, summary.id.value),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink2,
                    )
                }
                Spacer(Modifier.height(16.dp))

                // Both players, each with their own clock — the board header can only show the
                // clock of whoever is to move, and in correspondence the other one matters too.
                val toMove = state.detail?.record?.nextToMove
                PlayerLine(
                    color = StoneColor.BLACK,
                    player = info?.black,
                    fallbackName = nameFor(state, StoneColor.BLACK),
                    icon = iconFor(summary, StoneColor.BLACK, ownIconUrl, largeIconUrl).takeIf { showPlayerIcons },
                    isYou = summary.myColor == StoneColor.BLACK,
                    isToMove = toMove == StoneColor.BLACK,
                    isFinished = state.isFinished,
                )
                Hairline()
                PlayerLine(
                    color = StoneColor.WHITE,
                    player = info?.white,
                    fallbackName = nameFor(state, StoneColor.WHITE),
                    icon = iconFor(summary, StoneColor.WHITE, ownIconUrl, largeIconUrl).takeIf { showPlayerIcons },
                    isYou = summary.myColor == StoneColor.WHITE,
                    isToMove = toMove == StoneColor.WHITE,
                    isFinished = state.isFinished,
                )

                Spacer(Modifier.height(20.dp))

                // Only what a player cannot see for themselves on the board behind the sheet.
                // Komi, rules, rated, the time system and the weekend clock were all here and
                // are all fixed at game creation: they answer a question nobody asks twice.
                val size = state.boardSize
                if (size != null) InfoRow(stringResource(R.string.info_board), "${size}x$size")
                val handicap = info?.handicap ?: summary.handicap
                if (handicap > 0) InfoRow(stringResource(R.string.info_handicap), handicap.toString())
                // How long it has been running, which is what the start date is really asked for.
                info?.startedAt?.let { InfoRow(stringResource(R.string.info_started), Formatting.since(it)) }
                if (state.isFinished) {
                    // For a game that is over the interesting dates are the other way round:
                    // when it ended, and what it ended as.
                    summary.lastMoveAt?.let { InfoRow(stringResource(R.string.info_ended), Formatting.date(it)) }
                    InfoRow(stringResource(R.string.info_result), resultLine(summary.result))
                }
                // What the game is part of. Only when the server actually described the game:
                // a reopen with no network knows nothing, and "waiting room" would be a guess.
                if (info != null) EventRows(info, state.ladderStanding, tournamentUrl, onOpenWeb)

                Spacer(Modifier.height(20.dp))

                if (state.canPass) {
                    ActionLine(stringResource(R.string.board_pass), colors.accent, onPass)
                }
                if (gameUrl != null) {
                    ActionLine(
                        stringResource(R.string.info_open_web, serverName),
                        colors.accent,
                    ) { onOpenWeb(gameUrl) }
                }
                // Next to "Open on …": both take the game out of the app.
                if (onShareSgf != null) {
                    ActionLine(stringResource(R.string.info_share_sgf), colors.accent, onShareSgf)
                }
                // Saving apart from sharing, before Android 14 only: the share sheet lists apps
                // that take a file, and on a stock phone none of them saves an SGF to the phone
                // itself. From 14 on the sheet carries a "Save to device" action instead.
                if (onSaveSgf != null) {
                    ActionLine(stringResource(R.string.info_save_sgf), colors.accent, onSaveSgf)
                }
                // Last, and the only urgent thing in the sheet: giving the game up. Gone
                // once the game is over — there is nothing left to give up, and an offer to
                // resign a game you already lost would be alarming.
                if (!state.isFinished) {
                    ActionLine(stringResource(R.string.board_resign), colors.urgent, onResign)
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** "White by resignation", "Black by 7.5", "A draw" — the settled result, colour first. */
@Composable
private fun resultLine(result: GameResult?): String {
    if (result == null || result.by == ResultReason.NO_RESULT) return stringResource(R.string.score_no_result)
    val winner = result.winner ?: return stringResource(R.string.score_draw)
    val detail = outcomeDetail(result) ?: return stringResource(R.string.score_no_result)
    return stringResource(
        if (winner == StoneColor.BLACK) R.string.info_result_black else R.string.info_result_white,
        detail,
    )
}

/** What a side's icon is drawn from: whose picture, and which server its colours belong to. */
private class LineIcon(
    val url: String?,
    val server: ServerId,
    /** The picture shown large on a tap; only the opponent's, and only where there is one. */
    val large: String? = null,
)

private fun iconFor(
    summary: GameSummary,
    color: StoneColor,
    ownIconUrl: String?,
    largeIconUrl: (String) -> String?,
): LineIcon =
    if (summary.myColor == color) {
        LineIcon(ownIconUrl, summary.id.server)
    } else {
        val url = summary.opponent.iconUrl
        LineIcon(url, summary.id.server, url?.let(largeIconUrl))
    }

/** The handle to show for a side when the server sent no game info (an offline reopen). */
private fun nameFor(
    state: BoardUiState,
    color: StoneColor,
): String {
    val summary = state.headerSummary ?: return "?"
    return if (summary.myColor == color) {
        state.detail
            ?.record
            ?.let { if (color == StoneColor.BLACK) it.black.name else it.white.name }
            .orEmpty()
            .ifEmpty { "?" }
    } else {
        summary.opponent.handle
    }
}

/**
 * One side of the game: stone, who they are, how they stand, and their clock. The clock is
 * muted for the side not to move, exactly as a their-turn row is muted in the games list.
 */
@Composable
private fun PlayerLine(
    color: StoneColor,
    player: PlayerDetail?,
    fallbackName: String,
    icon: LineIcon?,
    isYou: Boolean,
    isToMove: Boolean,
    isFinished: Boolean = false,
) {
    val name = player?.handle ?: fallbackName
    val displayName = player?.let { Formatting.displayName(it.handle, it.displayName) }
    val details =
        buildList {
            player?.prisoners?.let { add(stringResource(R.string.info_captures, it)) }
            // Only worth a word when the rank actually moved during the game.
            player?.rankAtStart?.takeIf { it != player.rank }?.let {
                add(stringResource(R.string.info_was_rank, it))
            }
        }.joinToString(" · ")

    var showPicture by remember { mutableStateOf(false) }
    var bottom by remember { mutableFloatStateOf(0f) }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .onGloballyPositioned { bottom = it.boundsInWindow().bottom }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The stone first: which colour the line is about is what the sheet is ordered by.
        StoneOnBoard(color, 22.dp, Modifier.padding(end = 12.dp))
        icon?.let {
            val large = it.large
            if (large == null) {
                PlayerIcon(it.url, name, it.server, size = 36.dp, Modifier.padding(end = 12.dp))
            } else {
                // A picture that opens large wears a ring in the accent colour: the mark that it
                // can be tapped. The icon shrinks inside it, so the names still line up.
                val ring = if (iconIsSquare(it.server)) RoundedCornerShape(6.dp) else CircleShape
                Box(
                    Modifier
                        .padding(end = 12.dp)
                        .size(36.dp)
                        .clip(ring)
                        .border(1.5.dp, colors.accent, ring)
                        .clickable(onClickLabel = stringResource(R.string.info_show_picture)) { showPicture = true }
                        .padding(3.5.dp),
                ) {
                    PlayerIcon(it.url, name, it.server, size = 29.dp)
                }
                // Declared in the line, so the line is what it opens under.
                if (showPicture) {
                    PlayerPicturePopup(large, it.url, bottom) { showPicture = false }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // "you" on the name's own line rather than a line of its own: as the only detail
            // it gave the user's name a second line the opponent's lacks, and the name sat
            // off centre beside the stone and the clock.
            val you = stringResource(R.string.info_you)
            val secondary = colors.ink2
            val small = MaterialTheme.typography.bodyMedium.fontSize
            Text(
                buildAnnotatedString {
                    append(Formatting.opponent(name, player?.rank))
                    if (isYou) withStyle(SpanStyle(color = secondary, fontSize = small)) { append(" · $you") }
                },
                style = MaterialTheme.typography.titleMedium,
            )
            // Secondary to the handle, which is what identifies a player on the server.
            displayName?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
            }
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
            }
        }
        // A finished game has no clock worth a line; what its players want from that corner
        // is what the game did to their rating. Both sides, because the pair is the story:
        // the points one player took are the points the other lost.
        if (isFinished) {
            player?.ratingChange?.let {
                Text(
                    Formatting.ratingPoints(it),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.ink2,
                )
            }
        } else {
            RemainingTimeLabel(player?.remainingTime, muted = !isToMove)
        }
    }
}

/**
 * Where the game came from, in one row: a ladder, another tournament, or neither.
 *
 * A ladder is named by its number and nothing else. Its title carries no information a player
 * needs — "DGS Ladder (19x19)" is the word Ladder again, the server's own name, and a board
 * size the row above already gives — so the line is the number, plus whether the ladder is
 * rated, which is the one thing that actually tells two of them apart. An ordinary tournament
 * keeps its name: that one someone chose.
 *
 * A game in no competition at all is "Friendly" — the football and chess sense of a match that
 * counts for nothing beyond itself. It says what the row is actually for (this game is part of
 * nothing) without claiming how it was arranged, which DGS does not record: nothing on the game
 * tells a waiting-room pairing from an accepted invitation. Not "casual", which players read as
 * unrated, and a friendly game on DGS usually is rated.
 *
 * The event's kind ("Dragon Ladder", "Private Round Robin") is never shown: for a ladder it
 * repeats the label, and for anything else it repeats the tournament's own name.
 *
 * The event's line is a link to its page on the server ([tournamentUrl]): standings, pairings
 * and rules are all there, and none of them here.
 */
@Composable
private fun EventRows(
    info: GameInfo,
    standing: LadderStanding?,
    tournamentUrl: String?,
    onOpenWeb: (String) -> Unit,
) {
    val tournament = info.tournament
    if (tournament == null) {
        InfoRow(stringResource(R.string.info_game), stringResource(R.string.info_game_casual))
        return
    }
    // Rated is shown either way for a ladder: with both states named, the row identifies the
    // ladder; with only "rated" named, an unrated one would look like a server that went quiet.
    val detail =
        if (tournament.isLadder) {
            info.rated?.let { stringResource(if (it) R.string.info_rated else R.string.info_unrated) }
        } else {
            tournament.name
        }
    InfoRow(
        stringResource(if (tournament.isLadder) R.string.info_ladder else R.string.info_tournament),
        detail
            ?.let { stringResource(R.string.info_event_named, tournament.id, it) }
            ?: stringResource(R.string.info_event_id, tournament.id),
        onClick = tournamentUrl?.let { url -> { onOpenWeb(url) } },
    )
    val round = tournament.round
    val rounds = tournament.roundCount
    // "Round 1 of 1" is what every ladder challenge says, and says nothing.
    if (round != null && rounds != null && rounds > 1) {
        InfoRow(stringResource(R.string.info_round), stringResource(R.string.info_round_of, round, rounds))
    }
    // Appears a moment after the rest: it is the one row that costs a request. Appended
    // rather than inserted, so nothing above it moves when it lands. What is below it (the
    // actions) and the sheet's own top edge do move, so the row opens up instead of arriving
    // between two frames: the same slide the games list makes room for a new game with.
    // Already known when the sheet opens (a second look), it is simply there.
    AnimatedVisibility(
        visible = standing != null,
        enter =
            expandVertically(
                tween(STANDING_SLIDE_MILLIS, easing = FastOutSlowInEasing),
                expandFrom = Alignment.Top,
            ) + fadeIn(tween(STANDING_SLIDE_MILLIS, easing = LinearEasing)),
    ) {
        // Never null in here: the standing is only ever set, never cleared.
        val it = standing ?: return@AnimatedVisibility
        InfoRow(
            stringResource(R.string.info_standing),
            stringResource(
                if (it.youAreChallenger) {
                    R.string.info_standing_challenging
                } else {
                    R.string.info_standing_defending
                },
                it.yourRank,
                it.opponentRank,
            ),
        )
    }
}

/** As long as the games list takes to make room for a new row, so the two read as one motion. */
private const val STANDING_SLIDE_MILLIS = 300

@Composable
private fun InfoRow(
    label: String,
    value: String,
    /** Makes the row a link: the whole row takes the tap, and the value reads as a link. */
    onClick: (() -> Unit)? = null,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .heightIn(min = 44.dp)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The label is measured first and keeps its own width; the value takes what is
            // left and wraps within it. Weighting the label instead let a long value (a
            // tournament's full name) squeeze it down to one letter a line.
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.ink,
                maxLines = 1,
                modifier = Modifier.padding(end = 16.dp),
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                color = if (onClick != null) colors.accent else colors.ink2,
                textDecoration = if (onClick != null) TextDecoration.Underline else null,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
        Hairline()
    }
}

/** A full-width action, in the Settings screen's row vocabulary. */
@Composable
private fun ActionLine(
    label: String,
    color: Color,
    onClick: () -> Unit,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = color)
        }
        Hairline()
    }
}
