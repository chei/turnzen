package dev.turnzen.app.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.turnzen.app.R
import dev.turnzen.app.ui.common.BackButton
import dev.turnzen.app.ui.common.ErrorMessage
import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.app.ui.common.Hairline
import dev.turnzen.app.ui.common.PillButton
import dev.turnzen.app.ui.common.PlayerIcon
import dev.turnzen.app.ui.common.ServerDot
import dev.turnzen.app.ui.theme.colors

/** A line of the chat: a day's divider, or one message. */
private sealed interface ChatLine {
    val key: String

    data class Day(
        val label: String,
    ) : ChatLine {
        override val key get() = "day:$label"
    }

    data class Message(
        val entry: ChatEntry,
        /** The message before it is by someone else (or there is none): more space above. */
        val turn: Boolean,
    ) : ChatLine {
        override val key get() = "msg:${entry.message.id.value}"
    }
}

/**
 * The exchange with one player as a chat: their messages on the left, the user's on the
 * right, newest at the bottom, a day's divider over each day's first message, and a field to
 * write in at the foot. An invitation is a card across the chat, with its Accept and Decline.
 * The chat opens at its newest message; "Load older" at its top brings the earlier ones.
 */
@Composable
fun ChatScreen(
    conversation: Conversation,
    serverName: String,
    showIcon: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    draft: String,
    busy: Boolean,
    error: String?,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onAnswerInvitation: (accept: Boolean) -> Unit,
    onMarkUnread: () -> Unit,
    onLoadOlder: () -> Unit,
    onBack: () -> Unit,
) {
    val partner = conversation.partner
    val lines = chatLines(conversation.entries)
    val listState = rememberLazyListState()
    // The list is drawn bottom up, so item 0 is the newest message. When one arrives (the
    // user's own, just sent) the chat follows it, if it was showing the bottom already.
    val newest = conversation.last.message.id
    LaunchedEffect(newest) { if (listState.firstVisibleItemIndex <= 1) listState.animateScrollToItem(0) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onBack)
            if (showIcon) {
                PlayerIcon(url = null, name = partner.handle, server = conversation.key.server, size = 32.dp)
                Spacer(Modifier.width(12.dp))
            } else {
                Spacer(Modifier.width(4.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    Formatting.opponent(partner.handle, partner.rank),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ServerDot(conversation.key.server, Modifier.padding(end = 6.dp))
                    Text(
                        listOfNotNull(partner.displayName?.takeIf { it != partner.handle }, serverName)
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Opening the chat read it; this is the way back for their newest message.
            if (conversation.newestReceived != null && conversation.unread == 0) {
                Text(
                    stringResource(R.string.messages_mark_unread),
                    Modifier
                        .clickable(enabled = !busy, onClick = onMarkUnread)
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.accent,
                )
            }
        }
        Hairline()

        val maxBubble = (LocalConfiguration.current.screenWidthDp * 0.78f).dp
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        ) {
            items(lines.asReversed(), key = { it.key }) { line ->
                when (line) {
                    is ChatLine.Day -> {
                        DayDivider(line.label)
                    }

                    is ChatLine.Message -> {
                        Column(Modifier.padding(top = if (line.turn) 12.dp else 4.dp)) {
                            val card = line.entry.card
                            if (card != null) {
                                InvitationCard(line.entry, card, busy, onAnswerInvitation)
                            } else {
                                Bubble(line.entry, maxBubble)
                            }
                        }
                    }
                }
            }
            if (hasMore) {
                item(key = "older") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        PillButton(
                            stringResource(if (loading) R.string.messages_loading else R.string.messages_load_older),
                            onLoadOlder,
                            Modifier.width(200.dp),
                            enabled = !loading,
                        )
                    }
                }
            }
        }

        Hairline()
        error?.let { ErrorMessage(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        val invitation = conversation.openInvitation
        val target = conversation.replyTarget
        if (target == null && invitation == null) {
            // DGS sends only replies: a conversation with nothing of theirs to answer is to be read.
            Text(
                stringResource(R.string.messages_chat_read_only),
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
                textAlign = TextAlign.Center,
            )
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = !busy,
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    placeholder = {
                        Text(
                            stringResource(
                                if (invitation !=
                                    null
                                ) {
                                    R.string.messages_answer_label
                                } else {
                                    R.string.messages_write_label
                                },
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.ink2,
                        )
                    },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    colors = fieldColors(),
                    modifier = Modifier.weight(1f),
                )
                // With an invitation open, what is written goes with Accept or Decline.
                if (target != null && invitation == null) {
                    Spacer(Modifier.width(8.dp))
                    PillButton(
                        stringResource(if (busy) R.string.messages_sending else R.string.messages_send),
                        onSend,
                        Modifier.width(96.dp),
                        primary = true,
                        enabled = !busy && draft.isNotBlank(),
                    )
                }
            }
        }
    }
}

