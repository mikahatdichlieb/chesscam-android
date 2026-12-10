// Ported from @chesscam/recorder 0.4.2, src/rules/position.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
package io.github.mikahatdichlieb.chesscam.chess

// A move from one square to another, with the piece a pawn promotes to. Castling is the king's move, e.g. e1 to g1.
data class Move(val from: Int, val to: Int, val promotion: Role? = null)

// Everything a FEN says, before it is checked to be a legal position. Castling bits: 1 white king's side, 2 white
// queen's side, 4 black king's side, 8 black queen's side.
class Setup(
    val board: Board, val turn: Color, val castling: Int, val epSquare: Int?, val halfmoves: Int, val fullmoves: Int
)

class FenException(fen: String) : IllegalArgumentException("Invalid FEN: $fen")

// Why a setup is not a legal position: empty, kings, opposite-check or pawns-on-backrank
class IllegalSetupException(val reason: String) : IllegalArgumentException("Illegal position: $reason")

// The game's result; a null winner is a draw
data class Outcome(val winner: Color?)

private const val WHITE_KING_SIDE = 1
private const val WHITE_QUEEN_SIDE = 2
private const val BLACK_KING_SIDE = 4
private const val BLACK_QUEEN_SIDE = 8

// The rights lost when a piece moves from or to each corner
private fun cornerRights(square: Int): Int = when (square) {
    0 -> WHITE_QUEEN_SIDE
    7 -> WHITE_KING_SIDE
    56 -> BLACK_QUEEN_SIDE
    63 -> BLACK_KING_SIDE
    else -> 0
}

private const val PAWN = 0
private const val KNIGHT = 1
private const val BISHOP = 2
private const val ROOK = 3
private const val QUEEN = 4
private const val KING = 5

// Promotions in the order moves are listed
private val PROMOTIONS = listOf(Role.QUEEN, Role.ROOK, Role.BISHOP, Role.KNIGHT)

// The squares a step or a slide reaches from each square, in (file, rank) steps, one list per direction
private fun targets(steps: List<Pair<Int, Int>>, slide: Boolean): List<List<IntArray>> = List(64) { from ->
    steps.map { (df, dr) ->
        val squares = ArrayList<Int>()
        var file = squareFile(from) + df
        var rank = squareRank(from) + dr
        while (file in 0..7 && rank in 0..7) {
            squares.add(8 * rank + file)
            if (!slide) break
            file += df
            rank += dr
        }
        squares.toIntArray()
    }
}

private val KNIGHT_STEPS = targets(listOf(1 to 2, 2 to 1, 2 to -1, 1 to -2, -1 to -2, -2 to -1, -2 to 1, -1 to 2), false)
    .map { rays -> rays.flatMap { it.asList() }.toIntArray() }
private val KING_STEPS = targets(listOf(0 to 1, 1 to 1, 1 to 0, 1 to -1, 0 to -1, -1 to -1, -1 to 0, -1 to 1), false)
    .map { rays -> rays.flatMap { it.asList() }.toIntArray() }
private val ROOK_RAYS = targets(listOf(0 to 1, 1 to 0, 0 to -1, -1 to 0), true)
private val BISHOP_RAYS = targets(listOf(1 to 1, 1 to -1, -1 to -1, -1 to 1), true)
private val QUEEN_RAYS = List(64) { ROOK_RAYS[it] + BISHOP_RAYS[it] }

// Piece codes: 1-6 white pawn to king, 7-12 black
private fun base(color: Color): Int = if (color == Color.WHITE) 1 else 7

// Whether a piece of `by` attacks the square, on the board as `squares` has it
private fun isAttacked(squares: IntArray, square: Int, by: Color): Boolean {
    val b = base(by)
    val file = squareFile(square)
    // Pawns attack forwards, so a white attacker is below the square and a black one above
    val behind = if (by == Color.WHITE) -8 else 8
    val left = square + behind - 1
    val right = square + behind + 1
    if (file > 0 && left in 0..63 && squares[left] == b + PAWN) return true
    if (file < 7 && right in 0..63 && squares[right] == b + PAWN) return true
    for (from in KNIGHT_STEPS[square]) if (squares[from] == b + KNIGHT) return true
    for (from in KING_STEPS[square]) if (squares[from] == b + KING) return true
    for (ray in ROOK_RAYS[square]) {
        for (from in ray) {
            val piece = squares[from]
            if (piece == 0) continue
            if (piece == b + ROOK || piece == b + QUEEN) return true
            break
        }
    }
    for (ray in BISHOP_RAYS[square]) {
        for (from in ray) {
            val piece = squares[from]
            if (piece == 0) continue
            if (piece == b + BISHOP || piece == b + QUEEN) return true
            break
        }
    }
    return false
}

