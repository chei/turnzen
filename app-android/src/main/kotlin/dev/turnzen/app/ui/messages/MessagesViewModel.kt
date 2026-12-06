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

/** The Messages screen's three lists. */
enum class MessagesTab {
    /** What players wrote, invitations included: the ones that may want an answer. */
    PLAYERS,

    /** The server's own messages: challenges, results, notices. A log. */
    SERVER,

    /** What the user sent. */
    SENT,
    ;

    val folder: MessageFolder
        get() = if (this == SENT) MessageFolder.SENT else MessageFolder.RECEIVED

    fun holds(message: InboxMessage): Boolean =
        when (this) {
            PLAYERS -> message.from != null
            SERVER -> message.from == null
            SENT -> true
        }
}

/**
 * One message as a list shows it: the message, Turnzen's words for it, and where it leads —
 * the game it is about, or the server's page where it has to be answered.
 */
data class MessageRow(
    val message: InboxMessage,
    val text: MessageText,
    val game: GameId?,
    val webUrl: String?,
    /**
     * Whose picture leads the row: the writer of a player's message (the recipient of a sent
     * one), or for the server's own message the opponent in the game it is about. Null when
     * neither is known.
     */
    val person: Opponent? = null,
    /** The page of the tournament the message names ([MessageText.event]), for a link on its name. */
    val eventUrl: String? = null,
)

/** One tab's list, as far as it has been loaded. */
data class MessagesList(
    /** Null until the first page has come. */
    val rows: List<MessageRow>? = null,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    /** Why the last load did not work. */
    val problem: String? = null,
)

data class MessagesUiState(
    val lists: Map<MessagesTab, MessagesList> = emptyMap(),
    /** Unread messages from players: the count beside the Players tab and on the envelope. */
    val unreadFromPlayers: Int = 0,
    /** Unread messages from the server, for a quieter count beside its tab. */
    val unreadFromServer: Int = 0,
    val openMessage: MessageId? = null,
    /** An act on the open message is on its way to the server. */
    val messageBusy: Boolean = false,
    /** Why the last act on the open message did not work. */
    val messageError: String? = null,
) {
    fun list(tab: MessagesTab): MessagesList = lists[tab] ?: MessagesList()

    /** The row of [openMessage], from whichever list holds it. */
    val openRow: MessageRow?
        get() =
            openMessage?.let { id ->
                lists.values.firstNotNullOfOrNull { list -> list.rows?.firstOrNull { it.message.id == id } }
            }
}

/**
 * The Messages screen: the received messages split into the players' and the server's, and
 * the sent ones, each loaded [PAGE] at a time, newest first. Opening a message reads it, here
 * and on its server; there is no separate "mark as read", only the way back ([markUnread]).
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
            t.copy(
                lists =
                    MessagesTab.entries.associateWith { tab ->
                        val held = mailbox.list(tab.folder)
                        MessagesList(
                            rows = held?.filter(tab::holds)?.map { row(it, tab) },
                            hasMore = mailbox.hasMore(tab.folder),
                            loading = tab in busy,
                            problem = failed[tab],
                        )
                    },
                unreadFromPlayers = unread.count { it.from != null },
                unreadFromServer = unread.count { it.from == null },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MessagesUiState())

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
            inbox.mailbox.value
                .list(tab.folder)
                ?.count(tab::holds) ?: 0
        wanted.update { it + (tab to shown + PAGE) }
        load(tab)
    }

    private fun load(tab: MessagesTab) {
        if (tab in loading.value) return
        loading.update { it + tab }
        problems.update { it - tab }
        viewModelScope.launch {
            try {
                inbox.load(tab.folder, wanted.value.getValue(tab), tab::holds)
                pending?.let { id -> if (inbox.message(id) != null) open(id) }
            } catch (e: GoServerException) {
                val server = accounts.signedIn.firstOrNull { it.hasMessages }?.serverName ?: "The server"
                problems.update { it + (tab to problemFor(e, server).title) }
            } finally {
                loading.update { it - tab }
            }
        }
    }

    /** Opens [id] as soon as it is listed: a tapped notification names it before the lists come. */
    fun openWhenListed(id: MessageId) {
        if (inbox.message(id) != null) open(id) else pending = id
    }

    /** Opens the message: it shows in the sheet, and is read from now on. */
    fun open(id: MessageId) {
        pending = null
        transient.update { it.copy(openMessage = id, messageError = null, messageBusy = false) }
        val message = inbox.message(id) ?: return
        viewModelScope.launch { inbox.open(message) }
    }

    fun close() = transient.update { it.copy(openMessage = null, messageError = null, messageBusy = false) }

    /** Back on the new pile, as if it had not been opened. */
    fun markUnread(id: MessageId) = act(id, "Couldn't mark it as unread") { inbox.markUnread(it) }

    fun reply(
        id: MessageId,
        text: String,
    ) = act(id, "Couldn't send the reply") { inbox.reply(it, text) }

    /** Accepting starts a game, which the games list shows with its next refresh. */
    fun answerInvitation(
        id: MessageId,
        accept: Boolean,
        text: String?,
    ) = act(id, if (accept) "Couldn't accept the invitation" else "Couldn't decline the invitation") {
        inbox.answerInvitation(it, accept, text)
        if (accept) store.refresh()
    }

    /**
     * Runs [block] on the message [id]. The sheet closes once it has worked; a failure keeps
     * it open with [failure] and the server's reason.
     */
    private fun act(
        id: MessageId,
        failure: String,
        block: suspend (InboxMessage) -> Unit,
    ) {
        val message = inbox.message(id) ?: return
        transient.update { it.copy(messageBusy = true, messageError = null) }
        viewModelScope.launch {
            try {
                block(message)
                transient.update {
                    if (it.openMessage ==
                        id
                    ) {
                        it.copy(openMessage = null, messageBusy = false)
                    } else {
                        it.copy(messageBusy = false)
                    }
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

    private fun row(
        message: InboxMessage,
        tab: MessagesTab,
    ): MessageRow {
        if (tab == MessagesTab.SENT) {
            val to = message.to
            return MessageRow(
                message,
                MessageWording.sent(message),
                game = null,
                webUrl = null,
                person = to?.let { Opponent(it.handle, it.displayName, it.rank) },
            )
        }
        val game = MessagesStore.gameOf(message.topic)
        // A tournament invitation is answered on the website, whose status page lists it.
        val web =
            if (message.topic is MessageTopic.TournamentInvitation) {
                accounts
                    .session(
                        message.id.server,
                    ).accountUrl
            } else {
                null
            }
        val person =
            message.from?.let { Opponent(it.handle, it.displayName, it.rank) }
                ?: game?.let(store::summary)?.opponent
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
