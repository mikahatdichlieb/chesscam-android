package io.github.mikahatdichlieb.chesscam.vision

import android.os.Build
import android.os.Debug
import android.os.PowerManager
import java.util.Locale

// Frames a summary covers: 10 s at MAX_FPS
const val STATS_WINDOW = 40

private val STEPS = listOf("sample", "model", "fit", "tracker", "frame")
private val THERMAL = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")

// How long each step of reading a frame took over the last STATS_WINDOW frames, for the debug overlay and the log.
// Sample and model add up both reads of a frame read twice (see Recorder.frame). On the vision thread.
class FrameStats(private val power: PowerManager) {
    private val nanos = Array(STEPS.size) { LongArray(STATS_WINDOW) }
    private val starts = DoubleArray(STATS_WINDOW)
    private val reads = IntArray(STATS_WINDOW)
    private var count = 0

    // Filled in while a frame is read
    var sampleNanos = 0L
    var modelNanos = 0L
    var frameReads = 0

    // Ends a frame that started at `now` (ms); true once a whole window has passed since the last summary was due
    fun add(now: Double, fitNanos: Long, trackNanos: Long, frameNanos: Long): Boolean {
        val i = count % STATS_WINDOW
        longArrayOf(sampleNanos, modelNanos, fitNanos, trackNanos, frameNanos).forEachIndexed { step, n -> nanos[step][i] = n }
        starts[i] = now
        reads[i] = frameReads
        sampleNanos = 0L
        modelNanos = 0L
        frameReads = 0
        count += 1
        return count % STATS_WINDOW == 0
    }

    // Lines to show: the rate, each step's median and slowest time, and what the phone is doing
    fun summary(accelerator: String, histories: Int): List<String> {
        val n = minOf(count, STATS_WINDOW)
        if (n == 0) return emptyList()
        val last = (count - 1) % STATS_WINDOW
        val first = (count - n) % STATS_WINDOW
        val seconds = (starts[last] - starts[first]) / 1000
        val fps = if (n > 1 && seconds > 0) (n - 1) / seconds else 0.0
        val lines = mutableListOf("$accelerator  %.1f fps  %.2f reads/frame  %d histories"
            .format(Locale.ROOT, fps, reads.take(n).average(), histories))
        STEPS.forEachIndexed { step, name ->
            val sorted = nanos[step].copyOf(n).apply { sort() }
            lines += "%-8s %6.1f ms  max %6.1f".format(Locale.ROOT, name, sorted[n / 2] / 1e6, sorted[n - 1] / 1e6)
        }
        val gc = { name: String -> Debug.getRuntimeStat("art.gc.$name")?.toLongOrNull() ?: 0 }
        val runtime = Runtime.getRuntime()
        val thermal = if (Build.VERSION.SDK_INT >= 29) THERMAL.getOrElse(power.currentThermalStatus) { "?" } else "?"
        lines += "thermal %s  heap %d MB  GC %d (%d ms), blocking %d (%d ms)".format(Locale.ROOT, thermal,
            (runtime.totalMemory() - runtime.freeMemory()) shr 20, gc("gc-count"), gc("gc-time"),
            gc("blocking-gc-count"), gc("blocking-gc-time"))
        return lines
    }
}
