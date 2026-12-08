package dev.autom8.speech

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.autom8.ai.ModelFiles
import dev.autom8.speech.audio8.Audio8Engine
import dev.autom8.speech.audio8.Audio8Tts
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Voice cloning for Audio8: any audio clip → 44.1 kHz mono → the codec encoder → a saved voice (voices/user_<Name>).
 * The model reads up to about 10 seconds of the clip; it also needs the clip's transcript.
 */
object VoiceClone {
    data class UserVoice(val name: String, val transcript: String, val created: Long)
    const val PREFIX = "user_"
    const val MAX_SECONDS = 10.0

    fun encoderReady(context: Context) = ModelFiles.ready(context, "audio8clone")
    private fun voicesDir(context: Context) = File(ModelFiles.root(context), "audio8/voices")

    fun voices(context: Context): List<UserVoice> = voicesDir(context).listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(PREFIX) && File(it, "meta.json").isFile }.mapNotNull { d ->
        runCatching { val o = JSONObject(File(d, "meta.json").readText()); UserVoice(d.name.removePrefix(PREFIX), o.optString("reference_text"), o.optLong("recorded_epoch_ms")) }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun delete(context: Context, name: String) { File(voicesDir(context), PREFIX + name).deleteRecursively() }
    fun reference(context: Context, name: String) = File(File(voicesDir(context), PREFIX + name), "reference.wav")

    /** Clones a voice from a clip. Returns the name to use as tts.voices.<Name>. */
    fun clone(context: Context, clip: File, transcript: String, name: String): String {
        check(ModelFiles.ready(context, "audio8")) { "Download the Audio8 voice first" }
        check(encoderReady(context)) { "Download the voice-cloning add-on first" }
        require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,40}"))) { "Voice name: letters, numbers and underscores" }
        require(transcript.isNotBlank()) { "Type what is said in the clip, so the model can line the voice up with the words" }
        val audio = prepare(decode(clip, Audio8Engine.SR))
        require(audio.size >= Audio8Engine.SR * 2) { "The clip needs at least 2 seconds of speech" }
        SpeechBackend.withAudio8(context) { tts -> tts.registerVoice(audio, transcript.trim(), PREFIX + name) }
        return name
    }

    /** Decodes any Android-supported audio file to mono floats at [rate] Hz. */
    fun decode(file: File, rate: Int): FloatArray {
        val ex = MediaExtractor(); ex.setDataSource(file.path)
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: error("No audio track in this file")
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0); codec.start()
        var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var floatPcm = false
        val out = ArrayList<Float>(srcRate * 12)
        val info = MediaCodec.BufferInfo(); var inputDone = false; var outputDone = false
        val limit = (srcRate * channels * (MAX_SECONDS + 4)).toInt()
        try {
            while (!outputDone && out.size < limit) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { f ->
                        srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!; buf.position(info.offset); buf.limit(info.offset + info.size)
                        if (floatPcm) { val fb = buf.order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer(); while (fb.hasRemaining()) out += fb.get() }
                        else { val sb = buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); while (sb.hasRemaining()) out += sb.get() / 32768f }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally { runCatching { codec.stop() }; codec.release(); ex.release() }
        // Mix down to mono, then resample linearly to the target rate.
        val frames = out.size / max(1, channels)
        val mono = FloatArray(frames) { f -> var s = 0f; for (c in 0 until channels) s += out[f * channels + c]; s / channels }
        if (srcRate == rate) return mono
        val n = (frames.toLong() * rate / srcRate).toInt()
        return FloatArray(n) { i -> val pos = i.toDouble() * srcRate / rate; val a = pos.toInt().coerceAtMost(frames - 1); val b = min(a + 1, frames - 1); val t = (pos - a).toFloat(); mono[a] * (1 - t) + mono[b] * t }
    }

    /** Trims silence at both ends, keeps at most [MAX_SECONDS] and normalises the peak to about -1 dBFS. */
    fun prepare(audio: FloatArray): FloatArray {
        val window = Audio8Engine.SR / 50
        fun loud(i: Int): Boolean { var m = 0f; for (k in i until min(i + window, audio.size)) m = max(m, abs(audio[k])); return m > 0.02f }
        var start = 0; while (start < audio.size && !loud(start)) start += window
        var end = audio.size; while (end > start && !loud(max(start, end - window))) end -= window
        val keep = audio.copyOfRange(max(0, start - window), min(audio.size, end + window)).let { it.copyOf(min(it.size, (Audio8Engine.SR * MAX_SECONDS).toInt())) }
        val peak = keep.maxOfOrNull { abs(it) } ?: 0f
        require(peak > 0.01f) { "The clip is silent or too quiet" }
        val gain = 0.89f / peak
        return FloatArray(keep.size) { (keep[it] * gain).coerceIn(-1f, 1f) }
    }

    /** Transcribes exactly the part of the clip that cloning uses, with the on-device Whisper model. Null if no model is downloaded. */
    fun transcribe(context: Context, clip: File): String? {
        if (!Transcriber.ready(context)) return null
        val used = prepare(decode(clip, Audio8Engine.SR))
        return Transcriber.transcribeSamples(context, Transcriber.resample(used, Audio8Engine.SR, 16_000)).text.takeIf { it.isNotBlank() }
    }
}
