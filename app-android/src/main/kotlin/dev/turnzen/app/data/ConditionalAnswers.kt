package dev.turnzen.app.data

import android.content.Context
import android.content.SharedPreferences
import dev.turnzen.game.ConditionalLine
import dev.turnzen.game.ConditionalResolution
import dev.turnzen.game.Coordinates
import dev.turnzen.game.GameRecord
import dev.turnzen.game.Move
import dev.turnzen.game.PlayResult
import dev.turnzen.game.Point
import dev.turnzen.game.Replay
import dev.turnzen.game.Rules
import dev.turnzen.goserver.ConditionalKeeper
import dev.turnzen.goserver.GameDetail
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.PendingAction
import dev.turnzen.goserver.ServerId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * An answer the user armed by sending a move with a longer trial line behind it (see
 * `docs/conditional-moves.md`). Kept on this device only: no server knows of it unless its
 * [keeper] is the server.
 */
data class PendingAnswer(
    val gameId: GameId,
    val line: ConditionalLine,
    /** Who plays it: the server (OGS took it), or this app (DGS, or OGS refused it). */
    val keeper: ConditionalKeeper,
    /**
     * The games list's move number ([GameSummary.moveNumber]) once the user's move is in the
     * game: a list showing exactly one more means the opponent has made exactly one move. Kept
     * apart from [ConditionalLine.armedAt], which counts the record's moves, as a server may
     * count handicap stones in one and not the other.
     */
    val listNumber: Int,
    val opponent: String,
    val boardSize: Int,
) {
    /** "N15": the reply expected next. */
    val replyLabel: String
        get() = Coordinates.label(line.firstReply, boardSize)

    /** "N16": the answer to it. */
    val answerLabel: String
        get() = Coordinates.label(line.firstAnswer, boardSize)

    /** The list says nothing has happened since the line was armed. */
    fun waitingIn(summary: GameSummary?): Boolean =
        summary != null && !summary.isFinished && !summary.isMyTurn && summary.moveNumber == listNumber
}

/** Everything kept about conditional answers, across runs of the app. */
data class ConditionalState(
    val pending: Map<GameId, PendingAnswer> = emptyMap(),
    /** Per game, the move numbers (1-based, as the board counts) of answers played from a line. */
    val played: Map<GameId, Set<Int>> = emptyMap(),
    /** Per game, the move number of a reply that was not the one expected, once seen. */
    val deviated: Map<GameId, Int> = emptyMap(),
)

/** An answer this app has just played, for the notification that says so. */
data class PlayedAnswer(
    val gameId: GameId,
    val opponent: String,
    val reply: String,
    val answer: String,
    /** How many moves the game holds with the answer in it, in the list's counting. */
    val listNumber: Int,
)

/** Where [ConditionalState] is kept between runs. */
interface ConditionalStore {
    fun load(): ConditionalState

    fun save(state: ConditionalState)

    /** No persistence, for tests. */
    class InMemory(
        private var held: ConditionalState = ConditionalState(),
    ) : ConditionalStore {
        override fun load() = held

        override fun save(state: ConditionalState) {
            held = state
        }
    }
}

/** [ConditionalStore] in the app's private preferences, as one JSON entry. */
class PrefsConditionalStore internal constructor(
    private val prefs: SharedPreferences,
) : ConditionalStore {
    constructor(context: Context) : this(context.getSharedPreferences("turnzen_conditional", Context.MODE_PRIVATE))

    override fun load(): ConditionalState =
        prefs.getString(KEY, null)?.let(ConditionalCodec::decode) ?: ConditionalState()

    override fun save(state: ConditionalState) = prefs.edit().putString(KEY, ConditionalCodec.encode(state)).apply()

    private companion object {
        const val KEY = "state"
    }
}

/**
 * The armed answers, and the one place that plays them.
 *
 * The rules for playing without a tap are strict (see the design): an answer goes only when
 * the game is exactly one move on from where it was armed, that move is the expected reply,
 * and the answer is legal there. The send carries the move token the game was just read
 * with, so on DGS a game that changed in between refuses it.
 */
