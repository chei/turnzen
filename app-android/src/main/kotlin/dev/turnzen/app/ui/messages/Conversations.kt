package dev.turnzen.app.ui.messages

import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.MessageAuthor
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.ServerId

/** Which conversation: a server, and the other player on it. */
data class ConversationKey(
    val server: ServerId,
    /** The other player's id on [server] (their handle where the server gave no id). */
    val partner: String,
)

/** One message in a chat, as the chat shows it. */
data class ChatEntry(
    val message: InboxMessage,
    /** The user wrote it: a bubble on the right. */
    val mine: Boolean,
    /**
     * The subject, shown as the bubble's first line, or null when it says nothing new: the
     * same topic as the message before it, or no subject at all.
     */
    val subject: String?,
    /**
     * Turnzen's words for a game invitation, which is a card in the chat rather than a
     * bubble; null for every other message.
     */
    val card: MessageText? = null,
)

/**
 * The exchange with one player, put together from both folders: what they wrote to the user
 * and what the user wrote to them, oldest first, as a chat reads.
 */
data class Conversation(
    val key: ConversationKey,
    val partner: MessageAuthor,
    val entries: List<ChatEntry>,
) {
    val last: ChatEntry get() = entries.last()

    /** Their messages not read yet. */
    val unread: Int get() = entries.count { !it.mine && it.message.unread }

    /**
     * The message a reply from the chat answers: their newest one that can be answered. DGS
     * sends only replies, so a chat with nothing of theirs to answer cannot be written in.
     */
    val replyTarget: InboxMessage?
        get() = entries.lastOrNull { !it.mine && it.card == null && it.message.canReply }?.message

    /** Their game invitation still waiting for the user's answer, if any. */
    val openInvitation: InboxMessage?
        get() = entries.lastOrNull { !it.mine && isOpenInvitation(it.message) }?.message

    /** Their newest message, the one "Mark as unread" puts back on the new pile. */
    val newestReceived: InboxMessage?
        get() = entries.lastOrNull { !it.mine }?.message
}

fun isOpenInvitation(message: InboxMessage): Boolean {
    val topic = message.topic
    return topic is MessageTopic.GameInvitation && topic.settings != null && message.awaitsAnswer
}

/**
 * Puts players' messages together into conversations, one per player, instead of the
 * letters the server's folders hold. DGS threads messages by reply, not by person, so the
 * threads are ignored: whatever went between the user and one player is one conversation,
 * in the order it was written.
 */
object Conversations {
    /**
     * The conversations in [received] (players' messages to the user; the server's own are
     * left out) and [sent] (the user's), the one with the newest message first. [card] words
     * a game invitation.
     */
    fun build(
        received: List<InboxMessage>,
        sent: List<InboxMessage>,
        card: (InboxMessage) -> MessageText? = { null },
    ): List<Conversation> {
        val theirs = received.mapNotNull { message -> message.from?.let { Triple(it, message, false) } }
        val mine = sent.mapNotNull { message -> message.to?.let { Triple(it, message, true) } }
        return (theirs + mine)
            .distinctBy { it.second.id }
            .groupBy { (partner, message, _) ->
                ConversationKey(message.id.server, partner.id.ifBlank { partner.handle })
            }.map { (key, items) ->
                val ordered =
                    items.sortedWith(
                        compareBy<Triple<MessageAuthor, InboxMessage, Boolean>> { it.second.sentAt }
                            .thenBy {
                                it.second.id.value
                                    .toLongOrNull()
                            },
                    )
                // Their own messages say most about them (the sent folder may name only a handle).
                val partner = ordered.lastOrNull { !it.third }?.first ?: ordered.last().first
                Conversation(key, partner, entries(ordered.map { it.second to it.third }, card))
            }.sortedWith(
                compareByDescending<Conversation> { it.last.message.sentAt }
                    .thenByDescending {
                        it.last.message.id.value
                            .toLongOrNull()
                    },
            )
    }

    private fun entries(
        messages: List<Pair<InboxMessage, Boolean>>,
        card: (InboxMessage) -> MessageText?,
    ): List<ChatEntry> {
        var previous: String? = null
        return messages.mapIndexed { index, (message, mine) ->
            val topic = subjectKey(message.subject)
            val invitation = message.topic is MessageTopic.GameInvitation
            // A subject is shown when it changes the topic, and on the first message, which
            // says what the exchange began with. An invitation's subject is not shown, but a
            // reply to it is compared with it all the same.
            val shown =
                topic.isNotEmpty() &&
                    !invitation &&
                    (index == 0 || !topic.equals(previous, ignoreCase = true))
            previous = topic
            ChatEntry(
                message = message,
                mine = mine,
                subject = if (shown) topic else null,
                card = if (invitation) card(message) else null,
            )
        }
    }

    private val REPLY_PREFIX = Regex("""^\s*re\s*(\[\d+])?\s*:\s*""", RegexOption.IGNORE_CASE)

    /**
     * The subject as a topic: every "Re:" prefix dropped ("Re: Re:", "RE:", "Re[2]:"), and
     * the spaces around it. Empty for a subject that was nothing but "Re:".
     */
    fun subjectKey(subject: String): String {
        var rest = subject.trim()
        while (true) {
            val match = REPLY_PREFIX.find(rest) ?: return rest.trim()
            rest = rest.substring(match.range.last + 1)
        }
    }
}
