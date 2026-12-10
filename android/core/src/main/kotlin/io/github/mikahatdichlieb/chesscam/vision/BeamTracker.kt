// Ported from @chesscam/recorder 0.4.2, src/vision/beamTracker.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
// Android addition: BeamMove.provisional, so the app can mark the move shown provisionally.
package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.GameBoard
import io.github.mikahatdichlieb.chesscam.chess.MovesPair
import io.github.mikahatdichlieb.chesscam.chess.Position
import io.github.mikahatdichlieb.chesscam.chess.getMovesPairs
import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import io.github.mikahatdichlieb.chesscam.chess.parseSan
import kotlin.math.ln

// Follows several ways the game may have gone at once, so a move played for good can still be taken back when later
// frames fit a game without it better, such as a capture and recapture that a hand over the board seemed to show.
//
// Each history is a list of moves since the moves that are final, and a BayesianTracker looking on from the position
// after them. Where a tracker would play a move for good, the history splits in two: a copy plays it, taking that
// move's share of the tracker's belief, and the original goes on without it, taking the rest. A history's score is
// the log-probability of every frame given its moves (scaled by evidenceWeight, as the tracker's evidence is), plus
// the log of each share it took when splitting, so histories with different moves can be compared. Each frame the best
// `width` histories are kept, and those more than `margin` behind the best are dropped, as is any that parted from
// the best more than `horizon` seconds ago: over a longer time, a square the model keeps misreading (a piece hidden
// behind another) can add up enough to favour a wrong game. Histories that reach the same position are merged,
// keeping the better. Moves all the histories share are finalSans.
//
// The game shown is the best history's, with its provisional move. When the app's game changes other than by this
// tracker (a move taken back, a new game), it starts again from there, with every move in it final, as the user has
// just set them. Pausing detection doesn't start it again, so a move from just before a pause can still be corrected.

data class BeamOptions(
    // How many histories to keep
    val width: Int = 4,
    // How far behind the best a history may fall before it is dropped, in log-probability per unit of evidenceWeight,
    // as the scores scale with it
    val margin: Double = 37.5,
    // Seconds after which the best history's moves are finalSans
    val horizon: Double = 10.0,
)

// What the tracker needs to know of the game: its start position, and its moves as numbered SAN
class TrackedGame(val start: String, val moves: String)

// What the tracker shows: the whole game, when each move was played (the `now` of the frame its tracker played it on,
// or null for a provisional move or one from before the tracker started), and whether the last move is provisional
class BeamMove(val board: GameBoard, val times: List<Double?>, val provisional: Boolean)

private class History(
    // Moves after the final ones, and when each was played, in ms
    var sans: List<String>,
    var times: List<Double>,
    val position: Position,
    val movesPairs: List<MovesPair>,
    val tracker: BayesianTracker,
    var score: Double,
    // The move shown provisionally after `sans`, if any
    var greedy: String?,
)

