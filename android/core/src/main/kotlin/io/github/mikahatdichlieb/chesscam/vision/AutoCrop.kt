// Ported from @chesscam/recorder 0.4.2, src/vision/autoCrop.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
// Finds the board and keeps a crop around it. With no crop yet, the whole frame is read and the board fitted to it;
// once a fit is good, the crop is its box padded on every side. A board small in the frame is rarely fitted surely
// enough from the whole frame, so a rougher fit proposes a crop (propose), the same frame is read again in it, and that
// read's fit decides. Each read of the crop fits the board again, and the crop moves when the board comes near its
// edge, drifts or changes size (the camera moved), and is dropped when no board has been fitted for a while (the
// camera was knocked, or the board taken away).
package io.github.mikahatdichlieb.chesscam.vision

import kotlin.math.hypot

// Padding of the crop on every side, as a fraction of the board's box (30% in all), as the model was tested with
const val PAD = 0.15

// Minimum padding above the board as a fraction of board width, so steep side-angle views keep far-rank piece tops in
// frame
const val TOP_WIDTH_PAD = 0.25

// The crop moves when a board corner is this close to its edge, as a fraction of its size
const val EDGE_GAP = 0.03

// or the board's centre has moved this far from where it was when the crop was set, in board widths
const val MAX_SHIFT = 0.1

// or its width has changed by this factor
const val MAX_SIZE_CHANGE = 1.2

// Good fits averaged before moving the crop, as one fit is about 0.3 squares out
const val AVERAGE_FITS = 3

// How long without a good fit before the board counts as lost and the whole frame is read again, in ms. On the
// YunkerChess and ChessFlow test videos, hands broke the fit for at most 0.25 s at a time.
const val LOST_MS = 3000.0

// The most sigma (in squares) a fit of the whole frame may have to propose a crop. Fits of small boards in the whole
// frame have 0.6 to 1.5; with a second read in the crop proposed, the board was found on every YunkerChess and
// ChessFlow test video, and 2.4% more frames were read.
const val PROPOSE_SIGMA = 1.5

fun padBox(box: Roi, pad: Double = PAD, topWidthPad: Double = TOP_WIDTH_PAD): Roi {
    val padTop = maxOf(pad * box.height, topWidthPad * box.width)
    return Roi(box.x - pad * box.width, box.y - padTop, (1 + 2 * pad) * box.width, box.height + padTop + pad * box.height)
}

private fun plausible(box: Roi, width: Int, height: Int): Boolean =
    listOf(box.x, box.y, box.width, box.height).all { it.isFinite() } && box.width >= 32 && box.height >= 32 &&
        box.width <= 2 * width && box.height <= 2 * height

private fun average(fits: List<BoardFit>): List<Point> = fits[0].corners.indices.map { i ->
    Point(fits.sumOf { it.corners[i].x } / fits.size, fits.sumOf { it.corners[i].y } / fits.size)
}

class AutoCrop {
    // The crop read, or null while the board is being looked for in the whole frame
    var roi: Roi? = null
        private set

    // The board's box when the crop was set
    private var anchor: Roi? = null
    private var recent: List<BoardFit> = emptyList()
    private var lastGood = 0.0

    // Starts looking for the board again
    fun reset() {
        roi = null
        anchor = null
        recent = emptyList()
    }

    // While the board is being looked for, the crop to read the same frame again in, from a fit of the whole frame
    // that may be of a board (a looser test than goodFit); null otherwise. The second read's fit, not this one, goes
    // to update, as a board fitted from the whole frame is too small to place the crop well.
    fun propose(fit: BoardFit?, width: Int, height: Int): Roi? {
        if (roi != null || fit == null || fit.inliers < MIN_INLIERS || fit.sigma > PROPOSE_SIGMA || !convex(fit.corners)) {
            return null
        }
        val box = boundingBox(fit.corners)
        return if (plausible(box, width, height)) padBox(box) else null
    }

    // Takes the board fitted to a read of `roi` (or of the whole frame, while it is null) at time `now` in ms, in an
    // image of `width` x `height`. Returns whether the read's pieces can be used: never for a read of the whole frame,
    // and not for a read of the crop without a good fit, which was right for only 64% of squares on the test videos,
    // against 99% with one. Nothing is read while the board is being looked for.
    fun update(fit: BoardFit?, width: Int, height: Int, now: Double): Boolean {
        val good = fit != null && goodFit(fit) && plausible(boundingBox(fit.corners), width, height)
        if (roi == null) {
            // No read of the whole frame is used: one that found the board is too small to read well, and one that
            // didn't could be anything. A board that fills the frame is found, and cropped to, like any other.
            if (good) setCrop(fit!!.corners, now)
            return false
        }
        if (!good) {
            if (now - lastGood > LOST_MS) reset()
            return false
        }
        lastGood = now
        recent = (recent + fit!!).takeLast(AVERAGE_FITS)
        if (recent.size == AVERAGE_FITS && drifted(average(recent))) setCrop(average(recent), now)
        return true
    }

    private fun setCrop(corners: List<Point>, now: Double) {
        val box = boundingBox(corners)
        anchor = box
        roi = padBox(box)
        recent = emptyList()
        lastGood = now
    }

    private fun drifted(corners: List<Point>): Boolean {
        val roi = roi!!
        val anchor = anchor!!
        val box = boundingBox(corners)
        val gap = minOf(
            minOf((box.x - roi.x) / roi.width, (roi.x + roi.width - box.x - box.width) / roi.width),
            minOf((box.y - roi.y) / roi.height, (roi.y + roi.height - box.y - box.height) / roi.height),
        )
        val shift = hypot(box.x + box.width / 2 - anchor.x - anchor.width / 2,
            box.y + box.height / 2 - anchor.y - anchor.height / 2) / anchor.width
        val size = box.width / anchor.width
        return gap < EDGE_GAP || shift > MAX_SHIFT || size > MAX_SIZE_CHANGE || size < 1 / MAX_SIZE_CHANGE
    }
}