/** The chat's lines in order: each day's divider before its first message. */
private fun chatLines(entries: List<ChatEntry>): List<ChatLine> {
    val lines = ArrayList<ChatLine>()
    var day: String? = null
    var previous: ChatEntry? = null
    for (entry in entries) {
        val label = entry.message.sentAt?.let { Formatting.day(it) }
        val newDay = label != null && label != day
        if (newDay) {
            lines += ChatLine.Day(label)
            day = label
        }
        lines +=
            ChatLine.Message(
                entry,
                turn =
                    newDay || previous == null || previous.mine != entry.mine || previous.card != null ||
                        entry.card != null,
            )
        previous = entry
    }
    return lines
}

@Composable
private fun DayDivider(label: String) {
    Text(
        label,
        Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.ink2,
        textAlign = TextAlign.Center,
    )
}

/**
 * One message: on the left in `line` for theirs, on the right in `accentSoft` for the user's,
 * the corner nearest the writer's side squared off. A changed subject heads it, set apart in
 * a smaller bold line, as it marks a new topic; the time follows the text.
 */
@Composable
private fun Bubble(
    entry: ChatEntry,
    maxWidth: Dp,
) {
    val shape =
        if (entry.mine) {
            RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
        } else {
            RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
        }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (entry.mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier
                .widthIn(max = maxWidth)
                .background(if (entry.mine) colors.accentSoft else colors.line, shape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            entry.subject?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.ink2,
                )
                Spacer(Modifier.height(2.dp))
            }
            val text = entry.message.text.trim()
            if (text.isNotEmpty() || entry.subject == null) {
                // Selectable, so a line a player wrote can be copied out (long press, then Copy).
                SelectionContainer {
                    Text(
                        text.ifEmpty { stringResource(R.string.messages_no_text) },
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (text.isEmpty()) colors.ink2 else colors.ink,
                    )
                }
            }
            entry.message.sentAt?.let {
                Text(
                    Formatting.clock(it),
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.ink2,
                )
            }
        }
    }
}

/**
 * A game invitation, as a card across the chat rather than a bubble: what game it proposes,
 * what the player wrote with it, and, while it is open, Decline and Accept.
 */
@Composable
private fun InvitationCard(
    entry: ChatEntry,
    card: MessageText,
    busy: Boolean,
    onAnswer: (accept: Boolean) -> Unit,
) {
    val message = entry.message
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, colors.line, RoundedCornerShape(12.dp))
            .padding(16.dp),
    ) {
        Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        card.detail?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
        }
        message.text.trim().takeIf { it.isNotEmpty() }?.let {
            Spacer(Modifier.height(8.dp))
            SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) }
        }
        if (!entry.mine && isOpenInvitation(message)) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(
                    stringResource(R.string.messages_decline),
                    { onAnswer(false) },
                    Modifier.weight(1f),
                    enabled = !busy,
                )
                PillButton(
                    stringResource(R.string.messages_accept),
                    { onAnswer(true) },
                    Modifier.weight(1f),
                    primary = true,
                    enabled = !busy,
                )
            }
        }
        message.sentAt?.let {
            Text(
                Formatting.clock(it),
                Modifier.align(Alignment.End).padding(top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = colors.ink2,
            )
        }
    }
}

/** Underlined on a transparent ground, as the board's comment field. */
@Composable
private fun fieldColors() =
    TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = colors.accent,
        unfocusedIndicatorColor = colors.line,
        cursorColor = colors.accent,
        focusedTextColor = colors.ink,
        unfocusedTextColor = colors.ink,
    )
