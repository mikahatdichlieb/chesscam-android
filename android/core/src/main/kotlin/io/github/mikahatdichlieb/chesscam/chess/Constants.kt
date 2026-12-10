// Ported from @chesscam/recorder 0.4.2, src/constants.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
package io.github.mikahatdichlieb.chesscam.chess

const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

// The tracker's labels for a square: black pieces, white pieces, then the empty square
private const val LABELS = "bknpqrBKNPQR."
const val NUM_LABELS = 13
const val EMPTY = 12
private val PIECE_SYMBOLS = listOf(Role.BISHOP, Role.KING, Role.KNIGHT, Role.PAWN, Role.QUEEN, Role.ROOK)

fun pieceToLabel(role: Role, color: Color): Int = (if (color == Color.WHITE) 6 else 0) + PIECE_SYMBOLS.indexOf(role)

// The label of a FEN letter, or '.' for the empty square
fun labelOf(symbol: Char): Int = LABELS.indexOf(symbol)
