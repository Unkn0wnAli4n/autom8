// Kotlin port of the host loop in Edge0-AI/Audio8_TTS onnx_runtime_0_1b_int8/arktts_runtime (runtime.py, prompt.py)
// for the model Edge0/audio8-TTS-0.1B-ONNX-INT8. Both Apache-2.0.
package dev.autom8.speech.audio8mini

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Audio8 TTS Preview 0.1B on ONNX Runtime (CPU). A DualAR model: the slow AR (Falcon-H1 hybrid, attention + Mamba)
 * reads one [11, 1] column per call and predicts one semantic token per audio frame; the fast AR fills in the
 * frame's other 9 codebooks; the codec turns [10, frames] codes into 44.1 kHz audio.
 *
 * Differences from the reference host loop, all keeping its maths: the slow AR's recurrent state after the voice's
 * fixed prompt part (system text, reference transcript, reference codes, "<|im_end|>\n<|im_start|>user\n") is kept
 * per voice and restored for every sentence, so a sentence only runs its own tokens; the KV cache is updated in
 * place in direct buffers ONNX Runtime reads without copying; the Mamba states are double-buffered outputs.
 *
 * Not thread-safe: one [speak] at a time.
 */
class Audio8Mini(val dir: File, val threads: Int, private val liteCodec: LiteRtCodec? = null) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val manifest = JSONObject(File(dir, "runtime_manifest.json").readText())
    val tokenizer = FalconTokenizer.load(File(dir, "tokenizer/tokenizer.json"))
    private val slow: OrtSession
    private val fast: OrtSession
    /** This model's own ONNX codec (CPU); only created when no [liteCodec] is given. */
    private val codec: OrtSession?
    val codecName: String get() = liteCodec?.let { "LiteRT ${it.backend}" } ?: "ONNX CPU"
    val loadSeconds: Double

    private val layers = manifest.getInt("num_layers")              // 24
    private val heads = manifest.getInt("n_local_heads")            // 2
    private val seq = manifest.getInt("max_seq_len")                // 2048
    private val headDim = manifest.getInt("head_dim")               // 64
    private val semBegin = manifest.getInt("semantic_begin_id")     // 65537
    private val cbSize = manifest.getInt("codebook_size")           // 4096

    // Slow AR state. cache [L, 1, H, S, D]; conv [L, 1, 896, 4]; ssm [L, 1, 24, 32, 64].
    private val cacheLen = layers * heads * seq * headDim
    private val keys = floats(cacheLen)
    private val values = floats(cacheLen)
    private val convShape = longArrayOf(layers.toLong(), 1, 896, manifest.getInt("mamba_d_conv").toLong())
    private val ssmShape = longArrayOf(layers.toLong(), 1, manifest.getInt("mamba_n_heads").toLong(), manifest.getInt("mamba_d_head").toLong(), manifest.getInt("mamba_d_state").toLong())
    private val convLen = convShape.fold(1L) { a, b -> a * b }.toInt()
    private val ssmLen = ssmShape.fold(1L) { a, b -> a * b }.toInt()
    private val conv = arrayOf(floats(convLen), floats(convLen))
    private val ssm = arrayOf(floats(ssmLen), floats(ssmLen))
    private var cur = 0     // which of conv/ssm[0|1] holds the current state
    /** Highest cache position written since the last reset (positions above it are still zero). */
    private var written = -1

    private val codesIn = longs(NUM_CB + 1)
    private val positionIn = longs(1)
    private val logitsOut = floats(SEM_LOGITS)
    private val hiddenOut = floats(DIM)
    private val keyDelta = floats(layers * heads * headDim)
    private val valueDelta = floats(layers * heads * headDim)
    private val kTmp = FloatArray(layers * heads * headDim)
    private val vTmp = FloatArray(layers * heads * headDim)
    private val fkTmp = FloatArray(2 * 64)
    private val fvTmp = FloatArray(2 * 64)

    private val keysT: OnnxTensor
    private val valuesT: OnnxTensor
    private val convT: Array<OnnxTensor>
    private val ssmT: Array<OnnxTensor>
    private val codesT: OnnxTensor
    private val positionT: OnnxTensor
    private val logitsT: OnnxTensor
    private val hiddenT: OnnxTensor
    private val keyDeltaT: OnnxTensor
    private val valueDeltaT: OnnxTensor

    // Fast AR: 4 layers of [1, 2, 10, 64] caches.
    private val fastCacheLen = 2 * NUM_CB * 64
    private val fastKeys = Array(4) { floats(fastCacheLen) }
    private val fastValues = Array(4) { floats(fastCacheLen) }
    private val fastKeyDelta = Array(4) { floats(2 * 64) }
    private val fastValueDelta = Array(4) { floats(2 * 64) }
    private val fastLogits = floats(CB_SIZE)
    private val tokenIn = longs(1)
    private val fastPosIn = longs(1)
    private val fastInputs: Map<String, OnnxTensor>
    private val fastOutputs: Map<String, OnnxTensor>
    private val useHiddenTrue: OnnxTensor
    private val useHiddenFalse: OnnxTensor
    private val fastHiddenT: OnnxTensor
    private val fastInputsHidden: Map<String, OnnxTensor>
    private val fastInputsCode: Map<String, OnnxTensor>

    /** Saved slow-AR state after a voice's fixed prompt part. */
    private class Prefix(val voiceKey: String, val length: Int, val keys: FloatArray, val values: FloatArray, val conv: FloatArray, val ssm: FloatArray, val seconds: Double)
    private var prefix: Prefix? = null

    init {
        val t0 = SystemClock.elapsedRealtimeNanos()
        fun options() = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        }
        slow = env.createSession(File(dir, manifest.getString("slow_decode_model")).path, options())
        fast = env.createSession(File(dir, manifest.getString("fast_model")).path, options())
        codec = if (liteCodec != null) null else env.createSession(File(dir, manifest.getJSONObject("codec_models").getString("fp16")).path, options())
        val cacheShape = longArrayOf(layers.toLong(), 1, heads.toLong(), seq.toLong(), headDim.toLong())
        keysT = OnnxTensor.createTensor(env, keys, cacheShape)
        valuesT = OnnxTensor.createTensor(env, values, cacheShape)
        convT = Array(2) { OnnxTensor.createTensor(env, conv[it], convShape) }
        ssmT = Array(2) { OnnxTensor.createTensor(env, ssm[it], ssmShape) }
        codesT = OnnxTensor.createTensor(env, codesIn, longArrayOf(1, NUM_CB + 1L, 1))
        positionT = OnnxTensor.createTensor(env, positionIn, longArrayOf(1))
        logitsT = OnnxTensor.createTensor(env, logitsOut, longArrayOf(1, 1, SEM_LOGITS.toLong()))
        hiddenT = OnnxTensor.createTensor(env, hiddenOut, longArrayOf(1, 1, DIM.toLong()))
        keyDeltaT = OnnxTensor.createTensor(env, keyDelta, longArrayOf(layers.toLong(), 1, heads.toLong(), headDim.toLong()))
        valueDeltaT = OnnxTensor.createTensor(env, valueDelta, longArrayOf(layers.toLong(), 1, heads.toLong(), headDim.toLong()))

        val fastCacheShape = longArrayOf(1, 2, NUM_CB.toLong(), 64)
        val deltaShape = longArrayOf(1, 2, 1, 64)
        fastHiddenT = OnnxTensor.createTensor(env, hiddenOut, longArrayOf(1, 1, DIM.toLong()))
        useHiddenTrue = OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder()).put(0, 1.toByte()), longArrayOf(1), OnnxJavaType.BOOL)
        useHiddenFalse = OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder()).put(0, 0.toByte()), longArrayOf(1), OnnxJavaType.BOOL)
        fastInputs = buildMap {
            put("token_id", OnnxTensor.createTensor(env, tokenIn, longArrayOf(1, 1)))
            put("input_pos", OnnxTensor.createTensor(env, fastPosIn, longArrayOf(1)))
            for (i in 0 until 4) {
                put("cache_key_$i", OnnxTensor.createTensor(env, fastKeys[i], fastCacheShape))
                put("cache_value_$i", OnnxTensor.createTensor(env, fastValues[i], fastCacheShape))
            }
        }
        fastInputsHidden = fastInputs + mapOf("slow_hidden" to fastHiddenT, "use_slow_hidden" to useHiddenTrue)
        fastInputsCode = fastInputs + mapOf("slow_hidden" to fastHiddenT, "use_slow_hidden" to useHiddenFalse)
        fastOutputs = buildMap {
            put("logits", OnnxTensor.createTensor(env, fastLogits, longArrayOf(1, 1, CB_SIZE.toLong())))
            for (i in 0 until 4) {
                put("key_delta_$i", OnnxTensor.createTensor(env, fastKeyDelta[i], deltaShape))
                put("value_delta_$i", OnnxTensor.createTensor(env, fastValueDelta[i], deltaShape))
            }
        }
        loadSeconds = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9
    }

    /** A reference voice: its transcript and codec codes [10][frames] (the same codec as the 0.6B, so voices are shared). */
    class Voice(val id: String, val transcript: String, val codes: Array<IntArray>)

    class Speech(val pcm: ByteArray, val codes: List<IntArray>, val codecName: String, val slowMs: Double, val fastMs: Double, val frames: Int, val audioSeconds: Double, val prefillSeconds: Double, val prefixSeconds: Double,
                 val generateSeconds: Double, val codecSeconds: Double, val stoppedBy: String, val textTokens: Int) {
        val totalSeconds get() = prefixSeconds + prefillSeconds + generateSeconds + codecSeconds
        val rtf get() = totalSeconds / audioSeconds
    }

    /** Sampling of the reference runtime: temperature, top-p and top-k, plus RAS (a semantic token among the last 10 is resampled at temperature 1). */
    class Sampler(seed: Long, val temperature: Double = 0.7, val topP: Double = 0.9, val topK: Int = 50) {
        private val random = java.util.Random(seed)
        private val idx = IntArray(64)
        private val prob = DoubleArray(64)

        private val values = FloatArray(4097)
        private var keep = 0

        /**
         * Prepares a draw from [logits][0, n): top-k by value, then top-p on the untempered distribution over all n
         * values (the first token always stays). [draw] then samples from the kept tokens at any temperature, so the
         * reference's two draws per semantic step (normal and RAS at temperature 1, both top-p 0.9) share one pass.
         */
        fun prepare(logits: FloatBuffer, n: Int, p: Double = topP) {
            logits.rewind(); logits.get(values, 0, n); logits.rewind()
            val k = minOf(topK, n, idx.size)
            var m = 0
            var max = Float.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val v = values[i]
                if (v > max) max = v
                if (m < k) {
                    var j = m++
                    while (j > 0 && values[idx[j - 1]] < v) { idx[j] = idx[j - 1]; j-- }
                    idx[j] = i
                } else if (v > values[idx[m - 1]]) {
                    var j = m - 1
                    while (j > 0 && values[idx[j - 1]] < v) { idx[j] = idx[j - 1]; j-- }
                    idx[j] = i
                }
            }
            check(max.isFinite()) { "the model returned non-finite logits" }
            // exp(v - max) below e^-40 changes the total by less than 1e-14 of the top term: skip those.
            var total = 0.0
            val floor = max - 40f
            for (i in 0 until n) { val v = values[i]; if (v > floor) total += exp((v - max).toDouble()) }
            var cumulative = 0.0
            keep = 0
            for (j in 0 until m) {
                cumulative += exp((values[idx[j]] - max).toDouble()) / total
                if (j > 0 && cumulative > p) break
                keep++
            }
        }

        fun draw(t: Double = temperature): Int {
            val temp = max(t, 1e-5)
            var sum = 0.0
            val top = values[idx[0]]
            for (j in 0 until keep) { prob[j] = exp((values[idx[j]] - top) / temp); sum += prob[j] }
            var r = random.nextDouble() * sum
            for (j in 0 until keep) { r -= prob[j]; if (r <= 0) return idx[j] }
            return idx[keep - 1]
        }

        fun sample(logits: FloatBuffer, n: Int, t: Double = temperature): Int { prepare(logits, n); return draw(t) }
    }

    // ------------------------------------------------------------------ slow AR

    private fun resetSlow() {
        if (written >= 0) zeroCache(0, written)
        for (b in 0..1) { zero(conv[b]); zero(ssm[b]) }
        cur = 0; written = -1
    }

    private fun zeroCache(from: Int, to: Int) {
        if (to < from) return
        val n = (to - from + 1) * headDim
        val zeros = FloatArray(n)
        for (lh in 0 until layers * heads) {
            val off = (lh * seq + from) * headDim
            keys.position(off); keys.put(zeros); values.position(off); values.put(zeros)
        }
        keys.rewind(); values.rewind()
    }

    /** One slow step at [position] with column [col] (11 ids); afterwards logitsOut / hiddenOut hold its outputs. */
    private fun slowStep(col: LongArray, position: Int) {
        require(position in 0 until seq) { "the speech is too long for the model ($position positions)" }
        for (i in col.indices) codesIn.put(i, col[i])
        positionIn.put(0, position.toLong())
        val next = 1 - cur
        val inputs = mapOf("codes" to codesT, "position" to positionT, "cache_keys" to keysT, "cache_values" to valuesT,
            "conv_states" to convT[cur], "ssm_states" to ssmT[cur])
        val outputs = mapOf("logits" to logitsT, "hidden" to hiddenT, "key_delta" to keyDeltaT, "value_delta" to valueDeltaT,
            "next_conv_states" to convT[next], "next_ssm_states" to ssmT[next])
        val s0 = System.nanoTime()
        slow.run(inputs, outputs).close()
        slowNs += System.nanoTime() - s0
        cur = next
        // key/value delta [L, 1, H, D] → cache [L, 1, H, S, D] at the position.
        keyDelta.rewind(); keyDelta.get(kTmp); keyDelta.rewind()
        valueDelta.rewind(); valueDelta.get(vTmp); valueDelta.rewind()
        for (lh in 0 until layers * heads) {
            val off = (lh * seq + position) * headDim
            keys.position(off); keys.put(kTmp, lh * headDim, headDim)
            values.position(off); values.put(vTmp, lh * headDim, headDim)
        }
        keys.rewind(); values.rewind()
        if (position > written) written = position
    }

    private fun textColumns(ids: IntArray): List<LongArray> = ids.map { LongArray(NUM_CB + 1).apply { this[0] = it.toLong() } }

    private fun encodeParts(vararg parts: String): IntArray = parts.flatMap { tokenizer.encode(it).toList() }.toIntArray()

    /** Runs (or restores) the voice's fixed prompt part; returns its length and the seconds spent running it (0 when restored). */
    private fun usePrefix(voice: Voice, cancel: AtomicBoolean?): Pair<Int, Double> {
        val key = voice.id + "|" + voice.transcript.hashCode() + "|" + voice.codes[0].size + "|" + voice.codes[0].contentHashCode()
        val saved = prefix
        if (saved != null && saved.voiceKey == key) {
            if (written >= saved.length) zeroCache(saved.length, written)
            for (lh in 0 until layers * heads) {
                val off = lh * seq * headDim
                keys.position(off); keys.put(saved.keys, lh * saved.length * headDim, saved.length * headDim)
                values.position(off); values.put(saved.values, lh * saved.length * headDim, saved.length * headDim)
            }
            keys.rewind(); values.rewind()
            cur = 0
            conv[0].rewind(); conv[0].put(saved.conv).rewind(); ssm[0].rewind(); ssm[0].put(saved.ssm).rewind()
            written = saved.length - 1
            return saved.length to 0.0
        }
        val t0 = SystemClock.elapsedRealtimeNanos()
        resetSlow()
        val head = encodeParts("<|im_start|>system\n", "convert the provided text to speech reference to the following:\n\nText:\n",
            formatReference(voice.transcript), "\n\nSpeech:\n")
        val tail = encodeParts("<|im_end|>\n", "<|im_start|>user\n")
        val cols = ArrayList<LongArray>()
        cols += textColumns(head)
        val frames = voice.codes[0].size
        for (f in 0 until frames) cols += LongArray(NUM_CB + 1).also { c -> c[0] = (voice.codes[0][f] + semBegin).toLong(); for (q in 0 until NUM_CB) c[q + 1] = voice.codes[q][f].toLong() }
        cols += textColumns(tail)
        cols.forEachIndexed { p, c -> if (cancel?.get() == true) throw CancellationException("cancelled"); slowStep(c, p) }
        val n = cols.size
        val k = FloatArray(layers * heads * n * headDim)
        val v = FloatArray(k.size)
        for (lh in 0 until layers * heads) {
            keys.position(lh * seq * headDim); keys.get(k, lh * n * headDim, n * headDim)
            values.position(lh * seq * headDim); values.get(v, lh * n * headDim, n * headDim)
        }
        keys.rewind(); values.rewind()
        val c = FloatArray(convLen).also { conv[cur].rewind(); conv[cur].get(it); conv[cur].rewind() }
        val s = FloatArray(ssmLen).also { ssm[cur].rewind(); ssm[cur].get(it); ssm[cur].rewind() }
        // Restoring always starts from buffer 0.
        if (cur != 0) { conv[0].rewind(); conv[0].put(c).rewind(); ssm[0].rewind(); ssm[0].put(s).rewind(); cur = 0 }
        val seconds = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9
        prefix = Prefix(key, n, k, v, c, s, seconds)
        return n to seconds
    }

    // ------------------------------------------------------------------ fast AR

    /** One fast step; returns nothing, the logits are in fastLogits. Deltas go into the caches at [position]. */
    private fun fastStep(token: Int, useHidden: Boolean, position: Int) {
        tokenIn.put(0, token.toLong()); fastPosIn.put(0, position.toLong())
        val inputs = HashMap<String, OnnxTensor>(fastInputs)
        inputs["slow_hidden"] = fastHiddenT
        inputs["use_slow_hidden"] = if (useHidden) useHiddenTrue else useHiddenFalse
        val f0 = System.nanoTime()
        fast.run(inputs, fastOutputs).close()
        fastNs += System.nanoTime() - f0
        for (i in 0 until 4) {
            fastKeyDelta[i].rewind(); fastKeyDelta[i].get(fkTmp); fastKeyDelta[i].rewind()
            fastValueDelta[i].rewind(); fastValueDelta[i].get(fvTmp); fastValueDelta[i].rewind()
            for (h in 0 until 2) {
                val off = (h * NUM_CB + position) * 64
                fastKeys[i].position(off); fastKeys[i].put(fkTmp, h * 64, 64); fastKeys[i].rewind()
                fastValues[i].position(off); fastValues[i].put(fvTmp, h * 64, 64); fastValues[i].rewind()
            }
        }
    }

    // ------------------------------------------------------------------ speech

    /** Tokens of [text] after the reference cleaning; the speech limit is the model's context. */
    fun textTokens(text: String): Int = tokenizer.encode(cleanText(text)).size

    /**
     * Speaks [text] in [voice]. [maxFrames] caps the speech (default 1024 frames, 47.6 s). Throws CancellationException
     * when [cancel] is set. [onFrame] gets the frame count after each frame.
     */
    /** Time spent in slow / fast AR runs since the last [speak] started (milliseconds). */
    private var slowNs = 0L
    private var fastNs = 0L

    /**
     * Another decoder for the same codec (the 0.6B's LiteRT codec, which can run on the GPU), or null for this model's
     * ONNX codec on the CPU. It gets [10][frames] codes as a list of frames and returns float samples.
     */
    var externalCodec: Pair<String, (List<IntArray>) -> FloatArray>? = null

    fun speak(text: String, voice: Voice, seed: Long = 42, cancel: AtomicBoolean? = null, maxFrames: Int = 1024, onFrame: ((Int) -> Unit)? = null): Speech {
        slowNs = 0; fastNs = 0
        val target = cleanText(text)
        require(target.isNotEmpty()) { "There's nothing to say in that text" }
        val (prefixLen, prefixSeconds) = usePrefix(voice, cancel)
        val t0 = SystemClock.elapsedRealtimeNanos()
        val suffix = encodeParts(target, "<|im_end|>\n", "<|im_start|>assistant\n<|voice|>")
        val promptLen = prefixLen + suffix.size
        require(promptLen < seq - 16) { "That sentence is too long for Audio8 0.1B; split it" }
        textColumns(suffix).forEachIndexed { i, c -> slowStep(c, prefixLen + i) }
        val t1 = SystemClock.elapsedRealtimeNanos()
        val sampler = Sampler(seed)
        val limit = minOf(maxFrames, seq - promptLen)
        val frames = ArrayList<IntArray>(256)
        val previous = ArrayDeque<Int>()
        var stoppedBy = "limit"
        val column = LongArray(NUM_CB + 1)
        for (step in 0 until limit) {
            if (cancel?.get() == true) throw CancellationException("cancelled after ${frames.size} frames")
            // First frame: EOS is not allowed (an empty speech).
            if (frames.isEmpty()) logitsOut.put(CB_SIZE, Float.NEGATIVE_INFINITY)
            sampler.prepare(logitsOut, SEM_LOGITS)
            val normal = sampler.draw()
            val high = sampler.draw(1.0)
            val semantic = if (normal != CB_SIZE && normal in previous) high else normal
            if (semantic == CB_SIZE) { stoppedBy = "eos"; break }
            previous.addLast(semantic); if (previous.size > 10) previous.removeFirst()
            // Fast AR: hidden first, then codebooks 1..9 from the previous code.
            for (i in 0 until 4) { zero(fastKeys[i]); zero(fastValues[i]) }
            fastStep(0, true, 0)
            val codes = IntArray(NUM_CB)
            codes[0] = semantic
            var token = semantic
            for (q in 1 until NUM_CB) {
                fastStep(token, false, q)
                token = sampler.sample(fastLogits, CB_SIZE)
                codes[q] = token
            }
            frames += codes
            onFrame?.invoke(frames.size)
            if (step + 1 >= limit) break
            column[0] = (semantic + semBegin).toLong()
            for (q in 0 until NUM_CB) column[q + 1] = codes[q].toLong()
            slowStep(column, promptLen + step)
        }
        check(frames.isNotEmpty()) { "the model produced no audio" }
        val t2 = SystemClock.elapsedRealtimeNanos()
        if (cancel?.get() == true) throw CancellationException("cancelled before the codec")
        val ext = externalCodec
        val wav = ext?.second?.invoke(frames) ?: decode(frames)
        val t3 = SystemClock.elapsedRealtimeNanos()
        return Speech(pcm16(wav), frames, ext?.first ?: codecName, slowNs / 1e6, fastNs / 1e6, frames.size, wav.size / SR.toDouble(), (t1 - t0) / 1e9, prefixSeconds, (t2 - t1) / 1e9, (t3 - t2) / 1e9, stoppedBy, suffix.size)
    }

    /** Codec: [10, frames] codes → float samples. */
    fun decode(frames: List<IntArray>): FloatArray {
        liteCodec?.let { return it.decode(frames) }
        val codec = checkNotNull(codec)
        val n = frames.size
        val buf = longs(NUM_CB * n)
        for (q in 0 until NUM_CB) for (f in 0 until n) buf.put(q * n + f, frames[f][q].toLong())
        OnnxTensor.createTensor(env, buf, longArrayOf(1, NUM_CB.toLong(), n.toLong())).use { t ->
            codec.run(mapOf("codes" to t)).use { r ->
                val out = (r.get(0) as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()).also { out.get(it) }
            }
        }
    }

    // ------------------------------------------------------------------ checks (device test)

    /**
     * Teacher forcing on the voice's own codes: the rank of each true next semantic token among the slow AR's logits.
     * A correct runtime gives a median in the tens (the PC reference: 48); a broken int8 kernel gives hundreds.
     */
    fun referenceRanks(voice: Voice): IntArray {
        prefix = null
        resetSlow()
        val head = encodeParts("<|im_start|>system\n", "convert the provided text to speech reference to the following:\n\nText:\n",
            formatReference(voice.transcript), "\n\nSpeech:\n")
        textColumns(head).forEachIndexed { p, c -> slowStep(c, p) }
        val frames = voice.codes[0].size
        val ranks = IntArray(frames)
        for (f in 0 until frames) {
            val want = voice.codes[0][f]
            val wantLogit = logitsOut.get(want)
            var rank = 0
            for (i in 0 until CB_SIZE) if (logitsOut.get(i) > wantLogit) rank++
            ranks[f] = rank
            val c = LongArray(NUM_CB + 1).also { c -> c[0] = (want + semBegin).toLong(); for (q in 0 until NUM_CB) c[q + 1] = voice.codes[q][f].toLong() }
            slowStep(c, head.size + f)
        }
        resetSlow()
        return ranks
    }

    override fun close() {
        listOf(keysT, valuesT, codesT, positionT, logitsT, hiddenT, keyDeltaT, valueDeltaT, useHiddenTrue, useHiddenFalse, fastHiddenT).forEach { runCatching { it.close() } }
        (convT + ssmT).forEach { runCatching { it.close() } }
        (fastInputs.values + fastOutputs.values).forEach { runCatching { it.close() } }
        runCatching { slow.close() }; runCatching { fast.close() }; runCatching { codec?.close() }; runCatching { liteCodec?.close() }
        prefix = null
    }

    companion object {
        const val SR = 44100
        const val NUM_CB = 10
        const val CB_SIZE = 4096
        const val SEM_LOGITS = 4097   // relative semantic ids 0..4095, then EOS
        const val DIM = 512

        private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private fun longs(n: Int): LongBuffer = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder()).asLongBuffer()
        private fun zero(b: FloatBuffer) { val z = FloatArray(minOf(b.capacity(), 65536)); b.rewind(); while (b.hasRemaining()) b.put(z, 0, minOf(z.size, b.remaining())); b.rewind() }

        fun pcm16(wav: FloatArray): ByteArray {
            val out = ByteArray(wav.size * 2)
            for (i in wav.indices) { val s = (wav[i].coerceIn(-1f, 1f) * 32767f).toInt(); out[2 * i] = s.toByte(); out[2 * i + 1] = (s shr 8).toByte() }
            return out
        }

        private val CJK = Regex("[\\u1100-\\u11ff\\u2e80-\\u2fdf\\u3000-\\u303f\\u3040-\\u30ff\\u3100-\\u31ff\\u3400-\\u4dbf\\u4e00-\\u9fff\\ua960-\\ua97f\\uac00-\\ud7a3\\ud7b0-\\ud7ff\\uf900-\\ufaff\\ufe30-\\ufe4f\\uff01-\\uff9f]|[\\x{20000}-\\x{2fa1f}]")
        private val LINE_BREAK = Regex("[\\r\\n\\u000B\\f\\u001C-\\u001E\\u0085\\u2028\\u2029]")
        private val SPACES = Regex("[\\t\\n\\u000B\\f\\r\\u001C-\\u001F \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

        /** prompt.clean_text: drop control/format characters, collapse whitespace (a line break between CJK characters disappears). */
        fun cleanText(text: String): String {
            val sb = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val t = Character.getType(cp).toByte()
                val control = t == Character.CONTROL || t == Character.FORMAT || t == Character.SURROGATE || t == Character.PRIVATE_USE || t == Character.UNASSIGNED
                if (!control || Character.isWhitespace(cp) || cp == 0x85 || cp == 0x1C || cp == 0x1D || cp == 0x1E || cp == 0x1F) sb.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            val s = sb.toString()
            return SPACES.replace(s) { m ->
                val left = if (m.range.first > 0) s.substring(s.offsetByCodePoints(m.range.first, -1), m.range.first) else ""
                val right = if (m.range.last + 1 < s.length) s.substring(m.range.last + 1, s.offsetByCodePoints(m.range.last + 1, 1)) else ""
                if (LINE_BREAK.containsMatchIn(m.value) && CJK.matches(left) && CJK.matches(right)) "" else " "
            }.trim()
        }

        fun formatReference(text: String): String = cleanText(text).let { if (Regex("<\\|speaker:\\d+\\|>").containsMatchIn(it)) it else "<|speaker:0|>$it" }
    }
}
