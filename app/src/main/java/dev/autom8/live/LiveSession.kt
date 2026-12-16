package dev.autom8.live

import android.annotation.SuppressLint
import android.content.Context
import dev.autom8.autom8
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** What the panel talks to: Gemini Live ([LiveSession]) or the on-device pipeline ([LocalSession]). */
interface AssistantEngine {
    val state: FaceState
    fun sendText(text: String)
    fun sendImage(jpeg: ByteArray)
    /** Something the user typed: answered in text only (no voice needed), as cheaply as the engine can. */
    fun sendTyped(text: String) = sendText(text)
    /** A frame of a live screen / camera share (engines may hold these back until they're useful). */
    fun sendFrame(jpeg: ByteArray) = sendImage(jpeg)
    fun interrupt()
    /** Stop listening and send what was said so far. False when nothing was being said. */
    fun finishTurn(): Boolean = false
    fun setMuted(m: Boolean)
    fun close()
    val canSee: Boolean
    interface Listener {
        fun onState(state: FaceState)
        fun onUserText(text: String, final: Boolean)
        fun onAssistantText(text: String)
        fun onTurnComplete()
        fun onToolCall(name: String, args: JSONObject): String
        fun onError(message: String)
        fun onLevel(level: Float) {}
        fun onOutputLevel(level: Float) {}
        fun onSearch(queries: List<String>, sources: List<Pair<String, String>>) {}
    }
}

/**
 * One conversation with Gemini Live: speech in, speech out, tools and Google Search.
 *
 * Turn-taking happens here, not on Google's side (manual activity detection): Autom8 listens to the echo-cancelled mic
 * and only sends what it judges to be the user's voice, framed by activityStart / activityEnd. While the assistant is
 * talking it needs clearly louder speech than the echo of its own voice (barge-in); when that happens the reply stops
 * at once and the new turn begins, like Gemini. So the assistant never hears itself.
 */
/** One thing said in the conversation: role is "user" or "assistant". */
data class Msg(val role: String, val text: String)

class LiveSession(private val context: Context, private val listener: AssistantEngine.Listener) : AssistantEngine {
    /** Help for its hearing (language, names it will hear): see the Live API's inputAudioTranscription. */
    var hints: JSONObject = JSONObject()
    private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    private val closed = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    @Volatile private var muted = false
    @Volatile private var dropAudio = false
    @Volatile private var userTalking = false
    /** A reply is being generated (between its first content and turnComplete). */
    @Volatile private var replying = false
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    private val tools = Executors.newCachedThreadPool()
    private val playQueue = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
    /** Takes the model's stock disclaimer off the end of a spoken reply (see TailCut). Counts sound in step with queuedFrames. */
    private val tail = TailCut(24000)
    @Volatile private var tailDone = false
    @Volatile private var queuedFrames = 0L
    @Volatile private var playedFrames = 0L
    private var userBuffer = StringBuilder()
    private var assistantBuffer = StringBuilder()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var oldMode = AudioManager.MODE_NORMAL
    @Volatile override var state = FaceState.Connecting; private set
    override val canSee = true

