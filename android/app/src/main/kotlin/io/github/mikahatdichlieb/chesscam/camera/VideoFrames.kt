package io.github.mikahatdichlieb.chesscam.camera

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.github.mikahatdichlieb.chesscam.vision.YuvFrame

// Decodes a video file's frames in order, as fast as the phone allows, and hands each one `due` accepts (by its time
// in ms) to `onFrame` with the video's length in ms, until the end or until `active` turns false. Every frame must be
// decoded, as most only make sense after the one before, but only the frames read are copied out.
fun decodeVideo(
    context: Context, uri: Uri, active: () -> Boolean, due: (Double) -> Boolean,
    onFrame: (frame: YuvFrame, timeMs: Double, durationMs: Double) -> Unit,
) {
    val retriever = MediaMetadataRetriever()
    val rotation = try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
    } finally {
        retriever.release()
    }
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: throw IllegalArgumentException("The file has no video")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000.0
        else Double.NaN
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (active()) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                val timeMs = info.presentationTimeUs / 1000.0
                if (info.size > 0 && due(timeMs)) {
                    codec.getOutputImage(index)?.use { image ->
                        onFrame(YuvFrame.of(image, rotation, fullRange(codec.outputFormat), bt709(codec.outputFormat, minOf(image.width, image.height))),
                            timeMs, durationMs)
                    }
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.release()
        }
    } finally {
        extractor.release()
    }
}

// Video is limited range unless it says otherwise
private fun fullRange(format: MediaFormat): Boolean =
    format.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
        format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL

// BT.709 when it says so, or for HD video that doesn't say, as players assume
private fun bt709(format: MediaFormat, shortSide: Int): Boolean =
    if (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
        format.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT709
    } else {
        shortSide >= 720
    }
