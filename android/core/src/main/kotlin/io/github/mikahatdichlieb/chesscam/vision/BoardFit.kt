// Ported from @chesscam/recorder 0.4.2, src/vision/board.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt).
// Fitting the board to the model's square positions: a homography from board units to image pixels, which gives the
// board's outer corners even where the model can't see them.
package io.github.mikahatdichlieb.chesscam.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sqrt

data class Point(val x: Double, val y: Double)

// Board units: (0, 0) is a8's outer corner, x runs along the files a->h and y along the ranks 8->1, one per square
class BoardFit(
    // The board's outer corners in image pixels: a8, h8, h1, a1
    val corners: List<Point>,
    // Squares whose position agrees with the fitted board, of 64. Few agree when a hand covers the board.
    val inliers: Int,
    // How sure the model is of where the squares are: their median sigma, in squares of the fitted board. With no
    // board in view (or a blank frame) the model is unsure of every square, so they all agree with whatever board is
    // fitted, and this is what gives it away: about 0.1 for a crop of the board, 0.3 for a whole frame showing one,
    // and over 2 for an image with no board.
    val sigma: Double,
)

// Squares that must agree with a fit for it to count, of 64
const val MIN_INLIERS = 40

// The most sigma (in squares) a fit may have to count. Passes 91% of whole frames with a board and 97% of crops of
// one, and 3% of images without one, as measured on the YunkerChess and ChessFlow test videos.
const val MAX_SIGMA = 0.6

// A square agrees with the fit when it is within this many of its own sigmas of where the fit puts it
private const val INLIER_SIGMAS = 3.0

// Reweighting rounds of the robust fit
private const val ITERATIONS = 10

// Cauchy scale, in sigmas: a square this far off counts half
private const val CAUCHY_SCALE = 2.0

// Whether the four corners make a convex shape, as a board seen by a camera does: each turn along them is the same way
fun convex(corners: List<Point>): Boolean {
    val turns = corners.indices.map { i ->
        val c = corners[i]
        val b = corners[(i + 1) % 4]
        val d = corners[(i + 2) % 4]
        (b.x - c.x) * (d.y - b.y) - (b.y - c.y) * (d.x - b.x)
    }
    return turns.all { it > 0 } || turns.all { it < 0 }
}

// Whether a fit is surely of a board: most squares agree with it, the model is sure where they are, and it is the
// shape of one
fun goodFit(fit: BoardFit?): Boolean =
    fit != null && fit.inliers >= MIN_INLIERS && fit.sigma <= MAX_SIGMA && convex(fit.corners)

// Board corners, clockwise from a8's, in board units
private val OUTER = listOf(Point(0.0, 0.0), Point(8.0, 0.0), Point(8.0, 8.0), Point(0.0, 8.0))

// Square centres in FEN order (a8..h1), in board units
private val CENTRES = List(64) { Point(it % 8 + 0.5, it / 8 + 0.5) }

private typealias Matrix = Array<DoubleArray>

private fun multiply(a: Matrix, b: Matrix): Matrix =
    Array(a.size) { i -> DoubleArray(b[0].size) { j -> a[i].indices.sumOf { k -> a[i][k] * b[k][j] } } }

private fun invert3(m: Matrix): Matrix {
    val (a, b, c) = m[0]
    val (d, e, f) = m[1]
    val (g, h, i) = m[2]
    val ca = e * i - f * h
    val cb = -(d * i - f * g)
    val cc = d * h - e * g
    val det = a * ca + b * cb + c * cc
    return arrayOf(
        doubleArrayOf(ca / det, -(b * i - c * h) / det, (b * f - c * e) / det),
        doubleArrayOf(cb / det, (a * i - c * g) / det, -(a * f - c * d) / det),
        doubleArrayOf(cc / det, -(a * h - b * g) / det, (a * e - b * d) / det),
    )
}

fun project(h: Array<DoubleArray>, p: Point): Point {
    val w = h[2][0] * p.x + h[2][1] * p.y + h[2][2]
    return Point((h[0][0] * p.x + h[0][1] * p.y + h[0][2]) / w, (h[1][0] * p.x + h[1][1] * p.y + h[1][2]) / w)
}

// Hartley normalisation: moves the points' mean to the origin and their mean distance from it to sqrt(2)
private fun normaliser(points: List<Point>): Matrix {
    val mx = points.sumOf { it.x } / points.size
    val my = points.sumOf { it.y } / points.size
    val mean = points.sumOf { hypot(it.x - mx, it.y - my) } / points.size
    val s = sqrt(2.0) / (if (mean == 0.0 || mean.isNaN()) 1.0 else mean)
    return arrayOf(doubleArrayOf(s, 0.0, -s * mx), doubleArrayOf(0.0, s, -s * my), doubleArrayOf(0.0, 0.0, 1.0))
}

