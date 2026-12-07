package dev.turnzen.app.data

import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.MessageFolder
import dev.turnzen.goserver.MessageId
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's messages on every server that has a mailbox, in two parts:
 *
 * - [messages], the new pile: what is not read yet. Fetched with the games (see [refresh]),
 *   for the envelope's count, for the game rows a server message explains, and for the
 *   notifications.
 * - [mailbox], the Messages screen's folders, received and sent, read or not, newest first.
 *   Fetched only while that screen is shown, a page at a time ([load]).
 *
 * A message is unread exactly while it is on the new pile, so the two agree by construction:
 * opening one ([open]) takes it off the pile, here and on its server, and [markUnread] puts it
 * back. Every act shows at once and is undone if the server refuses.
 */
class MessagesStore(
    private val accounts: Accounts,
    /**
     * Told what each answering server said is new, after every [refresh]: the user has now
     * seen those messages, so the notifications need not announce them.
     */
    private val onSeen: (Map<ServerId, List<InboxMessage>>) -> Unit = {},
) {
    private val _messages = MutableStateFlow<List<InboxMessage>>(emptyList())

    /** The unread messages, newest first, across servers. */
    val messages: StateFlow<List<InboxMessage>> = _messages.asStateFlow()

    /** The Messages screen's folders, as far as they have been loaded. */
    data class Mailbox(
        /** Null until the screen first asks. */
        val received: List<InboxMessage>? = null,
        val sent: List<InboxMessage>? = null,
        /** Whether a server has older received messages than [received] holds. */
        val receivedMore: Boolean = false,
        val sentMore: Boolean = false,
    ) {
        fun list(folder: MessageFolder): List<InboxMessage>? =
            when (folder) {
                MessageFolder.RECEIVED -> received
                MessageFolder.SENT -> sent
            }

        fun hasMore(folder: MessageFolder): Boolean =
            when (folder) {
                MessageFolder.RECEIVED -> receivedMore
                MessageFolder.SENT -> sentMore
            }
    }

    private val _mailbox = MutableStateFlow(Mailbox())
    val mailbox: StateFlow<Mailbox> = _mailbox.asStateFlow()

    /** The server's new pile, before [leaving] and [returning] are applied. */
    private var listed: List<InboxMessage> = emptyList()

    /** Messages on their way off the new pile: hidden even if a refresh still lists them. */
    private var leaving: Set<MessageId> = emptySet()

    /** Messages on their way back onto it: shown though no refresh has listed them yet. */
    private var returning: Map<MessageId, InboxMessage> = emptyMap()

    /** Opened here: read, whatever the folder it was loaded from said. */
    private var readHere: Set<MessageId> = emptySet()

    /** What the user's own acts changed in a message, applied to whatever lists it. */
    private var edits: Map<MessageId, InboxMessage> = emptyMap()

    /** One folder of one server, as far as it has been paged through. */
    private class Pages(
        val messages: List<InboxMessage> = emptyList(),
        val next: Int = 0,
        val hasMore: Boolean = true,
    )

    private val pages = HashMap<Pair<MessageFolder, ServerId>, Pages>()

    /**
     * Asks every signed-in server for its new messages, all at once. A server that does not
     * answer keeps the messages it had; failures are returned, never thrown, and are not the
     * screen's to show — the games' refresh, made alongside, already names a server that is down.
     */
    suspend fun refresh(): Map<ServerId, GoServerException> {
        val sessions = accounts.signedIn
        val answers =
            coroutineScope {
                sessions
                    .map { session -> async { session.serverId to attempt { session.call { it.newMessages() } } } }
                    .awaitAll()
            }
        val failures =
            answers
                .mapNotNull { (server, answer) ->
                    answer.exceptionOrNull()?.let { server to it as GoServerException }
                }.toMap()
        val fresh = answers.mapNotNull { (server, answer) -> answer.getOrNull()?.let { server to it } }.toMap()
        onSeen(fresh)
        val signedIn = sessions.mapTo(HashSet()) { it.serverId }
        listed =
            newestFirst(
                listed.filter { it.id.server in failures.keys && it.id.server in signedIn } + fresh.values.flatten(),
            )
        // A refresh that lists a returning message has caught up with it.
        returning = returning.filterKeys { id -> listed.none { it.id == id } }
        publish()
        return failures
    }

    /** Whether any signed-in server has a mailbox at all: the envelope is shown only then. */
    val hasMailbox: Boolean
        get() = accounts.signedIn.any { it.hasMessages }

    /** Forgets what the screen had paged through, so the next [load] starts from the newest. */
    fun resetMailbox() {
        pages.clear()
        _mailbox.value = Mailbox()
    }

    /**
     * Loads [folder] until it holds at least [count] messages that [wanted] accepts, or the
     * servers have no more — the received folder is one list for two tabs, the players' and
     * the server's, and either may need older pages before it has a screenful. At most
     * [MAX_ROUNDS] pages per call, so a mailbox of nothing but one kind does not empty the
     * quota looking for the other. Throws when no server answered.
     */
    suspend fun load(
        folder: MessageFolder,
        count: Int,
        wanted: (InboxMessage) -> Boolean = { true },
    ) {
        repeat(MAX_ROUNDS) {
            val held = mailbox.value.list(folder)
            if (held != null && (held.count(wanted) >= count || !mailbox.value.hasMore(folder))) return
            loadPage(folder)
        }
    }

    private suspend fun loadPage(folder: MessageFolder) {
        val sessions = accounts.signedIn.filter { it.hasMessages }
        val asked = sessions.filter { pages[folder to it.serverId]?.hasMore != false }
        val answers =
            coroutineScope {
                asked
                    .map { session ->
                        async {
                            val held = pages[folder to session.serverId] ?: Pages()
                            session.serverId to
                                attempt { session.call { it.messages(folder, held.next, PAGE) } }.map { page ->
                                    Pages(
                                        (held.messages + page.messages).distinctBy { it.id },
                                        held.next + page.messages.size,
                                        page.hasMore,
                                    )
                                }
                        }
                    }.awaitAll()
            }
        answers.forEach { (server, answer) -> answer.getOrNull()?.let { pages[folder to server] = it } }
        val signedIn = sessions.mapTo(HashSet()) { it.serverId }
        val messages =
            newestFirst(pages.filterKeys { it.first == folder && it.second in signedIn }.values.flatMap { it.messages })
        val more = pages.any { (key, held) -> key.first == folder && key.second in signedIn && held.hasMore }
        _mailbox.value =
            when (folder) {
                MessageFolder.RECEIVED -> _mailbox.value.copy(received = messages, receivedMore = more)
                MessageFolder.SENT -> _mailbox.value.copy(sent = messages, sentMore = more)
            }
        publish()
        if (asked.isNotEmpty() && answers.all { it.second.isFailure }) throw answers.first().second.exceptionOrNull()!!
    }

    /** The message [id], wherever it is listed, as the user's acts have left it. */
    fun message(id: MessageId): InboxMessage? =
        (_messages.value + mailbox.value.received.orEmpty() + mailbox.value.sent.orEmpty()).firstOrNull { it.id == id }

    /**
     * The user opened [message]: it is read, here and on its server. An invitation still
     * waiting for its answer cannot leave the new pile on the server, so it stays; a refusal
     * puts the message back without a word, as nothing the user asked for went wrong.
     */
    suspend fun open(message: InboxMessage) {
        if (!message.unread || message.awaitsAnswer) return
        try {
            act(message, leave = true) { it.dismissMessage(message.id) }
        } catch (e: GoServerException) {
            // Still unread: the dot stays, and the next opening tries again.
        }
    }

    /** Back onto the new pile, here and on its server; a refusal is thrown on. */
    suspend fun markUnread(message: InboxMessage) {
        val back = (edits[message.id] ?: message).copy(unread = true)
        returning = returning + (message.id to back)
        readHere = readHere - message.id
        publish()
        try {
            accounts.session(message.id.server).call { it.markMessageUnread(message.id) }
        } catch (e: GoServerException) {
            returning = returning - message.id
            publish()
            throw e
        }
    }

    /**
     * The server's own unread messages about [game], read now that the user has opened it:
     * a challenge or a result says nothing the game does not.
     */
    suspend fun readAbout(game: GameId) {
        _messages.value
            .filter { it.from == null && gameOf(it.topic) == game }
            .forEach { open(it) }
    }

    /** Answers [message]; the server takes it off the new pile as it does. */
    suspend fun reply(
        message: InboxMessage,
        text: String,
    ) {
        act(message, leave = true) { it.replyToMessage(message, text) }
        sentChanged()
    }

    suspend fun answerInvitation(
        message: InboxMessage,
        accept: Boolean,
        text: String?,
    ) {
        act(message, leave = true) { it.answerInvitation(message, accept, text) }
        edits = edits + (message.id to message.copy(awaitsAnswer = false, unread = false))
        publish()
        sentChanged()
    }

    /**
     * The Sent folder has a new message at its head: fetched afresh from the newest, as far
     * as it had been loaded, so a chat shows what the user just wrote. What was held stays on
     * show meanwhile; a failure leaves it, and the next opening of the screen starts again.
     */
    private suspend fun sentChanged() {
        val held = _mailbox.value.sent ?: return
        pages.keys.removeAll { it.first == MessageFolder.SENT }
        try {
            repeat(MAX_ROUNDS) {
                loadPage(MessageFolder.SENT)
                val now = _mailbox.value
                if (now.sent.orEmpty().size > held.size || !now.sentMore) return
            }
        } catch (e: GoServerException) {
            // Shown as it was; the reply itself went through.
        }
    }

    /**
     * Runs [block] on [message]'s server, with the message off the new pile meanwhile when
     * [leave], and for good once it has worked. A failure puts it back and is thrown on.
     */
    private suspend fun act(
        message: InboxMessage,
        leave: Boolean,
        block: suspend (TurnBasedGoServerClient) -> Unit,
    ) {
        if (leave) leaving = leaving + message.id
        returning = returning - message.id
        publish()
        try {
            accounts.session(message.id.server).call(block)
            if (leave) {
                listed = listed.filterNot { it.id == message.id }
                readHere = readHere + message.id
            }
        } finally {
            leaving = leaving - message.id
            publish()
        }
    }

    private fun publish() {
        val pile =
            newestFirst(
                (listed.filterNot { it.id in returning } + returning.values)
                    .filterNot { it.id in leaving }
                    .map { (edits[it.id] ?: it).copy(unread = true) },
            )
        _messages.value = pile
        val unread = pile.mapTo(HashSet()) { it.id }

        // Unread while on the pile, or, for a message that came in since the pile was last
        // fetched, as its folder said, until it is opened here.
        fun shown(list: List<InboxMessage>?) =
            list?.map {
                (edits[it.id] ?: it).copy(
                    unread = it.id in unread || (it.unread && it.id !in readHere && it.id !in leaving),
                )
            }
        _mailbox.value =
            _mailbox.value.let { it.copy(received = shown(it.received), sent = it.sent?.map { m -> edits[m.id] ?: m }) }
    }

    private fun newestFirst(messages: List<InboxMessage>) =
        messages.sortedWith(
            compareByDescending<InboxMessage> { it.sentAt }.thenByDescending { it.id.value.toLongOrNull() },
        )

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: GoServerException) {
            Result.failure(e)
        }

    companion object {
        /** Messages asked for at a time; DGS allows up to 100 in one page. */
        const val PAGE = 50

        /** Pages one [load] may fetch, so a lopsided mailbox cannot run on. */
        const val MAX_ROUNDS = 4

        /** The game a message is about, if any. */
        fun gameOf(topic: MessageTopic): GameId? =
            when (topic) {
                is MessageTopic.LadderChallenge -> topic.game
                is MessageTopic.GameEnded -> topic.game
                is MessageTopic.Notice -> topic.game
                is MessageTopic.GameInvitation -> null
                MessageTopic.Conversation, is MessageTopic.TournamentInvitation -> null
            }
    }
}
