package dev.autom8.speech.audio8mini

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import dev.autom8.speech.audio8.Audio8Engine
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The Audio8 codec decoder in LiteRT (litert-community codec_decoder_fp16_T128.tflite, the 0.6B's codec; the 0.1B
 * uses the same codec). GPU when its output on [reference] codes matches the reference decode (Pearson ≥ 0.99),
 * otherwise the same file on the CPU. Fixed 128-frame windows; longer speech is decoded in windows that overlap by
 * 64 frames, as the 0.6B engine does.
 */
class LiteRtCodec(file: File, gpuCacheDir: File, threads: Int, reference: Audio8Engine.CheckReference?) : AutoCloseable {
    private var model: CompiledModel
    private var input: TensorBuffer
    private var output: TensorBuffer
    var backend: String
        private set
    var gpuError: String? = null
        private set

    init {
        var m: CompiledModel? = null
        var ok = false
        if (reference != null) try {
            val o = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU)
            o.cpuOptions = CompiledModel.CpuOptions(threads, null, null)
            o.gpuOptions = CompiledModel.GpuOptions(serializationDir = gpuCacheDir.apply { mkdirs() }.absolutePath, modelCacheKey = file.name)
            m = CompiledModel.create(file.absolutePath, o, null)
            val i = m.createInputBuffer("codes", "decode"); val out = m.createOutputBuffer("wav", "decode")
            val n = min(reference.codes[0].size, T)
            val buf = IntArray(Audio8Engine.NUM_CB * T)
            for (q in 0 until Audio8Engine.NUM_CB) System.arraycopy(reference.codes[q], 0, buf, q * T, n)
            i.writeInt(buf); m.run(mapOf("codes" to i), mapOf("wav" to out), "decode")
            val corr = pearson(out.readFloat().copyOf(n * Audio8Engine.FRAME), reference.wav.copyOf(n * Audio8Engine.FRAME))
            i.close(); out.close()
            ok = corr >= 0.99
            if (!ok) gpuError = "GPU output check failed (corr $corr)"
        } catch (e: Exception) { gpuError = e.toString(); Log.w("Audio8Mini", "GPU codec unavailable: $e") }
        if (!ok) {
            runCatching { m?.close() }
            val o = CompiledModel.Options(Accelerator.CPU)
            o.cpuOptions = CompiledModel.CpuOptions(threads, null, null)
            m = CompiledModel.create(file.absolutePath, o, null)
        }
        model = m!!
        backend = if (ok) "GPU" else "CPU"
        input = model.createInputBuffer("codes", "decode")
        output = model.createOutputBuffer("wav", "decode")
    }

    /** [frames] (each [10] codes) → float samples, FRAME per frame. */
    fun decode(frames: List<IntArray>): FloatArray {
        val n = frames.size
        val wav = FloatArray(n * Audio8Engine.FRAME)
        val ctx = T / 2
        val buf = IntArray(Audio8Engine.NUM_CB * T)
        var done = 0
        while (done < n) {
            val s = if (done == 0) 0 else max(0, done - ctx)
            val k = min(T, n - s)
            buf.fill(0)
            for (q in 0 until Audio8Engine.NUM_CB) for (j in 0 until k) buf[q * T + j] = frames[s + j][q]
            input.writeInt(buf)
            model.run(mapOf("codes" to input), mapOf("wav" to output), "decode")
            val out = output.readFloat()
            System.arraycopy(out, (done - s) * Audio8Engine.FRAME, wav, done * Audio8Engine.FRAME, (s + k - done) * Audio8Engine.FRAME)
            done = s + k
        }
        return wav
    }

    override fun close() { runCatching { input.close() }; runCatching { output.close() }; runCatching { model.close() } }

    companion object {
        const val T = 128
        const val FILE = "codec_decoder_fp16_T128.tflite"

        fun pearson(a: FloatArray, b: FloatArray): Double {
            val n = min(a.size, b.size)
            var ma = 0.0; var mb = 0.0
            for (i in 0 until n) { ma += a[i]; mb += b[i] }
            ma /= n; mb /= n
            var sab = 0.0; var saa = 0.0; var sbb = 0.0
            for (i in 0 until n) { val x = a[i] - ma; val y = b[i] - mb; sab += x * y; saa += x * x; sbb += y * y }
            return sab / sqrt(saa * sbb)
        }
    }
}
