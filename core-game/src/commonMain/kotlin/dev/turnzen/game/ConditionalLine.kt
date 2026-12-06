package dev.turnzen.game

/**
 * Answers prepared in advance: "if they play [Pair.first], play [Pair.second]", one pair after
 * another down a single line. Made when the user sends a move with a longer trial line behind
 * it, and kept until it is used up or the game goes another way.
 *
 * Pure bookkeeping on the game's move list: [resolve] says, for the moves the game holds now,
 * what has become of the line. Who plays an answer (the server, or the phone) is not its
 * business.
 */
data class ConditionalLine(
    /**
     * How many moves the game record holds once the user's own move, the one this line was
     * sent with, is in it. The first expected reply is the move at this index.
     */
    val armedAt: Int,
    /** (expected reply, answer), in order; never empty. */
    val pairs: List<Pair<Point, Point>>,
) {
    init {
        require(pairs.isNotEmpty()) { "A conditional line needs at least one answer" }
    }

    val firstReply: Point
        get() = pairs.first().first

    val firstAnswer: Point
        get() = pairs.first().second

    /** What became of the line, given every move the game now holds. */
    fun resolve(moves: List<ColoredMove>): ConditionalResolution {
        var line: ConditionalLine = this
        val played = mutableListOf<Int>()
        while (true) {
            val at = line.armedAt
            when {
                moves.size < at -> {
                    // The user's own move is no longer in the game (taken back).
                    return ConditionalResolution(null, played, ConditionalResolution.State.GONE)
                }

                moves.size == at -> {
                    return ConditionalResolution(line, played, ConditionalResolution.State.WAITING)
                }

                moves[at].point != line.firstReply -> {
                    return ConditionalResolution(
                        null,
                        played,
                        ConditionalResolution.State.DEVIATED,
                        deviatedAt = at + 1,
                    )
                }

                moves.size == at + 1 -> {
                    return ConditionalResolution(line, played, ConditionalResolution.State.ANSWER_DUE)
                }

                moves[at + 1].point != line.firstAnswer -> {
                    // Someone else answered: the user, by hand, somewhere else.
                    return ConditionalResolution(null, played, ConditionalResolution.State.GONE)
                }

                else -> {
                    played += at + 2
                    val rest = line.pairs.drop(1)
                    if (rest.isEmpty()) {
                        return ConditionalResolution(null, played, ConditionalResolution.State.USED_UP)
                    }
                    line = ConditionalLine(at + 2, rest)
                }
            }
        }
    }

    /** The line once its first pair has been played. Null when that was the last pair. */
    fun advanced(): ConditionalLine? = if (pairs.size == 1) null else ConditionalLine(armedAt + 2, pairs.drop(1))

    companion object {
        /**
         * The line a trial variation holds up to [depth] stones, sent from a game whose record
         * holds [moveCount] moves. Null unless [depth] ends on one of the user's own stones
         * after the first (3, 5, …) and every stone up to it is a stone, not a pass.
         */
        fun fromTrial(
            trial: TrialVariation,
            depth: Int,
            moveCount: Int,
        ): ConditionalLine? {
            if (depth < 3 || depth % 2 == 0 || depth > trial.size) return null
            val points = trial.moves.take(depth).map { it.point ?: return null }
            return ConditionalLine(
                armedAt = moveCount + 1,
                pairs = points.drop(1).chunked(2).map { (reply, answer) -> reply to answer },
            )
        }
    }
}

/** What [ConditionalLine.resolve] found. */
data class ConditionalResolution(
    /** What is still waiting to be played; null once nothing is. */
    val remaining: ConditionalLine?,
    /** The move numbers (1-based, as the board counts them) of answers already in the game. */
    val playedAt: List<Int>,
    val state: State,
    /** The move number of the reply that was not the one expected, for [State.DEVIATED]. */
    val deviatedAt: Int? = null,
) {
    enum class State {
        /** The opponent has not answered yet. */
        WAITING,

        /** The opponent played the expected reply; [remaining]'s first answer is due. */
        ANSWER_DUE,

        /** Every answer has been played. */
        USED_UP,

        /** The opponent played something else. */
        DEVIATED,

        /** The game went on without the line: the user moved by hand, or a move was taken back. */
        GONE,
    }
}
