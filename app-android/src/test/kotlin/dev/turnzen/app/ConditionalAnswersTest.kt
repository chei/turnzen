package dev.turnzen.app

import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.ConditionalAnswers
import dev.turnzen.app.data.ConditionalState
import dev.turnzen.app.data.ConditionalStore
import dev.turnzen.app.data.PendingAnswer
import dev.turnzen.app.data.PrefsConditionalStore
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.game.ConditionalLine
import dev.turnzen.game.Move
import dev.turnzen.game.Point
import dev.turnzen.goserver.ConditionalKeeper
import dev.turnzen.goserver.Credentials
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.MoveToken
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConditionalAnswersTest {
    private val game = GameId(DEMO_SERVER, "demo-9")

    // demo-9 has 12 moves and Black (the user) to play.
    private val mine = Point(0, 0) // A9
    private val reply = Point(1, 0) // B9
    private val answer = Point(0, 1) // A8
    private val line = ConditionalLine(armedAt = 13, pairs = listOf(reply to answer))

    private class Setup(
        val client: FakeTurnBasedGoServerClient = FakeTurnBasedGoServerClient(latencyMillis = 0),
        wrap: (TurnBasedGoServerClient) -> TurnBasedGoServerClient = { it },
    ) {
        val session = sessionFor(wrap(client))
        val store = ConditionalStore.InMemory()
        val answers = ConditionalAnswers(Accounts(listOf(session)), store)
    }

    /** Signs in, sends the user's move with [opponent] answering it, and arms [line]. */
    private suspend fun Setup.sendAndArm(opponent: Move) {
        session.signIn(Credentials("demo", "pw"))
        // The reply to the user's move, then passes, as the demo opponent always does.
        var replied = false
        client.opponentReply = { if (replied) Move.Pass else opponent.also { replied = true } }
        val token = client.game(game).summary.moveToken
        client.sendMove(game, token, Move.Play(mine), null)
        answers.arm(
            PendingAnswer(game, line, ConditionalKeeper.CLIENT, listNumber = 13, opponent = "BerndW", boardSize = 9),
        )
    }

    @Test
    fun `the expected reply gets the answer, once`() =
        runTest {
            val s = Setup()
            s.sendAndArm(Move.Play(reply))
            val played = s.answers.playDue(s.client.gamesAwaitingMe())
            assertEquals(1, played.size)
            assertEquals("B9", played[0].reply)
            assertEquals("A8", played[0].answer)
            val moves =
                s.client
                    .game(game)
                    .record.moves
            assertEquals(Move.Play(answer), moves[14].move)
            // The line is used up, and the answer is remembered as played from it.
            assertNull(s.answers.pending(game))
            assertEquals(setOf(15), s.answers.state.value.played[game])
            // Nothing is left to play on the next check.
            assertTrue(s.answers.playDue(s.client.gamesAwaitingMe()).isEmpty())
        }

    @Test
    fun `another reply drops the answer and plays nothing`() =
        runTest {
            val s = Setup()
            s.sendAndArm(Move.Play(Point(8, 8)))
            assertTrue(s.answers.playDue(s.client.gamesAwaitingMe()).isEmpty())
            assertEquals(
                14,
                s.client
                    .game(game)
                    .record.moves.size,
            )
            assertNull(s.answers.pending(game))
            assertEquals(14, s.answers.state.value.deviated[game])
        }

    @Test
    fun `a pass is not the expected reply`() =
        runTest {
            val s = Setup()
            s.sendAndArm(Move.Pass)
            assertTrue(s.answers.playDue(s.client.gamesAwaitingMe()).isEmpty())
            assertNull(s.answers.pending(game))
        }

    @Test
    fun `an answer the server could not take stays armed for the next check`() =
        runTest {
            var down = true
            val s =
                Setup { inner ->
                    object : TurnBasedGoServerClient by inner {
                        override suspend fun sendMove(
                            id: GameId,
                            token: MoveToken,
                            move: Move,
                            comment: String?,
                        ) {
                            if (down) throw GoServerException.Unreachable("offline")
                            inner.sendMove(id, token, move, comment)
                        }
                    }
                }
            s.sendAndArm(Move.Play(reply))
            assertTrue(s.answers.playDue(s.client.gamesAwaitingMe()).isEmpty())
            assertEquals(line, s.answers.pending(game)?.line)
            down = false
            assertEquals(1, s.answers.playDue(s.client.gamesAwaitingMe()).size)
        }

    @Test
    fun `an answer the server refuses is dropped`() =
        runTest {
            val s =
                Setup { inner ->
                    object : TurnBasedGoServerClient by inner {
                        override suspend fun sendMove(
                            id: GameId,
                            token: MoveToken,
                            move: Move,
                            comment: String?,
                        ): Unit = throw GoServerException.StaleGame()
                    }
                }
            s.sendAndArm(Move.Play(reply))
            assertTrue(s.answers.playDue(s.client.gamesAwaitingMe()).isEmpty())
            assertNull(s.answers.pending(game))
        }

    @Test
    fun `a list that has not moved on plays nothing and reads no game`() =
        runTest {
            var reads = 0
            val s =
                Setup { inner ->
                    object : TurnBasedGoServerClient by inner {
                        override suspend fun game(id: GameId) = inner.game(id).also { reads++ }
                    }
                }
            s.sendAndArm(Move.Play(reply))
            // The list as it stood before the reply: the user's own move is the last.
            val stale = s.client.gamesAwaitingMe().map { if (it.id == game) it.copy(moveNumber = 13) else it }
            assertTrue(s.answers.playDue(stale).isEmpty())
            assertEquals(0, reads)
            assertEquals(line, s.answers.pending(game)?.line)
        }

    @Test
    fun `the state survives a restart`() {
        val prefs = FakeSharedPreferences()
        val state =
            ConditionalState(
                pending =
                    mapOf(
                        game to PendingAnswer(game, line, ConditionalKeeper.SERVER, 13, "BerndW", 9),
                    ),
                played = mapOf(game to setOf(11, 15)),
                deviated = mapOf(GameId(DEMO_SERVER, "demo-13") to 40),
            )
        PrefsConditionalStore(prefs).save(state)
        assertEquals(state, PrefsConditionalStore(prefs).load())
    }
}
