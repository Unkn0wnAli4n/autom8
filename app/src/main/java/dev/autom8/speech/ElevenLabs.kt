package dev.autom8.speech

import android.content.Context
import dev.autom8.autom8
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * ElevenLabs voices (your API key, Settings → Speech): streamed 24 kHz PCM, so speaking
 * starts after the first chunk instead of the whole answer. Used by tts.speak / tts.synthesize with engine = tts.Engine.ElevenLabs.
 */
object ElevenLabs {
    const val SECRET = "elevenlabs.key"
    private const val API = "https://api.elevenlabs.io/v1"
    val Models = linkedMapOf("eleven_flash_v2_5" to "Flash v2.5 (fastest, cheapest)", "eleven_turbo_v2_5" to "Turbo v2.5", "eleven_multilingual_v2" to "Multilingual v2 (richest)", "eleven_v3" to "v3 (most expressive)")

    fun key(context: Context): String? = runCatching { context.autom8.secrets.getOrNull(SECRET) }.getOrNull()?.takeIf { it.isNotBlank() }
    fun setKey(context: Context, key: String?) { if (key.isNullOrBlank()) context.autom8.secrets.delete(SECRET) else context.autom8.secrets.put(SECRET, key.trim()) }
    fun voice(context: Context) = context.autom8.db.get("settings", "elevenlabs.voice") as? String ?: "21m00Tcm4TlvDq8ikWAM"   // "Rachel", a premade voice
    fun voiceName(context: Context) = context.autom8.db.get("settings", "elevenlabs.voiceName") as? String ?: "Rachel"
    fun model(context: Context) = context.autom8.db.get("settings", "elevenlabs.model") as? String ?: "eleven_flash_v2_5"

    private fun open(context: Context, path: String, method: String = "GET"): HttpURLConnection {
        val k = key(context) ?: error("Add your ElevenLabs API key in Settings → Speech")
        return (URL("$API$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 15000; readTimeout = 60000
            setRequestProperty("xi-api-key", k); setRequestProperty("Accept", if (path.startsWith("/text-to-speech")) "audio/pcm" else "application/json")
        }
    }
    private fun failure(c: HttpURLConnection): Nothing {
        val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        val msg = runCatching { JSONObject(body).optJSONObject("detail")?.optString("message") ?: JSONObject(body).optString("detail") }.getOrNull()?.ifBlank { null } ?: body.take(200)
        error(when (c.responseCode) { 401 -> "ElevenLabs rejected the API key"; 429 -> "ElevenLabs: too many requests or out of credits"; else -> "ElevenLabs HTTP ${c.responseCode}: $msg" })
    }

    /** Your voices (premade, cloned, library): (id, name, category). */
    fun voices(context: Context): List<Triple<String, String, String>> {
        val c = open(context, "/voices")
        if (c.responseCode != 200) failure(c)
        val a = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("voices") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Triple(it.getString("voice_id"), it.optString("name"), it.optString("category")) }.sortedBy { it.second.lowercase() }
    }

    /** Streams speech as 16-bit mono PCM at 24 kHz to [onChunk] (return false to stop). */
    fun stream(context: Context, text: String, voice: String = voice(context), model: String = model(context), onChunk: (ByteArray) -> Boolean) {
        require(text.isNotBlank())
        val c = open(context, "/text-to-speech/$voice/stream?output_format=pcm_24000", "POST")
        c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(JSONObject().put("text", text.take(5000)).put("model_id", model).toString().toByteArray()) }
        if (c.responseCode != 200) failure(c)
        c.inputStream.use { input ->
            val buf = ByteArray(4800); var carry: Byte? = null
            while (true) {
                val n = input.read(buf); if (n < 0) break
                // Keep samples whole (2 bytes) across reads.
                val chunk = if (carry != null) byteArrayOf(carry!!) + buf.copyOf(n) else buf.copyOf(n)
                carry = if (chunk.size % 2 == 1) chunk.last() else null
                if (!onChunk(if (carry != null) chunk.copyOf(chunk.size - 1) else chunk)) break
            }
        }
    }

    /** The whole answer as a WAV file (for tts.synthesize / tts.speak). */
    fun toWav(context: Context, text: String, voice: String?, out: File): Double {
        val pcm = java.io.ByteArrayOutputStream()
        stream(context, text, voice?.takeIf { it.isNotBlank() } ?: voice(context)) { pcm.write(it); true }
        val data = pcm.toByteArray(); val rate = 24000
        out.outputStream().use { o ->
            fun i32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
            fun i16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
            o.write("RIFF".toByteArray()); o.write(i32(36 + data.size)); o.write("WAVEfmt ".toByteArray()); o.write(i32(16)); o.write(i16(1)); o.write(i16(1))
            o.write(i32(rate)); o.write(i32(rate * 2)); o.write(i16(2)); o.write(i16(16)); o.write("data".toByteArray()); o.write(i32(data.size)); o.write(data)
        }
        return data.size / 2.0 / rate
    }
}
