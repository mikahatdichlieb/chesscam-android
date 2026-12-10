package io.github.mikahatdichlieb.chesscam.benchmark

import android.app.Activity
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

private const val TAG = "ChessCamBench"
private const val INPUT_BYTES = 320 * 320 * 4
private const val PROBS_SIZE = 64 * 13

// Times the piece model for each model file and accelerator, and writes its probabilities on the test crops.
// Started from adb, e.g.:
//   adb shell am start -n io.github.mikahatdichlieb.chesscam.benchmark/.BenchmarkActivity \
//     --es models a.tflite,b.tflite --es configs cpu1,cpu2,cpu4,gpu,gpu32 --ei runs 50 --ez check true
// Results go to logcat (tag ChessCamBench) and to the app's external files folder, for adb pull.
class BenchmarkActivity : Activity() {
    private lateinit var text: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = TextView(this).apply { textSize = 11f; setPadding(24, 24, 24, 24) }
        setContentView(ScrollView(this).apply { addView(text) })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val models = intent.getStringExtra("models")?.split(",")
            ?: assets.list("").orEmpty().filter { it.endsWith(".tflite") }
        val configs = (intent.getStringExtra("configs") ?: "cpu1,cpu2,cpu4,gpu").split(",")
        val runs = intent.getIntExtra("runs", 50)
        val check = intent.getBooleanExtra("check", true)
        val out = getExternalFilesDir(null)!!
        val inputs = assets.list("inputs").orEmpty().sorted()
            .associate { it.removeSuffix(".rgba") to assets.open("inputs/$it").use { s -> s.readBytes() } }

        thread(name = "benchmark") {
            val env = Environment.create(applicationContext)
            report("device ${android.os.Build.MODEL}, SoC ${android.os.Build.SOC_MODEL}, thermal ${thermal()}")
            for (model in models) {
                for (config in configs) {
                    try {
                        benchmark(env, model, config, runs, if (check) inputs else emptyMap(), out)
                    } catch (error: Exception) {
                        report("$model $config FAILED: ${error.message}")
                    }
                    SystemClock.sleep(3000) // lets the phone cool a little between configurations
                }
            }
            report("DONE")
        }
    }

    // cpuN: XNNPACK with N threads; cpucacheN: the same with its packed weights cached in a file between loads.
    // gpu: FP16 (the default); gpu32: FP32; gpucache: FP16 with the compiled GPU programs cached between loads.
    private fun options(config: String, file: String): CompiledModel.Options = when {
        config.startsWith("cpucache") -> CompiledModel.Options(Accelerator.CPU).apply {
            val path = File(cacheDir, "$file.xnnpack").path
            cpuOptions = CompiledModel.CpuOptions(config.removePrefix("cpucache").toInt(), null, path)
        }
        config.startsWith("cpu") -> CompiledModel.Options(Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(config.removePrefix("cpu").toInt(), null, null)
        }
        // No fallback, so a model the GPU can't run fails instead of quietly timing the CPU
        config == "gpu" -> CompiledModel.Options(Accelerator.GPU).disableAutoFallbackToCpu()
        config == "gpu32" -> CompiledModel.Options(Accelerator.GPU).disableAutoFallbackToCpu().apply {
            gpuOptions = CompiledModel.GpuOptions(
                null, null, null, CompiledModel.GpuOptions.Precision.FP32,
                null, null, null, null, null, null, null, null, null, null, null
            )
        }
        config == "gpucache" -> CompiledModel.Options(Accelerator.GPU).disableAutoFallbackToCpu().apply {
            gpuOptions = CompiledModel.GpuOptions(
                null, null, null, null, null, null,
                cacheDir.path, file, true, true, null, null, null, null, null
            )
        }
        else -> error("Unknown configuration $config")
    }

    private fun benchmark(
        env: Environment, file: String, config: String, runs: Int, inputs: Map<String, ByteArray>, out: File
    ) {
        val loadStart = SystemClock.elapsedRealtimeNanos()
        CompiledModel.create(assets, file, options(config, file), env).use { model ->
            val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStart) / 1e6
            val input = model.createInputBuffers()
            val output = model.createOutputBuffers()
            val pixels = inputs.values.firstOrNull() ?: ByteArray(INPUT_BYTES)
            // What the app pays per frame: writing the input, the run, and reading every output back
            val frame = {
                input[0].writeInt8(pixels)
                model.run(input, output)
                output.forEach { it.readFloat() }
            }
            repeat(5) { frame() }
            val wall = DoubleArray(runs)
            val native = DoubleArray(runs)
            for (i in 0 until runs) {
                val start = SystemClock.elapsedRealtimeNanos()
                frame()
                wall[i] = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                native[i] = model.lastNativeInferenceDurationNanoseconds / 1e6
            }
            wall.sort()
            native.sort()
            report(
                "%-48s %-6s load %6.0f ms  frame median %6.1f ms  p90 %6.1f  native median %6.1f  thermal %d".format(
                    file, config, loadMs, wall[runs / 2], wall[runs * 9 / 10], native[runs / 2], thermal()
                )
            )

            if (inputs.isEmpty()) return
            val probs = JSONObject()
            for ((id, bytes) in inputs) {
                input[0].writeInt8(bytes)
                model.run(input, output)
                val values = output.map { it.readFloat() }.first { it.size == PROBS_SIZE }
                probs.put(id, JSONArray(values.map { it.toDouble() }))
            }
            File(out, "probs-${file.removeSuffix(".tflite")}-$config.json").writeText(probs.toString())
        }
    }

    private fun thermal(): Int = (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus

    private fun report(line: String) {
        Log.i(TAG, line)
        File(getExternalFilesDir(null), "results.txt").appendText(line + "\n")
        runOnUiThread { text.append(line + "\n") }
    }
}
