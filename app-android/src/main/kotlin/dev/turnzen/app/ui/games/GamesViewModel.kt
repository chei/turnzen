package dev.turnzen.app.ui.games

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.Arrivals
import dev.turnzen.app.data.AuthState
import dev.turnzen.app.data.GameMarks
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.MessagesStore
import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.app.ui.common.ServerProblem
import dev.turnzen.app.ui.common.problemFor
import dev.turnzen.app.ui.messages.MessageText
import dev.turnzen.app.ui.messages.MessageWording
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.MessageId
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.Opponent
import dev.turnzen.goserver.PendingAction
import dev.turnzen.goserver.ServerId
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** The three content filters on the Games screen. */
enum class GamesTab { YOUR_TURN, ALL, FINISHED }

/**
 * What a row's background says about its game. [BEGUN] and [ENDED] last until the game is
 * opened; [SCORING] is a state, and lasts as long as scoring does.
 */
enum class RowMark { NONE, BEGUN, ENDED, SCORING }

/** How recent a refresh has to be for [GamesViewModel.refreshOnShow] to skip a new one. */
private val MIN_AUTO_REFRESH_NANOS = 15.seconds.inWholeNanoseconds

data class GamesUiState(
    /** Games where it is the user's move. null while the first load is in flight. */
    val yourTurn: List<GameSummary>? = null,
    /** Every running game. null while the first load is in flight. */
    val allRunning: List<GameSummary>? = null,
    /** The last finished games, newest first. null until the Finished tab has been opened. */
    val finished: List<GameSummary>? = null,
    /** The rows the last refresh brought in, for the screen to highlight once. */
    val arrivals: Arrivals = Arrivals(),
    /** The games just begun or just ended that have not been opened yet. */
    val marks: GameMarks = GameMarks(),
    val refreshing: Boolean = false,
    /**
     * The refresh nobody asked for, the one on showing the list, is on its way: the rows may
     * still change. Shown as a thin line under the tabs; a pull-to-refresh has its own
     * spinner and is [refreshing] instead.
     */
    val checking: Boolean = false,
    /** The same for the archive, fetched on its own: only the Finished tab shows it. */
    val checkingFinished: Boolean = false,
    /**
     * What went wrong in the last refresh, one entry per server that failed, plus one per
     * server whose session ended and needs the user to sign in again. Empty while every list
     * is trusted.
     */
    val problems: List<ServerProblem> = emptyList(),
    /** Sign-in problems of individual servers, kept apart from [problems] because they outlive a refresh. */
    val signedOut: List<ServerProblem> = emptyList(),
    /** The new messages, worded, newest first: the block above the "Your turn" list. */
    val messages: List<MessageRow> = emptyList(),
    /** The message open in the sheet, if any. */
    val openMessage: MessageId? = null,
    /** An act on the open message is on its way to the server. */
    val messageBusy: Boolean = false,
    /** Why the last act on the open message did not work. */
    val messageError: String? = null,
) {
    /** The row of [openMessage], while it is still on the list. */
    val openRow: MessageRow?
        get() = openMessage?.let { id -> messages.firstOrNull { it.message.id == id } }

    /** The first problem: the one a screen with nothing else to show puts in the middle. */
    val problem: ServerProblem?
        get() = (problems + signedOut).firstOrNull()

    /** Every problem, for the quiet lines above a list that is on screen. */
    val allProblems: List<ServerProblem>
        get() = problems + signedOut

    /**
     * The rows of [tab]. The running lists lead with the games that have just ended, once,
     * so the user meets the ending rather than the game slipping off to "Finished" unseen.
     * Only the rows: the tabs' counts and the queue are the running games alone.
     */
    fun listFor(tab: GamesTab): List<GameSummary>? =
        when (tab) {
            GamesTab.YOUR_TURN -> yourTurn?.let { marks.ended + it }
            GamesTab.ALL -> allRunning?.let { marks.ended + it }
            GamesTab.FINISHED -> finished
        }

    /**
     * Whether [tab]'s rows may still change under the user: a silent refresh is on its way.
     * Not while nothing has loaded (the loading row says so already), nor during a pull,
     * which shows its own spinner.
     */
    fun checkingFor(tab: GamesTab): Boolean =
        !refreshing && listFor(tab) != null && (checking || (tab == GamesTab.FINISHED && checkingFinished))

    /** The background of [game]'s row on [tab]. The archive marks nothing: it is all ended. */
    fun markFor(
        tab: GamesTab,
        game: GameSummary,
    ): RowMark =
        when {
            tab == GamesTab.FINISHED -> RowMark.NONE
            game.isFinished -> RowMark.ENDED
            game.id in marks.unopened -> RowMark.BEGUN
            game.pendingAction == PendingAction.SCORE -> RowMark.SCORING
            else -> RowMark.NONE
        }

    /**
     * The games to highlight on [tab]. Never the archive: it is fetched from scratch the
     * first time it is opened, so every row in it would count as new.
     */
    fun arrivalsFor(tab: GamesTab): Set<GameId> =
        when (tab) {
            GamesTab.YOUR_TURN -> arrivals.yourTurn
            GamesTab.ALL -> arrivals.allRunning
            GamesTab.FINISHED -> emptySet()
        }
}

