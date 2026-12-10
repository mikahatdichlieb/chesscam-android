// Ported from @chesscam/recorder 0.4.2, src/chess/board.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
// Android change: makeBoard stops at the first move that isn't legal.
package io.github.mikahatdichlieb.chesscam.chess

data class HistoryEntry(val move: Move, val san: String)

// A game from its start position, keeping the moves played so they can be numbered and undone
class GameBoard(val start: String) {
    val history = ArrayList<HistoryEntry>()
    var position: Position = Position.fromFen(start)
        private set

    val fen: String get() = position.fen()

    // The last move in UCI, or "" before any move
    val lastMove: String get() = history.lastOrNull()?.let { makeUci(it.move) } ?: ""

    // Numbered SAN from the start position, e.g. "1... e5 2. Nf3"
    val moves: String
        get() {
            val pos = Position.fromFen(start)
            val text = StringBuilder()
            history.forEachIndexed { index, (move, san) ->
                if (pos.turn == Color.WHITE) {
                    text.append(pos.fullmoves).append(". ")
                } else if (index == 0) {
                    text.append(pos.fullmoves).append("... ")
                }
                text.append(san).append(' ')
                pos.play(move)
            }
            return text.toString().trim()
        }

    // Each play returns the move, or null if it is not legal here
    fun playSan(san: String): Move? = parseSan(position, san)?.let { play(it, san) }

    fun playUci(uci: String): Move? {
        val move = parseUci(uci)
        if (move == null || !position.isLegal(move)) return null
        return play(move, makeSan(position, move))
    }

    fun undo() {
        if (history.removeLastOrNull() == null) return
        position = Position.fromFen(start)
        for (entry in history) position.play(entry.move)
    }

    private fun play(move: Move, san: String): Move {
        history.add(HistoryEntry(move, san))
        position.play(move)
        return move
    }
}

// The board for a game's start position and moves (numbered SAN, as a Game keeps them), up to the first move that isn't
// legal: the recorder skips it and plays on, which can give a move to the wrong side
fun makeBoard(moves: String, start: String): GameBoard {
    val board = GameBoard(start)
    for (san in parseMoveText(moves)) board.playSan(san) ?: break
    return board
}
