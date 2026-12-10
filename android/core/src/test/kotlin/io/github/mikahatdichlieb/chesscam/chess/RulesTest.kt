package io.github.mikahatdichlieb.chesscam.chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RulesTest {
    private fun perft(pos: Position, depth: Int): Long {
        if (depth == 0) return 1
        return pos.legalMoves().sumOf { move -> pos.clone().also { it.play(move) }.let { perft(it, depth - 1) } }
    }

    // Standard perft counts (chessprogramming.org/Perft_Results): castling, en passant, promotions and pins
    @Test
    fun legalMovesMatchPerft() {
        assertEquals(8902L, perft(Position.default(), 3))
        assertEquals(97862L, perft(Position.fromFen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"), 3))
        assertEquals(43238L, perft(Position.fromFen("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"), 4))
        assertEquals(9467L, perft(Position.fromFen("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"), 3))
    }

    @Test
    fun sanAndFenRoundTrip() {
        // En passant, an under-promotion with a capture, check and castling
        val moves = "1. e4 d5 2. exd5 e5 3. dxe6 Nc6 4. exf7+ Kd7 5. fxg8=N b6 6. Bb5 Bb7 7. Nf3 Qf6 8. O-O"
        val board = makeBoard(moves, START_FEN)
        assertEquals(moves, board.moves)
        assertEquals("e1g1", board.lastMove)
        // The en passant square only when a pawn can take there
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", makeBoard("1. e4", START_FEN).fen)
        assertEquals("rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3",
            makeBoard("1. e4 d5 2. e5 f5", START_FEN).fen)
        assertNull(board.playSan("Nxe5"))
        // Two knights can go to d2, so the SAN names the file
        val knights = Position.fromFen("4k3/8/8/8/8/5N2/8/1N2K3 w - - 0 1")
        assertEquals("Nbd2", makeSan(knights, parseUci("b1d2")!!))
    }

    @Test
    fun makeBoardStopsAtTheFirstIllegalMove() {
        // Ke2 can't be Black's move; playing on would give White's e5 to Black as e7-e5
        assertEquals("1. e4", makeBoard("1. e4 Ke2 2. e5", START_FEN).moves)
        // Nor does anything after a move that can't be read
        assertEquals("1. e4 e5 2. Nf3", makeBoard("1. e4 e5 2. Nf3 Nf3 3. Nc3", START_FEN).moves)
    }

    @Test
    fun illegalCastlesAreTheOnesTheRulesForbid() {
        val ucis = { fen: String -> illegalCastles(Position.fromFen(fen)).map { it.uci } }
        // Pieces still between king and rook: no castle to make, legal or not
        assertEquals(emptyList<String>(), ucis(START_FEN))
        // Both legal
        assertEquals(emptyList<String>(), ucis("r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w KQkq - 0 1"))
        // No rights for White; Black's castles are not White's to make
        assertEquals(listOf("e1g1", "e1c1"), ucis("r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w kq - 0 1"))
        // Through check on f8 for Black, and a knight on b8 in the way on the queen's side
        assertEquals(listOf("e8g8", "e8c8"), ucis("rn2k2r/8/8/8/8/8/8/4KR2 b kq - 0 1"))
    }

    @Test
    fun pgnHasTagsAndMoveTimes() {
        val pgn = makePgn("1. f3 e5 2. g4 Qh4#", START_FEN, listOf(1000.0, 2500.0, 64000.0, 3_666_000.0),
            mapOf("White" to "Me \"A\""))
        assertEquals(
            """
            [Event "?"]
            [Site "?"]
            [Date "????.??.??"]
            [Round "?"]
            [White "Me \"A\""]
            [Black "?"]
            [Result "0-1"]

            1. f3 { [%emt 0:00:01] } e5 { [%emt 0:00:02] } 2. g4 { [%emt 0:01:02] } Qh4# { [%emt 1:00:02] } 0-1
            """.trimIndent() + "\n",
            pgn,
        )
        assertEquals(listOf("e4", "e5", "Nf3"), parseMoveText("1. e4 {a comment} e5 (1... c5 (1... e6)) 2.Nf3 \$1 *"))
    }

    @Test
    fun newLastMoveIsOnlyAMovePlayed() {
        assertEquals("e4", newLastMove("", "1. e4"))
        assertNull(newLastMove("1. e4", "1. e4"))
        // A provisional move taken back leaves the check before it, which isn't new
        assertNull(newLastMove("1. e4 e5 2. Bc4 Nc6 3. Bxf7+ Kxf7", "1. e4 e5 2. Bc4 Nc6 3. Bxf7+"))
        // A move corrected to another is
        assertEquals("Bxf7+", newLastMove("1. e4 e5 2. Bc4 Nc6 3. Bb5", "1. e4 e5 2. Bc4 Nc6 3. Bxf7+"))
        assertEquals("Qh4#", newLastMove("1. f3 e5 2. g4", "1. f3 e5 2. g4 Qh4#"))
    }
}
