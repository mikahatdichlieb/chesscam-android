// Ported from @chesscam/recorder 0.4.2, src/chess/moves.ts and src/types.ts (MIT, © 2026 ChessCam; see
// THIRD_PARTY_NOTICES.txt). Android addition: illegalCastles.
package io.github.mikahatdichlieb.chesscam.chess

// The squares a move (or a move and its reply) changes, and the label each ends with
open class SquaresData(val from: IntArray, val to: IntArray, val targets: IntArray)

// One move: its UCI (e.g. e2e4, e7e8q, castling as the king's move), which tells moves apart, and its squares. A first
// move also has its SAN, as it is shown in the game.
class MovesData(val uci: String, from: IntArray, to: IntArray, targets: IntArray, val san: String = "") :
    SquaresData(from, to, targets)

// A first move, and a reply to it with what the two change together. Replies have no SAN, as working it out for
// every reply was most of the time spent making the pairs.
class MovesPair(val move1: MovesData, val move2: MovesData?, val moves: SquaresData?)

// The rook's move for the king's castling move, by the king's destination
private fun castlingRook(to: Int): IntArray? = when (to) {
    6 -> intArrayOf(7, 5, labelOf('R'))
    2 -> intArrayOf(0, 3, labelOf('R'))
    62 -> intArrayOf(63, 61, labelOf('r'))
    58 -> intArrayOf(56, 59, labelOf('r'))
    else -> null
}

private fun getData(pos: Position, move: Move, san: String = ""): MovesData {
    val from = arrayListOf(move.from)
    val to = arrayListOf(move.to)
    val piece = pos.board[move.from]
    val targetRole = move.promotion ?: piece?.role ?: Role.PAWN
    val targets = arrayListOf(pieceToLabel(targetRole, pos.turn))

    if (piece?.role == Role.KING && Math.abs(move.to - move.from) == 2) {
        // Castling
        castlingRook(move.to)?.let { (rookFrom, rookTo, label) ->
            from.add(rookFrom)
            to.add(rookTo)
            targets.add(label)
        }
    } else if (piece?.role == Role.PAWN && move.to != move.from && pos.board[move.to] == null &&
        move.from % 8 != move.to % 8
    ) {
        // En passant
        from.add(move.to % 8 + (move.from / 8) * 8)
    }
    return MovesData(makeUci(move), from.toIntArray(), to.toIntArray(), targets.toIntArray(), san)
}

private fun combineData(move1: MovesData, move2: MovesData): SquaresData {
    val bad = move2.from + move2.to
    val from1 = move1.from.filter { it !in bad }
    val to1 = ArrayList<Int>()
    val targets1 = ArrayList<Int>()
    for (i in move1.to.indices) {
        if (move1.to[i] in bad) continue
        to1.add(move1.to[i])
        targets1.add(move1.targets[i])
    }
    return SquaresData((from1 + move2.from.asList()).toIntArray(), (to1 + move2.to.asList()).toIntArray(),
        (targets1 + move2.targets.asList()).toIntArray())
}

fun getMovesPairs(board: Position): List<MovesPair> {
    val pos = board.clone()
    val pairs = ArrayList<MovesPair>()
    for (move1 in pos.legalMoves()) {
        // Only first moves are shown, so only they need SAN
        val move1Data = getData(pos, move1, makeSan(pos, move1))
        val pos2 = pos.clone()
        pos2.play(move1)
        var done = true
        for (move2 in pos2.legalMoves()) {
            val move2Data = getData(pos2, move2)
            pairs.add(MovesPair(move1Data, move2Data, combineData(move1Data, move2Data)))
            done = false
        }
        if (done) pairs.add(MovesPair(move1Data, null, null))
    }
    return pairs
}

// Android addition: castling as a player may do it when the rules forbid it (no castling right, in check, through
// check, or a piece on the b-file square), with the king and rook on their own squares and the two they land on empty.
// Not a move: the tracker weighs each like one but never shows it, so frames of such a castle are explained by it
// rather than by its rook's or king's move alone, which are legal and would otherwise be recorded.
fun illegalCastles(pos: Position): List<MovesData> {
    val home = if (pos.turn == Color.WHITE) 4 else 60
    if (pos.board[home] != Piece(Role.KING, pos.turn)) return emptyList()
    val legal = pos.legalMoves()
    return listOf(home + 2, home - 2).filter { to ->
        val (rookFrom, rookTo) = castlingRook(to)!!
        pos.board[rookFrom] == Piece(Role.ROOK, pos.turn) && pos.board[to] == null && pos.board[rookTo] == null &&
            legal.none { it.from == home && it.to == to }
    }.map { getData(pos, Move(home, it)) }
}

// The last one or two moves, numbered from the board's start position, e.g. "3...Nc6 4.Bb5"
fun getMoveText(board: GameBoard): String {
    val setup = parseFen(board.start)
    val initialPly = (setup.fullmoves - 1) * 2 + if (setup.turn == Color.WHITE) 0 else 1
    val firstIndex = maxOf(0, board.history.size - 2)
    return board.history.drop(firstIndex).mapIndexed { offset, entry ->
        val ply = initialPly + firstIndex + offset
        val moveNumber = ply / 2 + 1
        when {
            ply % 2 == 0 -> "$moveNumber.${entry.san}"
            offset == 0 -> "$moveNumber...${entry.san}"
            else -> entry.san
        }
    }.joinToString(" ")
}
