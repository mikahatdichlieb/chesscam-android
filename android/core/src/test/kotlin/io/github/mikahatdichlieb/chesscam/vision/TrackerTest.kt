package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.Board
import io.github.mikahatdichlieb.chesscam.chess.EMPTY
import io.github.mikahatdichlieb.chesscam.chess.NUM_LABELS
import io.github.mikahatdichlieb.chesscam.chess.START_FEN
import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import io.github.mikahatdichlieb.chesscam.chess.parseBoardFen
import io.github.mikahatdichlieb.chesscam.chess.pieceToLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    // A frame that reads the position with 90% on each square's piece
    private fun frameOf(moves: String): FloatArray = frameOf(makeBoard(moves, START_FEN).position.board)

    private fun frameOf(board: Board): FloatArray {
        val update = FloatArray(64 * NUM_LABELS) { 0.1f / (NUM_LABELS - 1) }
        for (square in 0 until 64) {
            val label = board[square]?.let { pieceToLabel(it.role, it.color) } ?: EMPTY
            update[square * NUM_LABELS + label] = 0.9f
        }
        return update
    }

    @Test
    fun followsAGameFromFrames() {
        val tracker = BeamTracker()
        var game = TrackedGame(START_FEN, "")
        var provisional = false
        var time = 0.0
        // Each position held for 3 s at 4 frames a second, including castling, a capture and a hand-blurred frame
        val shown = listOf("", "1. e4", "1. e4 e5", "1. e4 e5 2. Nf3", "1. e4 e5 2. Nf3 Nc6", "1. e4 e5 2. Nf3 Nc6 3. Bb5",
            "1. e4 e5 2. Nf3 Nc6 3. Bb5 Nf6", "1. e4 e5 2. Nf3 Nc6 3. Bb5 Nf6 4. O-O",
            "1. e4 e5 2. Nf3 Nc6 3. Bb5 Nf6 4. O-O Nxe4")
        for (moves in shown) {
            repeat(12) { frame ->
                // A frame halfway through each position reads nothing surely, as with a hand over the board
                val update = if (frame == 6) FloatArray(64 * NUM_LABELS) { 1f / NUM_LABELS } else frameOf(moves)
                tracker.update(update, time, game)?.let {
                    game = TrackedGame(START_FEN, it.board.moves)
                    provisional = it.provisional
                }
                time += 250
            }
        }
        assertEquals(shown.last(), game.moves)
        // Nothing has replied to the last move yet
        assertTrue(provisional)
    }

    // A game recorded on a phone, where 7. Bxc6+ was read as 7. Bc4: from clean frames it must come out whole,
    // including checks, a capture with check and the mate
    @Test
    fun followsAGameWithChecksToMate() {
        val truth = ("1. e4 e5 2. Nf3 d5 3. Nxe5 c6 4. exd5 b6 5. dxc6 b5 6. Bxb5 Nxc6 7. Bxc6+ Ke7 8. Qh5 Qd7 " +
            "9. Qxf7+ Kd6 10. Qxd7+ Kc5 11. Qd5+ Kb6 12. Na3 Bd7 13. Nac4+ Ka6 14. a4 Bxc6 15. a5 Bb7 16. Ra4 Bc6 " +
            "17. Nd6 g6 18. Qxc6#")
        val board = makeBoard(truth, START_FEN)
        val tracker = BeamTracker()
        var game = TrackedGame(START_FEN, "")
        var time = 0.0
        val prefix = io.github.mikahatdichlieb.chesscam.chess.GameBoard(START_FEN)
        for (ply in 0..board.history.size) {
            if (ply > 0) prefix.playSan(board.history[ply - 1].san)
            repeat(12) { frame ->
                val update = if (frame == 6) FloatArray(64 * NUM_LABELS) { 1f / NUM_LABELS } else frameOf(prefix.moves)
                tracker.update(update, time, game)?.let { game = TrackedGame(START_FEN, it.board.moves) }
                time += 250
            }
        }
        assertEquals(truth, game.moves)
    }

    // Every game shown while each board (FEN board part) is held for its seconds, at 4 frames a second, from the game
    // `moves` from `start`. A provisional move is marked with a "?".
    private fun shown(start: String, moves: String, vararg boards: Pair<String, Int>): List<String> {
        val tracker = BeamTracker()
        var game = TrackedGame(start, moves)
        val shown = ArrayList<String>()
        var time = 0.0
        for ((board, seconds) in boards) {
            repeat(seconds * 4) {
                tracker.update(frameOf(parseBoardFen(board)!!), time, game)?.let {
                    game = TrackedGame(start, it.board.moves)
                    shown.add(it.board.moves + if (it.provisional) "?" else "")
                }
                time += 250
            }
        }
        return shown
    }

    // Boards that no legal move or move and reply leads to show nothing, however long they are held: the tracker only
    // ever weighs legal moves, so a piece's path, whose turn it is, pins, checks and en passant are the rules'
    @Test
    fun showsNothingForMovesTheRulesForbid() {
        val start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
        val cases = mapOf(
            "Black moving first" to "rnbqkbnr/pppp1ppp/8/4p3/8/8/PPPPPPPP/RNBQKBNR",
            "a bishop through its own pawn" to "rnbqkbnr/pppppppp/8/8/5B2/8/PPPPPPPP/RN1QKBNR",
            "a knight to a square it can't reach" to "rnbqkbnr/pppppppp/8/8/8/6N1/PPPPPPPP/RNBQKB1R",
            "a pawn three squares on" to "rnbqkbnr/pppppppp/8/4P3/8/8/PPPP1PPP/RNBQKBNR",
            "a pawn gone from the board" to "rnbqkbnr/pppppppp/8/8/8/8/PPPP1PPP/RNBQKBNR",
            "a piece taking its own" to "rnbqkbnr/pppppppp/8/8/8/8/PPPNPPPP/R1BQKBNR",
            "two moves by White at once" to "rnbqkbnr/pppppppp/8/8/3PP3/8/PPP2PPP/RNBQKBNR",
        )
        for ((name, board) in cases) assertEquals(name, emptyList<String>(), shown(START_FEN, "", start to 2, board to 10))
        assertEquals("a pawn moving back", emptyList<String>(), shown(START_FEN, "1. e4 e5",
            "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR" to 2, "rnbqkbnr/pppp1ppp/8/4p3/8/8/PPPPPPPP/RNBQKBNR" to 10))
        assertEquals("a pinned bishop moving", emptyList<String>(), shown("4k3/4r3/8/8/8/8/4B3/4K3 w - - 0 1", "",
            "4k3/4r3/8/8/8/8/4B3/4K3" to 2, "4k3/4r3/8/8/8/5B2/8/4K3" to 10))
        assertEquals("a king moving into check", emptyList<String>(), shown("4k3/3r4/8/8/8/8/8/4K3 w - - 0 1", "",
            "4k3/3r4/8/8/8/8/8/4K3" to 2, "4k3/3r4/8/8/8/8/8/3K4" to 10))
        assertEquals("a king two squares on, without the rook", emptyList<String>(), shown(CASTLES, "",
            "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R" to 2, "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R5KR" to 10))
        // e5xd6 en passant is only legal straight after d7-d5, not two moves later
        assertEquals("en passant too late", emptyList<String>(), shown(START_FEN, "1. e4 a6 2. e5 d5 3. Nf3 a5",
            "rnbqkbnr/1pp1pppp/8/p2pP3/8/5N2/PPPP1PPP/RNBQKB1R" to 2,
            "rnbqkbnr/1pp1pppp/3P4/p7/8/5N2/PPPP1PPP/RNBQKB1R" to 10))
    }

    // A castle the rules forbid is not recorded as its rook's move (Rf1, a legal move on its own), even once the other
    // side replies; a legal one is recorded as castling
    @Test
    fun recordsOnlyLegalCastling() {
        val before = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R"
        val castled = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R4RK1"
        val replied = "r3k2r/pppp1ppp/8/4p3/8/8/PPPPPPPP/R4RK1"
        // The king has moved before, so White may no longer castle
        val noRights = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w kq - 0 1"
        assertEquals(emptyList<String>(), shown(noRights, "", before to 2, castled to 10))
        assertEquals(emptyList<String>(), shown(noRights, "", before to 2, castled to 3, replied to 10))
        // The rook's move on its own is still recorded
        assertEquals(listOf("1. Rf1?"), shown(noRights, "", before to 2, "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3KR2" to 10))
        // A rook on f2 attacks f1, which the king would pass through
        assertEquals(emptyList<String>(), shown("4k3/8/8/8/8/8/5r2/R3K2R w KQ - 0 1", "",
            "4k3/8/8/8/8/8/5r2/R3K2R" to 2, "4k3/8/8/8/8/8/5r2/R4RK1" to 3, "3k4/8/8/8/8/8/5r2/R4RK1" to 10))
        // A rook on e8 gives check, so White may not castle out of it
        assertEquals(emptyList<String>(), shown("4r1k1/8/8/8/8/8/8/R3K2R w KQ - 0 1", "",
            "4r1k1/8/8/8/8/8/8/R3K2R" to 2, "4r1k1/8/8/8/8/8/8/2KR3R" to 10))
        // The same castles where they are legal, the queen's side too, and a rook moved first is taken back for castling
        assertEquals(listOf("1. O-O?", "1. O-O e5?"), shown(CASTLES, "", before to 2, castled to 3, replied to 10))
        assertEquals(listOf("1. O-O-O?"), shown(CASTLES, "", before to 2, "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/2KR3R" to 10))
        assertEquals(listOf("1. Rf1?", "", "1. O-O?"),
            shown(CASTLES, "", before to 2, "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3KR2" to 3, castled to 10))
    }

    @Test
    fun recordsThePieceAPawnPromotesTo() {
        val start = "8/4P3/8/8/8/8/k7/4K3 w - - 0 1"
        assertEquals(listOf("1. e8=N?"), shown(start, "", "8/4P3/8/8/8/8/k7/4K3" to 2, "4N3/8/8/8/8/8/k7/4K3" to 10))
        assertEquals(listOf("1. e8=Q?"), shown(start, "", "8/4P3/8/8/8/8/k7/4K3" to 2, "4Q3/8/8/8/8/8/k7/4K3" to 10))
    }

    @Test
    fun recorderCropsToTheBoardBeforeReading() {
        val recorder = Recorder()
        recorder.start()
        // A board filling the middle of a 1280x720 frame: square centres spaced 50 px from (440, 160)
        val positions = FloatArray(64 * 3) { 0f }
        var reads = 0
        var time = 0.0
        val read = { roi: Roi? ->
            reads += 1
            val rect = roi ?: Roi(0.0, 0.0, 1280.0, 720.0)
            for (i in 0 until 64) {
                positions[3 * i] = ((440 + 50 * (i % 8 + 0.5) - rect.x) / rect.width).toFloat()
                positions[3 * i + 1] = ((160 + 50 * (i / 8 + 0.5) - rect.y) / rect.height).toFloat()
                positions[3 * i + 2] = (5 / ((rect.width + rect.height) / 2)).toFloat()
            }
            // The tracker's frames are in square order, so turn this one back into the model's FEN order
            val update = frameOf("1. d4")
            val probs = FloatArray(NUM_PROBS)
            val classes = ".PNBRQKpnbrqk"
            for (i in 0 until 64) for (j in classes.indices) {
                probs[i * 13 + j] = update[(8 * (7 - i / 8) + i % 8) * NUM_LABELS + io.github.mikahatdichlieb.chesscam.chess.labelOf(classes[j])]
            }
            ModelOutputs(probs, positions.copyOf())
        }
        repeat(40) {
            if (recorder.due(time)) recorder.frame(time, 1280, 720, read)
            time += 125
        }
        // 20 frames read at most 4 a second, the first read again in the proposed crop
        assertEquals(21, reads)
        assertEquals("1. d4", recorder.game.moves)
        // Shown on the second frame read in the crop (the first sets the crop), and timed from then
        assertEquals(listOf(500.0), recorder.game.times)
    }
}

// Kings and rooks on their squares with nothing between, and all castling rights
private const val CASTLES = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w KQkq - 0 1"
