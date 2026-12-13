package dev.turnzen.app.data

import dev.turnzen.game.DeadStones
import dev.turnzen.game.Point
import dev.turnzen.game.Position
import dev.turnzen.game.Replay
import dev.turnzen.game.StoneColor
import dev.turnzen.goserver.GameDetail
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.MoveToken
import dev.turnzen.goserver.PendingAction
import dev.turnzen.goserver.ScoreState
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.TournamentRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * What the last refresh brought into each running list: the rows the Games screen has not
 * yet drawn attention to. Consumed one row at a time, as each highlight plays out.
 */
data class Arrivals(
    val yourTurn: Set<GameId> = emptySet(),
    val allRunning: Set<GameId> = emptySet(),
)

/**
 * A game's scoring phase as the server last described it, held so that reopening the game
 * shows its marks at once instead of a plain board that switches to scoring a moment later.
 *
 * Tied to [token]: every mark sent or accepted is a move, so while the token stands the
 * server's marks cannot have changed.
 */
data class HeldScore(
    val token: MoveToken,
    val state: ScoreState,
    /** The taps of the device's guess at the dead stones; empty when there is none to make. */
    val guess: List<Point>,
)

/**
 * The game lists shown on the Games screen and used by the board screen's auto-advance.
 *
 * Three lists, all sorted with the most recent move first:
 * - [yourTurn]: games where it is the user's move (the "Your turn" tab, and the queue the
 *   board screen advances through after a Send).
 * - [allRunning]: every running game, whichever side is to move (the "All games" tab).
 * - [finished]: the tail of the archive, for the "Finished" tab. Fetched on its own, only
 *   when that tab is opened: finished games do not change, so polling them with every
 *   refresh would spend the server's quota on an answer that is already known.
 */
