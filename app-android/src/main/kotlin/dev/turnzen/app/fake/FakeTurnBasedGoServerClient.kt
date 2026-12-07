package dev.turnzen.app.fake

import dev.turnzen.app.data.GameMarks
import dev.turnzen.game.ColoredMove
import dev.turnzen.game.Coordinates
import dev.turnzen.game.DeadStones
import dev.turnzen.game.GameRecord
import dev.turnzen.game.GameResult
import dev.turnzen.game.Move
import dev.turnzen.game.PlayerInfo
import dev.turnzen.game.Point
import dev.turnzen.game.Replay
import dev.turnzen.game.ResultReason
import dev.turnzen.game.Scoring
import dev.turnzen.game.ScoringRules
import dev.turnzen.game.StoneColor
import dev.turnzen.goserver.CommentVisibility
import dev.turnzen.goserver.Credentials
import dev.turnzen.goserver.GameComment
import dev.turnzen.goserver.GameDetail
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameInfo
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.InvitationColor
import dev.turnzen.goserver.InvitationSettings
import dev.turnzen.goserver.LadderStanding
import dev.turnzen.goserver.MessageAuthor
import dev.turnzen.goserver.MessageFolder
import dev.turnzen.goserver.MessageId
import dev.turnzen.goserver.MessagePage
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.MoveToken
import dev.turnzen.goserver.Opponent
import dev.turnzen.goserver.PendingAction
import dev.turnzen.goserver.PlayerDetail
import dev.turnzen.goserver.RemainingTime
import dev.turnzen.goserver.ScoreState
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.SignInMethod
import dev.turnzen.goserver.SignedInUser
import dev.turnzen.goserver.TournamentRef
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * In-memory server for previews and for developing the UI without DGS. Sending a move
 * appends it to the record and lets the "opponent" answer with a pass.
 *
 * The demo build runs two of these, standing in for DGS and OGS, so a mixed games list can
 * be seen without accounts. [browserSignIn] makes one behave like OGS: it signs in "in the
 * browser", which here simply succeeds, and its comments are a request of their own rather
 * than part of the game.
 */