class ConditionalAnswers(
    private val accounts: Accounts,
    private val store: ConditionalStore,
) {
    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<ConditionalState> = _state.asStateFlow()

    /** One playing pass at a time: the background check and the screens may both ask. */
    private val playing = Mutex()

    fun pending(id: GameId): PendingAnswer? = _state.value.pending[id]

    /** Whether any answer waits for this app to play it: the background check must keep running. */
    val anyForClient: Boolean
        get() =
            _state.value.pending.values
                .any { it.keeper == ConditionalKeeper.CLIENT }

    fun arm(answer: PendingAnswer) =
        change { s ->
            s.copy(
                pending = s.pending + (answer.gameId to answer),
                deviated = s.deviated - answer.gameId,
            )
        }

    /** Drops [id]'s answer here, and on the server when the server holds it. */
    suspend fun cancel(id: GameId) {
        val answer = pending(id) ?: return
        change { it.copy(pending = it.pending - id) }
        if (answer.keeper == ConditionalKeeper.SERVER) {
            try {
                accounts.session(id.server).call { it.setConditionalMoves(id, null) }
            } catch (e: GoServerException) {
                // Nothing more to do from here: the server keeps its copy, and plays it if the
                // reply comes. Put it back, so the board keeps saying so.
                change { it.copy(pending = it.pending + (id to answer)) }
                throw e
            }
        }
    }

    /** Every waiting answer dropped, on the servers too (the setting was switched off). */
    suspend fun cancelAll() {
        for (id in _state.value.pending.keys
            .toList()) {
            try {
                cancel(id)
            } catch (e: GoServerException) {
                change { it.copy(pending = it.pending - id) }
            }
        }
    }

    /**
     * Brings [id]'s bookkeeping in line with the moves its record holds: answers that are in
     * the game are remembered as played, a reply other than the expected one is remembered as
     * such, and a line the game has left behind is dropped. Returns the resolution, or null when
     * nothing was pending.
     */
    fun reconcile(
        id: GameId,
        record: GameRecord,
    ): ConditionalResolution? {
        val answer = pending(id) ?: return null
        val resolution = answer.line.resolve(record.moves)
        apply(answer, resolution)
        return resolution
    }

    /**
     * Plays every answer that is due among [games] (the lists just read from one or more
     * servers), for the answers this app keeps. Reads the game once more before sending, for
     * its moves and a token that is current. Returns what was played.
     */
    suspend fun playDue(games: Collection<GameSummary>): List<PlayedAnswer> =
        playing.withLock {
            val byId = games.associateBy { it.id }
            val due =
                _state.value.pending.values.filter { answer ->
                    val summary = byId[answer.gameId] ?: return@filter false
                    answer.keeper == ConditionalKeeper.CLIENT &&
                        summary.isMyTurn &&
                        !summary.isFinished &&
                        summary.pendingAction == PendingAction.PLAY_MOVE &&
                        summary.moveNumber == answer.listNumber + 1
                }
            due.mapNotNull { playOne(it) }
        }

    /** For the board: [id]'s answer is due, so play it now (if this app keeps it). */
    suspend fun playNow(id: GameId): PlayedAnswer? =
        playing.withLock {
            val answer = pending(id)?.takeIf { it.keeper == ConditionalKeeper.CLIENT } ?: return@withLock null
            playOne(answer)
        }

    /**
     * Drops the answers of [server]'s games that are no longer running, given the server's
     * full list of running games.
     */
    fun prune(
        server: ServerId,
        running: Collection<GameSummary>,
    ) {
        val live = running.filter { !it.isFinished }.mapTo(HashSet()) { it.id }
        change { s ->
            val gone = s.pending.keys.filter { it.server == server && it !in live }
            if (gone.isEmpty()) s else s.copy(pending = s.pending - gone.toSet())
        }
    }

    private suspend fun playOne(answer: PendingAnswer): PlayedAnswer? {
        val id = answer.gameId
        val session = accounts.session(id.server)
        val detail: GameDetail =
            try {
                session.call { it.game(id) }
            } catch (e: GoServerException) {
                // The next check tries again; nothing has been decided.
                return null
            }
        val resolution = answer.line.resolve(detail.record.moves)
        apply(answer, resolution)
        if (resolution.state != ConditionalResolution.State.ANSWER_DUE) return null
        val line = resolution.remaining ?: return null
        val summary = detail.summary
        if (!summary.isMyTurn || summary.isFinished || summary.pendingAction != PendingAction.PLAY_MOVE) {
            return null
        }
        val replay = Replay(detail.record)
        val color = replay.finalPosition.toMove
        val move = Move.Play(line.firstAnswer)
        if (Rules.play(replay.finalPosition, color, move) !is PlayResult.Legal) {
            change { it.copy(pending = it.pending - id) }
            return null
        }
        try {
            session.call { it.sendMove(id, summary.moveToken, move) }
        } catch (e: GoServerException.StaleGame) {
            change { it.copy(pending = it.pending - id) }
            return null
        } catch (e: GoServerException.MoveRejected) {
            change { it.copy(pending = it.pending - id) }
            return null
        } catch (e: GoServerException) {
            // Not delivered: the next check tries again while the rules still hold.
            return null
        }
        val playedAt = detail.record.moves.size + 1
        val reply = Coordinates.label(line.firstReply, answer.boardSize)
        val answerLabel = Coordinates.label(line.firstAnswer, answer.boardSize)
        change { s ->
            val next = line.advanced()
            s.copy(
                pending =
                    if (next == null) {
                        s.pending - id
                    } else {
                        s.pending + (id to answer.copy(line = next, listNumber = summary.moveNumber + 2))
                    },
                played = s.played + (id to (s.played[id].orEmpty() + playedAt)),
            )
        }
        return PlayedAnswer(id, answer.opponent, reply, answerLabel, summary.moveNumber + 1)
    }

    private fun apply(
        answer: PendingAnswer,
        resolution: ConditionalResolution,
    ) {
        val id = answer.gameId
        change { s ->
            val played =
                if (resolution.playedAt.isEmpty()) {
                    s.played
                } else {
                    s.played + (id to (s.played[id].orEmpty() + resolution.playedAt))
                }
            val remaining = resolution.remaining
            val pending =
                when {
                    remaining == null -> {
                        s.pending - id
                    }

                    remaining == answer.line -> {
                        s.pending
                    }

                    else -> {
                        val advancedBy = remaining.armedAt - answer.line.armedAt
                        s.pending + (id to answer.copy(line = remaining, listNumber = answer.listNumber + advancedBy))
                    }
                }
            val deviated = resolution.deviatedAt?.let { s.deviated + (id to it) } ?: s.deviated
            if (pending == s.pending && played == s.played && deviated == s.deviated) {
                s
            } else {
                ConditionalState(pending, played, deviated)
            }
        }
    }

    private fun change(transform: (ConditionalState) -> ConditionalState) {
        var changed = false
        _state.update { before ->
            transform(before).also { changed = it != before }
        }
        if (changed) store.save(_state.value)
    }
}