class GamesStore(
    private val accounts: Accounts,
    /** The taps that mark the guessed dead stones on a board nobody has marked yet. */
    private val guessDeadStones: (Position) -> List<Point> = { DeadStones.guessTaps(it) },
    /** Where the guess runs: it plays a few hundred games out, too much for the main thread. */
    private val computeContext: CoroutineContext = Dispatchers.Default,
    /** Where the running lists are kept between runs of the app. */
    private val cache: GamesCache = GamesCache.None,
    /** Where downloaded game records are kept between runs of the app. */
    private val records: RecordCache = RecordCache.None,
    /**
     * Where the records of finished games are kept: apart from the running ones, which each
     * refresh prunes to the running list, and pruned to the archive tab's list instead.
     */
    private val finishedRecords: RecordCache = RecordCache.None,
    /** Where the marks of games not looked at yet are kept between runs. See [GameMarks]. */
    private val marksStore: GameMarksStore = GameMarksStore.None,
    /** The names of tournaments seen in records, for games whose record has gone. */
    private val tournaments: TournamentNames = TournamentNames.None,
    private val now: () -> Instant = { Clock.System.now() },
    /**
     * Told what each answering server said is awaiting the user, after every [refresh]: the
     * user has now seen those games, so the notifications need not announce them.
     */
    private val onYourTurnSeen: (Map<ServerId, List<GameSummary>>) -> Unit = {},
) {
    // What the servers last said. The published lists below are these with [outgoing] applied.
    private val _yourTurn = MutableStateFlow<List<GameSummary>?>(null)
    private val _allRunning = MutableStateFlow<List<GameSummary>?>(null)
    private val shownYourTurn = MutableStateFlow<List<GameSummary>?>(null)
    private val shownAllRunning = MutableStateFlow<List<GameSummary>?>(null)

    /**
     * Games whose move is on its way (see [MoveOutbox]): the user has played, the server has
     * not heard yet. Shown as already played — a refresh while it is on the wire must not put
     * the game back into the queue the user has just worked past.
     */
    private var outgoing: Set<GameId> = emptySet()

    /**
     * Games the user has played in, by the move count their move made and the order the moves
     * were played in ([playedCount] at the time). A refresh that was already on the wire when
     * the move landed may carry the server's answer from before it, which would put the game
     * back in the queue with the old position; [refresh] reads such an answer against this.
     */
    private val played = HashMap<GameId, Played>()
    private var playedCount = 0L

    private data class Played(
        val moveNumber: Int,
        val order: Long,
    )

    private val _finished = MutableStateFlow<List<GameSummary>?>(null)
    private val _arrivals = MutableStateFlow(Arrivals())
    private val _marks = MutableStateFlow(marksStore.load())

    /**
     * Games that have left the running list since the last refresh, as that list described
     * them, and not yet found in the archive — the archive could not be reached, say. Looked
     * for again on the next refresh. Not kept on disk: a game lost here only misses its mark.
     */
    private var endedUnresolved: Map<GameId, GameSummary> = emptyMap()

    /**
     * Full records fetched ahead of time, so opening those games needs no download. Kept
     * small and in insertion order: the oldest entry is dropped once the cap is reached.
     * Only ever touched from the main dispatcher (view-model scopes), so a plain map is fine.
     */
    private val details = LinkedHashMap<GameId, GameDetail>()

    /** Scoring states of games in the scoring phase, kept like [details]. */
    private val scores = LinkedHashMap<GameId, HeldScore>()

    /** null until the first successful load. */
    val yourTurn: StateFlow<List<GameSummary>?> = shownYourTurn.asStateFlow()
    val allRunning: StateFlow<List<GameSummary>?> = shownAllRunning.asStateFlow()

    /** The most recently finished games, newest first. null until the tab asks for them. */
    val finished: StateFlow<List<GameSummary>?> = _finished.asStateFlow()

    /** What the last [refresh] changed, for the screen to highlight. See [Arrivals]. */
    val arrivals: StateFlow<Arrivals> = _arrivals.asStateFlow()

    /** The games just begun or just ended that the user has not opened yet. See [GameMarks]. */
    val marks: StateFlow<GameMarks> = _marks.asStateFlow()

    private val _listedAt = MutableStateFlow<Map<ServerId, Instant>>(emptyMap())

    /**
     * When each server's part of the running lists was fetched — in this run of the app or
     * an earlier one — for the screen to say how old a list is that could not be refreshed.
     */
    val listedAt: StateFlow<Map<ServerId, Instant>> = _listedAt.asStateFlow()

    init {
        // The lists from the last run, so the screen opens on the games rather than on a
        // spinner, and keeps them when a server is down. The first refresh replaces them.
        val held = cache.load()
        if (held.isNotEmpty()) {
            val at = now()
            _yourTurn.value =
                held.values.flatMap { aged(it.yourTurn, at - it.fetchedAt) }.sortedByDescending { it.lastMoveAt }
            _allRunning.value =
                held.values.flatMap { aged(it.allRunning, at - it.fetchedAt) }.sortedByDescending { it.lastMoveAt }
            _listedAt.value = held.mapValues { it.value.fetchedAt }
            publish()
        }
    }

    /**
     * [games] with each clock run down by [elapsed], the time since they were listed: both
     * players' clocks keep going while the app is not looking. Can only show less time than
     * the server would (a clock paused for a weekend or a vacation did not run), which is the
     * safe side to be wrong on. A clock whose wording was not understood is left as it was.
     */
    private fun aged(
        games: List<GameSummary>,
        elapsed: Duration,
    ): List<GameSummary> {
        if (!elapsed.isPositive()) return games
        return games.map { game ->
            val time = game.remainingTime
            val main = time?.main ?: return@map game
            game.copy(remainingTime = time.copy(main = (main - elapsed).coerceAtLeast(Duration.ZERO)))
        }
    }

    /** Writes [server]'s part of the running lists to [cache], under the time it was fetched. */
    private fun persist(server: ServerId) {
        val at = _listedAt.value[server] ?: return
        cache.save(
            server,
            CachedLists(
                fetchedAt = at,
                yourTurn = _yourTurn.value.orEmpty().filter { it.id.server == server },
                allRunning = _allRunning.value.orEmpty().filter { it.id.server == server },
            ),
        )
    }

    /** Brings the published lists in line with the servers' lists and [outgoing]. */
    private fun publish() {
        shownYourTurn.value = _yourTurn.value?.filterNot { it.id in outgoing }
        shownAllRunning.value =
            _allRunning.value?.map { if (it.id in outgoing) it.copy(isMyTurn = false) else it }
    }

    /**
     * [games] with the moves in [moves] applied to the games the server describes from before
     * them: such a game is the opponent's turn, at the move count the user's move made, and
     * leaves the [queue]. A game the server has at that count or later has the move already
     * (and the opponent may have answered it), so it is taken as the server has it.
     */
    private fun afterMoves(
        games: List<GameSummary>,
        moves: Map<GameId, Played>,
        queue: Boolean,
    ): List<GameSummary> {
        if (moves.isEmpty()) return games

        fun before(game: GameSummary) = moves[game.id]?.let { game.moveNumber < it.moveNumber } ?: false
        return if (queue) {
            games.filterNot(::before)
        } else {
            games.map {
                if (before(it)) it.copy(isMyTurn = false, moveNumber = moves.getValue(it.id).moveNumber) else it
            }
        }
    }

    /** A move in [id] has been handed to the outbox: show the game as played from now on. */
    fun hold(id: GameId) {
        outgoing = outgoing + id
        publish()
    }

    /** The move in [id] did not go through: the game is the user's turn again. */
    fun release(id: GameId) {
        outgoing = outgoing - id
        publish()
    }

    /**
     * Fetches both lists from every signed-in server, all calls at once, and merges them into
     * one list per tab — the question the list answers is "what do I have to play", not
     * "what is on DGS".
     *
     * One server failing does not cost the other's games: a server that did not answer keeps
     * the games it had in the lists. Failures are returned, by server, for the screen to name;
     * nothing is thrown.
     */
    suspend fun refresh(): Map<ServerId, GoServerException> {
        val sessions = accounts.signedIn
        val startedAfter = playedCount
        val answers =
            coroutineScope {
                sessions
                    .map { session ->
                        async {
                            session.serverId to
                                attempt {
                                    coroutineScope {
                                        val turn = async { session.call { it.gamesAwaitingMe() } }
                                        val running = async { session.call { it.myRunningGames() } }
                                        turn.await() to running.await()
                                    }
                                }
                        }
                    }.awaitAll()
            }
        val failures =
            answers
                .mapNotNull { (server, answer) ->
                    answer.exceptionOrNull()?.let {
                        server to
                            it as GoServerException
                    }
                }.toMap()
        // Nothing answered: the lists stay exactly as they were, unloaded ones included, so a
        // first load that failed still reads as "nothing to show" rather than "no games".
        if (sessions.isNotEmpty() && failures.size == sessions.size) return failures
        // Moves played while this refresh was on the wire: the answer may predate them.
        val late = played.filterValues { it.order > startedAfter }
        val fresh =
            answers
                .mapNotNull { (server, answer) ->
                    answer.getOrNull()?.let { (turn, running) ->
                        server to (afterMoves(turn, late, queue = true) to afterMoves(running, late, queue = false))
                    }
                }.toMap()
        // A move played before the refresh was asked for is in the answer, whatever it says.
        played.entries.removeAll { (id, move) -> id.server in fresh && move.order <= startedAfter }
        onYourTurnSeen(fresh.mapValues { it.value.first })
        // Games of a server that is signed in but did not answer stay as they were.
        val stale = failures.keys
        val turnList = merge(_yourTurn.value, stale, fresh.values.flatMap { it.first })
        val runningList = merge(_allRunning.value, stale, fresh.values.flatMap { it.second })
        noteBegunAndEnded(fresh)
        // Worked out before the lists are replaced: what is new is only knowable
        // against what was there. Replaces the previous arrivals rather than adding to
        // them, so an old highlight never plays several refreshes late.
        _arrivals.value =
            Arrivals(
                yourTurn = arrivalsIn(_yourTurn.value, turnList),
                allRunning = arrivalsIn(_allRunning.value, runningList),
            )
        _yourTurn.value = turnList
        _allRunning.value = runningList
        publish()
        val at = now()
        _listedAt.update { it + fresh.keys.associateWith { at } }
        fresh.keys.forEach(::persist)
        // Records of games that are no longer running there have nothing left to open.
        for (server in fresh.keys) {
            records.retain(
                server,
                runningList
                    .filter {
                        it.id.server == server
                    }.mapTo(HashSet()) { it.id },
            )
        }
        if (endedUnresolved.isNotEmpty()) resolveEnded()
        return failures
    }

    /**
     * Compares each answering server's lists with what they held before, and marks what
     * changed: a game the lists did not have has just begun, and a game they no longer have
     * has left them — ended, unless the archive says otherwise ([resolveEnded]).
     *
     * Only against a list that was there: the first time a server's games are seen, in this
     * run of the app or from the lists kept on disk, none of them is news. A game the user
     * resigned has already left the lists ([onGameEnded]), so it is not taken for one that
     * ended on them.
     */
    private fun noteBegunAndEnded(fresh: Map<ServerId, Pair<List<GameSummary>, List<GameSummary>>>) {
        val before = (_allRunning.value.orEmpty() + _yourTurn.value.orEmpty()).associateBy { it.id }
        var unopened = _marks.value.unopened
        for ((server, lists) in fresh) {
            val now = (lists.first + lists.second).mapTo(HashSet()) { it.id }
            if (server in _listedAt.value) {
                val held = before.filterKeys { it.server == server }
                unopened = unopened + (now - held.keys)
                endedUnresolved = endedUnresolved + held.filterKeys { it !in now }
            }
            // A mark on a game no longer running has done its work, whatever became of it.
            unopened = unopened.filterTo(LinkedHashSet()) { it.server != server || it in now }
        }
        updateMarks { it.copy(unopened = unopened) }
    }

    /**
     * Looks the games that left the running lists up in the archive. One found there has
     * ended, and goes on the running lists once more, as the archive describes it, until it
     * is opened. One the archive does not have was not finished (DGS deletes a game that
     * ends in its first moves) and is let go; a server that does not answer is asked again
     * on the next refresh.
     */
    private suspend fun resolveEnded() {
        val servers = endedUnresolved.keys.mapTo(HashSet()) { it.server }
        val answers =
            coroutineScope {
                accounts.signedIn
                    .filter { it.serverId in servers }
                    .map { session ->
                        async { session.serverId to attempt { session.call { it.myFinishedGames(FINISHED_LIMIT) } } }
                    }.awaitAll()
            }
        val archives = answers.mapNotNull { (server, answer) -> answer.getOrNull()?.let { server to it } }.toMap()
        if (archives.isEmpty()) return
        val found =
            endedUnresolved.keys
                .filter { it.server in archives }
                .mapNotNull { id -> archives.getValue(id.server).firstOrNull { it.id == id } }
        endedUnresolved = endedUnresolved.filterKeys { it.server !in archives }
        updateMarks { marks ->
            val ended = marks.ended.filterNot { old -> found.any { it.id == old.id } } + found
            marks.copy(ended = ended.sortedByDescending { it.lastMoveAt })
        }
        // An archive already on hand is out of date by these games; the answer brings it up
        // to date for the servers that gave one. One not fetched yet stays so: it would hold
        // only these servers' games.
        // The fresh copy of a game wins; the tab keeps the older games "Load older" brought.
        _finished.value?.let { held ->
            _finished.value =
                (archives.values.flatten() + held)
                    .distinctBy { it.id }
                    .sortedByDescending { it.lastMoveAt }
                    .take(finishedLimit)
        }
    }

    private fun updateMarks(change: (GameMarks) -> GameMarks) {
        val before = _marks.value
        val after = change(before)
        if (after == before) return
        _marks.value = after
        marksStore.save(after)
    }

    /**
     * The user has opened [id]: it is no longer news. A game just begun loses its mark, and
     * one just ended leaves the running lists, for the archive.
     */
    fun onOpened(id: GameId) {
        updateMarks { marks -> GameMarks(marks.unopened - id, marks.ended.filterNot { it.id == id }) }
    }

    /** The fresh games plus the held ones of the servers in [keep], newest move first. */
    private fun merge(
        held: List<GameSummary>?,
        keep: Set<ServerId>,
        fresh: List<GameSummary>,
    ): List<GameSummary> = (held.orEmpty().filter { it.id.server in keep } + fresh).sortedByDescending { it.lastMoveAt }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: GoServerException) {
            Result.failure(e)
        }

    /**
     * Which of [now] are news since [before]: a game the list did not have, or one that has
     * advanced a move and is waiting on the user — the opponent having moved is the case
     * the highlight exists for. A game the user has just played in has advanced a move too,
     * but it is the opponent's turn afterwards, so it does not flash their own move back.
     *
     * Empty when [before] is null: nothing has been on screen yet, and a first load that
     * lit up every row at once would say nothing about any of them.
     */
    private fun arrivalsIn(
        before: List<GameSummary>?,
        now: List<GameSummary>,
    ): Set<GameId> {
        if (before == null) return emptySet()
        val known = before.associate { it.id to it.moveNumber }
        return now
            .filter { game ->
                val was = known[game.id]
                was == null || (game.moveNumber > was && game.isMyTurn)
            }.map { it.id }
            .toSet()
    }

    /** The highlight for [id] has played out; it must not play again on the next look. */
    fun onArrivalShown(id: GameId) {
        _arrivals.update { Arrivals(it.yourTurn - id, it.allRunning - id) }
    }

    /**
     * Fetches the last few finished games. Deliberately not part of [refresh]: it is a
     * request the user pays for only when they look at the archive.
     */
    suspend fun refreshFinished(): Map<ServerId, GoServerException> {
        val sessions = accounts.signedIn
        val limit = finishedLimit
        val answers =
            coroutineScope {
                sessions
                    .map { session ->
                        async { session.serverId to attempt { session.call { it.myFinishedGames(limit) } } }
                    }.awaitAll()
            }
        val failures =
            answers
                .mapNotNull { (server, answer) ->
                    answer.exceptionOrNull()?.let {
                        server to
                            it as GoServerException
                    }
                }.toMap()
        if (sessions.isNotEmpty() && failures.size == sessions.size) return failures
        // The most recent across servers: the limit is the tab's, not each server's. A
        // server that filled its share may have more; one that fell short has given all.
        val merged = merge(_finished.value, failures.keys, answers.flatMap { it.second.getOrNull().orEmpty() })
        finishedHasMore =
            limit < FINISHED_MAX &&
            (merged.size > limit || answers.any { (_, answer) -> (answer.getOrNull()?.size ?: 0) >= limit })
        _finished.value = merged.take(limit)
        // The records of finished games no longer in the tab, or on the running list as just
        // ended, have nothing left to open them from.
        val kept = (_finished.value.orEmpty() + _marks.value.ended).mapTo(HashSet()) { it.id }
        for (server in sessions.map { it.serverId }.filter { it !in failures }) {
            finishedRecords.retain(server, kept.filterTo(HashSet()) { it.server == server })
        }
        return failures
    }

    /**
     * How many finished games the tab asks for: [FINISHED_LIMIT] at first, that many more
     * with every [loadOlderFinished], up to [FINISHED_MAX] (the most a server gives in one
     * page; the tab is the tail of the archive, not a way to browse all of it).
     */
    private var finishedLimit = FINISHED_LIMIT

    /** Whether [loadOlderFinished] could bring more, as the last fetch of the archive says. */
    var finishedHasMore: Boolean = false
        private set

    /** [FINISHED_LIMIT] more finished games: the whole list is asked for again, longer. */
    suspend fun loadOlderFinished(): Map<ServerId, GoServerException> {
        finishedLimit = (finishedLimit + FINISHED_LIMIT).coerceAtMost(FINISHED_MAX)
        return refreshFinished()
    }

    /**
     * The record already held for [id], if one was fetched or prefetched earlier — in this
     * run of the app or, kept on disk, an earlier one. The caller reuses it only while the
     * list agrees the game has not moved on.
     */
    fun cachedDetail(id: GameId): GameDetail? = details[id] ?: storedRecord(id)?.detail?.also { remember(it) }

    /**
     * True when the list's [listed] says nothing about the game that [held] has not caught
     * up with: no move past it, and not over while [held] still has the game running. The
     * second matters for a game that ends without a move — a count both players accepted, a
     * timeout in scoring: the move count stays put, and a record held from the scoring phase
     * would otherwise go on standing in for the finished game, without its count.
     */
    fun listAgrees(
        listed: GameSummary?,
        held: GameDetail,
    ): Boolean =
        listed == null ||
            (listed.moveNumber <= held.summary.moveNumber && (!listed.isFinished || held.summary.isFinished))

    /**
     * The record kept on disk for [id], however old, and when it was downloaded: what the
     * board falls back on when the server cannot be reached and nothing current is held.
     */
    fun storedRecord(id: GameId): StoredRecord? =
        // A game that has ended may still have its running record too, until the next
        // refresh prunes it: the finished one is the later.
        finishedRecords.read(id) ?: records.read(id)

    /**
     * [detail] with the user's clock as the games list last reported it. A held record is
     * reused for as long as the list agrees the game has not moved on, which on a slow game
     * is days — and the clock of the player to move runs all that while: a record cached at
     * 12 h left kept saying 12 h on the board long after the list said 3 h. The list is
     * fetched far more often, so while both describe the same move its clock is the fresher.
     * Only the user's own clock: the list carries no other.
     */
    fun withListClock(detail: GameDetail): GameDetail {
        val listed = summary(detail.summary.id) ?: return detail
        val time = listed.remainingTime
        if (listed.isFinished || listed.moveNumber != detail.summary.moveNumber || time == null) return detail
        if (time == detail.summary.remainingTime) return detail
        val info =
            detail.info?.let {
                if (detail.summary.myColor == StoneColor.BLACK) {
                    it.copy(black = it.black.copy(remainingTime = time))
                } else {
                    it.copy(white = it.white.copy(remainingTime = time))
                }
            }
        return detail.copy(summary = detail.summary.copy(remainingTime = time), info = info)
    }

    /**
     * [detail] with the opponent's icon from the games list when it has none. Records stored
     * before the icon was kept with them (up to 0.3.36) read back without one, and showed
     * the generated letter on the board while the list beside it had the picture.
     */
    fun withListIcon(detail: GameDetail): GameDetail {
        if (detail.summary.opponent.iconUrl != null) return detail
        val icon = summary(detail.summary.id)?.opponent?.iconUrl ?: return detail
        return detail.copy(summary = detail.summary.copy(opponent = detail.summary.opponent.copy(iconUrl = icon)))
    }

    /** Remember a record just downloaded, so reopening the game costs nothing. */
    fun cache(detail: GameDetail) {
        remember(detail)
        (if (detail.summary.isFinished) finishedRecords else records).write(StoredRecord(detail, now()))
    }

    private fun remember(detail: GameDetail) {
        val id = detail.summary.id
        detail.info?.tournament?.let { tournaments.remember(id.server, it) }
        details.remove(id)
        details[id] = detail
        while (details.size > MAX_CACHED_DETAILS) {
            details.remove(details.keys.first())
        }
    }

    /** The scoring state held for [id], if it is the one for the move [token] names. */
    fun cachedScore(
        id: GameId,
        token: MoveToken,
    ): HeldScore? = scores[id]?.takeIf { it.token == token }

    /**
     * Reads the scoring state of [detail], a game in its scoring phase, and works out the
     * device's guess at the dead stones; kept for the next time the game is opened.
     *
     * The guess is made only when the server holds no marks and the user is the one to mark:
     * the opponent's marks are what the user is there to review, and a guess shown while
     * waiting would be marks nobody can send.
     */
    suspend fun readScore(detail: GameDetail): HeldScore {
        val id = detail.summary.id
        val token = detail.summary.moveToken
        val state = accounts.session(id.server).call { it.scoreState(id, token) }
        val guess =
            if (state.deadStones.isNotEmpty() || !detail.summary.isMyTurn) {
                emptyList()
            } else {
                val position = Replay(detail.record).finalPosition
                withContext(computeContext) { guessDeadStones(position) }
            }
        val score = HeldScore(token, state, guess)
        scores.remove(id)
        scores[id] = score
        while (scores.size > MAX_CACHED_DETAILS) {
            scores.remove(scores.keys.first())
        }
        return score
    }

    /** Downloads under way, so that opening a game being warmed waits for that download. */
    private val downloads = HashMap<GameId, CompletableDeferred<GameDetail?>>()

    /**
     * Downloads [id]'s record and keeps it. A download of the same game already under way
     * (the warm-up after a refresh, usually) is joined rather than asked again, unless [join]
     * is false: after the server has said the game moved on, one begun earlier may predate it.
     * A joined download that fails leaves this call to ask for itself, so the error it throws
     * is its own.
     */
    suspend fun download(
        id: GameId,
        join: Boolean = true,
    ): GameDetail {
        if (join) downloads[id]?.await()?.let { return it }
        val mine = CompletableDeferred<GameDetail?>()
        downloads[id] = mine
        try {
            val detail = accounts.session(id.server).call { it.game(id) }
            cache(detail)
            mine.complete(detail)
            return detail
        } finally {
            // Failed or cancelled: whoever waits on it asks for itself.
            mine.complete(null)
            if (downloads[id] === mine) downloads.remove(id)
        }
    }

    /**
     * Download [id]'s record in the background so opening it is instantaneous — and, for a
     * game in scoring, its scoring state too, or the board would open without the marks
     * and switch to them a moment later. Skipped when a copy the games list agrees with is
     * already held, so a game that has not moved on costs nothing. Best effort: a failure
     * here never reaches the user, the game simply loads when they open it.
     */
    suspend fun prefetch(id: GameId) {
        try {
            warmOne(id)
        } catch (e: GoServerException) {
            // Never surfaced: the game is fetched for real when it is opened.
        }
    }

    /** [prefetch], letting the server's errors through: [warm] stops asking a server that limits it. */
    private suspend fun warmOne(id: GameId) {
        if (id in outgoing) return
        val known = cachedDetail(id)
        val detail =
            if (known != null && listAgrees(summary(id), known)) {
                known
            } else {
                download(id)
            }
        if (detail.summary.pendingAction != PendingAction.SCORE) return
        if (cachedScore(id, detail.summary.moveToken) == null) readScore(detail)
    }

    /**
     * Brings the record of every running game the list says has moved on up to date, so
     * that any of them opens at once — and those just ended on the running list, which
     * download once. Games that have not moved on cost nothing: the list is what says so,
     * one request for all of them, cheaper than asking about each.
     *
     * Your turn first, newest move first, as the list shows them. One game at a time per
     * server, the servers side by side, so a long list does not land on a server as a burst;
     * a server that says it is being asked too much is left alone until the next refresh.
     */
    suspend fun warmRunning() {
        val games =
            (shownYourTurn.value.orEmpty() + shownAllRunning.value.orEmpty() + _marks.value.ended)
                .distinctBy { it.id }
        warm(games.map { it.id })
    }

    /**
     * Downloads the finished games in the archive tab that are not kept yet. Once is enough:
     * a finished game does not change, so each costs a download the first time it is listed
     * and never again.
     */
    suspend fun warmFinished() {
        warm(_finished.value.orEmpty().map { it.id })
    }

    private suspend fun warm(ids: List<GameId>) {
        coroutineScope {
            ids.groupBy { it.server }.values.forEach { games ->
                launch {
                    for (id in games) {
                        try {
                            warmOne(id)
                        } catch (e: GoServerException.RateLimited) {
                            return@launch
                        } catch (e: GoServerException) {
                            // This one loads when it is opened; the next may still come.
                        }
                    }
                }
            }
        }
    }

    /**
     * Record that the user has just played their move in [id], which brought the game to
     * [moveNumber] moves. It leaves the "Your turn" queue, but stays in the running list now
     * on the opponent's turn, so the "All games" tab keeps showing it (without the "your
     * turn" marker) until the next refresh.
     *
     * The list's move count goes up with it: a board reopened on the game compares it with
     * the record it holds, and a count that stayed put would vouch for the position from
     * before the move.
     */
    fun onMovePlayed(
        id: GameId,
        moveNumber: Int,
    ) {
        // The cached record predates the move that was just sent, so it is no longer usable.
        details.remove(id)
        records.remove(id)
        scores.remove(id)
        onArrivalShown(id)
        outgoing = outgoing - id
        played[id] = Played(moveNumber, ++playedCount)
        _yourTurn.update { list -> list?.filterNot { it.id == id } }
        _allRunning.update { list ->
            list?.map {
                if (it.id == id) it.copy(isMyTurn = false, moveNumber = maxOf(it.moveNumber, moveNumber)) else it
            }
        }
        publish()
        persist(id.server)
    }

    /**
     * The game is over — the user resigned it. It leaves both lists and the record cache,
     * so the queue steps past it and the list does not show it until the next refresh.
     */
    fun onGameEnded(id: GameId) {
        played.remove(id)
        details.remove(id)
        records.remove(id)
        scores.remove(id)
        onArrivalShown(id)
        onOpened(id)
        _yourTurn.update { list -> list?.filterNot { it.id == id } }
        _allRunning.update { list -> list?.filterNot { it.id == id } }
        publish()
        persist(id.server)
        // The game has just joined the archive, which this copy predates: drop it so the
        // Finished tab fetches the list again rather than showing one without this game.
        _finished.value = null
    }

    /** [ref], the tournament [id] was played for, with its name where a record ever gave it. */
    fun tournament(
        id: GameId,
        ref: TournamentRef,
    ): TournamentRef = tournaments.resolve(id.server, ref)

    /**
     * The known summary for [id], if it is in either list. Lets the board screen draw the
     * header and an empty grid in their final position while the full record loads.
     */
    fun summary(id: GameId): GameSummary? =
        shownAllRunning.value?.firstOrNull { it.id == id }
            ?: shownYourTurn.value?.firstOrNull { it.id == id }
            ?: _marks.value.ended.firstOrNull { it.id == id }
            ?: _finished.value?.firstOrNull { it.id == id }

    /**
     * The next game strictly after [id] within the list the user is browsing: all running
     * games when [all] is true, otherwise the "your turn" queue. Does not wrap: null when
     * [id] is the last game (or not in the list), which the UI reads as "back to the list".
     *
     * Reads the servers' list, so [id] is found even while its own move is on its way; the
     * games after it whose moves are on their way too are stepped over.
     */
    fun nextAfter(
        id: GameId,
        all: Boolean = false,
    ): GameId? {
        val list = (if (all) _allRunning else _yourTurn).value ?: return null
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return null
        return list
            .drop(index + 1)
            .firstOrNull { all || it.id !in outgoing }
            ?.id
    }

    /**
     * The finished game after [id] in the Finished tab's list, newest first, so stepping on
     * goes further back in time. Null when [id] is the last game there (or not in it), which
     * the UI reads as "back to the list", as with [nextAfter].
     */
    fun nextFinishedAfter(id: GameId): GameId? {
        val list = _finished.value ?: return null
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return null
        return list.getOrNull(index + 1)?.id
    }

    /**
     * Signs [session] out and takes its games out of every list; the other servers' games
     * stay. Otherwise the next account to sign in on this phone would briefly see the
     * previous one's games.
     */
    suspend fun signOut(session: SessionManager) {
        forget(session.serverId)
        session.signOut()
    }

    /** A server was signed out: its games leave every list, the others stay. */
    fun forget(server: ServerId) {
        details.keys.removeAll { it.server == server }
        scores.keys.removeAll { it.server == server }
        played.keys.removeAll { it.server == server }
        _yourTurn.update { list -> list?.filterNot { it.id.server == server } }
        _allRunning.update { list -> list?.filterNot { it.id.server == server } }
        _finished.update { list -> list?.filterNot { it.id.server == server } }
        publish()
        endedUnresolved = endedUnresolved.filterKeys { it.server != server }
        updateMarks { marks ->
            GameMarks(
                marks.unopened.filterTo(LinkedHashSet()) { it.server != server },
                marks.ended.filterNot {
                    it.id.server ==
                        server
                },
            )
        }
        _listedAt.update { it - server }
        cache.forget(server)
        records.forget(server)
        finishedRecords.forget(server)
    }

    fun clear() {
        finishedLimit = FINISHED_LIMIT
        finishedHasMore = false
        _yourTurn.value = null
        _allRunning.value = null
        _finished.value = null
        _arrivals.value = Arrivals()
        endedUnresolved = emptyMap()
        updateMarks { GameMarks() }
        _listedAt.value = emptyMap()
        cache.clear()
        records.clear()
        finishedRecords.clear()
        details.clear()
        scores.clear()
        played.clear()
        publish()
    }

    private companion object {
        /** Enough for the game in view plus the lookahead and a little history. */
        const val MAX_CACHED_DETAILS = 8

        /**
         * How many finished games the archive tab holds. A plain number, not "as many as the
         * screen fits": the count has to mean the same thing on every device, and a list that
         * scrolls a little is no worse than one that hides games already paid for. Fifteen is
         * a few weeks of correspondence play — enough to find the game you are thinking of,
         * far short of an archive to browse.
         */
        const val FINISHED_LIMIT = 15

        /** The most "Load older" goes to: DGS gives at most 100 games in one page. */
        const val FINISHED_MAX = 90
    }
}
