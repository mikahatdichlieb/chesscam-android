package io.github.mikahatdichlieb.chesscam.vision

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

private const val TAG = "PieceModel"
private const val CPU_THREADS = 4

// The piece model (assets/model/*.tflite, fetched at build time), on the GPU, or on the CPU where the GPU can't run
// it. Not thread-safe: the app runs it on one thread. Measured on a Pixel 8a: 24 ms a frame on the GPU, 34-55 ms on
// four CPU threads (see ARCHITECTURE.md, section 4).
class PieceModel private constructor(
    private val model: CompiledModel,
    // "GPU" or "CPU, 4 threads", for the status line and the debug overlay
    val accelerator: String,
) : AutoCloseable {
    private val inputs: List<TensorBuffer> = model.createInputBuffers()
    private val outputs: List<TensorBuffer> = model.createOutputBuffers()

    // Runs the model on MODEL_SIZE x MODEL_SIZE RGBA pixels
    fun run(pixels: ByteArray): ModelOutputs {
        inputs[0].writeInt8(pixels)
        model.run(inputs, outputs)
        val arrays = outputs.map { it.readFloat() }
        return ModelOutputs(
            arrays.firstOrNull { it.size == NUM_PROBS } ?: error("The model gives no square probabilities"),
            arrays.firstOrNull { it.size == NUM_POSITIONS } ?: error("The model gives no square positions"),
        )
    }

    override fun close() {
        inputs.forEach { it.close() }
        outputs.forEach { it.close() }
        model.close()
    }

    companion object {
        // Loads the model on the GPU, or on the CPU if the GPU fails to load it or gives non-finite outputs. The GPU's
        // compiled programs and the CPU's packed weights are cached, so only the first start is slow (about 10 s).
        fun load(context: Context): PieceModel {
            val name = context.assets.list("model").orEmpty().single { it.endsWith(".tflite") }
            val path = "model/$name"
            val env = Environment.create(context.applicationContext)
            val cache = context.cacheDir.path
            try {
                val gpu = CompiledModel.Options(Accelerator.GPU).disableAutoFallbackToCpu().apply {
                    gpuOptions = CompiledModel.GpuOptions(
                        null, null, null, null, null, null, cache, name, true, true, null, null, null, null, null
                    )
                }
                val model = PieceModel(CompiledModel.create(context.assets, path, gpu, env), "GPU")
                if (model.works()) return model
                Log.w(TAG, "The GPU gave non-finite outputs; using the CPU")
                model.close()
            } catch (error: Exception) {
                Log.w(TAG, "The GPU can't run the model; using the CPU", error)
            }
            val cpu = CompiledModel.Options(Accelerator.CPU).apply {
                // More threads were slower on a Pixel 7a (8 cores), as the web app found
                cpuOptions = CompiledModel.CpuOptions(CPU_THREADS, null, File(cache, "$name.xnnpack").path)
            }
            return PieceModel(CompiledModel.create(context.assets, path, cpu, env), "CPU, $CPU_THREADS threads").also {
                check(it.works()) { "The model gives non-finite outputs" }
            }
        }
    }

    // A warm-up run on blank pixels, so the first frame isn't slow, that checks the outputs are numbers
    private fun works(): Boolean {
        val outputs = run(ByteArray(MODEL_SIZE * MODEL_SIZE * 4))
        return outputs.probs.all { it.isFinite() } && outputs.positions.all { it.isFinite() }
    }
}