/** The stored form of [ConditionalState]. Anything that does not read back is dropped. */
internal object ConditionalCodec {
    private const val VERSION = 1

    fun encode(state: ConditionalState): String =
        buildJsonObject {
            put("v", VERSION)
            put(
                "pending",
                buildJsonArray {
                    state.pending.values.forEach { a ->
                        add(
                            buildJsonObject {
                                put("server", a.gameId.server.value)
                                put("id", a.gameId.value)
                                put("armedAt", a.line.armedAt)
                                put(
                                    "pairs",
                                    buildJsonArray {
                                        a.line.pairs.forEach { (reply, answer) ->
                                            add(
                                                buildJsonArray {
                                                    add(JsonPrimitive(reply.col))
                                                    add(JsonPrimitive(reply.row))
                                                    add(JsonPrimitive(answer.col))
                                                    add(JsonPrimitive(answer.row))
                                                },
                                            )
                                        }
                                    },
                                )
                                put("keeper", a.keeper.name)
                                put("listNumber", a.listNumber)
                                put("opponent", a.opponent)
                                put("boardSize", a.boardSize)
                            },
                        )
                    }
                },
            )
            put("played", games(state.played.mapValues { it.value.toList() }))
            put("deviated", games(state.deviated.mapValues { listOf(it.value) }))
        }.toString()

    private fun games(map: Map<GameId, List<Int>>) =
        buildJsonArray {
            map.forEach { (id, numbers) ->
                add(
                    buildJsonObject {
                        put("server", id.server.value)
                        put("id", id.value)
                        put("moves", buildJsonArray { numbers.forEach { add(JsonPrimitive(it)) } })
                    },
                )
            }
        }

    fun decode(text: String): ConditionalState? =
        try {
            val root = Json.parseToJsonElement(text) as JsonObject
            if (root.long("v") != VERSION.toLong()) {
                null
            } else {
                val pending =
                    (root["pending"] as JsonArray).map { it as JsonObject }.associate { o ->
                        val id = GameId(ServerId(o.string("server")!!), o.string("id")!!)
                        val pairs =
                            (o["pairs"] as JsonArray).map { pair ->
                                val n = (pair as JsonArray).map { (it as JsonPrimitive).content.toInt() }
                                Point(n[0], n[1]) to Point(n[2], n[3])
                            }
                        id to
                            PendingAnswer(
                                gameId = id,
                                line = ConditionalLine(o.long("armedAt")!!.toInt(), pairs),
                                keeper = ConditionalKeeper.valueOf(o.string("keeper")!!),
                                listNumber = o.long("listNumber")!!.toInt(),
                                opponent = o.string("opponent")!!,
                                boardSize = o.long("boardSize")!!.toInt(),
                            )
                    }
                ConditionalState(
                    pending = pending,
                    played = games(root["played"]).mapValues { it.value.toSet() },
                    deviated = games(root["deviated"]).mapValues { it.value.first() },
                )
            }
        } catch (e: RuntimeException) {
            null
        }

    private fun games(element: JsonElement?): Map<GameId, List<Int>> =
        (element as JsonArray).map { it as JsonObject }.associate { o ->
            GameId(ServerId(o.string("server")!!), o.string("id")!!) to
                (o["moves"] as JsonArray).map { (it as JsonPrimitive).content.toInt() }
        }
}
