package dev.turnzen.app

import dev.turnzen.app.notify.LiveIconChoice
import dev.turnzen.game.StoneColor
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.MoveToken
import dev.turnzen.goserver.Opponent
import dev.turnzen.goserver.PendingAction
import dev.turnzen.goserver.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class LiveIconChoiceTest {
    private val dgs = ServerId("dgs")
    private val ogs = ServerId("ogs")

    private fun game(
        server: ServerId,
        id: String,
    ) = GameSummary(
        id = GameId(server, id),
        opponent = Opponent("opp$id", null, null),
        myColor = StoneColor.BLACK,
        boardSize = 19,
        handicap = 0,
        moveNumber = 10,
        lastMoveAt = Instant.fromEpochSeconds(0),
        remainingTime = null,
        pendingAction = PendingAction.PLAY_MOVE,
        isMyTurn = true,
        moveToken = MoveToken("t"),
    )

    private fun games(
        server: ServerId,
        n: Int,
    ) = (1..n).map { game(server, "${server.value}$it") }

    @Test
    fun `switched off, the ordinary icon`() {
        assertNull(LiveIconChoice.stones(false, setOf(dgs), mapOf(dgs to games(dgs, 3))))
    }

    @Test
    fun `signed in nowhere, the ordinary icon rather than an empty board`() {
        assertNull(LiveIconChoice.stones(true, emptySet(), emptyMap()))
    }

    @Test
    fun `nothing waiting is the empty board`() {
        assertEquals(0, LiveIconChoice.stones(true, setOf(dgs), mapOf(dgs to emptyList())))
    }

    @Test
    fun `one stone per waiting game on every server`() {
        val waiting = mapOf(dgs to games(dgs, 2), ogs to games(ogs, 3))
        assertEquals(5, LiveIconChoice.stones(true, setOf(dgs, ogs), waiting))
    }

    @Test
    fun `a signed-out server's games are not counted`() {
        val waiting = mapOf(dgs to games(dgs, 2), ogs to games(ogs, 3))
        assertEquals(2, LiveIconChoice.stones(true, setOf(dgs), waiting))
    }

    @Test
    fun `at most twelve stones`() {
        assertEquals(12, LiveIconChoice.stones(true, setOf(dgs), mapOf(dgs to games(dgs, 20))))
    }

    @Test
    fun `a server that did not answer the check counts what the games list last showed`() {
        val known = games(dgs, 4) + games(ogs, 1)
        val merged = LiveIconChoice.merge(setOf(dgs, ogs), mapOf(ogs to games(ogs, 2)), known)
        assertEquals(4, merged.getValue(dgs).size)
        assertEquals(2, merged.getValue(ogs).size)
        assertEquals(6, LiveIconChoice.stones(true, setOf(dgs, ogs), merged))
    }

    @Test
    fun `with nothing known, a server that did not answer counts none`() {
        val merged = LiveIconChoice.merge(setOf(dgs), emptyMap(), null)
        assertEquals(0, LiveIconChoice.stones(true, setOf(dgs), merged))
    }
}
