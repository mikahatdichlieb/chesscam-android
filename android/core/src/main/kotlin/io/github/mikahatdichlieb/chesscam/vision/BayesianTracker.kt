// Ported from @chesscam/recorder 0.4.2, src/vision/bayesianTracker.ts (MIT, © 2026 ChessCam; see
// THIRD_PARTY_NOTICES.txt). Android addition: illegal castles are weighed as ways the game may have gone on, but never
// shown (see illegalCastles).
package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.EMPTY
import io.github.mikahatdichlieb.chesscam.chess.MovesPair
import io.github.mikahatdichlieb.chesscam.chess.NUM_LABELS
import io.github.mikahatdichlieb.chesscam.chess.Position
import io.github.mikahatdichlieb.chesscam.chess.illegalCastles
import io.github.mikahatdichlieb.chesscam.chess.pieceToLabel
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

// The game as the tracker sees it: the position it looks for moves from, and the moves and replies from there.
// movesPairs must be a new list for each new position, as that is how the tracker knows the game has moved on: it
// starts again whenever the list changes, and after playing a move for good it waits for a new one.
class TrackerGame(val movesPairs: List<MovesPair>, val position: Position)

// A move to play. A greedy move is shown provisionally, until its reply confirms it, and a different move may still
// replace it, or a null san retracts it when belief drops back below the threshold.
data class TrackerMove(val san: String?, val greedy: Boolean)

data class BayesianOptions(
    // Chance that the game moves on by one more move, per REFERENCE_INTERVAL. Like evidenceWeight, it is scaled to the
    // time between frames, so the tracker behaves the same however many frames a second the device manages.
    val moveChance: Double = 0.01,
    // Temperature for the model's probabilities: each square's become softmax(log p / temperature), as the model is
    // overconfident
    val temperature: Double = 3.0,
    // Share of each square's probability spread evenly over all labels, so a hand over one square can't rule out a move
    val floor: Double = 0.05,
    // Power each frame's evidence is raised to, per REFERENCE_INTERVAL: below 1 at 4 frames a second, as consecutive
    // frames are not independent. A frame twice as far from the last counts twice as much.
    val evidenceWeight: Double = 2.5,
    // How sure the tracker must be of a move before showing it, and of a move with a reply before playing it for good.
    // Above 0.5, so only one move can pass it at a time.
    val threshold: Double = 0.95,
    // Chance that the model read a frame with the board turned half way round, as it sometimes does in endgames, when
    // where the pieces stand no longer shows which side is White. Each way is weighed by how well it explains the
    // frame either way round, so a frame read turned round counts for the right squares instead of looking like every
    // piece moved. 0 reads every frame as it comes.
    val flipChance: Double = 0.05,
)
// The defaults were set for chessq-chesscam-mnv4m-320-v1 and kept since, by replaying 42 recorded blitz games with
// the beam (see the recorder's bayesianTracker.ts for how).

// The time between frames, in ms, that moveChance and evidenceWeight are given for: the app's 4 frames a second
const val REFERENCE_INTERVAL = 250.0

// The most a frame counts for, in ms, so one frame after a stall can't carry seconds of evidence
const val MAX_INTERVAL = 1000.0

// One way the game may have gone on since the last move played: a move, or a move and its reply
private class Hypothesis(
    // Its first move, as an index into the tracker's firsts
    val first: Int,
    // The reply's UCI, for a pair
    val second: String?,
    // For a pair, the index of the hypothesis of its first move alone
    val parent: Int,
    // The squares it changes, and the label each ends with
    val squares: IntArray,
    val labels: IntArray,
)

// Decides which move each frame's probabilities show by keeping a probability for every way the game may have gone
// on since the last move played: no move, any legal move, or any move and reply. Each frame shifts a little of it
// along to the next move, then weighs each way by how well it explains the frame. Once a move's share (alone or with
// any reply) passes the threshold it is shown provisionally, as a greedy move, and once its share with a reply does,
// it is played for good and the tracker looks on from there. Until then a different move can replace it, such as when
// a piece is put down and picked up again. A move whose destination the frames don't show stays split with the other
// moves of the same piece, so it is not shown on a guess.
//
// The app doesn't use it on its own: BeamTracker runs one for each way the game may have gone, splitting where one
// plays a move for good, so a move can still be taken back.
class BayesianTracker(private val options: BayesianOptions = BayesianOptions()) {
    private var movesPairs: List<MovesPair>? = null
    private var hypotheses: List<Hypothesis> = emptyList()

