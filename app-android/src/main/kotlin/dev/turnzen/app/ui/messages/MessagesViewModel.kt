package dev.turnzen.app.ui.messages

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.MessagesStore
import dev.turnzen.app.ui.common.problemFor
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.MessageFolder
import dev.turnzen.goserver.MessageId
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.Opponent
import dev.turnzen.goserver.ServerId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The Messages screen's two lists. */
enum class MessagesTab {
    /** The conversations with players, invitations included: the ones that may want an answer. */
    PLAYERS,

    /** The server's own messages: challenges, results, notices. A log. */
    SERVER,
}

/**
 * One of the server's messages as its list shows it: the message, Turnzen's words for it,
 * and where it leads — the game it is about, or the server's page where it has to be answered.
 */
data class MessageRow(
    val message: InboxMessage,
    val text: MessageText,
    val game: GameId?,
    val webUrl: String?,
    /**
     * Whose picture leads the row: the opponent in the game the message is about. Null when
     * there is none the app knows.
     */
    val person: Opponent? = null,
    /** The page of the tournament the message names ([MessageText.event]), for a link on its name. */
    val eventUrl: String? = null,
)

/** The server's list, as far as it has been loaded. */
data class MessagesList(
    /** Null until the first page has come. */
    val rows: List<MessageRow>? = null,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    /** Why the last load did not work. */
    val problem: String? = null,
)

/** The conversations, as far as the two folders they are made from have been loaded. */
data class ChatsList(
    /** Null until both folders' first pages have come. */
    val conversations: List<Conversation>? = null,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val problem: String? = null,
)

data class MessagesUiState(
    val chats: ChatsList = ChatsList(),
    val server: MessagesList = MessagesList(),
    /** Unread messages from players: the count beside the Players tab and on the envelope. */
    val unreadFromPlayers: Int = 0,
    /** Unread messages from the server, for a quieter count beside its tab. */
    val unreadFromServer: Int = 0,
    /** The conversation shown as a chat, over the tabs. */
    val openConversation: ConversationKey? = null,
    /** What the user is writing in the open chat. */
    val draft: String = "",
    /** The server message open in its sheet. */
    val openMessage: MessageId? = null,
    /** An act in the open chat or sheet is on its way to the server. */
    val messageBusy: Boolean = false,
    /** Why the last act in the open chat or sheet did not work. */
    val messageError: String? = null,
) {
    val openChat: Conversation?
        get() = openConversation?.let { key -> chats.conversations?.firstOrNull { it.key == key } }

    /** The row of [openMessage]. */
    val openRow: MessageRow?
        get() = openMessage?.let { id -> server.rows?.firstOrNull { it.message.id == id } }
}

/**
 * The Messages screen: the players' messages as conversations, one per player, made from the
 * received and the sent folders together, and the server's own messages as a log. Each is
 * loaded [PAGE] messages at a time, newest first. Opening a chat reads what it holds, here
 * and on the server; there is no separate "mark as read", only the way back ([markUnread]).
 */