private fun findKing(squares: IntArray, color: Color): Int = squares.indexOf(base(color) + KING)

// A standard chess position: the board, whose turn it is, castling rights, the en passant square and move counters
class Position private constructor(
    var board: Board,
    var turn: Color,
    var castling: Int,
    // The square a pawn passed over on the last move, whether or not it can be taken there
    var epSquare: Int?,
    var halfmoves: Int,
    var fullmoves: Int,
) {
    companion object {
        fun default(): Position = fromFen(START_FEN)

        // Why the setup is not a legal position, if it isn't
        fun validate(setup: Setup): String? {
            val squares = setup.board.squares
            if (squares.all { it == 0 }) return "empty"
            val kings = { color: Color -> squares.count { it == base(color) + KING } }
            if (kings(Color.WHITE) != 1 || kings(Color.BLACK) != 1) return "kings"
            if (isAttacked(squares, findKing(squares, setup.turn.opposite), setup.turn)) return "opposite-check"
            for (file in 0 until 8) {
                for (square in listOf(file, 56 + file)) {
                    if (squares[square] == 1 + PAWN || squares[square] == 7 + PAWN) return "pawns-on-backrank"
                }
            }
            return null
        }

        // The position, with castling rights and an en passant square the board can't have dropped. Throws an
        // IllegalSetupException if it is not a legal position.
        fun fromSetup(setup: Setup): Position {
            validate(setup)?.let { throw IllegalSetupException(it) }
            val squares = setup.board.squares
            var castling = 0
            fun keep(right: Int, king: Int, rook: Int, color: Color) {
                if ((setup.castling and right) != 0 && squares[king] == base(color) + KING &&
                    squares[rook] == base(color) + ROOK
                ) {
                    castling = castling or right
                }
            }
            keep(WHITE_KING_SIDE, 4, 7, Color.WHITE)
            keep(WHITE_QUEEN_SIDE, 4, 0, Color.WHITE)
            keep(BLACK_KING_SIDE, 60, 63, Color.BLACK)
            keep(BLACK_QUEEN_SIDE, 60, 56, Color.BLACK)
            var epSquare = setup.epSquare
            if (epSquare != null) {
                // On the square behind a pawn that has just moved two squares
                val forward = if (setup.turn == Color.WHITE) 8 else -8
                val valid = squareRank(epSquare) == (if (setup.turn == Color.WHITE) 5 else 2) && squares[epSquare] == 0 &&
                    squares[epSquare - forward] == base(setup.turn.opposite) + PAWN && squares[epSquare + forward] == 0
                epSquare = if (valid) epSquare else null
            }
            return Position(setup.board.clone(), setup.turn, castling, epSquare, setup.halfmoves, setup.fullmoves)
        }

        fun fromFen(fen: String): Position = fromSetup(parseFen(fen))
    }

    // The setup, with the en passant square only if a pawn can legally take there
    fun toSetup(): Setup = Setup(board.clone(), turn, castling, legalEpSquare(), halfmoves, fullmoves)

    fun fen(): String = makeFen(toSetup())

    fun clone(): Position = Position(board.clone(), turn, castling, epSquare, halfmoves, fullmoves)

    fun isCheck(): Boolean = isAttacked(board.squares, findKing(board.squares, turn), turn.opposite)

    // Every legal move, by the square it is from, then the square it goes to (castling counts as going to the rook's
    // square), with promotions queen first
    fun legalMoves(): List<Move> {
        val squares = board.squares
        val us = turn
        val them = us.opposite
        val ours = base(us)
        val king = findKing(squares, us)
        val forward = if (us == Color.WHITE) 8 else -8
        val startRank = if (us == Color.WHITE) 1 else 6
        val lastRank = if (us == Color.WHITE) 7 else 0
        val moves = ArrayList<Move>(64)
        // Destinations from one square, and the square each sorts by
        val dests = IntArray(32)
        val keys = IntArray(32)
        var count = 0

        // Whether the move leaves the king safe, tried on the board and undone
        fun safe(from: Int, to: Int, captured: Int): Boolean {
            val piece = squares[from]
            val taken = squares[captured]
            val target = squares[to]
            squares[captured] = 0
            squares[to] = piece
            squares[from] = 0
            val result = !isAttacked(squares, if (from == king) to else king, them)
            squares[from] = piece
            squares[to] = target
            squares[captured] = taken
            return result
        }

        fun isOurs(piece: Int) = piece >= ours && piece < ours + 6
        fun isTheirs(piece: Int) = piece != 0 && !isOurs(piece)
        fun add(from: Int, to: Int, captured: Int = to, key: Int = to) {
            if (safe(from, to, captured)) {
                dests[count] = to
                keys[count] = key
                count += 1
            }
        }

        for (from in 0 until 64) {
            val piece = squares[from]
            if (!isOurs(piece)) continue
            count = 0
            val role = piece - ours
            when (role) {
                PAWN -> {
                    val one = from + forward
                    if (squares[one] == 0) {
                        add(from, one)
                        val two = one + forward
                        if (squareRank(from) == startRank && squares[two] == 0) add(from, two)
                    }
                    for (side in intArrayOf(-1, 1)) {
                        val file = squareFile(from) + side
                        if (file < 0 || file > 7) continue
                        val to = one + side
                        if (isTheirs(squares[to])) {
                            add(from, to)
                        } else if (to == epSquare) {
                            add(from, to, to - forward)
                        }
                    }
                }
                KNIGHT, KING -> {
                    for (to in if (role == KNIGHT) KNIGHT_STEPS[from] else KING_STEPS[from]) {
                        if (!isOurs(squares[to])) add(from, to)
                    }
                    if (role == KING) castlingMoves(from, ::add)
                }
                else -> {
                    val rays = when (role) {
                        BISHOP -> BISHOP_RAYS[from]
                        ROOK -> ROOK_RAYS[from]
                        else -> QUEEN_RAYS[from]
                    }
                    for (ray in rays) {
                        for (to in ray) {
                            val target = squares[to]
                            if (isOurs(target)) break
                            add(from, to)
                            if (target != 0) break
                        }
                    }
                }
            }
            // Insertion sort by key, stable as the recorder's sort is; a piece has at most 27 destinations
            for (i in 1 until count) {
                val dest = dests[i]
                val key = keys[i]
                var j = i - 1
                while (j >= 0 && keys[j] > key) {
                    dests[j + 1] = dests[j]
                    keys[j + 1] = keys[j]
                    j -= 1
                }
                dests[j + 1] = dest
                keys[j + 1] = key
            }
            for (i in 0 until count) {
                val to = dests[i]
                if (role == PAWN && squareRank(to) == lastRank) {
                    for (promotion in PROMOTIONS) moves.add(Move(from, to, promotion))
                } else {
                    moves.add(Move(from, to))
                }
            }
        }
        return moves
    }

    private fun castlingMoves(from: Int, add: (from: Int, to: Int, captured: Int, key: Int) -> Unit) {
        val squares = board.squares
        val white = turn == Color.WHITE
        val them = turn.opposite
        val home = if (white) 4 else 60
        if (from != home || isAttacked(squares, home, them)) return
        val rook = base(turn) + ROOK
        // The king's side: f and g empty, and the king not passing through check on f
        if ((castling and (if (white) WHITE_KING_SIDE else BLACK_KING_SIDE)) != 0 && squares[home + 3] == rook &&
            squares[home + 1] == 0 && squares[home + 2] == 0 && !isAttacked(squares, home + 1, them)
        ) {
            add(from, home + 2, home + 2, home + 3)
        }
        // The queen's side: b, c and d empty, and the king not passing through check on d
        if ((castling and (if (white) WHITE_QUEEN_SIDE else BLACK_QUEEN_SIDE)) != 0 && squares[home - 4] == rook &&
            squares[home - 1] == 0 && squares[home - 2] == 0 && squares[home - 3] == 0 &&
            !isAttacked(squares, home - 1, them)
        ) {
            add(from, home - 2, home - 2, home - 4)
        }
    }

    fun isLegal(move: Move): Boolean = move in legalMoves()

    // Plays a move, which must be legal
    fun play(move: Move) {
        val squares = board.squares
        val (from, to) = move
        val piece = squares[from]
        val role = roleOf(piece)
        val color = colorOf(piece)
        val ep = epSquare
        epSquare = null
        halfmoves += 1
        if (squares[to] != 0) halfmoves = 0
        if (role == Role.PAWN) {
            halfmoves = 0
            if (to == ep) {
                squares[to + if (color == Color.WHITE) -8 else 8] = 0
            } else if (Math.abs(to - from) == 16) {
                epSquare = (from + to) / 2
            }
        } else if (role == Role.KING) {
            castling = castling and if (color == Color.WHITE) (WHITE_KING_SIDE or WHITE_QUEEN_SIDE).inv()
            else (BLACK_KING_SIDE or BLACK_QUEEN_SIDE).inv()
            if (to - from == 2) {
                squares[from + 1] = squares[from + 3]
                squares[from + 3] = 0
            } else if (from - to == 2) {
                squares[from - 1] = squares[from - 4]
                squares[from - 4] = 0
            }
        }
        castling = castling and (cornerRights(from) or cornerRights(to)).inv()
        squares[to] = move.promotion?.let { pieceCode(it, color) } ?: piece
        squares[from] = 0
        if (color == Color.BLACK) fullmoves += 1
        turn = color.opposite
    }

    fun isCheckmate(): Boolean = isCheck() && legalMoves().isEmpty()

    fun isStalemate(): Boolean = !isCheck() && legalMoves().isEmpty()

    // Neither side has the pieces to mate, even with the other's help
    fun isInsufficientMaterial(): Boolean = insufficient(Color.WHITE) && insufficient(Color.BLACK)

    private fun insufficient(color: Color): Boolean {
        val squares = board.squares
        val b = base(color)
        val own = { role: Int -> squares.count { it == b + role } }
        if (own(PAWN) + own(ROOK) + own(QUEEN) > 0) return false
        val others = base(color.opposite)
        if (own(KNIGHT) > 0) {
            // A lone knight, against a king and only queens, can't mate
            return own(KNIGHT) + own(BISHOP) == 1 && squares.all {
                it == 0 || it < others || it >= others + 6 || it == others + KING || it == others + QUEEN
            }
        }
        if (own(BISHOP) > 0) {
            // Bishops all on one colour, with no pawns or knights on the board at all
            var light = false
            var dark = false
            squares.forEachIndexed { square, piece ->
                if (piece == 1 + BISHOP || piece == 7 + BISHOP) {
                    if ((squareFile(square) + squareRank(square)) % 2 == 0) dark = true else light = true
                }
            }
            return !(light && dark) && squares.none { it in intArrayOf(1 + PAWN, 7 + PAWN, 1 + KNIGHT, 7 + KNIGHT) }
        }
        return true
    }

    // The game's result, if it is over by checkmate, stalemate or insufficient material
    fun outcome(): Outcome? = when {
        isCheckmate() -> Outcome(turn.opposite)
        isInsufficientMaterial() || isStalemate() -> Outcome(null)
        else -> null
    }

    fun legalEpSquare(): Int? {
        val ep = epSquare ?: return null
        val pawn = base(turn) + PAWN
        return if (legalMoves().any { it.to == ep && board.squares[it.from] == pawn }) ep else null
    }
}