class BeamTracker(
    private val trackerOptions: BayesianOptions = BayesianOptions(),
    private val options: BeamOptions = BeamOptions(),
) {
    // The game up to the moves that are final, and the histories on from it. Null until the first frame.
    private var start = ""
    private val finalSans = ArrayList<String>()
    private val finalTimes = ArrayList<Double?>()
    private var histories: List<History>? = null

    // The moves the app's game had when this tracker last checked or changed it, to see if anything else changed it
    private var known: String? = null

    // The game last shown, as SAN with the provisional move, to show a change only once
    private var shown = ""

    // Moves and replies from each position, by FEN, shared between histories
    private val pairs = HashMap<String, List<MovesPair>>()

    // How many histories are kept, for the debug screen
    val historyCount: Int get() = histories?.size ?: 0

    // `update` is a 64x13 state in square order for one frame, `now` its time in ms, and `game` the game as it is
    // now. Returns the game to show, if it changed.
    fun update(update: FloatArray, now: Double, game: TrackedGame): BeamMove? {
        var histories = histories
        if (histories == null || game.start != start || game.moves != known) histories = restart(game)
        val next = ArrayList<History>()
        for (history in histories) {
            val move = history.tracker.update(update, now, TrackerGame(history.movesPairs, history.position))
            history.score += history.tracker.frameLogLikelihood
            if (move == null) {
                next.add(history)
            } else if (move.greedy) {
                history.greedy = move.san
                next.add(history)
            } else {
                // Split: a copy plays the move, and this history goes on without it
                val san = move.san!!
                val played = history.tracker.clone()
                val share = history.tracker.exclude(san)
                val position = history.position.clone()
                val chessMove = parseSan(position, san)
                    ?: throw IllegalStateException("The tracker played $san, which is illegal here")
                position.play(chessMove)
                next.add(History(history.sans + san, history.times + now, position, movesPairs(position), played,
                    history.score + ln(share), null))
                if (share < 1) {
                    history.score += ln(1 - share)
                    history.greedy = null
                    next.add(history)
                }
            }
        }
        val kept = prune(next, now)
        finalise(kept)
        this.histories = kept

        val best = kept[0]
        val greedy = best.greedy
        val sans = finalSans + best.sans + listOfNotNull(greedy)
        val shown = sans.joinToString(" ")
        if (shown == this.shown) return null
        this.shown = shown
        val board = GameBoard(start)
        for (san in sans) board.playSan(san)
        known = board.moves
        val times = finalTimes + best.times + (if (greedy == null) emptyList() else listOf(null))
        return BeamMove(board, times, greedy != null)
    }

    // One history from the app's game, all of whose moves are finalSans
    private fun restart(game: TrackedGame): List<History> {
        val board = makeBoard(game.moves, game.start)
        start = game.start
        finalSans.clear()
        finalSans.addAll(board.history.map { it.san })
        finalTimes.clear()
        finalTimes.addAll(finalSans.map { null })
        known = game.moves
        shown = finalSans.joinToString(" ")
        val position = board.position.clone()
        return listOf(History(emptyList(), emptyList(), position, movesPairs(position), BayesianTracker(trackerOptions),
            0.0, null))
    }

    // The best histories, best first, one per position, with scores relative to the best
    private fun prune(histories: MutableList<History>, now: Double): List<History> {
        histories.sortByDescending { it.score }
        val margin = options.margin * trackerOptions.evidenceWeight
        val horizon = now - 1000 * options.horizon
        val seen = HashSet<String>()
        val kept = ArrayList<History>()
        for (history in histories) {
            val key = positionKey(history.position)
            if (key in seen || history.score < histories[0].score - margin || parted(history, histories[0]) < horizon) {
                continue
            }
            seen.add(key)
            kept.add(history)
            if (kept.size == options.width) break
        }
        val best = kept[0].score
        for (history in kept) history.score -= best
        return kept
    }

    // Moves every history has are finalSans
    private fun finalise(histories: List<History>) {
        var shared = 0
        while (histories.all { shared < it.sans.size && it.sans[shared] == histories[0].sans[shared] }) shared += 1
        if (shared == 0) return
        finalSans.addAll(histories[0].sans.take(shared))
        finalTimes.addAll(histories[0].times.take(shared))
        for (history in histories) {
            history.sans = history.sans.drop(shared)
            history.times = history.times.drop(shared)
        }
    }

    private fun movesPairs(position: Position): List<MovesPair> {
        val key = positionKey(position)
        return pairs[key] ?: run {
            if (pairs.size > 500) pairs.clear()
            getMovesPairs(position).also { pairs[key] = it }
        }
    }
}

// When two histories parted: when the first move one played and the other didn't was played, in ms
private fun parted(a: History, b: History): Double {
    var k = 0
    while (k < a.sans.size && k < b.sans.size && a.sans[k] == b.sans[k]) k += 1
    return minOf(a.times.getOrNull(k) ?: Double.POSITIVE_INFINITY, b.times.getOrNull(k) ?: Double.POSITIVE_INFINITY)
}

// The position, without the move counters, which differ between move orders that reach it
private fun positionKey(position: Position): String = position.fen().split(" ").take(4).joinToString(" ")