class MessagesViewModel(
    private val accounts: Accounts,
    private val store: GamesStore,
    private val inbox: MessagesStore,
) : ViewModel() {
    /** How many messages each tab means to show: [PAGE] more with every "Load older". */
    private val wanted = MutableStateFlow(MessagesTab.entries.associateWith { PAGE })
    private val loading = MutableStateFlow<Set<MessagesTab>>(emptySet())
    private val problems = MutableStateFlow<Map<MessagesTab, String>>(emptyMap())
    private val transient = MutableStateFlow(MessagesUiState())

    /** A message to open once the lists hold it: one a notification named. */
    private var pending: MessageId? = null

    val state: StateFlow<MessagesUiState> =
        combine(inbox.mailbox, inbox.messages, loading, problems, transient) { mailbox, unread, busy, failed, t ->
            val received = mailbox.received
            t.copy(
                chats =
                    ChatsList(
                        conversations = conversations(mailbox),
                        hasMore = mailbox.receivedMore || mailbox.sentMore,
                        loading = MessagesTab.PLAYERS in busy,
                        problem = failed[MessagesTab.PLAYERS],
                    ),
                server =
                    MessagesList(
                        rows = received?.filter { it.from == null }?.map(::row),
                        hasMore = mailbox.receivedMore,
                        loading = MessagesTab.SERVER in busy,
                        problem = failed[MessagesTab.SERVER],
                    ),
                unreadFromPlayers = unread.count { it.from != null },
                unreadFromServer = unread.count { it.from == null },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MessagesUiState())

    /** The conversations in what [mailbox] holds; null until both folders have come. */
    private fun conversations(mailbox: MessagesStore.Mailbox = inbox.mailbox.value): List<Conversation>? {
        val received = mailbox.received ?: return null
        val sent = mailbox.sent ?: return null
        return Conversations.build(received, sent) { MessageWording.describe(it, store::summary) }
    }

    /** The open chat as the store holds it now, which [state] may not show yet. */
    private fun openChat(): Conversation? =
        transient.value.openConversation?.let { key -> conversations()?.firstOrNull { it.key == key } }

    fun serverName(server: ServerId): String = accounts.session(server).serverName

    /** The screen came into view: the lists start again from the newest message. */
    fun onShown() {
        inbox.resetMailbox()
        wanted.value = MessagesTab.entries.associateWith { PAGE }
        problems.value = emptyMap()
    }

    /** [tab] came into view: loaded up to what it means to show, if it is not already. */
    fun onTabShown(tab: MessagesTab) = load(tab)

    fun loadOlder(tab: MessagesTab) {
        val shown =
            inbox.mailbox.value.received
                ?.count { holds(tab, it) } ?: 0
        wanted.update { it + (tab to shown + PAGE) }
        load(tab)
    }

    private fun holds(
        tab: MessagesTab,
        message: InboxMessage,
    ) = when (tab) {
        MessagesTab.PLAYERS -> message.from != null
        MessagesTab.SERVER -> message.from == null
    }

    private fun load(tab: MessagesTab) {
        if (tab in loading.value) return
        loading.update { it + tab }
        problems.update { it - tab }
        viewModelScope.launch {
            try {
                val count = wanted.value.getValue(tab)
                inbox.load(MessageFolder.RECEIVED, count) { holds(tab, it) }
                // A conversation is what both sides wrote: the user's messages come from Sent.
                if (tab == MessagesTab.PLAYERS) inbox.load(MessageFolder.SENT, count)
                pending?.let(::openWhenListed)
            } catch (e: GoServerException) {
                val server = accounts.signedIn.firstOrNull { it.hasMessages }?.serverName ?: "The server"
                problems.update { it + (tab to problemFor(e, server).title) }
            } finally {
                loading.update { it - tab }
            }
        }
    }

    /**
     * Opens what holds [id] as soon as it is listed — its conversation, or for a server
     * message its sheet: a tapped notification names it before the lists come.
     */
    fun openWhenListed(id: MessageId) {
        val conversation = conversations()?.firstOrNull { c -> c.entries.any { it.message.id == id } }
        val received =
            inbox.mailbox.value.received
                .orEmpty()
        when {
            conversation != null -> openConversation(conversation.key)
            received.any { it.id == id && it.from == null } -> open(id)
            else -> pending = id
        }
    }

    /** Opens the chat with one player: what they wrote in it is read from now on. */
    fun openConversation(key: ConversationKey) {
        pending = null
        transient.update {
            it.copy(
                openConversation = key,
                openMessage = null,
                draft = if (it.openConversation == key) it.draft else "",
                messageError = null,
                messageBusy = false,
            )
        }
        val conversation = conversations()?.firstOrNull { it.key == key } ?: return
        viewModelScope.launch {
            conversation.entries
                .filter { !it.mine && it.message.unread }
                .forEach { inbox.open(it.message) }
        }
    }

    fun closeConversation() =
        transient.update {
            it.copy(openConversation = null, messageError = null, messageBusy = false)
        }

    fun onDraftChange(text: String) = transient.update { it.copy(draft = text) }

    /** Sends the draft as a reply to their newest message; the chat stays open. */
    fun send() {
        val chat = openChat() ?: return
        val target = chat.replyTarget ?: return
        val text = transient.value.draft.trim()
        if (text.isEmpty()) return
        act(target.id, "Couldn't send the message", closeSheet = false, clearDraft = true) { inbox.reply(it, text) }
    }

    /**
     * Answers the open invitation in the chat, with the draft, if any, as the message that
     * goes with the answer. Accepting starts a game, which the games list shows with its
     * next refresh.
     */
    fun answerInvitation(accept: Boolean) {
        val invitation = openChat()?.openInvitation ?: return
        val text =
            transient.value.draft
                .trim()
                .ifEmpty { null }
        act(
            invitation.id,
            if (accept) "Couldn't accept the invitation" else "Couldn't decline the invitation",
            closeSheet = false,
            clearDraft = true,
        ) {
            inbox.answerInvitation(it, accept, text)
            if (accept) store.refresh()
        }
    }

    /** Opens one of the server's messages in its sheet: it is read from now on. */
    fun open(id: MessageId) {
        pending = null
        transient.update { it.copy(openMessage = id, messageError = null, messageBusy = false) }
        val message = inbox.message(id) ?: return
        viewModelScope.launch { inbox.open(message) }
    }

    fun close() = transient.update { it.copy(openMessage = null, messageError = null, messageBusy = false) }

    /** Back on the new pile, as if it had not been opened: the sheet's message. */
    fun markUnread(id: MessageId) = act(id, "Couldn't mark it as unread") { inbox.markUnread(it) }

    /** The open chat's newest message from them back on the new pile; the chat closes. */
    fun markChatUnread() {
        val message = openChat()?.newestReceived ?: return
        act(message.id, "Couldn't mark it as unread", closeSheet = false) {
            inbox.markUnread(it)
            transient.update { t -> t.copy(openConversation = null) }
        }
    }

    /**
     * Runs [block] on the message [id]. Once it has worked the sheet closes ([closeSheet]) and
     * the draft empties ([clearDraft]); a failure keeps both with [failure] and the reason.
     */
    private fun act(
        id: MessageId,
        failure: String,
        closeSheet: Boolean = true,
        clearDraft: Boolean = false,
        block: suspend (InboxMessage) -> Unit,
    ) {
        val message = inbox.message(id) ?: return
        transient.update { it.copy(messageBusy = true, messageError = null) }
        viewModelScope.launch {
            try {
                block(message)
                transient.update {
                    it.copy(
                        openMessage = if (closeSheet && it.openMessage == id) null else it.openMessage,
                        draft = if (clearDraft) "" else it.draft,
                        messageBusy = false,
                    )
                }
            } catch (e: GoServerException) {
                val reason = problemFor(e, accounts.session(id.server).serverName).title
                transient.update {
                    it.copy(
                        messageBusy = false,
                        messageError = listOfNotNull(failure, reason).joinToString(". "),
                    )
                }
            }
        }
    }

    private fun row(message: InboxMessage): MessageRow {
        val game = MessagesStore.gameOf(message.topic)
        // A tournament invitation is answered on the website, whose status page lists it.
        val web =
            if (message.topic is MessageTopic.TournamentInvitation) {
                accounts.session(message.id.server).accountUrl
            } else {
                null
            }
        val person = game?.let(store::summary)?.opponent
        val text = MessageWording.describe(message, store::summary, store::tournament)
        return MessageRow(
            message,
            text,
            game,
            web,
            person,
            text.event?.let { accounts.session(message.id.server).tournamentUrl(it.ref) },
        )
    }

    companion object {
        /** Messages a tab shows at first, and how many more each "Load older" brings. */
        const val PAGE = 30
    }
}
