package dev.autom8.live

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * One utterance through Android's on-device speech recogniser, fed with Autom8's own microphone audio (a pipe), so it
 * works from the floating panel and doesn't fight over the mic. begin → write… → end; [onDone] gets the words, or
 * null with failed = false when nothing was said (noise) and failed = true when the recogniser itself broke.
 */
class PhoneSpeech(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pipe: ParcelFileDescriptor.AutoCloseOutputStream? = null
    private var recognizer: SpeechRecognizer? = null

    val available get() = Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isRecognitionAvailable(context)

    fun begin(pre: List<ByteArray>, onPartial: (String) -> Unit, onDone: (text: String?, failed: Boolean) -> Unit) {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val out = ParcelFileDescriptor.AutoCloseOutputStream(write)
        pre.forEach { runCatching { out.write(it) } }
        pipe = out
        main.post {
            val r = if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = r
            var done = false; var partial: String? = null
            fun finish(text: String?, failed: Boolean) { if (done) return; done = true; r.destroy(); if (recognizer === r) recognizer = null; onDone(text?.trim()?.ifBlank { null }, failed) }
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, b: Bundle?) {}
                override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { partial = it; onPartial(it) } }
                // (Some phones end with an empty final result after delivering every word along the way: then those words are the result.)
                override fun onResults(b: Bundle?) = finish(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() } ?: partial, false)
                override fun onError(e: Int) = finish(partial, partial == null && e != SpeechRecognizer.ERROR_NO_MATCH && e != SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true).putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000))
        }
    }

    fun write(chunk: ByteArray) { runCatching { pipe?.write(chunk) } }
    /** The user stopped talking: the recogniser finishes with what it heard. */
    fun end() { val p = pipe; pipe = null; runCatching { p?.close() } }
    fun cancel() { end(); main.post { recognizer?.cancel(); recognizer?.destroy(); recognizer = null } }
}
