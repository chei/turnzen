package dev.turnzen.app.ui.messages

import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.game.ResultReason
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.InvitationColor
import dev.turnzen.goserver.InvitationSettings
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.TournamentRef

/** A message as Turnzen words it: one line that says what happened, one with the particulars. */
data class MessageText(
    val title: String,
    val detail: String?,
    /** The tournament [detail] names, so its name can be a link to the tournament's page. */
    val event: EventMention? = null,
)

/** A tournament named in a message's detail line: the words used for it there, and which it is. */
data class EventMention(
    val label: String,
    val ref: TournamentRef,
)

/**
 * Turnzen's own sentences for the messages a server writes. The server's wording is not used
 * for them: DGS writes a challenge in the challenger's language and damages its accented
 * letters, so the message is read for what it is about ([MessageTopic]) and said again here.
 * A player's message is theirs, and is shown as they wrote it.
 *
 * [game] looks a game up in the lists the app holds, for the opponent's name and a finished
 * game's result; a game it does not know is described without them. [tournament] puts a name
 * to the tournament a game was played for, which the lists give only by id.
 */
object MessageWording {
    fun describe(
        message: InboxMessage,
        game: (GameId) -> GameSummary?,
        tournament: (GameId, TournamentRef) -> TournamentRef = { _, ref -> ref },
    ): MessageText =
        when (val topic = message.topic) {
            MessageTopic.Conversation -> {
                MessageText(
                    title = message.from?.handle ?: message.subject,
                    detail = conversationLine(message),
                )
            }

            is MessageTopic.LadderChallenge -> {
                val challenger =
                    topic.game
                        ?.let(game)
                        ?.opponent
                        ?.handle
                val ranks =
                    if (topic.yourRank != null && topic.challengerRank != null) {
                        "you #${topic.yourRank}, ${challenger ?: "challenger"} #${topic.challengerRank}"
                    } else {
                        null
                    }
                val ladder = "Ladder #${topic.tournamentId}"
                MessageText(
                    title = if (challenger != null) "$challenger challenged you" else "Ladder challenge",
                    detail = listOfNotNull(ladder, ranks).joinToString(" · "),
                    event = EventMention(ladder, TournamentRef(id = topic.tournamentId, isLadder = true)),
                )
            }

            is MessageTopic.GameEnded -> {
                gameEnded(game(topic.game), tournament) ?: MessageText("A game has ended", firstLine(message.text))
            }

            is MessageTopic.TournamentInvitation -> {
                val name = "Tournament #${topic.tournamentId}"
                MessageText(
                    "Tournament invitation",
                    "$name, answered on the website",
                    EventMention(name, TournamentRef(id = topic.tournamentId)),
                )
            }

            is MessageTopic.GameInvitation -> {
                val who = message.from?.handle ?: "A player"
                MessageText(
                    title = "$who invites you to a game",
                    detail = topic.settings?.let(::settingsLine) ?: "No longer open",
                )
            }

            is MessageTopic.Notice -> {
                MessageText(message.subject.ifBlank { "Message from the server" }, firstLine(message.text))
            }
        }

    /**
     * The same, for a notification, where nothing else says it is a message: a player's
     * message is "Message from mkvtl" rather than the bare name a row in the block shows.
     */
    fun notification(
        message: InboxMessage,
        game: (GameId) -> GameSummary?,
        tournament: (GameId, TournamentRef) -> TournamentRef = { _, ref -> ref },
    ): MessageText {
        val text = describe(message, game, tournament)
        val from = message.from
        return if (message.topic == MessageTopic.Conversation && from != null) {
            text.copy(title = "Message from ${from.handle}")
        } else {
            text
        }
    }

    /** "13x13, rated, you play black, handicap 1, komi 0.5, F: 10d + 1d". */
    fun settingsLine(settings: InvitationSettings): String =
        listOfNotNull(
            "${settings.boardSize}x${settings.boardSize}",
            when (settings.rated) {
                true -> "rated"
                false -> "unrated"
                null -> null
            },
            when (settings.myColor) {
                InvitationColor.BLACK -> "you play black"
                InvitationColor.WHITE -> "you play white"
                InvitationColor.NIGIRI -> "colours by lot"
                InvitationColor.DOUBLE -> "two games, one each colour"
                InvitationColor.FAIR_KOMI -> "colours by komi bidding"
                null -> null
            },
            settings.handicap?.takeIf { it > 0 }?.let { "handicap $it" },
            settings.komi?.let { "komi ${Formatting.points(it)}" },
            settings.timeLimit,
        ).joinToString(", ")

    /**
     * "You lost against tsuke_42" / "by 2 · DGS Ladder (19x19) · rating −0.25", from the
     * finished game the lists hold: how it ended, what it was played for, and what it did to
     * the user's rating — or that it was unrated, a friendly game.
     */
    private fun gameEnded(
        game: GameSummary?,
        tournament: (GameId, TournamentRef) -> TournamentRef,
    ): MessageText? {
        if (game == null || !game.isFinished) return null
        val result = game.result
        val opponent = game.opponent.handle
        val title =
            when {
                result == null || result.by == ResultReason.NO_RESULT -> "No result against $opponent"
                result.winner == null -> "Draw against $opponent"
                result.winner == game.myColor -> "You won against $opponent"
                else -> "You lost against $opponent"
            }
        val how =
            when (result?.by) {
                ResultReason.RESIGNATION -> "by resignation"
                ResultReason.TIMEOUT -> "on time"
                ResultReason.FORFEIT -> "by forfeit"
                ResultReason.POINTS -> result.margin?.let { "by ${Formatting.points(it)}" }
                else -> null
            }
        val event = game.tournament?.let { tournament(game.id, it) }?.let { EventMention(eventName(it), it) }
        val rating =
            game.ratingChange?.let { "rating ${Formatting.ratingPoints(it)}" }
                ?: "unrated".takeIf { game.rated == false }
        return MessageText(title, listOfNotNull(how, event?.label, rating).joinToString(" · ").ifEmpty { null }, event)
    }

    /** A message the user sent: whom it went to, and what it said. */
    fun sent(message: InboxMessage): MessageText =
        MessageText(
            title = message.to?.handle?.let { "To $it" } ?: message.subject.ifBlank { "Sent message" },
            detail = conversationLine(message),
        )

    /**
     * Why a game that has just begun is on the list, from the server's message about it: a
     * ladder challenge, as its row's second line says it. Null for any other message.
     */
    fun beginning(
        message: InboxMessage,
        game: (GameId) -> GameSummary?,
    ): String? {
        if (message.from != null || message.topic !is MessageTopic.LadderChallenge) return null
        val detail = describe(message, game).detail ?: return "Ladder challenge"
        return "Challenge · $detail"
    }

    /** "DGS Ladder (19x19)", or by number where no record ever gave the name: "Ladder #315". */
    private fun eventName(ref: TournamentRef): String =
        ref.name ?: if (ref.isLadder) "Ladder #${ref.id}" else "Tournament #${ref.id}"

    /** The subject, then as much of the text as fits; a "Re:" subject says nothing, so it goes. */
    private fun conversationLine(message: InboxMessage): String? {
        val subject = message.subject.trim().takeUnless { it.isEmpty() || it.startsWith("re:", ignoreCase = true) }
        return listOfNotNull(subject, firstLine(message.text)).joinToString(" · ").ifEmpty { null }
    }

    private fun firstLine(text: String): String? =
        text
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
}
