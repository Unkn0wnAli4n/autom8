package dev.autom8.wear

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import dev.autom8.live.FaceState
import dev.autom8.live.TailCut
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * A spoken conversation with an add-on's live page (an assistant), held by the watch itself: its microphone and
 * speaker, straight to the live voice. The phone gives what's needed to start ([info]: key, voice, instructions, tools)
 * and does the tools the voice asks for with the add-on; this only talks and listens.
 *
 * Turn-taking is decided here: only sound that looks like speech is sent, with a little before it, and the reply is
 * asked for as soon as they stop. Talking clearly over it (louder than its own voice coming back) cuts it short.
 */
class LiveTalk(private val context: Context, private val info: JSONObject, private val listener: Listener) {
    interface Listener {
        fun onState(state: FaceState)
        fun onHeard(text: String)
        fun onSaid(text: String)
        fun onExpress(emotion: String)
        fun onTool(name: String, done: Boolean)
        fun onLevels(input: Float, output: Float)
        fun onError(message: String)
        /** The conversation is over (they said so, it was asked to close, or nothing was said for a while). */
        fun onGoodbye()
    }

    private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).connectTimeout(12, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    private val closed = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    private val tools = Executors.newCachedThreadPool()
    private val play = LinkedBlockingQueue<ByteArray>()
    private val addon = info.optString("addon")
    /** Takes the model's stock disclaimer off the end of a spoken reply; [starts] is where each queued piece of sound begins. */
    private val tail = TailCut(24000)
    private val starts = java.util.IdentityHashMap<ByteArray, Long>()
    @Volatile private var tailDone = false
    @Volatile private var dropAudio = false
    @Volatile private var replying = false
    @Volatile private var lastPlayedAt = 0L
    @Volatile private var busyTools = 0
    @Volatile private var goodbye = false
    @Volatile var state = FaceState.Connecting; private set
    @Volatile private var lastActivity = System.currentTimeMillis()
    private var heard = StringBuilder(); private var said = StringBuilder()
    @Volatile private var lastHeard = ""; @Volatile private var lastSaid = ""
    // When words were last really heard, when it last finished speaking, and whether it ended on a question.
    @Volatile private var heardAt = 0L; @Volatile private var readyAt = 0L; @Volatile private var askedSomething = false
    /** The last turn was very short (it may only have been a noise); and: its reply is being thrown away. */
    @Volatile private var suspect = false; @Volatile private var ignoring = false
    private val model = info.optString("model")
    /** Nothing said for this long after an answer: it closes ({idle} seconds from the page, 0 = only when told). */
    private val patienceMs = info.optInt("idle", 60).let { if (it <= 0) Long.MAX_VALUE else (it * 1000L).coerceIn(6_000L, 600_000L) }

    // "Speaking" lasts until the sound has actually left the speaker, plus a moment for the room: otherwise the
    // microphone takes the end of its own sentence for the wearer and it answers itself.
    @Volatile private var speaker: AudioTrack? = null
    @Volatile private var written = 0L
    private fun unplayed(): Long = speaker?.let { t -> runCatching { written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) }.getOrDefault(0L) } ?: 0L
    private val speaking: Boolean get() {
        if (play.isNotEmpty()) return true
        if (unplayed() > 480) { lastPlayedAt = System.currentTimeMillis(); return true }
        return System.currentTimeMillis() - lastPlayedAt < 650
    }

    private fun set(s: FaceState) { if (state != s && (!closed.get() || s == FaceState.Closed)) { state = s; listener.onState(s) } }
    private fun send(o: JSONObject) { runCatching { ws?.send(o.toString()) } }

    private var startedAt = 0L
    // Earbuds connected to the watch itself: the conversation goes through them.
    private val audioManager = context.getSystemService(android.media.AudioManager::class.java)
    @Volatile private var throughBuds = false
    private fun useBuds() = runCatching {
        if (android.os.Build.VERSION.SDK_INT < 31) return@runCatching
        val buds = audioManager.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO } ?: audioManager.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET } ?: return@runCatching
        audioManager.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
        throughBuds = audioManager.setCommunicationDevice(buds)
        if (!throughBuds) audioManager.mode = android.media.AudioManager.MODE_NORMAL
    }

    fun start() {
        startedAt = System.currentTimeMillis()
        useBuds()
        val req = Request.Builder().url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent").header("x-goog-api-key", info.optString("key")).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "connected in ${System.currentTimeMillis() - startedAt} ms")
                val setup = JSONObject().put("model", if (model.startsWith("models/")) model else "models/$model")
                    .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put("languageCode", info.optString("language", "en-US")).put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", info.optString("voice", "Kore"))))))
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", info.optString("prompt")))))
                    .put("contextWindowCompression", JSONObject().put("triggerTokens", 24000).put("slidingWindow", JSONObject().put("targetTokens", 12000)))
                    .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)))
                    .put("inputAudioTranscription", JSONObject()).put("outputAudioTranscription", JSONObject())
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", info.optJSONArray("functions") ?: JSONArray())).put(JSONObject().put("googleSearch", JSONObject())))
                webSocket.send(JSONObject().put("setup", setup).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closed.get()) return
                Log.w(TAG, "failed: ${t.message} ${response?.code}")
                listener.onError(when (response?.code) { 429 -> "The AI's limit is used up for now"; 401, 403 -> "The AI key was refused"
                    else -> if (t is java.net.UnknownHostException || t is java.net.SocketTimeoutException || t is java.net.ConnectException) "No internet on the watch" else "The connection dropped" })
                close()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed.get() && code != 1000) { Log.w(TAG, "closed $code $reason"); listener.onError(if (reason.contains("quota", true) || reason.contains("exceeded", true)) "The AI's limit is used up for now" else "The conversation ended (${reason.take(60).ifBlank { code.toString() }})") }
                close()
            }
        })
        Thread(::playLoop, "a8-talk-play").start()
        Thread(::micLoop, "a8-talk-mic").start()
    }

    private fun handle(text: String) {
        lastActivity = System.currentTimeMillis()
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        when {
            o.has("setupComplete") -> { Log.i(TAG, "ready ${System.currentTimeMillis() - startedAt} ms after starting"); readyAt = System.currentTimeMillis(); ready.set(true); set(FaceState.Listening)
                info.optString("say").takeIf { it.isNotBlank() }?.let { sendText(it) } }
            o.has("toolCall") -> {
                val calls = o.getJSONObject("toolCall").getJSONArray("functionCalls").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                // Everything asked for together is answered together, in one message: answered separately, the live
                // voice speaks once for each answer and says the same thing twice.
                val answers = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
                fun answer(c: JSONObject, result: String, silent: Boolean) { val response = JSONObject().put("result", result); if (silent) response.put("scheduling", "SILENT")
                    answers += JSONObject().put("id", c.optString("id")).put("name", c.getString("name")).put("response", response) }
                fun sendAll() = send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray(answers.toList()))))
                val real = ArrayList<JSONObject>()
                for (c in calls) {
                    val name = c.getString("name"); val args = c.optJSONObject("args") ?: JSONObject()
                    when (name) {
                        "express" -> { listener.onExpress(args.optString("emotion")); answer(c, "ok", silent = true) }
                        "close_assistant", "minimize", "close" -> { goodbye = true; answer(c, "ok", silent = true) }
                        else -> real += c
                    }
                }
                if (real.isEmpty()) sendAll()
                else { val left = java.util.concurrent.atomic.AtomicInteger(real.size); set(FaceState.Thinking)
                    for (c in real) { val name = c.getString("name"); val args = c.optJSONObject("args") ?: JSONObject()
                        listener.onTool(name, false)
                        tools.execute {
                            busyTools++; val t0 = System.currentTimeMillis()
                            val result = try { Link.ask(context, "liveTool", JSONObject().put("addon", addon).put("name", name).put("args", args).put("heard", lastHeard), 240)?.optString("text") ?: "The phone didn't answer (it may be out of reach)." } catch (e: Exception) { "Error: ${e.message}" }
                            busyTools--; Log.i(TAG, "tool $name on the phone: ${System.currentTimeMillis() - t0} ms")
                            listener.onTool(name, true); answer(c, result.take(8000), silent = false)
                            if (left.decrementAndGet() == 0) sendAll()
                        } } }
            }
            o.has("serverContent") -> {
                val sc = o.getJSONObject("serverContent")
                sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { heard.append(it); lastHeard = heard.toString().trim()
                    if (suspect && NOISE.matches(lastHeard)) { Log.i(TAG, "a noise, not speech: reply dropped"); ignoring = true; dropAudio = true; play.clear(); interruptedAt = System.currentTimeMillis(); lastPlayedAt = 0; said = StringBuilder(); if (state != FaceState.Hearing) set(FaceState.Listening) }
                    else if (DONE.matches(lastHeard)) { Log.i(TAG, "they're done"); ignoring = true; dropAudio = true; play.clear(); listener.onGoodbye() }
                    else if (isEcho(lastHeard)) { Log.i(TAG, "heard its own voice: reply dropped"); ignoring = true; dropAudio = true; play.clear(); said = StringBuilder(); if (state != FaceState.Hearing) set(FaceState.Listening) }
                    else { heardAt = System.currentTimeMillis(); if (lastHeard.length > 6) suspect = false; if (!ignoring) listener.onHeard(lastHeard) } }
                if (sc.has("modelTurn") || sc.has("outputTranscription")) replying = true
                sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() && !dropAudio && tail.cutAt < 0 }?.let { said.append(it)
                    tail.words(said.toString())?.let { keep -> said = StringBuilder(keep) }
                    listener.onSaid(said.toString().trim()) }
                sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                    for (i in 0 until parts.length()) parts.getJSONObject(i).optJSONObject("inlineData")?.let { d ->
                        if (!dropAudio && d.optString("mimeType").startsWith("audio")) {
                            val pcm = Base64.decode(d.getString("data"), Base64.DEFAULT); synchronized(starts) { starts[pcm] = tail.queued }; tail.sound(pcm); play.put(pcm) }
                    }
                }
                if (sc.optBoolean("interrupted")) { play.clear(); dropAudio = false; said = StringBuilder(); tail.reset(); synchronized(starts) { starts.clear() } }
                if (sc.optBoolean("turnComplete")) {
                    val u = heard.toString().trim(); val a = said.toString().trim()
                    if (a.isNotEmpty()) { lastSaid = a; askedSomething = a.trimEnd().endsWith("?") }
                    heard = StringBuilder(); said = StringBuilder(); dropAudio = false; replying = false
                    if (tail.cutAt < 0 || play.isEmpty()) { tail.reset(); synchronized(starts) { if (play.isEmpty()) starts.clear() } } else tailDone = true
                    val wasNoise = ignoring; ignoring = false; suspect = false
                    // The add-on keeps the conversation, as it does on the phone.
                    if (!wasNoise && (u.isNotEmpty() || a.isNotEmpty())) tools.execute { Link.send(context, "liveTurn", JSONObject().put("addon", addon).put("user", u).put("assistant", a)) }
                    if (!speaking && state == FaceState.Thinking) set(FaceState.Listening)
                }
            }
        }
    }

    /** What was "heard" is mostly its own words coming back through the microphone. */
    private fun isEcho(text: String): Boolean {
        fun words(t: String) = t.lowercase().replace(Regex("[^\\p{L}0-9' ]"), " ").split(' ').filter { it.length > 1 }
        val mine = words(lastSaid + " " + said).takeLast(60).toSet(); val got = words(text)
        return got.size >= 2 && mine.isNotEmpty() && got.count { it in mine } >= got.size * 0.75
    }

    // ------------------------------------------------------------ Speaker

    private fun playLoop() {
        val rate = 24000
        val track = runCatching {
            AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(if (throughBuds) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 2)).setTransferMode(AudioTrack.MODE_STREAM).build().also {
                    if (android.os.Build.VERSION.SDK_INT >= 31) runCatching { it.setStartThresholdInFrames(rate / 25) }
                    it.play() }
        }.getOrNull() ?: run { listener.onError("The watch's speaker isn't available"); return }
        speaker = track
        try {
            while (!closed.get()) {
                val chunk = play.poll(120, TimeUnit.MILLISECONDS)
                if (chunk == null) {
                    if (state == FaceState.Speaking && !speaking) {
                        listener.onLevels(0f, 0f)
                        if (goodbye && !replying) { listener.onGoodbye(); return }
                        if (!replying) set(FaceState.Listening)
                    }
                    continue
                }
                if (dropAudio) continue
                val begins = synchronized(starts) { starts.remove(chunk) } ?: -1L; val cut = tail.cutAt
                if (cut >= 0 && begins >= 0 && begins >= cut) { if (tailDone && play.isEmpty()) { tailDone = false; tail.reset() }; continue }
                val stopAt = if (cut >= 0 && begins >= 0 && cut < begins + chunk.size / 2) ((cut - begins) * 2).toInt().coerceIn(0, chunk.size) else chunk.size
                set(FaceState.Speaking)
                var off = 0; val started = System.currentTimeMillis()
                while (off < stopAt && !closed.get() && !dropAudio && interruptedAt < started) {       // ~40 ms at a time: the mouth moves with it, and a tap stops it at once
                    val n = minOf(1920, stopAt - off)
                    listener.onLevels(0f, level(chunk, off, n))
                    val w = track.write(chunk, off, n); if (w > 0) written += w / 2; off += n; lastPlayedAt = System.currentTimeMillis()
                }
                if (dropAudio || interruptedAt >= started) runCatching { track.pause(); track.flush(); written = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL; track.play() }
            }
        } finally { speaker = null; runCatching { track.stop() }; runCatching { track.release() } }
    }
    private fun level(b: ByteArray, off: Int, n: Int): Float {
        var sum = 0.0; var i = off; val end = off + n - 1
        while (i < end) { val s = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8); sum += s.toDouble() * s; i += 2 }
        return (sqrt(sum / (n / 2).coerceAtLeast(1)) / 32768.0 * 4.0).toFloat().coerceIn(0f, 1f)
    }

    // ------------------------------------------------------------ Microphone

    /** How often the wave crosses zero, per sample: voices sit in a band; thumps are far below it and rustling far above. */
    private fun crossings(b: ByteArray, n: Int): Float {
        var c = 0; var prev = 0; var i = 0
        while (i < n - 1) { val v = ((b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)).toShort().toInt(); if ((v >= 0) != (prev >= 0)) c++; prev = v; i += 2 }
        return c / (n / 2f).coerceAtLeast(1f)
    }
    @SuppressLint("MissingPermission")
    private fun micLoop() {
        val rate = 16000; val size = rate / 50 * 2          // 20 ms
        val rec = runCatching { AudioRecord(if (throughBuds) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), size * 20)) }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { listener.onError("The watch's microphone isn't available"); close(); return }
        runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.enabled = true }
        runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true }
        val before = java.util.ArrayDeque<ByteArray>()        // the moment before speech starts (so the first word isn't clipped)
        val held = ArrayList<ByteArray>()                     // the first moment of a turn, until it's clearly speech and not a knock
        var floor = 0.004; var echo = 0.0; var loud = 0; var quiet = 0; var frames = 0; var voice = 0.0
        var talking = false; var begun = false; var voiced = 0; var settleUntil = 0L
        try {
            rec.startRecording()
            val buf = ByteArray(size)
            while (!closed.get()) {
                val n = rec.read(buf, 0, size); if (n <= 0) continue
                val now = System.currentTimeMillis()
                if (!ready.get()) continue
                if (settleUntil == 0L) settleUntil = now + 350          // let the arm come to rest first
                val rms = level(buf, 0, n) / 4.0
                val z = crossings(buf, n); val voiceLike = z in 0.012f..0.30f
                val playing = speaking
                if (playing) echo = maxOf(echo * 0.97, rms * 0.6).let { it * 0.97 + rms * 0.03 }
                else { floor = if (rms < floor) floor * 0.9 + rms * 0.1 else floor * 0.998 + rms * 0.002; echo *= 0.97 }
                if (!playing) listener.onLevels(((rms - floor) * 14).toFloat().coerceIn(0f, 1f), 0f)
                val chunk = buf.copyOf(n)
                if (!talking) {
                    before.addLast(chunk); while (before.size > 20) before.removeFirst()
                    if (now - interruptedAt < 350 || now < settleUntil) { loud = 0; continue }
                    // Over its own voice it takes clearly more than the echo, for longer, to count as them talking.
                    val threshold = if (!playing) maxOf(floor * 3, 0.008) else maxOf(floor * 4, echo * 2.8, 0.035)
                    loud = if (rms > threshold && voiceLike) loud + 1 else maxOf(0, loud - 1)
                    if (loud >= if (playing) 10 else 4) {
                        talking = true; quiet = 0; loud = 0; frames = 0; voice = rms; voiced = 4
                        if (playing || replying) {
                            Log.i(TAG, "spoken over (mic %.4f, its echo %.4f)".format(rms, echo))
                            begun = true
                            dropAudio = replying; play.clear(); interruptedAt = now; lastPlayedAt = 0
                            send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject()))); before.forEach { sendAudio(it) }
                        } else { begun = false; held.clear(); held.addAll(before) }
                        before.clear(); set(FaceState.Hearing)
                    }
                    // Nothing said for a while: it's over. Longer when it asked something or nothing has been said yet.
                    if (state == FaceState.Listening && busyTools == 0 && !replying && patienceMs != Long.MAX_VALUE) {
                        val since = now - maxOf(heardAt, lastPlayedAt, readyAt)
                        val patience = when { heardAt == 0L && lastSaid.isEmpty() -> maxOf(patienceMs, 15_000L); askedSomething -> maxOf(patienceMs, 20_000L); else -> patienceMs }
                        if (since > patience) { Log.i(TAG, "quiet for ${since / 1000} s: closing"); listener.onGoodbye(); return }
                    }
                    if (state == FaceState.Thinking && busyTools == 0 && !replying && now - lastActivity > 8000) set(FaceState.Listening)
                } else {
                    frames++
                    if (voiceLike && rms > maxOf(floor * 2.5, voice * 0.15, 0.006)) voiced++
                    if (begun) sendAudio(chunk) else { held.add(chunk)
                        // 0.4 s in: is this someone talking (voice for at least a third of it), or a knock, a rustle, the arm moving?
                        if (frames >= 20) { if (voiced >= 9) { begun = true; send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject()))); held.forEach { sendAudio(it) }; held.clear() }
                            else { talking = false; held.clear(); if (!speaking) set(FaceState.Listening); continue } } }
                    if (rms > voice * 0.5) voice = voice * 0.9 + rms * 0.1
                    quiet = if (rms < maxOf(floor * 2.5, voice * 0.12, 0.003)) quiet + 1 else 0
                    // A tap while it's hearing: that's everything, send it now.
                    if (endNow && !begun && held.isNotEmpty()) { begun = true; send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject()))); held.forEach { sendAudio(it) }; held.clear() }
                    if (quiet >= 30 || frames > 1500 || endNow) {               // 0.6 s quiet, 30 s, or a tap
                        endNow = false; talking = false; held.clear()
                        if (begun) { suspect = voiced < 22; flushMic(); send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject()))); lastActivity = now; set(FaceState.Thinking) }
                        else if (!speaking) set(FaceState.Listening)
                    }
                }
            }
        } catch (e: Exception) { Log.w(TAG, "mic: ${e.message}") } finally { runCatching { rec.stop() }; runCatching { rec.release() } }
    }
    /** When it was last cut short (for a beat after, the tail of its voice in the room isn't taken for the wearer). */
    @Volatile private var interruptedAt = 0L
    private val micOut = java.io.ByteArrayOutputStream()
    private fun sendAudio(pcm: ByteArray) { micOut.write(pcm); if (micOut.size() >= 1920) flushMic() }
    private fun flushMic() { if (micOut.size() == 0) return; val b = micOut.toByteArray(); micOut.reset()
        send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000").put("data", Base64.encodeToString(b, Base64.NO_WRAP))))) }

    @Volatile private var endNow = false
    /** A tap while it's hearing: stop listening and send what was said so far. False when nothing is being said. */
    fun finish(): Boolean { if (state != FaceState.Hearing) return false; endNow = true; return true }
    /** Whether a tap should cut it short (it's talking, or its answer is on the way). */
    val busy: Boolean get() = state == FaceState.Speaking || replying

    /** Cut it short (a tap): it stops at once and listens. */
    fun interrupt() {
        if (state != FaceState.Speaking && !replying) return
        dropAudio = replying; play.clear(); interruptedAt = System.currentTimeMillis(); lastPlayedAt = 0
        set(FaceState.Listening)
    }
    fun sendText(text: String) = send(JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text))))).put("turnComplete", true)))

    fun close() {
        if (closed.getAndSet(true)) return
        runCatching { ws?.close(1000, null) }; play.clear(); tools.shutdown()
        if (throughBuds) runCatching { audioManager.clearCommunicationDevice(); audioManager.mode = android.media.AudioManager.MODE_NORMAL }
        state = FaceState.Closed; listener.onState(FaceState.Closed)
        runCatching { client.dispatcher.executorService.shutdown() }
    }

    companion object { private const val TAG = "Autom8Talk"
        /** Words that mean "we're finished". */
        private val DONE = Regex("^(?:(?:ok(?:ay)?|alright|great|perfect|lovely|cool|nice|good|that'?s (?:all|it|great|perfect)),? )*(?:thanks(?: a lot| very much)?|thank you(?: very much)?|cheers|bye(?: bye)?|goodbye|good night|dismiss(?: yourself)?|close(?: yourself| the assistant)?|go away|that'?s all|that'?s it|never ?mind|stop listening|see (?:you|ya)(?: later)?|you can go(?: now)?|nothing(?: else)?|i'?m (?:good|done|fine))(?:,? (?:thanks|thank you|bye))?[.! ]*$", RegexOption.IGNORE_CASE)
        /** What a knock, a rustle or silence tends to come back as. */
        private val NOISE = Regex("^[¿¡\\s\"'.…-]*(qu[eé]|eh|huh|h+m+|m+h*m*|u+h+|a+h+|o+h+)?[?!.…\\s\"']*$", RegexOption.IGNORE_CASE) }
}