    // The label on each square in the position the hypotheses start from
    private var root = IntArray(64)

    // Each first move, and how many single moves and replies there are, worked out once per position. The legal moves
    // come first, then any illegal castles, which have no SAN and are never shown.
    private var firsts: List<String> = emptyList()
    private var moveCount = 0

    // Each first move's group: the same move, but for the piece a pawn promotes to. A pair can't tell a group's moves
    // apart when the reply takes the new piece, and the model often can't either, so the threshold is on a group's
    // share, and the move picked from it is the one with the largest share (the queen, on a tie).
    private var groups = IntArray(0)
    private var groupCount = 0
    private var replies = IntArray(0)

    // Whether each first move ends the game (checkmate or stalemate), so no reply can ever confirm it. Such a move is
    // played for good once shown, or the board being cleared after the game would lose it.
    private var ends = BooleanArray(0)

    // The share of no move, and of each way. Each frame's shares are worked out in next, then the two are swapped.
    private var none = 1.0
    private var belief = DoubleArray(0)
    private var next = DoubleArray(0)

    // Each frame's log-probability of each label on each square, and each way's evidence
    private val logs = DoubleArray(64 * NUM_LABELS)
    private var evidence = DoubleArray(0)

    // The move just played for good, until the game moves on to the position after it
    private var played: String? = null

    // The move shown provisionally, if any
    private var shown: String? = null

    // When the last frame came, in ms
    private var lastTime: Double? = null

    // How well the last frame fitted the game so far: its log-probability given the position, with every way the game
    // may have gone on weighed by its share, scaled by evidenceWeight. Unlike the evidence, which is against the
    // position not changing, it can be compared between trackers following different games (BeamTracker).
    var frameLogLikelihood = 0.0
        private set

    // A copy that goes on from here independently
    fun clone(): BayesianTracker {
        val copy = BayesianTracker(options)
        copy.movesPairs = movesPairs
        copy.hypotheses = hypotheses
        copy.root = root
        copy.firsts = firsts
        copy.moveCount = moveCount
        copy.groups = groups
        copy.groupCount = groupCount
        copy.replies = replies
        copy.ends = ends
        copy.none = none
        copy.belief = belief.copyOf()
        copy.next = DoubleArray(next.size)
        copy.evidence = DoubleArray(evidence.size)
        copy.played = played
        copy.shown = shown
        copy.lastTime = lastTime
        copy.frameLogLikelihood = frameLogLikelihood
        return copy
    }

    // Goes on as if `san` had not been played: drops every way through it, shares the rest out again, and returns the
    // share it had, which a tracker that played it (a clone from before) takes instead
    fun exclude(san: String): Double {
        var dropped = 0.0
        for (i in hypotheses.indices) {
            if (firsts[hypotheses[i].first] == san) {
                dropped += belief[i]
                belief[i] = 0.0
            }
        }
        val kept = 1 - dropped
        if (kept > 0) {
            none /= kept
            for (i in belief.indices) belief[i] /= kept
        }
        played = null
        shown = null
        return dropped
    }

