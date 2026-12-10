// Ported from @chesscam/recorder 0.4.2, src/vision/model.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt):
// what the model's outputs mean. Running the model is the app's (PieceModel).
package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.NUM_LABELS
import io.github.mikahatdichlieb.chesscam.chess.labelOf

// The model's input is MODEL_SIZE x MODEL_SIZE RGBA
const val MODEL_SIZE = 320

// Model classes, in output order
private const val CLASS_SYMBOLS = ".PNBRQKpnbrqk"
const val NUM_PROBS = 64 * 13
const val NUM_POSITIONS = 64 * 3

// Region of interest, in upright image pixels
data class Roi(val x: Double, val y: Double, val width: Double, val height: Double)

// One read of the model: square probabilities (64x13 in FEN order, a8..h1, by model class) and where each square is
// with its sigma (64x3, x, y and sigma in [0, 1] of the input). Output order is up to the converter, so the two are
// told apart by size.
class ModelOutputs(val probs: FloatArray, val positions: FloatArray)

// Probabilities in FEN order (a8..h1) -> 64x13 state in square order (a1..h8), by the tracker's labels
fun toUpdate(probs: FloatArray): FloatArray {
    val update = FloatArray(64 * NUM_LABELS)
    for (i in 0 until 64) {
        val square = 8 * (7 - i / 8) + i % 8
        for (j in CLASS_SYMBOLS.indices) {
            update[square * NUM_LABELS + labelOf(CLASS_SYMBOLS[j])] = probs[i * CLASS_SYMBOLS.length + j]
        }
    }
    return update
}
