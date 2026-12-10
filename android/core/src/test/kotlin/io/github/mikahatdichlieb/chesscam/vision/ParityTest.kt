package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// Replays the fixtures that tools/recorder_fixtures.mjs wrote by running the published @chesscam/recorder (JS) on
// generated model outputs: the port must give the same results, frame by frame. The script describes the format.
class ParityTest {
    @Test fun kingsideCastling() = replayTracker("kingside")
    @Test fun queensideCastling() = replayTracker("queenside")
    @Test fun enPassant() = replayTracker("en-passant")
    @Test fun promotions() = replayTracker("promotion")
    @Test fun handsAndAKnockedOverPiece() = replayTracker("hands")
    @Test fun takebacks() = replayTracker("takeback")

    private fun lines(name: String): List<String> =
        javaClass.getResource("/parity/$name")!!.readText().lines().filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun replayTracker(name: String) {
        val tracker = BeamTracker()
        var start = ""
        var game = TrackedGame(start, "")
        var shown: BeamMove? = null
        var frame = ""
        for (line in lines("tracker-$name.txt")) {
            val parts = line.split(" ", limit = 3)
            when (parts[0]) {
                "start" -> {
                    start = line.removePrefix("start ")
                    game = TrackedGame(start, "")
                }
                "f" -> {
                    frame = "$name, frame at ${parts[1]} ms"
                    shown = tracker.update(toUpdate(decode(parts[2])), parts[1].toDouble(), game)
                }
                "=" -> {
                    if (parts.size == 1) {
                        assertNull("$frame: nothing shown", shown)
                    } else {
                        val (times, moves) = line.removePrefix("= ").split("|")
                        val move = shown
                        assertNotNull("$frame: $moves shown", move)
                        assertEquals(frame, moves, move!!.board.moves)
                        val expected = if (times.isEmpty()) emptyList() else times.split(",").map { it.toDoubleOrNull() }
                        assertEquals("$frame: times", expected, move.times)
                        game = TrackedGame(start, moves)
                    }
                }
                "undo" -> game = TrackedGame(start, makeBoard(game.moves, start).apply { undo() }.moves)
                else -> error("Unknown line: $line")
            }
        }
    }

    @Test
    fun autoCropFollowsTheBoard() {
        val crop = AutoCrop()
        var width = 0
        var height = 0
        var now = 0.0
        // The crop the next read is in, and that read's fit
        var readIn: Roi? = null
        var fit: BoardFit? = null
        for (line in lines("autocrop.txt")) {
            val parts = line.split(" ")
            val at = "frame at $now ms"
            when (parts[0]) {
                "size" -> {
                    width = parts[1].toInt()
                    height = parts[2].toInt()
                }
                "c" -> {
                    now = parts[1].toDouble()
                    readIn = crop.roi
                }
                "r" -> {
                    assertRoi("$at: read in", roiOf(parts[1]), readIn)
                    val positions = FloatArray(NUM_POSITIONS) { (parts[2 + it].toInt() / 10000.0).toFloat() }
                    fit = fitBoard(positions, readIn ?: Roi(0.0, 0.0, width.toDouble(), height.toDouble()))
                }
                "=" -> if (parts[1] == "-") {
                    assertNull("$at: no fit", fit)
                } else {
                    val f = fit
                    assertNotNull("$at: a fit", f)
                    val numbers = parts.drop(1).map { it.toDouble() }
                    val expected = BoardFit(List(4) { Point(numbers[2 * it], numbers[2 * it + 1]) }, numbers[8].toInt(),
                        numbers[9])
                    // A fit with no board in view is ill-conditioned, so rounding differences between JS and the JVM
                    // grow in it: only fits of a board are compared, and what the crop does with either is below
                    if (goodFit(expected)) {
                        for (i in 0 until 4) {
                            assertClose("$at: corner $i x", expected.corners[i].x, f!!.corners[i].x)
                            assertClose("$at: corner $i y", expected.corners[i].y, f.corners[i].y)
                        }
                        assertEquals("$at: inliers", expected.inliers, f!!.inliers)
                        assertClose("$at: sigma", expected.sigma, f.sigma)
                    }
                }
                "p" -> {
                    readIn = crop.propose(fit, width, height)
                    assertRoi("$at: proposed", roiOf(parts[1]), readIn)
                }
                "u" -> {
                    assertEquals("$at: used", parts[1].toBoolean(), crop.update(fit, width, height, now))
                    assertRoi("$at: crop", roiOf(parts[2]), crop.roi)
                }
                else -> error("Unknown line: $line")
            }
        }
    }

    private fun roiOf(text: String): Roi? =
        if (text == "-") null else text.split(",").map { it.toDouble() }.let { Roi(it[0], it[1], it[2], it[3]) }

    private fun assertRoi(message: String, expected: Roi?, actual: Roi?) {
        if (expected == null || actual == null) return assertEquals(message, expected, actual)
        assertClose("$message x", expected.x, actual.x)
        assertClose("$message y", expected.y, actual.y)
        assertClose("$message width", expected.width, actual.width)
        assertClose("$message height", expected.height, actual.height)
    }

    // JS and the JVM round some maths functions differently in the last bit, which the fit's 10 rounds can grow
    private fun assertClose(message: String, expected: Double, actual: Double) =
        assertEquals(message, expected, actual, 1e-6 * maxOf(1.0, kotlin.math.abs(expected)))
}

private const val CLASSES = ".PNBRQKpnbrqk"
private val TOKEN = Regex("([.PNBRQKpnbrqk])(\\d\\d)?(?:/([.PNBRQKpnbrqk])(\\d\\d))?")

// A fixture's frame as the model's probabilities (decoded as the script's `decode`)
private fun decode(frame: String): FloatArray {
    val probs = FloatArray(NUM_PROBS)
    val tokens = TOKEN.findAll(frame).toList()
    assertEquals(64, tokens.size)
    tokens.forEachIndexed { i, token ->
        val (c1, d1, c2, d2) = token.destructured
        val p1 = if (d1.isEmpty()) 0.95 else d1.toInt() / 100.0
        val p2 = if (c2.isEmpty()) 0.0 else d2.toInt() / 100.0
        probs.fill(((1 - p1 - p2) / (if (c2.isEmpty()) 12 else 11)).toFloat(), 13 * i, 13 * (i + 1))
        probs[13 * i + CLASSES.indexOf(c1[0])] = p1.toFloat()
        if (c2.isNotEmpty()) probs[13 * i + CLASSES.indexOf(c2[0])] = p2.toFloat()
    }
    return probs
}