    // `update` is a 64x13 state in square order for one frame (see toUpdate), unsmoothed, and `now` the frame's time
    // in ms
    fun update(update: FloatArray, now: Double, game: TrackerGame): TrackerMove? {
        // The first frame counts as one at the usual rate
        val interval = lastTime?.let { minOf(maxOf(now - it, 0.0), MAX_INTERVAL) } ?: REFERENCE_INTERVAL
        lastTime = now
        if (game.movesPairs !== movesPairs) {
            start(game)
        } else if (played != null) {
            // The game has not moved on from the move just played yet
            return null
        }
        val hypotheses = hypotheses
        val n = hypotheses.size
        val threshold = options.threshold
        val flipChance = options.flipChance
        // The settings for the time since the last frame
        val steps = interval / REFERENCE_INTERVAL
        val moveChance = if (steps == 1.0) options.moveChance else 1 - (1 - options.moveChance).pow(steps)
        val evidenceWeight = options.evidenceWeight * steps
        val belief = belief

        // A little of each way's share moves on to the next move
        val next = next
        for (i in 0 until n) {
            val h = hypotheses[i]
            if (h.second == null) {
                val onward = if (replies[i] > 0) moveChance else 0.0
                next[i] = belief[i] * (1 - onward) + none * moveChance / moveCount
            } else {
                next[i] = belief[i] + belief[h.parent] * moveChance / replies[h.parent]
            }
        }
        var none = none * (1 - moveChance)

        // Each way weighed by how well it explains the frame, against the position not changing. Each square's
        // probabilities are softened by the temperature, then mixed with the floor.
        val logs = logs
        frameLogs(update, options.temperature, options.floor, logs)
        // How well the position not changing explains the frame as read, and turned round (square s read as 63 - s)
        val root = root
        var upright = 0.0
        var turned = 0.0
        for (square in 0 until 64) {
            upright += logs[square * NUM_LABELS + root[square]]
            if (flipChance > 0) turned += logs[(63 - square) * NUM_LABELS + root[square]]
        }
        val uprightPrior = ln(1 - flipChance)
        val turnedPrior = ln(flipChance)
        val unchanged = if (flipChance > 0) mix(uprightPrior + upright, turnedPrior + turned) else upright
        frameLogLikelihood = evidenceWeight * unchanged
        if (n == 0) {
            // No legal moves: the game is over
            return null
        }
        val evidence = evidence
        var top = 0.0
        for (i in 0 until n) {
            val h = hypotheses[i]
            val squares = h.squares
            val labels = h.labels
            var sum = 0.0
            var turnedSum = 0.0
            for (k in squares.indices) {
                val square = squares[k]
                sum += logs[square * NUM_LABELS + labels[k]] - logs[square * NUM_LABELS + root[square]]
                turnedSum += logs[(63 - square) * NUM_LABELS + labels[k]] - logs[(63 - square) * NUM_LABELS + root[square]]
            }
            if (flipChance > 0) {
                sum = mix(uprightPrior + upright + sum, turnedPrior + turned + turnedSum) - unchanged
            }
            evidence[i] = evidenceWeight * sum
            if (evidence[i] > top) top = evidence[i]
        }
        var total = none * exp(-top)
        for (i in 0 until n) {
            next[i] *= exp(evidence[i] - top)
            total += next[i]
        }
        frameLogLikelihood += top + ln(total)
        none = none * exp(-top) / total
        for (i in 0 until n) next[i] /= total
        this.none = none
        this.belief = next
        this.next = belief

        // Each first move's share in all, and each group's share in all and with a reply. The threshold is above 0.5,
        // so only the largest group can pass it.
        val groups = groups
        val shares = DoubleArray(firsts.size)
        val groupShares = DoubleArray(groupCount)
        val replied = DoubleArray(groupCount)
        for (i in 0 until n) {
            val first = hypotheses[i].first
            shares[first] += next[i]
            groupShares[groups[first]] += next[i]
            if (hypotheses[i].second != null) replied[groups[first]] += next[i]
        }
        val best = largest(replied)
        if (replied[best] > threshold) {
            val move = firsts[pick(best, shares)]
            played = move
            shown = null
            return TrackerMove(move, false)
        }
        val shownGroup = largest(groupShares)
        val first = pick(shownGroup, shares)
        // An illegal castle passing the threshold shows nothing, and takes back a move shown before it
        if (groupShares[shownGroup] > threshold && first < moveCount) {
            val move = firsts[first]
            if (ends[first]) {
                // Nothing can reply to it, and the pieces moved as the board is cleared afterwards would replace it
                played = move
                shown = null
                return TrackerMove(move, false)
            }
            if (move != shown) {
                shown = move
                return TrackerMove(move, true)
            }
        } else if (shown != null) {
            shown = null
            return TrackerMove(null, true)
        }
        return null
    }

    // The first move in a group with the largest share, the earliest on a tie
    private fun pick(group: Int, shares: DoubleArray): Int {
        var best = -1
        for (first in shares.indices) {
            if (groups[first] == group && (best == -1 || shares[first] > shares[best])) best = first
        }
        return best
    }