    private fun set(s: FaceState) { if (s == FaceState.Thinking) lastActivity = System.currentTimeMillis(); if (state != s && (!closed.get() || s == FaceState.Closed)) { state = s; listener.onState(s) } }
    @Volatile private var lastPlayedAt = 0L
    /** Reply audio still queued, or finished less than half a second ago (what's in the speaker's buffer and the room's echo). */
    // "Speaking" lasts until the sound has actually left the speaker: what's been handed over is still waiting in the
    // speaker's own buffer for a while after. Without that, the end of each sentence counted as silence, and the
    // microphone took the assistant's last words for the user's.
    @Volatile private var writtenTotal = 0L
    private fun unplayed(): Long = track?.let { t -> runCatching { writtenTotal - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) }.getOrDefault(0L) } ?: 0L
    private val speaking: Boolean get() {
        if (queuedFrames > playedFrames + 240) return true
        if (unplayed() > 480) { lastPlayedAt = System.currentTimeMillis(); return true }        // more than 20 ms still to come out
        return System.currentTimeMillis() - lastPlayedAt < 600
    }
    /** When it last made a sound (for telling its own voice from the user's shortly afterwards). */
    private val spokeRecently get() = speaking || System.currentTimeMillis() - lastPlayedAt < 2500

    fun start(apiKey: String, model: String, voice: String, systemPrompt: String, functions: JSONArray, listen: Boolean = true) {
        set(FaceState.Connecting)
        liveModel = model; instructions = systemPrompt
        val req = Request.Builder().url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent").header("x-goog-api-key", apiKey).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setup = JSONObject()
                    .put("model", if (model.startsWith("models/")) model else "models/$model")
                    .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put("languageCode", languageCode()).put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                    // Live bills the whole context on every turn: keep it bounded (old turns and frames slide out).
                    .put("contextWindowCompression", JSONObject().put("triggerTokens", 24000).put("slidingWindow", JSONObject().put("targetTokens", 12000)))
                    .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)))
                    .put("inputAudioTranscription", hints).put("outputAudioTranscription", JSONObject())
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", functions)).put(JSONObject().put("googleSearch", JSONObject())))
                // Long conversations: Live trims its own context once it passes a size, keeping the instructions and the
                // newest turns (otherwise every turn re-bills everything said so far).
                if (context.autom8.db.get("settings", "assistant.liveCompression") != false)
                    setup.put("contextWindowCompression", JSONObject().put("triggerTokens", 24000).put("slidingWindow", JSONObject().put("targetTokens", 12000)))
                setupAt = System.currentTimeMillis()
                webSocket.send(JSONObject().put("setup", setup).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closed.get()) return
                val body = runCatching { response?.body?.string() }.getOrNull().orEmpty()
                listener.onError(friendly(t.message ?: "connection failed", response?.code, body)); close()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                // If this Live model turned the session down because of the trimming option, don't send it again.
                if (!closed.get() && code != 1000 && System.currentTimeMillis() - setupAt < 4000 && Regex("(?i)contextWindowCompression|sliding|unknown name|invalid json|invalid argument").containsMatchIn(reason))
                    context.autom8.db.set("settings", "assistant.liveCompression", false)
                // The same for the hearing hints, should this Live model not take them.
                if (!closed.get() && code != 1000 && System.currentTimeMillis() - setupAt < 4000 && Regex("(?i)languageCodes|customVocabulary|transcription|unknown name|invalid json|invalid argument").containsMatchIn(reason))
                    context.autom8.db.set("settings", "assistant.liveHints", false)
                if (!closed.get() && code != 1000) listener.onError(friendly(reason, code, ""))
                close()
            }
        })
        startPlayback()
        if (listen) startMic()
        mainHandler.postDelayed(watchdog, 2000)
    }

    /** The phone's language (e.g. en-GB), so Live hears and answers in it instead of guessing from the sound. */
    @Volatile private var setupAt = 0L
    private fun languageCode() = java.util.Locale.getDefault().let { l -> if (l.country.isNotEmpty()) "${l.language}-${l.country}" else l.language }

    private fun friendly(msg: String, code: Int?, body: String): String = when {
        code == 401 || code == 403 || body.contains("API key", true) -> "Gemini rejected the API key. Check the Gemini profile in Settings → AI models."
        code == 429 || msg.contains("quota", true) || msg.contains("exhausted", true) -> "Gemini's limit for live voice is used up for now. Switch the assistant to on-device in Settings → Assistant."
        msg.contains("Unable to resolve host") || msg.contains("timeout", true) || msg.contains("failed to connect", true) -> "No connection to Gemini."
        else -> "Gemini Live: ${msg.take(200)}"
    }

    // Never stuck on "Thinking": with no reply, tool or audio for 12 s, go back to listening.
    @Volatile private var lastActivity = System.currentTimeMillis()
    private val busyTools = java.util.concurrent.atomic.AtomicInteger(0)
    private val watchdog = object : Runnable {
        override fun run() {
            if (closed.get()) return
            if (state == FaceState.Thinking && !speaking && !replying && !recognizing && !muted && busyTools.get() == 0 && System.currentTimeMillis() - lastActivity > 12_000) {
                Log.i(TAG, "thinking with nothing happening: back to listening"); set(FaceState.Listening)
            }
            mainHandler.postDelayed(this, 2000)
        }
    }
    private fun handle(text: String) {
        lastActivity = System.currentTimeMillis()
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (o.has("usageMetadata") && (o.has("serverContent") || o.has("toolCall"))) recordUsage(o.getJSONObject("usageMetadata"))
        when {
            o.has("setupComplete") -> { ready.set(true); set(if (muted) FaceState.Thinking else FaceState.Listening); early.toList().also { early.clear() }.forEach { sendText(it) } }
            o.has("toolCall") -> {
                val calls = o.getJSONObject("toolCall").getJSONArray("functionCalls").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                val real = calls.filter { it.getString("name") != "express" }
                if (real.isNotEmpty()) set(FaceState.Thinking)
                // Everything asked for together is answered together, in ONE message. Measured on the live voice: when the
                // face tool's answer and a real tool's answer go back separately, it speaks once for each ("I've turned it
                // off." … "Done, that's off for you."). One message back, one reply.
                val answers = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
                fun answer(c: JSONObject, result: String, silent: Boolean) { val response = JSONObject().put("result", result.take(8000)); if (silent) response.put("scheduling", "SILENT")
                    answers += JSONObject().put("id", c.optString("id")).put("name", c.getString("name")).put("response", response) }
                fun sendAll() = send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray(answers.toList()))))
                // The face: shown at once; its answer waits for the real tools' answers if there are any.
                calls.filter { it.getString("name") == "express" }.forEach { c -> runCatching { listener.onToolCall("express", c.optJSONObject("args") ?: JSONObject()) }; answer(c, "ok", silent = true) }
                if (real.isEmpty()) sendAll()
                else { val left = java.util.concurrent.atomic.AtomicInteger(real.size)
                    for (c in real) tools.execute { busyTools.incrementAndGet(); try {
                        val result = try { listener.onToolCall(c.getString("name"), c.optJSONObject("args") ?: JSONObject()) } catch (e: Exception) { "Error: ${e.message}" }
                        answer(c, result, silent = false)
                    } finally { busyTools.decrementAndGet(); if (left.decrementAndGet() == 0) sendAll() } } }
            }
            o.has("serverContent") -> {
                val sc = o.getJSONObject("serverContent")
                sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { userBuffer.append(it); listener.onUserText(userBuffer.toString().trim(), false) }
                if (sc.has("modelTurn") || sc.has("outputTranscription")) replying = true
                sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let {
                    if (dropAudio) return@let
                    if (userBuffer.isNotEmpty()) { listener.onUserText(userBuffer.toString().trim(), true); userBuffer = StringBuilder() }
                    if (tail.cutAt >= 0) return@let                      // the disclaimer it was about to say: neither spoken nor shown
                    assistantBuffer.append(it)
                    tail.words(assistantBuffer.toString())?.let { keep -> android.util.Log.i("Autom8Live", "a stock disclaimer was cut off the end of the reply"); assistantBuffer = StringBuilder(keep) }
                    listener.onAssistantText(assistantBuffer.toString().trim())
                }
                sc.optJSONObject("groundingMetadata")?.let { g ->
                    val q = g.optJSONArray("webSearchQueries")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                    val src = g.optJSONArray("groundingChunks")?.let { a -> (0 until a.length()).mapNotNull { a.getJSONObject(it).optJSONObject("web")?.let { w -> w.optString("title") to w.optString("uri") } } }.orEmpty()
                    if (q.isNotEmpty() || src.isNotEmpty()) listener.onSearch(q, src)
                }
                sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                    for (i in 0 until parts.length()) parts.getJSONObject(i).optJSONObject("inlineData")?.let { d ->
                        if (!dropAudio && d.optString("mimeType").startsWith("audio")) enqueue(Base64.decode(d.getString("data"), Base64.DEFAULT))
                    }
                }
                // The server stopped the old reply (we barged in): what comes next is the new one.
                if (sc.optBoolean("interrupted")) { stopPlayback(); dropAudio = false; assistantBuffer = StringBuilder(); tail.reset() }
                if (sc.optBoolean("turnComplete")) {
                    if (userBuffer.isNotEmpty()) transcript += Msg("user", userBuffer.toString().trim())
                    if (assistantBuffer.isNotEmpty()) transcript += Msg("assistant", assistantBuffer.toString().trim())
                    if (userBuffer.isNotEmpty()) { listener.onUserText(userBuffer.toString().trim(), true); userBuffer = StringBuilder() }
                    if (assistantBuffer.isNotEmpty()) lastSaid = assistantBuffer.toString()
                    assistantBuffer = StringBuilder(); dropAudio = false; replying = false
                    // The cut stays in force until what's queued has been passed, then the next reply starts clean.
                    if (tail.cutAt < 0 || playedFrames >= queuedFrames) tail.reset() else tailDone = true
                    listener.onTurnComplete()
                    if (!speaking && state == FaceState.Thinking) set(if (muted) FaceState.Thinking else FaceState.Listening)
                }
            }
            o.has("usageMetadata") && !o.has("serverContent") && !o.has("toolCall") -> recordUsage(o.getJSONObject("usageMetadata"))
            o.has("goAway") -> Log.i(TAG, "server will close soon: ${o.optJSONObject("goAway")}")
        }
    }

    /** Live reports tokens per turn; charge them to the assistant (Settings → Insights shows it). */
    private fun recordUsage(u: JSONObject) = runCatching {
        dev.autom8.ai.Spend.record(context, null, "gemini", liveModel, u.optLong("promptTokenCount"), u.optLong("responseTokenCount") + u.optLong("thoughtsTokenCount"))
    }
    private var liveModel = "gemini-live"

    private fun send(o: JSONObject) { if (!closed.get()) ws?.send(o.toString()) }

    // Typed messages don't need Live (it answers in audio, the priciest part): Gemini Flash-Lite answers in text with
    // the same tools and search, and the exchange is added to Live's context (without a reply) so speaking next
    // carries on from it.
    private val transcript = java.util.Collections.synchronizedList(ArrayList<Msg>())
    private var instructions = ""
    @Volatile private var lastFrame: ByteArray? = null
    // Typed messages go to Live as a turn of text; it answers in its voice like any other.
    override fun sendTyped(text: String) { transcript += Msg("user", text); sendText(text) }

    private val early = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun sendText(text: String) {
        if (!ready.get()) { early += text; return }   // sent once Live is set up
        stopPlayback()
        flushFrame(true)
        send(JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text))))).put("turnComplete", true)))
        set(FaceState.Thinking)
    }

    /** A frame of the shared screen or camera, or a single picture. */
    override fun sendImage(jpeg: ByteArray) = send(JSONObject().put("realtimeInput", JSONObject().put("video", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))))

    // Screen / camera frames cost tokens whenever they're sent, but Gemini only uses them when it answers. So they're
    // held back while nobody is talking: the latest one goes out as the user starts speaking, then at most one every
    // 1.5 s while they talk, and a picture that hasn't changed isn't sent again.
    @Volatile private var pendingFrame: ByteArray? = null
    private var lastFrameHash = 0
    private var lastFrameAt = 0L
    override fun sendFrame(jpeg: ByteArray) { pendingFrame = jpeg; if (userTalking) flushFrame(false) }
    @Synchronized private fun flushFrame(force: Boolean) {
        val f = pendingFrame ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastFrameAt < 1500) return
        pendingFrame = null
        val h = f.contentHashCode()
        if (h == lastFrameHash && now - lastFrameAt < 60_000) return
        lastFrameHash = h; lastFrameAt = now; lastFrame = f
        sendImage(f)
    }

    /** Stops the reply now; the rest of it is dropped. */
    override fun interrupt() { stopPlayback(); set(if (muted) FaceState.Thinking else FaceState.Listening) }
    override fun finishTurn() = capture?.finish() == true

    override fun setMuted(m: Boolean) {
        muted = m
        if (m && userTalking) { userTalking = false; send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject()))) }
        if (!speaking) set(if (m) FaceState.Thinking else FaceState.Listening)
    }

    // ------------------------------------------------------------ microphone (VoiceCapture: echo-cancelled, local turn-taking)
    private var capture: VoiceCapture? = null
    private val held = ArrayList<ByteArray>()
    private var heldFrames = 0
    private var gated = false

    private fun startMic() {
        if (phoneHearing) { startPhoneMic(); return }
        capture = VoiceCapture(context, speaking = { speaking }, muted = { muted || !ready.get() }, onLevel = { listener.onLevel(it) },
            // A turn only starts (and costs anything) once there's been ~240 ms of speech: clicks, bumps and short
            // noises are dropped here instead of becoming a billed turn that Gemini answers.
            onStart = { pre, over ->
                if (over) {
                    // Talking over it: stop at once and tell Gemini now (a quick "stop" or "wait" must count).
                    stopPlayback()
                    synchronized(held) { held.clear(); gated = false }
                    userTalking = true
                    send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject())))
                    flushFrame(true)
                    pre.forEach { sendAudio(it) }
                } else synchronized(held) { held.clear(); held.addAll(pre); heldFrames = 0; gated = true }
                set(FaceState.Hearing)
            },
            onAudio = { chunk ->
                val open = synchronized(held) {
                    if (!gated) return@synchronized null
                    held.add(chunk); heldFrames++
                    if (heldFrames < 12) emptyList() else { gated = false; held.toList().also { held.clear() } }
                }
                when {
                    open == null -> sendAudio(chunk)
                    open.isNotEmpty() -> {
                        userTalking = true
                        send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject())))
                        flushFrame(true)
                        open.forEach { sendAudio(it) }
                    }
                }
            },
            onEnd = {
                val wasGated = synchronized(held) { val g = gated; gated = false; held.clear(); g }
                if (wasGated) { if (!speaking) set(if (muted) FaceState.Thinking else FaceState.Listening) }
                else if (userTalking) { userTalking = false; send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject()))); set(FaceState.Thinking) }
            },
            onError = { listener.onError(it) }, reference = { playbackLevel() }).also { it.start() }
    }

    // ------------------------------------------------------------ hearing with the phone (Settings → Assistant → Live hears with)
    // The phone's own recogniser turns speech into text and only the words go to Live (it still answers in its voice).
    // Audio input is ~25 tokens a second and stays in the context that every turn is billed for, so this is far
    // cheaper; and noise that isn't words never reaches Gemini. Talking over it: the voice ducks at once and only stops
    // when the recogniser hears real words that aren't its own echo. If the recogniser breaks, the audio goes instead.
    private val phoneHearing = context.autom8.db.get("settings", "assistant.liveHearing") != "gemini" && android.os.Build.VERSION.SDK_INT >= 33
    private val speech by lazy { PhoneSpeech(context) }
    private var heardAudio = java.io.ByteArrayOutputStream()
    @Volatile private var recognizing = false
    @Volatile private var barge = false            // started over the assistant, not yet confirmed as words
    @Volatile private var lastSaid = ""            // what the assistant said most recently (to recognise its echo)

    private fun duck(on: Boolean) { runCatching { track?.setVolume(if (on) 0.25f else 1f) } }

    /**
     * Whether what was "heard" is the assistant's own voice coming back through the microphone. The recogniser mishears
     * an echo ("crash" as "crush", half a sentence missing), so words count as its own when they match, or nearly match,
     * something it has just said or is saying; half of them matching is enough. A real interruption ("stop", "no, wait",
     * a new question) shares few words with what it's saying.
     */
    private fun isEcho(text: String): Boolean {
        fun words(t: String) = t.lowercase().replace(Regex("[^\\p{L}0-9' ]"), " ").split(' ').filter { it.length > 1 }
        val said = words(lastSaid + " " + assistantBuffer).takeLast(90)
        val heard = words(text)
        if (heard.isEmpty() || said.isEmpty()) return false
        val exact = said.toSet()
        fun near(w: String) = w.length >= 4 && said.any { o -> kotlin.math.abs(o.length - w.length) <= 2 && o.take(2) == w.take(2) && w.zip(o).count { (a, b) -> a == b } >= minOf(w.length, o.length) - 2 }
        val mine = heard.count { it in exact || near(it) }
        return mine >= heard.size * 0.5
    }
    /**
     * Whether words heard over its reply are someone cutting in: a short "stop", "wait", "no"…, or at least three words
     * that aren't its own. Fewer words could still be its echo arriving ahead of the text of what it is saying.
     */
    private fun interrupts(text: String): Boolean {
        val w = text.lowercase().replace(Regex("[^\\p{L}0-9' ]"), " ").split(' ').filter { it.isNotBlank() }
        if (w.isNotEmpty() && w.size <= 3 && w.any { it in STOP_WORDS }) return true
        return w.size >= 3 && !isEcho(text)
    }
    @Volatile private var heardNearSpeech = false       // this utterance began while it was speaking, or just after

    private fun startPhoneMic() {
        capture = VoiceCapture(context, speaking = { speaking }, muted = { muted || !ready.get() }, onLevel = { listener.onLevel(it) },
            onStart = { pre, over ->
                joinHold()   // still talking: don't send the first half of the sentence yet
                heardAudio = java.io.ByteArrayOutputStream().also { b -> pre.forEach { b.write(it) } }
                barge = over
                // Its own last words can arrive just after it stops: anything that starts then is checked against what it said.
                heardNearSpeech = over || spokeRecently
                if (over) duck(true) else set(FaceState.Hearing)
                recognizing = true
                speech.begin(pre,
                    onPartial = { t -> if (barge && interrupts(t)) { barge = false; stopPlayback(); duck(false); set(FaceState.Hearing) }
                        if (!barge) listener.onUserText(t, false) },
                    onDone = { text, failed -> recognizing = false; heardPhone(text, failed) })
            },
            onAudio = { chunk -> if (heardAudio.size() < 16000 * 2 * 30) heardAudio.write(chunk); speech.write(chunk) },
            // Thinking only while the recogniser still has the words (it often finishes before this fires).
            onEnd = { speech.end(); if (!barge && recognizing) set(FaceState.Thinking) },
            onError = { listener.onError(it) }, reference = { playbackLevel() }).also { it.start() }
    }

    private fun heardPhone(text: String?, failed: Boolean, rechecked: Boolean = false) {
        val wasBarge = barge; barge = false
        // Heard while it was talking (or just after) and not matching its words yet: the text of what it said can lag
        // behind its voice, so look again shortly before taking it as the user's.
        if (!rechecked && text != null && (wasBarge || heardNearSpeech) && !isEcho(text) && !interruptsShort(text)) {
            mainHandler.postDelayed({ barge = wasBarge; heardPhone(text, failed, true) }, 800); return
        }
        val own = text != null && (wasBarge || heardNearSpeech) && isEcho(text)
        if (own) Log.i(TAG, "ignored its own voice: “${text?.take(80)}”")
        when {
            text != null && !own -> {
                if (wasBarge || speaking) stopPlayback()
                duck(false)
                // A pause mid-sentence splits it into two pieces: join them, and only send once they've stopped.
                synchronized(join) { if (join.isNotEmpty()) join.append(' '); join.append(text) }
                listener.onUserText(synchronized(join) { join.toString() }, false)
                joinLater()
            }
            failed && heardAudio.size() > 16000 * 2 / 2 -> {
                // The recogniser broke: let Gemini hear it after all.
                duck(false); if (wasBarge) stopPlayback()
                val pcm = heardAudio.toByteArray()
                send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject())))
                var off = 0; while (off < pcm.size) { val e = minOf(pcm.size, off + 3200); sendAudio(pcm.copyOfRange(off, e)); off = e }
                send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject())))
                set(FaceState.Thinking)
            }
            else -> { duck(false); if (synchronized(join) { join.isNotEmpty() }) joinLater() else if (!speaking) set(if (muted) FaceState.Thinking else FaceState.Listening) }   // noise or its own echo
        }
    }

    private fun interruptsShort(text: String) = text.lowercase().replace(Regex("[^\\p{L}0-9' ]"), " ").split(' ').filter { it.isNotBlank() }.let { w -> w.isNotEmpty() && w.size <= 3 && w.any { it in STOP_WORDS } }
    private val join = StringBuilder()
    private val joinTask = Runnable { sendHeard() }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var lastSent = ""; @Volatile private var lastSentAt = 0L
    private fun joinLater() { mainHandler.removeCallbacks(joinTask); mainHandler.postDelayed(joinTask, 600) }
    private fun joinHold() { mainHandler.removeCallbacks(joinTask) }
    private fun sendHeard() {
        val text = synchronized(join) { join.toString().trim().also { join.setLength(0) } }
        if (text.isEmpty()) return
        // The same words twice in a row (the recogniser repeating itself) only count once.
        if (text.equals(lastSent, true) && System.currentTimeMillis() - lastSentAt < 8000) return
        lastSent = text; lastSentAt = System.currentTimeMillis()
        listener.onUserText(text, true)
        transcript += Msg("user", text)
        flushFrame(true)
        // A new client turn also stops whatever Live was still saying.
        send(JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text))))).put("turnComplete", true)))
        set(FaceState.Thinking)
    }

    // Loudness of what was just written to the speaker (40 ms pieces), so the mic can tell the echo from the user.
    private val playedLevels = java.util.ArrayDeque<Pair<Long, Double>>()
    private fun notePlayed(rms: Double) = synchronized(playedLevels) {
        val now = System.currentTimeMillis(); playedLevels.addLast(now to rms)
        while (playedLevels.isNotEmpty() && now - playedLevels.first.first > 600) playedLevels.removeFirst()
    }
    /** Loudest piece of the last ~350 ms (covers the speaker's delay). */
    private fun playbackLevel(): Double = synchronized(playedLevels) {
        val now = System.currentTimeMillis(); playedLevels.filter { now - it.first < 350 }.maxOfOrNull { it.second } ?: 0.0
    }

    private fun sendAudio(pcm: ByteArray) = send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000").put("data", Base64.encodeToString(pcm, Base64.NO_WRAP)))))

    /** Test hook: feeds 16 kHz PCM as one spoken turn, as the mic would. */
    fun speak(pcm16k: ByteArray) {
        send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject())))
        var off = 0; while (off < pcm16k.size) { val e = minOf(pcm16k.size, off + 3200); sendAudio(pcm16k.copyOfRange(off, e)); off = e }
        sendAudio(ByteArray(16000))
        send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject())))
        set(FaceState.Thinking)
    }

    // ------------------------------------------------------------ playback

    private fun startPlayback() {
        val rate = 24000
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2).build()
        track = t; t.play()
        // Writes in small pieces so "what has been played" is known closely: that's what turn-taking keys on.
        Thread({
            val piece = 960 * 2     // 40 ms
            while (!closed.get()) {
                val pcm = playQueue.poll(100, TimeUnit.MILLISECONDS)
                if (pcm == null) {
                    if (state == FaceState.Speaking && !speaking) set(if (muted) FaceState.Thinking else FaceState.Listening)
                    continue
                }
                var off = 0
                while (off < pcm.size && !closed.get() && !dropAudio) {
                    // Past the cut: the rest of this reply is thrown away unheard.
                    val cut = tail.cutAt
                    if (cut >= 0 && playedFrames >= cut) { playedFrames += (pcm.size - off) / 2; off = pcm.size
                        if (tailDone && playedFrames >= queuedFrames) { tailDone = false; tail.reset() }; break }
                    val len = minOf(piece, pcm.size - off).let { l -> if (cut >= 0) minOf(l.toLong(), ((cut - playedFrames) * 2).coerceAtLeast(2)).toInt() else l }
                    var sum = 0.0
                    for (i in off until off + len - 1 step 2) { val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort() / 32768.0; sum += s * s }
                    val level = sqrt(sum / (len / 2)); notePlayed(level)
                    listener.onOutputLevel((level * 4).toFloat().coerceIn(0f, 1f))
                    val w = t.write(pcm, off, len)
                    if (w <= 0) break
                    off += w; playedFrames += w / 2; writtenTotal += w / 2; lastPlayedAt = System.currentTimeMillis()
                }
            }
        }, "assistant-playback").start()
    }

    private fun enqueue(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        if (tailDone && playedFrames >= queuedFrames) { tailDone = false; tail.reset() }          // sound for a new reply, the old one fully passed: its cut is finished with
        tail.sound(pcm)
        queuedFrames += pcm.size / 2
        playQueue.offer(pcm)
        if (state != FaceState.Speaking && !userTalking) set(FaceState.Speaking)
    }

    private fun stopPlayback() {
        if (replying) dropAudio = true
        playQueue.clear(); tail.reset(); tailDone = false
        track?.let { t -> runCatching { t.pause(); t.flush(); writtenTotal = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL; t.play() } }
        playedFrames = queuedFrames
        listener.onOutputLevel(0f)
    }

    override fun close() {
        if (phoneHearing) runCatching { speech.cancel() }
        if (!closed.compareAndSet(false, true)) return
        runCatching { ws?.close(1000, null) }
        playQueue.clear()
        runCatching { track?.stop(); track?.release() }; track = null
        capture?.stop()
        tools.shutdown()
        state = FaceState.Closed; listener.onState(FaceState.Closed)
    }

    companion object {
        const val TAG = "Autom8Live"
        private val STOP_WORDS = setOf("stop", "wait", "no", "pause", "hold", "enough", "cancel", "quiet", "shush", "shut")
    }
}
