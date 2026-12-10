package io.github.mikahatdichlieb.chesscam.vision

import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor

// A YUV_420_888 frame from the camera or a video decoder: its planes, the part of the buffer that is picture (`crop`),
// how far to turn it clockwise to stand it upright, and how its colours are coded
class YuvFrame(
    val y: ByteBuffer, val yRowStride: Int, val yPixelStride: Int,
    val u: ByteBuffer, val v: ByteBuffer, val uvRowStride: Int, val uvPixelStride: Int,
    val crop: Rect, val rotation: Int,
    // Full range (0-255) or limited (16-235), and BT.709 or BT.601 coefficients
    val fullRange: Boolean, val bt709: Boolean,
) {
    // The upright picture's size
    val width: Int get() = if (rotation % 180 == 0) crop.width() else crop.height()
    val height: Int get() = if (rotation % 180 == 0) crop.height() else crop.width()

    companion object {
        // Camera frames are full-range BT.601 (JFIF)
        fun of(image: ImageProxy): YuvFrame {
            val (y, u, v) = image.planes
            return YuvFrame(y.buffer, y.rowStride, y.pixelStride, u.buffer, v.buffer, u.rowStride, u.pixelStride,
                image.cropRect, image.imageInfo.rotationDegrees, fullRange = true, bt709 = false)
        }

        fun of(image: Image, rotation: Int, fullRange: Boolean, bt709: Boolean): YuvFrame {
            val (y, u, v) = image.planes
            return YuvFrame(y.buffer, y.rowStride, y.pixelStride, u.buffer, v.buffer, u.rowStride, u.pixelStride,
                image.cropRect, rotation, fullRange, bt709)
        }
    }
}

// The most samples per output pixel along each side, which bounds the time for a crop of a large frame
private const val MAX_SAMPLES = 4

// Each thread's copies of a frame's Y, U and V planes, reused from frame to frame. Reading a byte from a ByteBuffer
// costs a call; a 1280x720 frame takes about 1.2 million samples, which took 66 ms that way on a Pixel 8a.
private val planeCopies = ThreadLocal.withInitial { arrayOf(ByteArray(0), ByteArray(0), ByteArray(0)) }

// The plane's bytes from its start, in the `index`th of this thread's copies
private fun copy(plane: ByteBuffer, index: Int): ByteArray {
    val bytes = plane.duplicate().apply { rewind() }
    val copies = planeCopies.get()!!
    if (copies[index].size < bytes.remaining()) copies[index] = ByteArray(bytes.remaining())
    return copies[index].also { bytes.get(it, 0, bytes.remaining()) }
}

