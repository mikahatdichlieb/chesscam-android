// Ported from @chesscam/recorder 0.4.2, src/rules/san.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
package io.github.mikahatdichlieb.chesscam.chess

private val ROLES_BY_LETTER = mapOf('N' to Role.KNIGHT, 'B' to Role.BISHOP, 'R' to Role.ROOK, 'Q' to Role.QUEEN,
    'K' to Role.KING)
private val UCI = Regex("^([a-h][1-8])([a-h][1-8])([nbrq])?$")
private val SAN = Regex("^([NBRQK])?([a-h])?([1-8])?[-x]?([a-h][1-8])(?:=?([NBRQnbrq]))?$")
private val MARKS = Regex("[+#!?]+$")

// e.g. e2e4, e7e8q, e1g1 for castling
fun makeUci(move: Move): String =
    makeSquare(move.from) + makeSquare(move.to) + (move.promotion?.letter?.lowercase() ?: "")

fun parseUci(uci: String): Move? {
    val match = UCI.matchEntire(uci) ?: return null
    val (from, to, promotion) = match.destructured
    return Move(parseSquare(from)!!, parseSquare(to)!!, promotion.firstOrNull()?.let { ROLES_BY_LETTER[it.uppercaseChar()] })
}

// The move in SAN, e.g. Nbd7, exd5, O-O, e8=Q+, Qh4#. The move must be legal.
fun makeSan(pos: Position, move: Move): String {
    val squares = pos.board.squares
    val piece = squares[move.from]
    val role = roleOf(piece)
    val san = StringBuilder()
    if (role == Role.KING && Math.abs(move.to - move.from) == 2) {
        san.append(if (move.to > move.from) "O-O" else "O-O-O")
    } else {
        val capture = squares[move.to] != 0 || (role == Role.PAWN && squareFile(move.from) != squareFile(move.to))
        if (role == Role.PAWN) {
            if (capture) san.append(FILE_NAMES[squareFile(move.from)]).append('x')
        } else {
            san.append(role.letter)
            // Other pieces of the same kind that could go to the same square
            val others = pos.legalMoves().filter { it.to == move.to && it.from != move.from && squares[it.from] == piece }
            if (others.isNotEmpty()) {
                val sameRank = others.any { squareRank(it.from) == squareRank(move.from) }
                val sameFile = others.any { squareFile(it.from) == squareFile(move.from) }
                if (sameRank || !sameFile) san.append(FILE_NAMES[squareFile(move.from)])
                if (sameFile) san.append(squareRank(move.from) + 1)
            }
            if (capture) san.append('x')
        }
        san.append(makeSquare(move.to))
        move.promotion?.let { san.append('=').append(it.letter) }
    }
    val after = pos.clone()
    after.play(move)
    if (after.isCheck()) san.append(if (after.legalMoves().isEmpty()) "#" else "+")
    return san.toString()
}

// The legal move a SAN names, or null if it names none or more than one. Accepts O-O and 0-0, and check and
// annotation marks.
fun parseSan(pos: Position, san: String): Move? {
    val text = san.replace(MARKS, "")
    val legal = pos.legalMoves()
    val squares = pos.board.squares
    val castle = when (text) {
        "O-O", "0-0" -> 2
        "O-O-O", "0-0-0" -> -2
        else -> 0
    }
    if (castle != 0) return legal.find { roleOf(squares[it.from]) == Role.KING && it.to - it.from == castle }
    val match = SAN.matchEntire(text) ?: return null
    val groups = match.groups
    val role = groups[1]?.value?.let { ROLES_BY_LETTER[it[0]] } ?: Role.PAWN
    val file = groups[2]?.value?.let { FILE_NAMES.indexOf(it[0]) }
    val rank = groups[3]?.value?.let { it[0] - '1' }
    val to = parseSquare(groups[4]!!.value)!!
    val promotion = groups[5]?.value?.let { ROLES_BY_LETTER[it[0].uppercaseChar()] }
    val candidates = legal.filter { move ->
        move.to == to && squares[move.from] != 0 && roleOf(squares[move.from]) == role && move.promotion == promotion &&
            // A pawn's move names its file only when it captures
            (if (file == null) role != Role.PAWN || squareFile(move.from) == squareFile(to)
            else squareFile(move.from) == file) &&
            (rank == null || squareRank(move.from) == rank) &&
            // Castling is only written O-O, never as the king's move
            !(role == Role.KING && Math.abs(move.to - move.from) == 2)
    }
    return candidates.singleOrNull()
}
