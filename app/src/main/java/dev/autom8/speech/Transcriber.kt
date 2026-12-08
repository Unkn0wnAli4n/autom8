package dev.autom8.speech

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import dev.autom8.ai.LocalChat
import dev.autom8.autom8
import dev.autom8.ai.ModelFiles
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder

/**
 * On-device speech-to-text with Whisper (whisper.cpp). Works on any audio or video file Android can decode.
 * Two models: Whisper Base (fast, 60 MB) and Whisper Large v3 Turbo (accurate, 574 MB).
 */
object Transcriber {
    init { System.loadLibrary("autom8_ai") }
    private external fun nativeTranscribe(model: String, pcm: FloatArray, language: String?, translate: Boolean, threads: Int, timeoutMs: Long, gpu: Boolean, libDir: String, prompt: String?): String
    private external fun nativeCancel()
    private external fun nativeUnload()

    val Models = listOf("whisper-turbo", "whisper-base")
    const val MAX_SECONDS = 30 * 60

    /** The model to use: the chosen one if downloaded, otherwise whichever is. */
    fun model(context: Context, preferred: String? = null): String? {
        val choice = preferred ?: (context.autom8.db.get("settings", "whisperModel") as? String)
        return listOfNotNull(choice).plus(Models).firstOrNull { it in Models && ModelFiles.ready(context, it) }
    }
    fun ready(context: Context) = model(context) != null

    data class Result(val text: String, val language: String, val seconds: Double, val millis: Long, val segments: List<Map<String, Any?>>, val model: String) {
        fun view() = mapOf("text" to text, "language" to language, "seconds" to seconds, "segments" to segments, "model" to model, "processingSeconds" to millis / 1000.0)
    }

    /**
     * Transcribes [file]. [language] is a code like "en" or null to detect; [translate] gives English.
     * Long files are processed in one pass (Whisper handles 30 s windows internally).
     */
    @Synchronized fun transcribe(context: Context, file: File, language: String? = null, translate: Boolean = false, model: String? = null, prompt: String? = null, cancelled: () -> Boolean = { false }, deadline: Long = System.nanoTime() + 300_000_000_000L): Result {
        return transcribeSamples(context, decode(file, cancelled), language, translate, model, prompt, cancelled, deadline)
    }

    /** [pcm] is 16 kHz mono. */
    @Synchronized fun transcribeSamples(context: Context, pcm: FloatArray, language: String? = null, translate: Boolean = false, model: String? = null, prompt: String? = null, cancelled: () -> Boolean = { false }, deadline: Long = System.nanoTime() + 300_000_000_000L): Result {
        val bundle = model(context, model) ?: error("Download a transcription model first: Settings → Speech → Transcription")
        val path = File(File(ModelFiles.root(context), bundle), ModelFiles.specifications(context, bundle).first().getString("path")).path
        require(pcm.size >= 1600) { "The audio is too short to transcribe" }
        val watcher = Thread { while (!Thread.currentThread().isInterrupted) { if (cancelled()) { nativeCancel(); break }; try { Thread.sleep(100) } catch (_: InterruptedException) { break } } }.apply { isDaemon = true; start() }
        try {
            val left = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1000)
            val threads = (LocalChat.threads() - 2).coerceIn(2, 6)
            val o = JSONObject(nativeTranscribe(path, pcm, language?.lowercase()?.takeIf { it.matches(Regex("[a-z]{2,3}")) }, translate, threads, left, false, context.applicationInfo.nativeLibraryDir, prompt?.take(400)))
            val segs = o.getJSONArray("segments").let { a -> (0 until a.length()).map { a.getJSONObject(it).let { s -> mapOf("start" to s.getLong("start") / 1000.0, "end" to s.getLong("end") / 1000.0, "text" to s.getString("text").trim()) } } }
            return Result(o.getString("text").trim(), o.getString("language"), pcm.size / 16000.0, o.getLong("ms"), segs, bundle)
        } finally { watcher.interrupt() }
    }

    fun unload() = runCatching { nativeUnload() }

    /** Any Android-decodable audio (or a video's audio track) → 16 kHz mono floats. */
    fun decode(file: File, cancelled: () -> Boolean = { false }): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: error("That file has no audio")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val codec = MediaCodec.createDecoderByType(mime)
            val mono = FloatArrayBuilder()
            try {
                codec.configure(format, null, null, 0); codec.start()
                val info = MediaCodec.BufferInfo(); var inputDone = false; var outputDone = false
                var pcmFloat = false
                while (!outputDone) {
                    check(!cancelled()) { "Transcription cancelled" }
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { f ->
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            pcmFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                        }
                        o >= 0 -> {
                            val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            if (pcmFloat) { val f = buf.asFloatBuffer(); while (f.remaining() >= channels) { var s = 0f; repeat(channels) { s += f.get() }; mono.add(s / channels) } }
                            else { val sh = buf.asShortBuffer(); while (sh.remaining() >= channels) { var s = 0f; repeat(channels) { s += sh.get() / 32768f }; mono.add(s / channels) } }
                            codec.releaseOutputBuffer(o, false)
                            check(mono.size <= rate.toLong() * MAX_SECONDS) { "Audio longer than ${MAX_SECONDS / 60} minutes isn't supported" }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            return resample(mono.toArray(), rate, 16000)
        } finally { extractor.release() }
    }

    /** Windowed-sinc-free linear resampler with a simple low-pass when downsampling; good enough for speech. */
    fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return x
        val src = if (from > to) lowPass(x, to / 2.0 / from) else x
        val n = (src.size.toLong() * to / from).toInt(); val out = FloatArray(n); val step = from.toDouble() / to
        for (i in 0 until n) { val p = i * step; val j = p.toInt(); val f = (p - j).toFloat(); out[i] = if (j + 1 < src.size) src[j] * (1 - f) + src[j + 1] * f else src[src.size - 1] }
        return out
    }
    private fun lowPass(x: FloatArray, cutoff: Double): FloatArray {
        // Single-pole IIR run forwards and backwards (zero phase).
        val a = Math.exp(-2 * Math.PI * cutoff).toFloat(); val y = FloatArray(x.size); var s = 0f
        for (i in x.indices) { s = (1 - a) * x[i] + a * s; y[i] = s }
        s = 0f; for (i in y.indices.reversed()) { s = (1 - a) * y[i] + a * s; y[i] = s }
        return y
    }
    private class FloatArrayBuilder { var data = FloatArray(1 shl 16); var size = 0
        fun add(v: Float) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        fun toArray() = data.copyOf(size) }
}