class FakeTurnBasedGoServerClient(
    private val latencyMillis: Long = 300,
    override val serverId: ServerId = ServerId("dgs"),
    override val serverName: String = "Demo server",
    private val browserSignIn: Boolean = false,
    /**
     * Gives this instance only its share of the demo games, for the demo build's two servers:
     * the browser-signed-in one gets the 9x9s, the other the rest. Off, it has them all.
     */
    private val shareGames: Boolean = false,
) : TurnBasedGoServerClient {
    override val registrationUrl = "https://www.dragongoserver.net/register.php"
    override val passwordDomain = if (browserSignIn) null else "www.dragongoserver.net"
    override val signInMethod: SignInMethod = if (browserSignIn) SignInMethod.BROWSER else SignInMethod.PASSWORD

    /** The demo opponent's answer to every move sent: a pass, unless a test says otherwise. */
    var opponentReply: (GameId) -> Move = { Move.Pass }

    private var signedIn = false
    private val user = SignedInUser("1", "demo", "Demo User", "8k")

    private class FakeGame(
        val id: GameId,
        val opponent: Opponent,
        val myColor: StoneColor,
        var record: GameRecord,
        var moveId: Int,
        var lastMoveAt: Instant,
        val remaining: RemainingTime,
        var awaitingMe: Boolean = true,
        /** True once the game has reached the scoring phase. */
        val scoring: Boolean = false,
        /** The dead stones both players are working from, as the server holds them. */
        val dead: MutableSet<Point> = LinkedHashSet(),
        /** Set when the game is over, which takes it out of [games] and into [archive]. */
        var result: GameResult? = null,
        var finished: Boolean = false,
        /** What the finished game did to the demo user's rating, in ranks. */
        var ratingChange: Double? = null,
        val comments: MutableList<GameComment> = mutableListOf(),
        /** The tournament the game is played for, as its record names it; null for a casual one. */
        val tournament: TournamentRef? = null,
    )

    // Split between the two demo servers when asked, so each has games of its own and the
    // list mixes them.
    private val games: MutableList<FakeGame> =
        when {
            !shareGames -> {
                mutableListOf(
                    demo19(serverId),
                    demo13(serverId),
                    demo9(serverId),
                    demoWaiting(serverId),
                    demoScoring(serverId),
                    demoScoring13(serverId),
                )
            }

            browserSignIn -> {
                mutableListOf(demoNew(serverId), demo9(serverId), demoWaiting(serverId))
            }

            else -> {
                mutableListOf(demo19(serverId), demo13(serverId), demoScoring(serverId), demoScoring13(serverId))
            }
        }

    /** Finished games, newest first — including the ones ended during this demo session. */
    private val archive: MutableList<FakeGame> =
        when {
            !shareGames -> mutableListOf(demoFinishedWin(serverId), demoFinishedLoss(serverId))
            browserSignIn -> mutableListOf(demoFinishedWin(serverId))
            else -> mutableListOf(demoResigned(serverId), demoFinishedLoss(serverId))
        }

    override suspend fun signIn(credentials: Credentials): SignedInUser {
        delay(latencyMillis)
        if (credentials.password == "wrong") throw GoServerException.InvalidCredentials()
        signedIn = true
        return user
    }

    override suspend fun signInInBrowser(openPage: (url: String) -> Unit): SignedInUser {
        delay(latencyMillis)
        signedIn = true
        return user
    }

    override suspend fun signOut() {
        signedIn = false
    }

    override suspend fun currentUser(): SignedInUser {
        if (!signedIn) throw GoServerException.SessionExpired()
        return user
    }

    override suspend fun gamesAwaitingMe(): List<GameSummary> {
        delay(latencyMillis)
        requireSession()
        return games.filter { it.awaitingMe }.map { it.summary() }
    }

    override suspend fun myRunningGames(): List<GameSummary> {
        delay(latencyMillis)
        requireSession()
        return games.map { it.summary() }
    }

    override suspend fun myFinishedGames(limit: Int): List<GameSummary> {
        delay(latencyMillis)
        requireSession()
        return archive.take(limit).map { it.summary() }
    }

    override suspend fun game(id: GameId): GameDetail {
        delay(latencyMillis)
        requireSession()
        val g = find(id)
        // Like OGS, the browser-signed-in server keeps its chat apart from the game.
        return GameDetail(
            g.summary(),
            g.record,
            g.info(),
            if (browserSignIn) null else g.comments.toList(),
            // A game that ended on a count keeps it, the marks it was agreed on included.
            finalScore =
                g.result
                    ?.takeIf { g.finished && it.by == ResultReason.POINTS }
                    ?.let { g.stateFor(g.dead).copy(result = it) },
        )
    }

    override suspend fun comments(id: GameId): List<GameComment> {
        delay(latencyMillis)
        requireSession()
        return find(id).comments.toList()
    }

    override suspend fun sendMove(
        id: GameId,
        token: MoveToken,
        move: Move,
        comment: String?,
    ) {
        delay(latencyMillis)
        requireSession()
        val g = find(id)
        if (token.value != g.moveId.toString()) throw GoServerException.StaleGame()
        val opponentColor = g.myColor.opposite
        comment?.trim()?.takeIf { it.isNotEmpty() }?.let {
            g.comments += GameComment(g.record.moves.size + 1, g.myColor, it)
        }
        g.record =
            g.record.copy(
                moves = g.record.moves + ColoredMove(g.myColor, move) + ColoredMove(opponentColor, opponentReply(id)),
            )
        g.moveId += 2
        g.lastMoveAt = Clock.System.now()
    }

    override suspend fun resign(
        id: GameId,
        token: MoveToken,
        comment: String?,
    ) {
        delay(latencyMillis)
        requireSession()
        val g = find(id)
        if (token.value != g.moveId.toString()) throw GoServerException.StaleGame()
        g.addComment(comment)
        // A resigned game is over, so it leaves both lists exactly as it would on a real
        // server — and turns up in the archive, which is also what a real server does.
        g.finish(GameResult(g.myColor.opposite, null, ResultReason.RESIGNATION))
    }

    /**
     * Scoring works here the way it works on a real server: the marks live on the server,
     * a client may preview toggles without committing them, and the score comes back with
     * the territory it is based on. The arithmetic is [Scoring]'s, the same code the app
     * shows live while marking.
     */
    override suspend fun scoreState(
        id: GameId,
        token: MoveToken,
        toggle: List<Point>,
    ): ScoreState {
        delay(latencyMillis)
        requireSession()
        val g = requireScoring(id)
        return g.stateFor(g.toggled(toggle))
    }

    override suspend fun disputeScore(
        id: GameId,
        token: MoveToken,
        toggle: List<Point>,
        comment: String?,
    ) {
        delay(latencyMillis)
        requireSession()
        val g = requireScoring(id)
        if (token.value != g.moveId.toString()) throw GoServerException.StaleGame()
        g.addComment(comment)
        val marked = g.toggled(toggle)
        g.dead.clear()
        g.dead += marked
        g.moveId += 1
        g.lastMoveAt = Clock.System.now()
        // The opponent now reviews the marks, so the turn passes exactly as after a move.
        g.awaitingMe = false
    }

    override suspend fun acceptScore(
        id: GameId,
        token: MoveToken,
        comment: String?,
    ) {
        delay(latencyMillis)
        requireSession()
        val g = requireScoring(id)
        if (token.value != g.moveId.toString()) throw GoServerException.StaleGame()
        g.addComment(comment)
        // The demo opponent always agrees, so accepting finishes the game.
        g.finish(g.stateFor(g.dead).result)
    }

    /** Keeps the user's message at the current position, as a server stores it with the act. */
    private fun FakeGame.addComment(comment: String?) {
        comment?.trim()?.takeIf { it.isNotEmpty() }?.let {
            comments += GameComment(record.moves.size, myColor, it)
        }
    }

    /** Ends a game: out of the running list, in at the top of the archive. */
    private fun FakeGame.finish(outcome: GameResult?) {
        games.remove(this)
        result = outcome
        finished = true
        // A plausible rating move, so the archive shows the same shape a real server does:
        // DGS counts in ranks, and one game is worth a fraction of a stone.
        ratingChange = if (outcome?.winner == myColor) 0.31 else -0.29
        awaitingMe = false
        lastMoveAt = Clock.System.now()
        archive.add(0, this)
    }

    private fun requireScoring(id: GameId): FakeGame {
        val g = find(id)
        if (!g.scoring) throw GoServerException.MoveRejected("invalid_action", "Game is not being scored")
        return g
    }

    /** The marks after replaying the taps, each flipping an area as DGS does. */
    private fun FakeGame.toggled(toggle: List<Point>): Set<Point> {
        val board = Replay(record).finalPosition.board
        return toggle.fold(dead.toSet()) { marked, point -> DeadStones.toggle(board, marked, point) }
    }

    private fun FakeGame.stateFor(marked: Set<Point>): ScoreState {
        val position = Replay(record).finalPosition
        val score = Scoring.score(position, marked, record.komi ?: 0.0, ScoringRules.TERRITORY)
        return ScoreState(
            result = score.result,
            rules = ScoringRules.TERRITORY,
            deadStones = marked,
            blackTerritory = score.territoryOf(StoneColor.BLACK),
            whiteTerritory = score.territoryOf(StoneColor.WHITE),
            dame = score.dame,
        )
    }

    /** The demo ladder: one challenge the user started, so the sheet has a standing to show. */
    override suspend fun ladderStandings(tournament: TournamentRef): Map<GameId, LadderStanding> =
        if (tournament.isLadder) {
            mapOf(GameId(serverId, "demo-13") to LadderStanding(12, opponentRank = 7, youAreChallenger = true))
        } else {
            emptyMap()
        }

    /**
     * The demo mailbox, on the password-signed-in server only (messages are a DGS feature):
     * one of each kind the new-messages block tells apart. Only in the demo build's pair of
     * servers ([shareGames]): a test double of its own starts with an empty mailbox.
     */
    private val inbox: MutableList<InboxMessage> =
        if (shareGames && !browserSignIn) demoMessages(serverId).toMutableList() else mutableListOf()

    /** The messages already read, and the ones the user sent: the rest of the mailbox. */
    private val readMail: MutableList<InboxMessage> =
        if (shareGames && !browserSignIn) demoReadMessages(serverId).toMutableList() else mutableListOf()
    private val sentMail: MutableList<InboxMessage> =
        if (shareGames && !browserSignIn) demoSentMessages(serverId).toMutableList() else mutableListOf()

    override val hasMessages: Boolean get() = !browserSignIn

    override suspend fun messages(
        folder: MessageFolder,
        offset: Int,
        limit: Int,
    ): MessagePage {
        delay(latencyMillis)
        requireSession()
        val all =
            when (folder) {
                MessageFolder.RECEIVED -> {
                    inbox.map { it.copy(unread = true) } +
                        readMail.map { it.copy(unread = false) }
                }

                MessageFolder.SENT -> {
                    sentMail.toList()
                }
            }.sortedByDescending { it.sentAt }
        return MessagePage(all.drop(offset).take(limit), hasMore = offset + limit < all.size)
    }

    override suspend fun markMessageUnread(id: MessageId) {
        delay(latencyMillis)
        requireSession()
        val message = readMail.firstOrNull { it.id == id } ?: return
        readMail.remove(message)
        inbox.add(0, message)
    }

    /** Puts [message] in the mailbox, for a test. */
    fun deliver(message: InboxMessage) {
        inbox.add(0, message)
    }

    override suspend fun newMessages(): List<InboxMessage> {
        delay(latencyMillis)
        requireSession()
        return inbox.toList()
    }

    override suspend fun dismissMessage(id: MessageId) {
        delay(latencyMillis)
        requireSession()
        val message = inbox.firstOrNull { it.id == id } ?: return
        if (message.awaitsAnswer) throw GoServerException.ServerError("move_msg", "$serverName kept the message")
        inbox.remove(message)
        readMail.add(0, message)
    }

    override suspend fun replyToMessage(
        message: InboxMessage,
        text: String,
    ) {
        delay(latencyMillis)
        requireSession()
        file(message)
        sentMail.add(0, sentBy(message, text))
    }

    /** Off the new pile into the read messages, as answering one does on a real server. */
    private fun file(message: InboxMessage) {
        val held = inbox.firstOrNull { it.id == message.id } ?: return
        inbox.remove(held)
        readMail.add(0, held.copy(awaitsAnswer = false))
    }

    private fun sentBy(
        message: InboxMessage,
        text: String,
    ) = InboxMessage(
        id = MessageId(serverId, "demo-sent-${sentMail.size + 100}"),
        from = MessageAuthor("1", user.handle, user.displayName, user.rank),
        sentAt = Clock.System.now(),
        subject = if (message.subject.startsWith("Re:")) message.subject else "Re: ${message.subject}",
        text = text,
        topic = MessageTopic.Conversation,
        canReply = false,
        to = message.from,
    )

    override suspend fun answerInvitation(
        message: InboxMessage,
        accept: Boolean,
        text: String?,
    ) {
        delay(latencyMillis)
        requireSession()
        file(message)
        if (!text.isNullOrBlank()) sentMail.add(0, sentBy(message, text))
        // An accepted invitation starts the game, as on a real server: it comes onto the
        // running list with the next refresh, which is how the demo shows a game just begun.
        val topic = message.topic as? MessageTopic.GameInvitation ?: return
        if (accept) games.add(0, invitedGame(topic, message.from))
    }

    /** The game an accepted invitation starts: an empty board, the user to move if black. */
    private fun invitedGame(
        topic: MessageTopic.GameInvitation,
        from: MessageAuthor?,
    ): FakeGame {
        val settings = topic.settings
        val myColor = if (settings?.myColor == InvitationColor.WHITE) StoneColor.WHITE else StoneColor.BLACK
        val me = PlayerInfo(user.displayName, user.rank)
        val them = PlayerInfo(from?.handle ?: "opponent", from?.rank)
        return FakeGame(
            id = topic.game ?: GameId(serverId, "demo-invited"),
            opponent = Opponent(from?.handle ?: "opponent", from?.displayName, from?.rank),
            myColor = myColor,
            record =
                GameRecord(
                    boardSize = settings?.boardSize ?: 19,
                    komi = settings?.komi ?: 6.5,
                    black = if (myColor == StoneColor.BLACK) me else them,
                    white = if (myColor == StoneColor.WHITE) me else them,
                ),
            moveId = 0,
            lastMoveAt = Clock.System.now(),
            remaining = RemainingTime("10d", 10.days, "+ 1d"),
            awaitingMe = myColor == StoneColor.BLACK,
        )
    }

    override fun tournamentUrl(tournament: TournamentRef): String =
        when {
            !browserSignIn -> "https://www.dragongoserver.net/tournaments/view_tournament.php?tid=${tournament.id}"
            tournament.isLadder -> "https://online-go.com/ladder/${tournament.id}"
            else -> "https://online-go.com/tournament/${tournament.id}"
        }

    override fun gameUrl(id: GameId): String =
        if (browserSignIn) {
            "https://online-go.com/game/${id.value}"
        } else {
            "https://www.dragongoserver.net/game.php?gid=${id.value}"
        }

    override fun exportSession(): String? = if (signedIn) "demo" else null

    override fun restoreSession(session: String) {
        signedIn = session == "demo"
    }

    private fun requireSession() {
        if (!signedIn) throw GoServerException.SessionExpired()
    }

    private fun find(id: GameId) =
        games.firstOrNull { it.id == id }
            ?: archive.firstOrNull { it.id == id }
            ?: throw GoServerException.ServerError("unknown_game", "Unknown game")

    /**
     * The marks a demo starts with ([GameMarks]): the game just begun and the one just ended,
     * as if the lists had been seen once before they happened. A real start marks nothing,
     * which would leave the demo without them until the user made a game begin or end.
     */
    fun demoMarks(): GameMarks =
        GameMarks(
            unopened = games.filter { it.id.value == DEMO_NEW }.mapTo(LinkedHashSet()) { it.id },
            ended = archive.filter { it.id.value == DEMO_RESIGNED }.map { it.summary() },
        )

    private fun FakeGame.summary() =
        GameSummary(
            id = id,
            opponent = opponent,
            myColor = myColor,
            boardSize = record.boardSize,
            handicap = record.handicap,
            moveNumber = record.moves.size,
            lastMoveAt = lastMoveAt,
            // A finished game has no clock left to report, exactly as DGS reports none.
            remainingTime = if (finished) null else remaining,
            pendingAction =
                when {
                    finished -> PendingAction.OTHER
                    scoring -> PendingAction.SCORE
                    else -> PendingAction.PLAY_MOVE
                },
            isMyTurn = awaitingMe && !finished,
            moveToken = MoveToken(moveId.toString()),
            isFinished = finished,
            result = result,
            ratingChange = ratingChange,
            rated = true,
            // As DGS's lists do: the id only. The name is in the record.
            tournament = tournament?.let { TournamentRef(id = it.id) },
        )

    /** The demo server's stand-in for what DGS reports about a game beyond the summary. */
    private fun FakeGame.info(): GameInfo {
        val prisoners = Replay(record).finalPosition.prisoners

        fun side(color: StoneColor): PlayerDetail {
            val player = if (color == StoneColor.BLACK) record.black else record.white
            val mine = color == myColor
            return PlayerDetail(
                handle = if (mine) user.handle else opponent.handle,
                displayName = if (mine) user.displayName else opponent.displayName,
                rank = player.rank,
                country = if (mine) "ch" else "de",
                rankAtStart = player.rank,
                prisoners = prisoners[color] ?: 0,
                remainingTime = remaining,
                // The opponent's move is this one's mirror: the ranks one side takes are
                // the ranks the other gives up.
                ratingChange = ratingChange?.let { if (mine) it else -it },
            )
        }
        return GameInfo(
            black = side(StoneColor.BLACK),
            white = side(StoneColor.WHITE),
            komi = record.komi,
            handicap = record.handicap,
            ruleset = "Japanese",
            rated = true,
            timeLimit = "F: 30d (+ 1d)",
            weekendClock = true,
            startedAt = lastMoveAt.minus(40.days),
            tournament = tournament,
        )
    }

    private companion object {
        fun moves(
            size: Int,
            labels: String,
        ): List<ColoredMove> {
            var color = StoneColor.BLACK
            return labels.split(' ').filter { it.isNotBlank() }.map { label ->
                val point = checkNotNull(Coordinates.parse(label, size)) { "bad label $label" }
                ColoredMove(color, Move.Play(point)).also { color = color.opposite }
            }
        }

        fun demo19(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 19,
                    komi = 6.5,
                    moves =
                        moves(
                            19,
                            "Q16 D4 Q4 D16 R14 C14 F17 F3 D3 E3 C3 C4 D2 B4 O17 Q10 R10 Q9 R9 Q8 R7 P12 O3 K16 " +
                                "K17 J16 H17 L16 K4 K3 J3 L3 L4 M4 L5 M3 R12 Q12 Q13 P13 P14 O14",
                        ),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("mkvtl", "7k"),
                )
            return FakeGame(
                id = GameId(server, "demo-19"),
                opponent = Opponent("mkvtl", null, "7k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(18.minutes),
                remaining = RemainingTime("3d 4h", 3.days + 4.hours, "+ 1d * 10"),
                comments =
                    mutableListOf(
                        GameComment(2, StoneColor.WHITE, "Hi, have a good game!"),
                        GameComment(
                            record.moves.size,
                            StoneColor.WHITE,
                            "I wasn't sure about O14. We'll see.",
                        ),
                        GameComment(
                            record.moves.size,
                            StoneColor.WHITE,
                            "Nice fight in the top right",
                            CommentVisibility.EVERYONE,
                        ),
                    ),
            )
        }

        fun demo13(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 13,
                    komi = 0.5,
                    handicap = 2,
                    setupBlack = listOf(Coordinates.parse("D10", 13)!!, Coordinates.parse("K4", 13)!!),
                    moves =
                        moves(13, "D4 K10 C7 G3 F10 K7 E3 J4").map { it.copy(color = it.color.opposite) },
                    black = PlayerInfo("hana_go", "9k"),
                    white = PlayerInfo("Demo User", "8k"),
                )
            return FakeGame(
                id = GameId(server, "demo-13"),
                opponent = Opponent("hana_go", null, "9k"),
                myColor = StoneColor.WHITE,
                record = record,
                moveId = record.moves.size + 1,
                lastMoveAt = Clock.System.now().minus(2.hours),
                remaining = RemainingTime("6h", 6.hours, "+ 15d / 8"),
                tournament =
                    TournamentRef(
                        id = "1042",
                        name = "Turnzen Demo Ladder (13x13)",
                        kind = "Dragon Ladder",
                        isLadder = true,
                        round = 1,
                        roundCount = 1,
                    ),
            )
        }

        const val DEMO_NEW = "demo-new"
        const val DEMO_RESIGNED = "demo-resigned"

        /** A challenge the user sent, accepted an hour ago: an empty board, the user to play. */
        fun demoNew(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 19,
                    komi = 6.5,
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("ayumi", "7k"),
                )
            return FakeGame(
                id = GameId(server, DEMO_NEW),
                opponent = Opponent("ayumi", "Ayumi", "7k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = 0,
                lastMoveAt = Clock.System.now().minus(1.hours),
                remaining = RemainingTime("7d", 7.days, "+ 1d"),
            )
        }

        /** A game the opponent resigned while the app was not looking. */
        fun demoResigned(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 13,
                    komi = 6.5,
                    moves = moves(13, "D4 K10 K4 D10 C7 G3 F10 K7 J8 H9"),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("rokuro", "8k"),
                )
            return FakeGame(
                id = GameId(server, DEMO_RESIGNED),
                opponent = Opponent("rokuro", null, "8k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(2.hours),
                remaining = RemainingTime("–"),
                awaitingMe = false,
                result = GameResult(StoneColor.BLACK, null, ResultReason.RESIGNATION),
                finished = true,
                ratingChange = 0.27,
            )
        }

        fun demo9(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 9,
                    komi = 5.5,
                    moves = moves(9, "C7 G3 G7 C3 E7 E3 F4 F5 G5 E5 D5 D4"),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("BerndW", "6k"),
                )
            return FakeGame(
                id = GameId(server, "demo-9"),
                opponent = Opponent("BerndW", "Bernd", "6k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(1.days),
                remaining = RemainingTime("5d", 5.days, "+ 1d"),
                comments = mutableListOf(GameComment(record.moves.size, StoneColor.WHITE, "Your move, Demo!")),
            )
        }

        /**
         * A 9x9 that has run to two passes and is waiting to be scored. One white stone sits
         * stranded inside black's area: while it counts as alive the whole top of the board is
         * nobody's, and marking it dead turns that into eighteen points and a prisoner — which
         * is the point of the marking step, in one tap.
         */
        fun demoScoring(server: ServerId): FakeGame {
            val size = 9

            fun point(label: String) = checkNotNull(Coordinates.parse(label, size)) { "bad label $label" }
            val moves = ArrayList<ColoredMove>()
            val columns = listOf("A", "B", "C", "D", "E", "F", "G", "H", "J")
            for (column in columns) {
                moves += ColoredMove(StoneColor.BLACK, Move.Play(point("${column}7")))
                moves += ColoredMove(StoneColor.WHITE, Move.Play(point("${column}5")))
            }
            moves += ColoredMove(StoneColor.BLACK, Move.Pass)
            moves += ColoredMove(StoneColor.WHITE, Move.Play(point("D8")))
            moves += ColoredMove(StoneColor.BLACK, Move.Pass)
            moves += ColoredMove(StoneColor.WHITE, Move.Pass)
            val record =
                GameRecord(
                    boardSize = size,
                    komi = 6.5,
                    moves = moves,
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("kaya_r", "8k"),
                )
            return FakeGame(
                id = GameId(server, "demo-scoring"),
                opponent = Opponent("kaya_r", null, "8k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(40.minutes),
                remaining = RemainingTime("2d", 2.days, "+ 1d * 10"),
                scoring = true,
            )
        }

        /**
         * A 13x13 from a real game, scored after two passes, with two dead white corners on
         * the right: six lone stones in the top right and a chain in the bottom right. It is
         * the position that made marking go by area — one chain at a time it took seven taps —
         * and the board opens with both corners guessed dead. Laid out as setup stones, since
         * the moves that led here are not what the demo is about.
         */
        fun demoScoring13(server: ServerId): FakeGame {
            val rows =
                listOf(
                    "......OXX..X.",
                    ".....O.OX.O.O",
                    "...O..OOXX.O.",
                    ".....OOOOXXXO",
                    "....OXXXOOXO.",
                    "..O..OOXXX.XO",
                    ".OO..O.OX.XXX",
                    "OOXOO.OOOX.XO",
                    "OXXO.OXXX.XOO",
                    "X.XOOX...XXXO",
                    ".XXOXXX.XOOOO",
                    "...XXXX..X...",
                    ".......XXX.X.",
                )
            val black = ArrayList<Point>()
            val white = ArrayList<Point>()
            rows.forEachIndexed { row, line ->
                line.forEachIndexed { col, c ->
                    when (c) {
                        'X' -> black += Point(col, row)
                        'O' -> white += Point(col, row)
                    }
                }
            }
            val record =
                GameRecord(
                    boardSize = 13,
                    komi = 6.5,
                    setupBlack = black,
                    setupWhite = white,
                    firstToMove = StoneColor.WHITE,
                    moves = listOf(ColoredMove(StoneColor.WHITE, Move.Pass), ColoredMove(StoneColor.BLACK, Move.Pass)),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("ricardo_m", "9k"),
                )
            return FakeGame(
                id = GameId(server, "demo-scoring-13"),
                opponent = Opponent("ricardo_m", null, "9k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(3.hours),
                remaining = RemainingTime("12h", 12.hours, "+ 1d"),
                scoring = true,
            )
        }

        /** A game where the opponent is to move: shows in "All games" but not "Your turn". */
        fun demoWaiting(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 19,
                    komi = 6.5,
                    // Odd number of moves: last is Black's, so White (the opponent) is to move.
                    moves = moves(19, "Q16 D4 Q4 D16 C14"),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("kaya_go", "5k"),
                )
            return FakeGame(
                id = GameId(server, "demo-waiting"),
                opponent = Opponent("kaya_go", null, "5k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(5.hours),
                remaining = RemainingTime("9d", 9.days, "+ 1d"),
                awaitingMe = false,
            )
        }

        /**
         * An archived win on points, so the Finished tab has something in it from the start.
         * It ends the way every scored game ends — two passes — which is also what the
         * board's opening cursor has to step over.
         */
        fun demoFinishedWin(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 9,
                    komi = 6.5,
                    moves =
                        moves(9, "E5 G7 C3 G3 E7 E3 D4 F4 F5 G5 G4 H4") +
                            ColoredMove(StoneColor.BLACK, Move.Pass) +
                            ColoredMove(StoneColor.WHITE, Move.Pass),
                    black = PlayerInfo("Demo User", "8k"),
                    white = PlayerInfo("nori_88", "8k"),
                )
            return FakeGame(
                id = GameId(server, "demo-done-win"),
                opponent = Opponent("nori_88", null, "8k"),
                myColor = StoneColor.BLACK,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(3.days),
                remaining = RemainingTime("–"),
                awaitingMe = false,
                result = GameResult(StoneColor.BLACK, 12.5, ResultReason.POINTS),
                finished = true,
                ratingChange = 0.34,
            )
        }

        /** And an archived loss, because a list of only wins would flatter the demo. */
        fun demoFinishedLoss(server: ServerId): FakeGame {
            val record =
                GameRecord(
                    boardSize = 19,
                    komi = 6.5,
                    moves = moves(19, "Q16 D4 Q4 D16 R14 C14 F17 F3 D3 E3 C3 C4"),
                    black = PlayerInfo("tsuke_42", "6k"),
                    white = PlayerInfo("Demo User", "8k"),
                )
            return FakeGame(
                id = GameId(server, "demo-done-loss"),
                opponent = Opponent("tsuke_42", null, "6k"),
                myColor = StoneColor.WHITE,
                record = record,
                moveId = record.moves.size,
                lastMoveAt = Clock.System.now().minus(9.days),
                remaining = RemainingTime("–"),
                awaitingMe = false,
                result = GameResult(StoneColor.BLACK, null, ResultReason.RESIGNATION),
                finished = true,
                ratingChange = -0.25,
                tournament =
                    TournamentRef(
                        id = "1043",
                        name = "Turnzen Demo League (19x19)",
                        kind = "Public League",
                        round = 3,
                        roundCount = 5,
                    ),
            )
        }

        /** Older, read messages, enough of them that the Messages screen has pages to load. */
        fun demoReadMessages(server: ServerId): List<InboxMessage> {
            val now = Clock.System.now()
            val players =
                listOf(
                    MessageAuthor("22", "mkvtl", "Mika", "5k"),
                    MessageAuthor("31", "kito", "Kito Sato", "7k"),
                    MessageAuthor("44", "hana_go", null, "4k"),
                )
            return (1..60).map { n ->
                val sentAt = now.minus((n * 2 + 10).days)
                if (n % 3 == 0) {
                    val from = players[n % players.size]
                    InboxMessage(
                        id = MessageId(server, "demo-old-$n"),
                        from = from,
                        sentAt = sentAt,
                        subject = "About our game",
                        text = "Message number $n from ${from.handle}. Good luck in the league!",
                        topic = MessageTopic.Conversation,
                        canReply = true,
                    )
                } else {
                    InboxMessage(
                        id = MessageId(server, "demo-old-$n"),
                        from = null,
                        sentAt = sentAt,
                        subject = "Game result",
                        text = "",
                        topic = MessageTopic.GameEnded(GameId(server, "demo-old-game-$n")),
                        canReply = false,
                    )
                }
            }
        }

        fun demoSentMessages(server: ServerId): List<InboxMessage> {
            val now = Clock.System.now()
            return listOf(
                InboxMessage(
                    id = MessageId(server, "demo-sent-2"),
                    from = MessageAuthor("1", "demo", "Demo User", "8k"),
                    sentAt = now.minus(3.days),
                    subject = "Re: About our game",
                    text = "Thanks, you too!",
                    topic = MessageTopic.Conversation,
                    canReply = false,
                    to = MessageAuthor("22", "mkvtl", "Mika", "5k"),
                ),
                InboxMessage(
                    id = MessageId(server, "demo-sent-1"),
                    from = MessageAuthor("1", "demo", "Demo User", "8k"),
                    sentAt = now.minus(20.days),
                    subject = "Re: Rematch?",
                    text = "Sure, send me an invitation.",
                    topic = MessageTopic.Conversation,
                    canReply = false,
                    to = MessageAuthor("44", "hana_go", null, "4k"),
                ),
            )
        }

        fun demoMessages(server: ServerId): List<InboxMessage> {
            val now = Clock.System.now()

            fun id(n: Int) = MessageId(server, "demo-msg-$n")
            return listOf(
                InboxMessage(
                    id = id(4),
                    from = null,
                    sentAt = now.minus(2.hours),
                    subject = "Challenge started for tournament #119",
                    text = "",
                    topic =
                        MessageTopic.LadderChallenge(
                            "119",
                            GameId(server, "demo-13"),
                            challengerRank = 12,
                            yourRank = 7,
                        ),
                    canReply = false,
                ),
                InboxMessage(
                    id = id(3),
                    from = MessageAuthor("31", "kito", "Kito Sato", "7k"),
                    sentAt = now.minus(5.hours),
                    subject = "Game invitation",
                    text = "Fancy a quick 13x13?",
                    topic =
                        MessageTopic.GameInvitation(
                            GameId(server, "demo-invited"),
                            InvitationSettings(
                                boardSize = 13,
                                rated = true,
                                ruleset = "Japanese",
                                timeLimit = "F: 10d + 1d",
                                handicap = 1,
                                komi = 0.5,
                                myColor = InvitationColor.BLACK,
                            ),
                        ),
                    canReply = true,
                    awaitsAnswer = true,
                ),
                InboxMessage(
                    id = id(2),
                    from = MessageAuthor("22", "mkvtl", "Mika", "5k"),
                    sentAt = now.minus(1.days),
                    subject = "Our game",
                    text =
                        "Thanks for the game! I'll be travelling next week, so my moves may be slow.\n" +
                            "See you on the board.",
                    topic = MessageTopic.Conversation,
                    canReply = true,
                ),
                InboxMessage(
                    id = id(1),
                    from = null,
                    sentAt = now.minus(9.days),
                    subject = "Game result",
                    text = "The result in the game: tsuke_42 (B) vs. Demo User (W) was: Black wins by resignation",
                    topic = MessageTopic.GameEnded(GameId(server, "demo-done-loss")),
                    canReply = false,
                ),
            )
        }
    }
}