// The unit eigenvector of a symmetric matrix with the smallest eigenvalue, by Jacobi rotations
private fun smallestEigenvector(input: Matrix): DoubleArray {
    val n = input.size
    val a = Array(n) { input[it].copyOf() }
    val v = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    for (sweep in 0 until 50) {
        var off = 0.0
        for (p in 0 until n) for (q in p + 1 until n) off += a[p][q] * a[p][q]
        if (off < 1e-30) break
        for (p in 0 until n) {
            for (q in p + 1 until n) {
                if (abs(a[p][q]) < 1e-300) continue
                val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
                val t = (if (theta == 0.0 || theta.isNaN()) 1.0 else sign(theta)) / (abs(theta) + sqrt(theta * theta + 1))
                val c = 1 / sqrt(t * t + 1)
                val s = t * c
                for (k in 0 until n) {
                    val akp = a[k][p]
                    val akq = a[k][q]
                    a[k][p] = c * akp - s * akq
                    a[k][q] = s * akp + c * akq
                }
                for (k in 0 until n) {
                    val apk = a[p][k]
                    val aqk = a[q][k]
                    a[p][k] = c * apk - s * aqk
                    a[q][k] = s * apk + c * aqk
                }
                for (k in 0 until n) {
                    val vkp = v[k][p]
                    val vkq = v[k][q]
                    v[k][p] = c * vkp - s * vkq
                    v[k][q] = s * vkp + c * vkq
                }
            }
        }
    }
    var best = 0
    for (i in 1 until n) if (a[i][i] < a[best][best]) best = i
    return DoubleArray(n) { v[it][best] }
}

// The homography taking the square centres to `points` that best fits them weighted by `weights` (direct linear
// transform, on normalised points)
private fun weightedHomography(points: List<Point>, weights: DoubleArray): Matrix {
    val ta = normaliser(CENTRES)
    val tb = normaliser(points)
    val ata = Array(9) { DoubleArray(9) }
    val row = DoubleArray(9)
    fun addRow() {
        for (i in 0 until 9) for (j in i until 9) ata[i][j] += row[i] * row[j]
    }
    for (k in 0 until 64) {
        val (x, y) = project(ta, CENTRES[k])
        val (u, v) = project(tb, points[k])
        val w = weights[k]
        doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, -u).forEachIndexed { i, value -> row[i] = w * value }
        addRow()
        doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, -v).forEachIndexed { i, value -> row[i] = w * value }
        addRow()
    }
    for (i in 0 until 9) for (j in 0 until i) ata[i][j] = ata[j][i]
    val hv = smallestEigenvector(ata)
    val hn = arrayOf(hv.copyOfRange(0, 3), hv.copyOfRange(3, 6), hv.copyOfRange(6, 9))
    val h = multiply(multiply(invert3(tb), hn), ta)
    val scale = h[2][2]
    return Array(3) { i -> DoubleArray(3) { j -> h[i][j] / scale } }
}

// Fits the board to the model's square positions, (x, y, sigma) per square in FEN order in [0, 1] input coordinates,
// from a read of `rect` of the image (in image pixels). Null when no board can be fitted.
fun fitBoard(positions: FloatArray, rect: Roi): BoardFit? {
    val scale = (rect.width + rect.height) / 2
    val points = List(64) { Point(rect.x + positions[3 * it] * rect.width, rect.y + positions[3 * it + 1] * rect.height) }
    val sigmas = DoubleArray(64) { maxOf(positions[3 * it + 2] * scale, 1e-6) }
    if (!points.all { it.x.isFinite() && it.y.isFinite() } || !sigmas.all { it.isFinite() }) return null
    var weights = DoubleArray(64) { 1 / sigmas[it] }
    var h: Matrix = emptyArray()
    var residuals = DoubleArray(64)
    for (iteration in 0 until ITERATIONS) {
        h = weightedHomography(points, weights)
        residuals = DoubleArray(64) { k ->
            val p = project(h, CENTRES[k])
            hypot(p.x - points[k].x, p.y - points[k].y) / sigmas[k]
        }
        weights = DoubleArray(64) { k -> (1 / sigmas[k]) / (1 + (residuals[k] / CAUCHY_SCALE).let { it * it }) }
    }
    val corners = OUTER.map { project(h, it) }
    if (!corners.all { it.x.isFinite() && it.y.isFinite() }) return null
    val side = corners.indices.sumOf { i ->
        hypot(corners[(i + 1) % 4].x - corners[i].x, corners[(i + 1) % 4].y - corners[i].y)
    } / 32
    val sorted = sigmas.sorted()
    val sigma = (sorted[31] + sorted[32]) / 2 / side
    return BoardFit(corners, residuals.count { it < INLIER_SIGMAS }, sigma)
}

// The rectangle around a board's corners
fun boundingBox(corners: List<Point>): Roi {
    val x = corners.minOf { it.x }
    val y = corners.minOf { it.y }
    return Roi(x, y, corners.maxOf { it.x } - x, corners.maxOf { it.y } - y)
}