/**
 * One message of the new-messages block: the message, Turnzen's words for it, and where it
 * leads — the game it is about, or the server's page where it has to be answered.
 */
data class MessageRow(
    val message: InboxMessage,
    val text: MessageText,
    val game: GameId?,
    val webUrl: String?,
    /**
     * Whose picture leads the row: the writer of a player's message, or for the server's own
     * message the opponent in the game it is about. Null when neither is known.
     */
    val person: Opponent? = null,
    /** The page of the tournament the message names ([MessageText.event]), for a link on its name. */
    val eventUrl: String? = null,
)

class GamesViewModel(
    private val accounts: Accounts,
    private val store: GamesStore,
    private val inbox: MessagesStore = MessagesStore(accounts),
    /** Run after every refresh of the running lists, with what failed (conditional answers). */
    private val afterRefresh: suspend (Map<ServerId, GoServerException>) -> Unit = {},
) : ViewModel() {
    private val transient = MutableStateFlow(GamesUiState())

    val state: StateFlow<GamesUiState> =
        combine(
            combine(store.yourTurn, store.allRunning, store.finished, ::Triple),
            combine(store.arrivals, inbox.messages, store.marks, ::Triple),
            accounts.states,
            transient,
        ) { (yourTurn, allRunning, finished), (arrivals, messages, marks), auth, t ->
            t.copy(
                yourTurn = yourTurn,
                allRunning = allRunning,
                finished = finished,
                arrivals = arrivals,
                marks = shownMarks(marks, auth),
                signedOut = signedOutLines(auth),
                messages = messages.map(::row),
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            GamesUiState(
                yourTurn = store.yourTurn.value,
                allRunning = store.allRunning.value,
                finished = store.finished.value,
                arrivals = store.arrivals.value,
                marks = shownMarks(store.marks.value, accounts.sessions.map { it.state.value }),
            ),
        )

    private var inFlight = false
    private var lastRefreshAt = 0L
    private var finishedInFlight = false

    /**
     * Whether the list is on screen. A refresh can still be answered after the user has left
     * the app, and Android cuts a backgrounded app off the network, so that answer is often
     * "can't reach" for every server. Nobody saw it happen and it says nothing about the
     * network the user comes back to; kept, it would flash above the list on return until
     * the refresh made then landed.
     */
    private var onScreen = true

    init {
        // A server signed in or out (from Settings, say) changes what the lists should hold:
        // fetch at once rather than wait for the next time the list is shown.
        viewModelScope.launch {
            accounts.states
                .map { states ->
                    accounts.sessions
                        .zip(
                            states,
                        ).filter { it.second is AuthState.SignedIn }
                        .map { it.first.serverId }
                        .toSet()
                }.distinctUntilChanged()
                .drop(1)
                .collect {
                    lastRefreshAt = 0L
                    start(silent = true)
                    if (store.finished.value != null) loadFinished(silent = true)
                }
        }
    }

    /**
     * Pull to refresh: the user asked, so the spinner shows. On the archive that means the
     * archive only — the running lists are refreshed whenever the screen is shown, and the
     * two answers cost two requests.
     */
    fun refresh(tab: GamesTab = GamesTab.YOUR_TURN) {
        if (tab == GamesTab.FINISHED) loadFinished(silent = false) else start(silent = false)
    }

    /** A row has finished its highlight, so it is no longer new. */
    fun onArrivalShown(id: GameId) = store.onArrivalShown(id)

    /** The name of the server [id] is on, for what the screen says about it. */
    fun serverName(id: GameId): String = serverName(id.server)

    fun serverName(server: ServerId): String = accounts.session(server).serverName

    /** The web page of a game Turnzen lists but cannot show ([GameSummary.onlyOnWeb]). */
    fun gameUrl(id: GameId): String? = accounts.session(id.server).gameUrl(id)

    /**
     * The marks of the servers signed in: an ended game of a server that is not — the demo's,
     * marked before its first sign-in — has no list to stand on.
     */
    private fun shownMarks(
        marks: GameMarks,
        states: List<AuthState>,
    ): GameMarks {
        val signedIn =
            accounts.sessions
                .zip(states)
                .filter { it.second is AuthState.SignedIn }
                .mapTo(HashSet()) { it.first.serverId }
        return marks.copy(ended = marks.ended.filter { it.id.server in signedIn })
    }

    /**
     * A server that signed the user out while another one stays signed in: one line in the
     * list, not a trip back to the sign-in screen (the other server's games are still here).
     */
    private fun signedOutLines(states: List<AuthState>): List<ServerProblem> =
        accounts.sessions.zip(states).mapNotNull { (session, state) ->
            val reason = (state as? AuthState.SignedOut)?.reason ?: return@mapNotNull null
            ServerProblem(title = "Signed out", message = reason, transient = false, server = session.serverId)
        }

    /**
     * A server that could not be refreshed but has games on screen says how old they are,
     * in place of the advice: the line sits above a list, and pulling it is the retry.
     */
    private fun problemsFor(failures: Map<ServerId, GoServerException>): List<ServerProblem> =
        failures.map { (server, e) ->
            val problem = problemFor(e, accounts.session(server).serverName).copy(server = server)
            val listedAt = store.listedAt.value[server]
            if (problem.transient && listedAt != null) {
                problem.copy(message = "Showing the list from ${Formatting.moment(listedAt)}.")
            } else {
                problem
            }
        }

    /**
     * The user switched to a tab. Only the archive has anything to do here: it is fetched
     * the first time it is looked at, and then left alone, because a finished game does not
     * change. [GamesStore.onGameEnded] drops the list when a game joins the archive, which
     * is what makes the next visit fetch it again.
     */
    fun onTabShown(tab: GamesTab) {
        if (tab == GamesTab.FINISHED && store.finished.value == null) loadFinished(silent = true)
    }

    private fun loadFinished(silent: Boolean) {
        if (finishedInFlight) return
        finishedInFlight = true
        if (!silent) transient.update { it.copy(refreshing = true, problems = emptyList()) }
        if (silent) transient.update { it.copy(checkingFinished = true) }
        viewModelScope.launch {
            try {
                val failures = store.refreshFinished()
                transient.update { it.copy(refreshing = false, problems = shownProblems(failures)) }
            } finally {
                finishedInFlight = false
                if (silent) transient.update { it.copy(checkingFinished = false) }
            }
        }
    }

    /**
     * Called whenever the list comes back into view — app start, returning from a game, or
     * resuming the app — so it is never the list from the last time it was opened.
     *
     * Silent: the games already on screen stay put and no spinner appears; rows update when
     * the answer lands. Skipped when a refresh finished moments ago, so walking through a
     * queue of games does not re-ask the server on every step back to the list.
     *
     * A refresh made here takes the problem lines down first: they are about an earlier
     * attempt, often hours old, and the network the user comes back to is usually a
     * different one. If the server still cannot be reached, the new attempt puts them back.
     */
    fun refreshOnShow() {
        onScreen = true
        if (System.nanoTime() - lastRefreshAt < MIN_AUTO_REFRESH_NANOS) return
        transient.update { it.copy(problems = emptyList()) }
        start(silent = true)
    }

    /** The list went out of view: the app was left, or a game opened over it. */
    fun onHidden() {
        onScreen = false
    }

    private fun shownProblems(failures: Map<ServerId, GoServerException>): List<ServerProblem> =
        if (onScreen) problemsFor(failures) else emptyList()

    private fun start(silent: Boolean) {
        if (inFlight) return
        inFlight = true
        if (!silent) transient.update { it.copy(refreshing = true, problems = emptyList()) }
        if (silent) transient.update { it.copy(checking = true) }
        viewModelScope.launch {
            try {
                // Failures are shown for a silent refresh too: they explain why the list, or
                // one server's part of it, looks unchanged.
                // The messages alongside the games: they explain the list, a new game or one
                // gone, so the two should land together. Their failures go unsaid: a server
                // that is down is already named by the games' own.
                val messages = async { inbox.refresh() }
                val failures = store.refresh()
                afterRefresh(failures)
                messages.await()
                if (failures.size < accounts.signedIn.size) lastRefreshAt = System.nanoTime()
                transient.update { it.copy(refreshing = false, problems = shownProblems(failures)) }
                loadEndedGames()
                warmFirstGame()
            } finally {
                inFlight = false
                if (silent) transient.update { it.copy(checking = false) }
            }
        }
    }

    /**
     * A "game result" message is worded from the finished game itself, which is on the archive
     * the Finished tab fetches — so a message about a game the app does not know as finished
     * fetches it, once, rather than leaving the message to say only that a game has ended.
     */
    private fun loadEndedGames() {
        val ended =
            inbox.messages.value.mapNotNull { (it.topic as? MessageTopic.GameEnded)?.game }
        if (ended.any { store.summary(it)?.isFinished != true }) loadFinished(silent = true)
    }

    private fun row(message: InboxMessage): MessageRow {
        val game =
            when (val topic = message.topic) {
                is MessageTopic.LadderChallenge -> topic.game

                is MessageTopic.GameEnded -> topic.game

                is MessageTopic.Notice -> topic.game

                // Not a game yet: it starts when the invitation is accepted.
                is MessageTopic.GameInvitation -> null

                MessageTopic.Conversation, is MessageTopic.TournamentInvitation -> null
            }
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

    fun openMessage(id: MessageId) = transient.update { it.copy(openMessage = id, messageError = null) }

    fun closeMessage() = transient.update { it.copy(openMessage = null, messageError = null, messageBusy = false) }

    /** Off the new pile, here and on the server. */
    fun dismissMessage(id: MessageId) = act(id, "Couldn't mark it as read") { inbox.dismiss(it) }

    fun reply(
        id: MessageId,
        text: String,
    ) = act(id, "Couldn't send the reply") { inbox.reply(it, text) }

    /** Accepting starts a game, so the lists are fetched again to show it. */
    fun answerInvitation(
        id: MessageId,
        accept: Boolean,
        text: String?,
    ) = act(id, if (accept) "Couldn't accept the invitation" else "Couldn't decline the invitation") {
        inbox.answerInvitation(it, accept, text)
        if (accept) {
            lastRefreshAt = 0L
            start(silent = true)
        }
    }

    /**
     * Runs [block] on the message [id]. The sheet closes once it has worked — the message has
     * left the list; a failure keeps it open with [failure] and the server's reason.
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

    /**
     * Download the record of the game at the top of "Your turn" once the list lands, so the
     * first game the user opens is already there. One game only: the rest of the queue is
     * warmed a game at a time from the board itself.
     */
    private fun warmFirstGame() {
        val first =
            store.yourTurn.value
                ?.firstOrNull()
                ?.id ?: return
        viewModelScope.launch { store.prefetch(first) }
    }
}
