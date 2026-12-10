// Ported from @chesscam/recorder 0.4.2, src/game.ts and src/types.ts (MIT, © 2026 ChessCam; see
// THIRD_PARTY_NOTICES.txt). Play mode's fromOpponent is left out, as the app has no play mode. Android addition:
// newLastMove.
package io.github.mikahatdichlieb.chesscam.chess

data class Game(
    // The position after the moves, as FEN
    val fen: String,
    // Numbered SAN from the start position, e.g. "1. e4 e5 2. Nf3"
    val moves: String,
    // The start position, as FEN
    val start: String,
    // The last move in UCI, or "" before any move
    val lastMove: String,
    // For a timed game, the ms since recording started at each move; otherwise empty
    val times: List<Double>,
)

fun newGame(start: String = START_FEN): Game = Game(start, "", start, "", emptyList())

// The game after `board`'s moves, with `times`
fun gameOf(board: GameBoard, times: List<Double>): Game =
    Game(board.fen, board.moves, board.start, board.lastMove, times)

// The times of the moves `moves` shares with the game, from the start
fun keptTimes(game: Game, moves: String): List<Double> {
    val before = makeBoard(game.moves, game.start).history
    val after = makeBoard(moves, game.start).history
    var kept = 0
    while (kept < minOf(before.size, game.times.size) && before[kept].san == after.getOrNull(kept)?.san) kept += 1
    return game.times.take(kept)
}

// Moves kept from before keep their times, so a move shown before it was confirmed is timed from when it was first
// seen. New moves are timed at `elapsed`, less how long ago each was seen (`ago`, ms, by index in the game), as a move
// the tracker corrects may have been played a few seconds before it was shown, and without `elapsed` the game is
// untimed.
fun updateTimes(game: Game, moves: String, elapsed: Double?, ago: List<Double?> = emptyList()): List<Double> {
    if (elapsed == null) return emptyList()
    val times = keptTimes(game, moves).toMutableList()
    val after = makeBoard(moves, game.start).history
    for (i in times.size until after.size) {
        // Never before the move before it
        times.add(maxOf(elapsed - (ago.getOrNull(i) ?: 0.0), times.getOrNull(i - 1) ?: 0.0))
    }
    return times
}

// Full PGN for export, with the seven standard tags plus any extra headers, and with times, the time each move took
// as a [%emt] comment
fun makePgn(moves: String, start: String, times: List<Double> = emptyList(), headers: Map<String, String> = emptyMap()):
    String {
    val board = makeBoard(moves, start)
    val pgnMoves = board.history.mapIndexed { index, entry ->
        // Whole seconds, as detection is only good to about a second
        if (index < times.size) {
            PgnMove(entry.san, "[%emt ${makeClock((times[index] - (times.getOrNull(index - 1) ?: 0.0)) / 1000)}]")
        } else {
            PgnMove(entry.san)
        }
    }
    val tags = linkedMapOf("Event" to "?", "Site" to "?", "Date" to "????.??.??", "Round" to "?", "White" to "?",
        "Black" to "?", "Result" to makeOutcome(board.position.outcome()))
    if (start != START_FEN) {
        tags["SetUp"] = "1"
        tags["FEN"] = start
    }
    tags.putAll(headers)
    val first = Position.fromFen(start)
    return writePgn(tags, pgnMoves, first.turn, first.fullmoves, tags["Result"] ?: "*")
}

fun makePgn(game: Game, headers: Map<String, String> = emptyMap()): String =
    makePgn(game.moves, game.start, game.times, headers)

// The last move of `after` (numbered SAN) if it is new: `before` had another move there, or none. Null when nothing
// changed or moves were only taken back, so a check is sounded once, when it is played.
fun newLastMove(before: String, after: String): String? {
    val sans = parseMoveText(after)
    val last = sans.lastOrNull() ?: return null
    return last.takeIf { parseMoveText(before).getOrNull(sans.size - 1) != it }
}
