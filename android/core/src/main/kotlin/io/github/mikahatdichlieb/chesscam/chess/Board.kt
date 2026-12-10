// Ported from @chesscam/recorder 0.4.2, src/rules/board.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
// The pieces on the board. Squares are numbered 0 (a1) to 63 (h8), a1, b1, ..., h1, a2, ..., h8.
package io.github.mikahatdichlieb.chesscam.chess

enum class Color {
    WHITE, BLACK;

    val opposite: Color get() = if (this == WHITE) BLACK else WHITE
}

// In the order of the piece codes, with each one's letter in SAN
enum class Role(val letter: String) { PAWN(""), KNIGHT("N"), BISHOP("B"), ROOK("R"), QUEEN("Q"), KING("K") }

data class Piece(val role: Role, val color: Color)

const val FILE_NAMES = "abcdefgh"

fun squareFile(square: Int): Int = square and 7
fun squareRank(square: Int): Int = square shr 3
fun makeSquare(square: Int): String = "${FILE_NAMES[squareFile(square)]}${squareRank(square) + 1}"

private val SQUARE = Regex("^[a-h][1-8]$")

fun parseSquare(name: String): Int? =
    if (SQUARE.matches(name)) FILE_NAMES.indexOf(name[0]) + 8 * (name[1] - '1') else null

// A piece as a number: 0 for an empty square, 1-6 white pawn to king, 7-12 black pawn to king
fun pieceCode(role: Role, color: Color): Int = role.ordinal + if (color == Color.WHITE) 1 else 7
fun roleOf(code: Int): Role = Role.entries[(code - 1) % 6]
fun colorOf(code: Int): Color = if (code <= 6) Color.WHITE else Color.BLACK

// One shared object per piece, so reading the board never allocates
private val PIECES: List<Piece?> = listOf(null) + Color.entries.flatMap { color -> Role.entries.map { Piece(it, color) } }

class Board(val squares: IntArray = IntArray(64)) {
    operator fun get(square: Int): Piece? = PIECES[squares[square]]

    fun clone(): Board = Board(squares.copyOf())
}

private const val FEN_LETTERS = "PNBRQKpnbrqk"

// The board part of a FEN, rank 8 first
fun makeBoardFen(board: Board): String = (7 downTo 0).joinToString("/") { rank ->
    val text = StringBuilder()
    var empty = 0
    for (file in 0 until 8) {
        val piece = board.squares[8 * rank + file]
        if (piece == 0) {
            empty += 1
            continue
        }
        if (empty > 0) {
            text.append(empty)
            empty = 0
        }
        text.append(FEN_LETTERS[piece - 1])
    }
    if (empty > 0) text.append(empty)
    text.toString()
}

fun parseBoardFen(text: String): Board? {
    val board = Board()
    val ranks = text.split("/")
    if (ranks.size != 8) return null
    for (i in 0 until 8) {
        var file = 0
        for (char in ranks[i]) {
            if (char in '1'..'8') {
                file += char - '0'
            } else {
                val letter = FEN_LETTERS.indexOf(char)
                if (letter == -1 || file > 7) return null
                board.squares[8 * (7 - i) + file] = letter + 1
                file += 1
            }
        }
        if (file != 8) return null
    }
    return board
}