// Writes a region of the upright frame (null for the whole frame), resized to MODEL_SIZE x MODEL_SIZE RGBA without
// keeping its aspect ratio, into `out`, as the web app draws the video to its canvas. Each output pixel averages about
// one sample per frame pixel it covers (a box filter, like the browser's high-quality downscale), and whatever of the
// region is past the frame's edges is black, as in training. Only the output's pixels are worked out: no bitmap of the
// whole frame is made.
fun sample(frame: YuvFrame, roi: Roi?, out: ByteArray) {
    val width = frame.width
    val height = frame.height
    val region = roi ?: Roi(0.0, 0.0, width.toDouble(), height.toDouble())
    // Each output column's and row's samples, as the offset of their part of a pixel's place in the Y and chroma
    // planes, or -1 off the frame: a pixel's offset is its column's part plus its row's
    val columns = samples(region.x, region.width, width)
    val rows = samples(region.y, region.height, height)
    val (yColumn, cColumn) = offsets(frame, columns, horizontal = true)
    val (yRow, cRow) = offsets(frame, rows, horizontal = false)
    val nx = columns.size / MODEL_SIZE
    val ny = rows.size / MODEL_SIZE

    // YCbCr to RGB, for the frame's coding
    val kr = if (frame.bt709) 0.2126 else 0.299
    val kb = if (frame.bt709) 0.0722 else 0.114
    val kg = 1 - kr - kb
    val yScale = if (frame.fullRange) 1.0 else 255.0 / 219
    val yOffset = if (frame.fullRange) 0.0 else 16.0
    val cScale = if (frame.fullRange) 1.0 else 255.0 / 224
    val rv = 2 * (1 - kr) * cScale
    val bu = 2 * (1 - kb) * cScale
    val gu = 2 * kb * (1 - kb) / kg * cScale
    val gv = 2 * kr * (1 - kr) / kg * cScale

    val yPlane = copy(frame.y, 0)
    val uPlane = copy(frame.u, 1)
    val vPlane = copy(frame.v, 2)
    var o = 0
    for (oy in 0 until MODEL_SIZE) {
        for (ox in 0 until MODEL_SIZE) {
            var sy = 0
            var su = 0
            var sv = 0
            var count = 0
            for (j in oy * ny until (oy + 1) * ny) {
                val rowY = yRow[j]
                if (rowY < 0) continue
                val rowC = cRow[j]
                for (i in ox * nx until (ox + 1) * nx) {
                    val columnY = yColumn[i]
                    if (columnY < 0) continue
                    sy += yPlane[rowY + columnY].toInt() and 0xFF
                    su += uPlane[rowC + cColumn[i]].toInt() and 0xFF
                    sv += vPlane[rowC + cColumn[i]].toInt() and 0xFF
                    count += 1
                }
            }
            if (count == 0) {
                out[o] = 0
                out[o + 1] = 0
                out[o + 2] = 0
            } else {
                // The average of the samples on the frame, faded to black by the share of samples off it. The
                // conversion is linear, so converting the average is the same as averaging the converted samples.
                val yy = (sy.toDouble() / count - yOffset) * yScale
                val cb = su.toDouble() / count - 128
                val cr = sv.toDouble() / count - 128
                val fade = count.toDouble() / (nx * ny)
                out[o] = channel((yy + rv * cr) * fade)
                out[o + 1] = channel((yy - gu * cb - gv * cr) * fade)
                out[o + 2] = channel((yy + bu * cb) * fade)
            }
            out[o + 3] = 255.toByte()
            o += 4
        }
    }
}

private fun channel(value: Double): Byte = value.toInt().coerceIn(0, 255).toByte()

// The upright pixel each sample falls in, MODEL_SIZE * n of them, n per output pixel spread evenly across it, or -1
// off the frame
private fun samples(start: Double, length: Double, size: Int): IntArray {
    val n = ceil(length / MODEL_SIZE).toInt().coerceIn(1, MAX_SAMPLES)
    return IntArray(MODEL_SIZE * n) { k ->
        val pixel = floor(start + (k + 0.5) / n * length / MODEL_SIZE).toInt()
        if (pixel in 0 until size) pixel else -1
    }
}

// For upright columns (or rows), their part of a pixel's offset in the Y plane and in the chroma planes. Turning the
// picture upright swaps or reverses the buffer's axes, so an upright column may be a buffer row.
private fun offsets(frame: YuvFrame, pixels: IntArray, horizontal: Boolean): Pair<IntArray, IntArray> {
    val crop = frame.crop
    val y = IntArray(pixels.size)
    val c = IntArray(pixels.size)
    for (k in pixels.indices) {
        val p = pixels[k]
        if (p < 0) {
            y[k] = -1
            continue
        }
        // Which buffer axis the upright one runs along, and whether reversed
        val alongX: Boolean
        val reversed: Boolean
        when (frame.rotation) {
            90 -> { alongX = !horizontal; reversed = horizontal }
            180 -> { alongX = horizontal; reversed = true }
            270 -> { alongX = !horizontal; reversed = !horizontal }
            else -> { alongX = horizontal; reversed = false }
        }
        if (alongX) {
            val x = crop.left + if (reversed) crop.width() - 1 - p else p
            y[k] = x * frame.yPixelStride
            c[k] = (x / 2) * frame.uvPixelStride
        } else {
            val row = crop.top + if (reversed) crop.height() - 1 - p else p
            y[k] = row * frame.yRowStride
            c[k] = (row / 2) * frame.uvRowStride
        }
    }
    return y to c
}