    // The hypotheses from a new position. After a move this tracker played, its pairs carry their share over as the
    // reply alone, and the move itself as no move; otherwise the game starts from no move.
    private fun start(game: TrackerGame) {
        val played = played
        val old = hypotheses
        val oldFirsts = firsts
        val oldBelief = belief
        movesPairs = game.movesPairs
        this.played = null
        shown = null
        root = IntArray(64) { square ->
            game.position.board[square]?.let { pieceToLabel(it.role, it.color) } ?: EMPTY
        }

        val hypotheses = ArrayList<Hypothesis>()
        val firsts = ArrayList<String>()
        // The hypothesis of each first move alone, by its UCI
        val singles = HashMap<String, Int>()
        val ucis = ArrayList<String>()
        for (pair in game.movesPairs) {
            val move1 = pair.move1
            if (move1.uci !in singles) {
                singles[move1.uci] = hypotheses.size
                hypotheses.add(Hypothesis(firsts.size, null, -1, move1.from + move1.to,
                    IntArray(move1.from.size) { EMPTY } + move1.targets))
                firsts.add(move1.san)
                ucis.add(move1.uci)
            }
            val move2 = pair.move2
            val moves = pair.moves
            if (move2 != null && moves != null) {
                val parent = singles.getValue(move1.uci)
                hypotheses.add(Hypothesis(hypotheses[parent].first, move2.uci, parent, moves.from + moves.to,
                    IntArray(moves.from.size) { EMPTY } + moves.targets))
            }
        }
        moveCount = firsts.size
        // Only while the game goes on, as the share moving on is split over the legal moves
        if (moveCount > 0) {
            for (castle in illegalCastles(game.position)) {
                hypotheses.add(Hypothesis(firsts.size, null, -1, castle.from + castle.to,
                    IntArray(castle.from.size) { EMPTY } + castle.targets))
                firsts.add("")
                ucis.add(castle.uci)
            }
        }
        this.hypotheses = hypotheses
        this.firsts = firsts
        // Promotions to each piece are generated queen first, so the queen comes first in its group. A group is the
        // UCI without the piece promoted to; an illegal castle's can't be a legal move's.
        val groupOf = HashMap<String, Int>()
        groups = IntArray(ucis.size) { groupOf.getOrPut(ucis[it].substring(0, 4)) { groupOf.size } }
        groupCount = groupOf.size
        replies = IntArray(hypotheses.size)
        for (h in hypotheses) if (h.second != null) replies[h.parent] += 1
        // Every legal first move has a hypothesis of its own, from the loop above
        ends = BooleanArray(ucis.size) { it < moveCount && replies[singles.getValue(ucis[it])] == 0 }
        belief = DoubleArray(hypotheses.size)
        next = DoubleArray(hypotheses.size)
        evidence = DoubleArray(hypotheses.size)
        none = 1.0
        if (played == null) return
        var none = 0.0
        old.forEachIndexed { i, h ->
            if (oldFirsts[h.first] != played) return@forEachIndexed
            if (h.second == null) {
                none += oldBelief[i]
            } else {
                singles[h.second]?.let { belief[it] += oldBelief[i] }
            }
        }
        val total = none + belief.sum()
        if (total > 0) {
            this.none = none / total
            for (i in belief.indices) belief[i] /= total
        }
    }
}

// Each square's log-probability of each label in one frame (`update`, 64x13 in square order), into `logs`: softened by
// the temperature, then mixed with the floor (see BayesianOptions)
fun frameLogs(update: FloatArray, temperature: Double, floor: Double, logs: DoubleArray) {
    for (square in 0 until 64) {
        val row = square * NUM_LABELS
        var sum = 0.0
        for (label in 0 until NUM_LABELS) {
            logs[row + label] = max(update[row + label].toDouble(), 1e-30).pow(1 / temperature)
            sum += logs[row + label]
        }
        for (label in 0 until NUM_LABELS) {
            logs[row + label] = ln((1 - floor) * logs[row + label] / sum + floor / NUM_LABELS)
        }
    }
}

// log(e^a + e^b), without overflow
fun mix(a: Double, b: Double): Double {
    val top = max(a, b)
    return if (top == Double.NEGATIVE_INFINITY) top else top + ln(exp(a - top) + exp(b - top))
}

// The index of the largest value
private fun largest(values: DoubleArray): Int {
    var best = 0
    for (i in 1 until values.size) if (values[i] > values[best]) best = i
    return best
}