private val CASTLING_LETTERS = listOf(WHITE_KING_SIDE to 'K', WHITE_QUEEN_SIDE to 'Q', BLACK_KING_SIDE to 'k',
    BLACK_QUEEN_SIDE to 'q')
private val CASTLING = Regex("^(-|K?Q?k?q?)$")

// Reads a FEN. Missing fields after the board take their usual values. Throws a FenException if it can't be read.
fun parseFen(fen: String): Setup {
    val fields = fen.trim().split(Regex("\\s+"))
    val board = parseBoardFen(fields[0])
    val turn = fields.getOrElse(1) { "w" }
    val castling = fields.getOrElse(2) { "-" }
    val ep = fields.getOrElse(3) { "-" }
    val halfmoves = fields.getOrElse(4) { "0" }.toIntOrNull()
    val fullmoves = fields.getOrElse(5) { "1" }.toIntOrNull()
    val epSquare = if (ep == "-") null else parseSquare(ep)
    if (board == null || (turn != "w" && turn != "b") || !CASTLING.matches(castling) || castling.isEmpty() ||
        (ep != "-" && epSquare == null) || halfmoves == null || halfmoves < 0 || fullmoves == null || fullmoves < 1 ||
        fields.size > 6
    ) {
        throw FenException(fen)
    }
    return Setup(
        board, if (turn == "w") Color.WHITE else Color.BLACK,
        CASTLING_LETTERS.fold(0) { rights, (right, letter) -> if (letter in castling) rights or right else rights },
        epSquare, halfmoves, fullmoves,
    )
}

fun makeFen(setup: Setup): String {
    val castling = CASTLING_LETTERS.filter { (right) -> (setup.castling and right) != 0 }.map { it.second }
        .joinToString("")
    return listOf(
        makeBoardFen(setup.board), if (setup.turn == Color.WHITE) "w" else "b", castling.ifEmpty { "-" },
        setup.epSquare?.let(::makeSquare) ?: "-", setup.halfmoves, setup.fullmoves,
    ).joinToString(" ")
}
