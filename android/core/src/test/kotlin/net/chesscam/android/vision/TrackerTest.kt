package net.chesscam.android.vision

import net.chesscam.android.chess.NUM_LABELS
import net.chesscam.android.chess.Position
import net.chesscam.android.chess.START_FEN
import net.chesscam.android.chess.makeBoard
import net.chesscam.android.chess.pieceToLabel
import net.chesscam.android.chess.EMPTY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    // A frame that reads the position with 90% on each square's piece
    private fun frameOf(moves: String): FloatArray {
        val board = makeBoard(moves, START_FEN).position.board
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
        val prefix = net.chesscam.android.chess.GameBoard(START_FEN)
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
                probs[i * 13 + j] = update[(8 * (7 - i / 8) + i % 8) * NUM_LABELS + net.chesscam.android.chess.labelOf(classes[j])]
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
