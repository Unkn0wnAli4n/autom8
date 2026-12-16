package dev.autom8.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Autom8's own microphone with voice detection, shared by Gemini Live and the on-device assistant (16 kHz mono PCM).
 *
 * Audio runs in "voice chat" mode (like a call on speaker), so the phone's echo canceller removes the assistant's own
 * voice from the mic: that's what lets you talk over it. On top of that, while it talks your voice must stand out
 * from what's left of its echo (barge-in), so it never interrupts itself.
 *
 * A turn starts when speech rises above the background (with ~300 ms of audio from just before) and ends after
 * 0.9 s that's quiet *compared with how loud you were speaking*, so softer words mid-sentence don't cut it short.
 */
class VoiceCapture(
    private val context: Context,
    private val speaking: () -> Boolean,
    private val muted: () -> Boolean,
    private val onLevel: (Float) -> Unit,
    private val onStart: (List<ByteArray>, Boolean) -> Unit,
    private val onAudio: (ByteArray) -> Unit,
    private val onEnd: () -> Unit,
    private val onError: (String) -> Unit,
    /** Call-style audio with echo cancelling (for conversations). Off for the wake word, so music and calls aren't touched. */
    private val communication: Boolean = true,
    /** How loud the assistant's own voice is right now (rms 0..1 of what's being played), for telling it apart from the user's. */
    private val reference: () -> Double = { 0.0 },
) {
    private val running = AtomicBoolean(true)
    @Volatile var talking = false; private set
    @Volatile private var endNow = false
    /** A tap while it's hearing you: what's been said so far is the whole of it. False when nobody is speaking. */
    fun finish(): Boolean { if (!talking) return false; endNow = true; return true }
    private val audio = context.getSystemService(AudioManager::class.java)
    private var started = false

    private fun headset() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
    }

    private fun voiceChat(on: Boolean) = runCatching {
        if (systemCall) return@runCatching          // Samsung's call screen / Telecom own the audio route (speaker, Bluetooth…)
        if (on) {
            if (inCommunication.getAndIncrement() == 0) savedMode = audio.mode
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            // Earbuds connected: talk and listen through them (their microphone is by your mouth; the phone may be in a pocket).
            val buds: AudioDeviceInfo? = if (headset() && Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull { it.type in setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET) } else null
            if (buds != null && Build.VERSION.SDK_INT >= 31) { val ok = audio.setCommunicationDevice(buds); android.util.Log.i(TAG, "talking through ${buds.productName} (${if (ok) "ok" else "refused"})") }
            else if (!headset()) {
                if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull { it.type == (if (earpiece) AudioDeviceInfo.TYPE_BUILTIN_EARPIECE else AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) }?.let { audio.setCommunicationDevice(it) }
                else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = true }
            }
        } else {
            // A conversation that's closing (in the background) mustn't undo the audio set-up of one that just opened.
            if (inCommunication.decrementAndGet() > 0) return@runCatching
            inCommunication.set(0)
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = false }
            audio.mode = savedMode.takeIf { it != AudioManager.MODE_IN_COMMUNICATION } ?: AudioManager.MODE_NORMAL
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (communication) { voiceChat(true); started = true }
        Thread({
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try { AudioRecord(if (communication) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate)) }
                catch (e: Exception) { onError("Can't use the microphone: ${e.message}"); return@Thread }
            if (rec.state != AudioRecord.STATE_INITIALIZED) { onError("The microphone is busy or Autom8 isn't allowed to use it"); rec.release(); return@Thread }
            if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true }
            if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(rec.audioSessionId)?.enabled = true }
            rec.startRecording()
            android.util.Log.i(TAG, "recording state=${rec.recordingState}")
            val frame = ByteArray(rate / 50 * 2)       // 20 ms
            val preRoll = ArrayDeque<ByteArray>()
            var floor = 0.004                          // background noise (rms 0..1)
            var echo = 0.0                             // the assistant's own voice left in the mic
            var voice = 0.0                            // how loud the user is speaking this turn
            var loud = 0; var quiet = 0; var frames = 0
            var peak = 0.0; var since = System.currentTimeMillis()
            var gain = 0.6; var learned = 0             // how much of the speaker reaches the mic (mic rms / played rms)
            while (running.get()) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) continue
                val chunk = frame.copyOf(n)
                var sum = 0.0
                for (i in 0 until n - 1 step 2) { val s = ((chunk[i].toInt() and 0xFF) or (chunk[i + 1].toInt() shl 8)).toShort() / 32768.0; sum += s * s }
                val rms = sqrt(sum / (n / 2))
                peak = maxOf(peak, rms)
                if (System.currentTimeMillis() - since > 5000) { android.util.Log.i(TAG, "peak=%.4f floor=%.4f echo=%.4f".format(peak, floor, echo)); peak = 0.0; since = System.currentTimeMillis() }
                val assistantTalking = speaking()
                val ref = if (assistantTalking) reference() else 0.0
                if (!talking && ref > 0.004) {
                    // Learn the echo path from moments the user is quiet (ratios well above what's learned are them talking).
                    val r = rms / ref
                    if (learned < 25 || r < gain * 1.8) { gain = (gain * 0.97 + r * 0.03).coerceIn(0.01, 4.0); learned++ }
                }
                if (!talking) {
                    if (assistantTalking) echo = maxOf(echo * 0.97, rms * 0.6).let { it * 0.97 + rms * 0.03 }
                    else { floor = if (rms < floor) floor * 0.9 + rms * 0.1 else floor * 0.998 + rms * 0.002; echo *= 0.97 }
                }
                onLevel(((rms - floor) * 14).toFloat().coerceIn(0f, 1f))
                if (muted()) { loud = 0; if (talking) { talking = false; onEnd() }; continue }
                if (!talking) {
                    preRoll.addLast(chunk); while (preRoll.size > 15) preRoll.removeFirst()
                    // Over the assistant: with a playback reference, the user only has to be clearly louder than the echo
                    // that voice makes (much less than before, so you can talk over it at a normal volume).
                    val threshold = when {
                        !assistantTalking -> maxOf(floor * 3, 0.008)
                        learned >= 25 && ref > 0.0 -> maxOf(floor * 3, gain * ref * 2.6 + floor * 2, 0.007)
                        else -> maxOf(floor * 4, echo * 2.2, 0.015)
                    }
                    loud = if (rms > threshold) loud + 1 else maxOf(0, loud - 1)
                    if (loud >= if (assistantTalking) 9 else 4) {     // 180 ms over the echo / 80 ms in quiet
                        talking = true; quiet = 0; loud = 0; frames = 0; voice = rms
                        android.util.Log.i(TAG, "speech start (over assistant: $assistantTalking)")
                        onStart(preRoll.toList(), assistantTalking); preRoll.clear()
                    }
                } else {
                    onAudio(chunk); frames++
                    if (rms > voice * 0.5) voice = voice * 0.9 + rms * 0.1
                    val silent = rms < maxOf(floor * 2.5, voice * 0.12, 0.003)
                    quiet = if (silent) quiet + 1 else 0
                    if (quiet >= 38 || frames > 1500 || endNow) {     // 0.75 s quiet, 30 s, or a tap ("that's all")
                        endNow = false
                        talking = false; android.util.Log.i(TAG, "speech end after ${frames * 20} ms"); onEnd()
                    }
                }
            }
            runCatching { rec.stop() }; rec.release()
        }, "voice-capture").start()
    }

    fun stop() { running.set(false); if (communication && started) { started = false; voiceChat(false) } }

    companion object {
        const val TAG = "Autom8Voice"
        private val inCommunication = java.util.concurrent.atomic.AtomicInteger(0)
        @Volatile private var savedMode = AudioManager.MODE_NORMAL
        /** On a phone call with it: through the earpiece (Speaker on the call screen switches it). */
        @Volatile var earpiece = false
        /** On a Galaxy-style call: the phone's own call screen routes the audio; hands off. */
        @Volatile var systemCall = false
        /** Switches the open conversation between earpiece and loudspeaker. */
        fun route(context: Context, speaker: Boolean) {
            if (systemCall) return
            earpiece = !speaker
            val audio = context.getSystemService(AudioManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull { it.type == (if (speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) }?.let { audio.setCommunicationDevice(it) }
            else @Suppress("DEPRECATION") { audio.isSpeakerphoneOn = speaker }
        }
    }
}
