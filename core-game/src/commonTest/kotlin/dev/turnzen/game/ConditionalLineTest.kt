package dev.turnzen.game

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConditionalLineTest {
    private val b = StoneColor.BLACK
    private val w = StoneColor.WHITE

    private fun p(
        col: Int,
        row: Int,
    ) = Point(col, row)

    private fun play(
        color: StoneColor,
        point: Point,
    ) = ColoredMove(color, Move.Play(point))

    private fun TrialVariation.placed(point: Point): TrialVariation = (place(point) as TrialOutcome.Placed).variation

    private fun trial(vararg points: Point): TrialVariation =
        points.fold(TrialVariation.start(Position.empty(19), b)) { v, pt -> v.placed(pt) }

    // The game had 10 moves; the user sent the 11th.
    private val earlier = List(10) { i -> play(if (i % 2 == 0) b else w, p(i, 0)) }
    private val mine = play(b, p(5, 5))
    private val line = ConditionalLine(armedAt = 11, pairs = listOf(p(6, 6) to p(7, 7), p(8, 8) to p(9, 9)))

    @Test
    fun `a trial is a line only on the user's own stone after the first`() {
        val t = trial(p(5, 5), p(6, 6), p(7, 7), p(8, 8), p(9, 9))
        assertNull(ConditionalLine.fromTrial(t, 1, 10))
        assertNull(ConditionalLine.fromTrial(t, 2, 10))
        assertEquals(ConditionalLine(11, listOf(p(6, 6) to p(7, 7))), ConditionalLine.fromTrial(t, 3, 10))
        assertNull(ConditionalLine.fromTrial(t, 4, 10))
        assertEquals(line, ConditionalLine.fromTrial(t, 5, 10))
        assertNull(ConditionalLine.fromTrial(t, 7, 10))
    }

    @Test
    fun `a pass in the line makes no line`() {
        val t = trial(p(5, 5)).pass().placed(p(7, 7))
        assertNull(ConditionalLine.fromTrial(t, 3, 10))
    }

    @Test
    fun `nothing has happened yet`() {
        val r = line.resolve(earlier + mine)
        assertEquals(ConditionalResolution.State.WAITING, r.state)
        assertEquals(line, r.remaining)
    }

    @Test
    fun `the expected reply makes the answer due`() {
        val r = line.resolve(earlier + mine + play(w, p(6, 6)))
        assertEquals(ConditionalResolution.State.ANSWER_DUE, r.state)
        assertEquals(p(7, 7), r.remaining?.firstAnswer)
    }

    @Test
    fun `another reply drops the line`() {
        val r = line.resolve(earlier + mine + play(w, p(1, 1)))
        assertEquals(ConditionalResolution.State.DEVIATED, r.state)
        assertEquals(12, r.deviatedAt)
        assertNull(r.remaining)
    }

    @Test
    fun `a pass is not the expected reply`() {
        val r = line.resolve(earlier + mine + ColoredMove(w, Move.Pass))
        assertEquals(ConditionalResolution.State.DEVIATED, r.state)
    }

    @Test
    fun `a played answer moves the line on and is remembered`() {
        val r = line.resolve(earlier + mine + play(w, p(6, 6)) + play(b, p(7, 7)))
        assertEquals(ConditionalResolution.State.WAITING, r.state)
        assertEquals(listOf(13), r.playedAt)
        assertEquals(ConditionalLine(13, listOf(p(8, 8) to p(9, 9))), r.remaining)
    }

    @Test
    fun `the whole line played is used up`() {
        val moves = earlier + mine + play(w, p(6, 6)) + play(b, p(7, 7)) + play(w, p(8, 8)) + play(b, p(9, 9))
        val r = line.resolve(moves)
        assertEquals(ConditionalResolution.State.USED_UP, r.state)
        assertEquals(listOf(13, 15), r.playedAt)
    }

    @Test
    fun `an answer made by hand elsewhere ends the line`() {
        val r = line.resolve(earlier + mine + play(w, p(6, 6)) + play(b, p(2, 2)))
        assertEquals(ConditionalResolution.State.GONE, r.state)
    }

    @Test
    fun `the user's own move taken back ends the line`() {
        assertEquals(ConditionalResolution.State.GONE, line.resolve(earlier).state)
    }
}
