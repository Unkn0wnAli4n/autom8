package dev.autom8.ai

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object NeedleEngine {
    init { System.loadLibrary("autom8_ai") }
    private external fun nativeInit(path: String, schemas: String): Int
    private external fun nativeComplete(prompt: ByteArray): ByteArray
    private external fun nativePrefix(system: String, schemas: String): Int
    private external fun nativeEmbed(text: ByteArray): FloatArray?
    private var activeSystem = ""
    @Volatile var ready = false; private set
    var loadMs = 0.0; private set
    var prefixTokens = 0; private set
    private var activeSchemas = ""
    private const val HASH = "c9d915eca282ed42d1a09b143b592adb4cc6744ffe2d294adf5cfc5548170c38"

    @Synchronized fun initialize(context: Context, schemas: String = "[]") {
        if (ready) {
            if (activeSchemas != schemas) { prefixTokens = nativeInit("", schemas); activeSchemas = schemas; activeSystem = "" }
            return
        }
        val start = SystemClock.elapsedRealtimeNanos()
        val model = File(context.filesDir, "needle3.cact")
        if (!model.exists()) {
            val temp = File(context.filesDir, "needle3.cact.tmp")
            context.assets.open("needle3.cact").use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.renameTo(model)) { "Cannot install model in app-private storage" }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) { val n = stream.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == HASH) { "Model hash mismatch" }
        prefixTokens = nativeInit(model.absolutePath, schemas)
        activeSchemas = schemas
        loadMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
        ready = true
    }

    /**
     * One request. [schemas] are the tools on offer (five or fewer works best); [system] is the situation as plain facts
     * ("screen: Settings; app: WhatsApp"): Needle reads facts there, not instructions.
     */
    @Synchronized fun complete(context: Context, prompt: String, schemas: String = "[]", system: String = ""): JSONObject {
        require(prompt.length in 1..1024 && '\u0000' !in prompt) { "Invalid request length or NUL" }
        val encoded = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(prompt))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        initialize(context, schemas)
        if (system != activeSystem || schemas != activeSchemas) { prefixTokens = nativePrefix(system, schemas); activeSystem = system; activeSchemas = schemas }
        val start = SystemClock.elapsedRealtimeNanos()
        val raw = JSONObject(nativeComplete(bytes).toString(Charsets.UTF_8))
        val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
        check(elapsed <= 15_000) { "Inference deadline exceeded; no action executed" }
        return JSONObject().put("model", raw).put("inference_ms", elapsed)
    }

    /** A sentence vector for [text], normalised to length 1 (so a dot product is the cosine similarity). */
    @Synchronized fun embed(context: Context, text: String): FloatArray {
        require(text.isNotBlank() && text.length <= 1000)
        initialize(context, activeSchemas.ifEmpty { "[]" })
        val v = nativeEmbed(text.toByteArray(Charsets.UTF_8)) ?: error("Needle returned no embedding")
        var n = 0.0; for (x in v) n += x * x
        val len = Math.sqrt(n).toFloat().coerceAtLeast(1e-9f)
        return FloatArray(v.size) { v[it] / len }
    }
}
