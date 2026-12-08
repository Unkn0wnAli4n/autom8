package dev.autom8.ai

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow

/**
 * Google's on-device Gemini Nano through Android AICore (ML Kit GenAI Prompt API). Private and offline, but only on
 * supported phones, and Android may refuse to run it while Autom8 isn't on screen.
 */
object GeminiNano {
    private val model by lazy { Generation.getClient() }
    enum class State(val label: String) { Available("Ready"), Downloadable("Download needed"), Downloading("Downloading"), Unavailable("Not supported on this phone") }

    fun state(): State = runBlocking {
        runCatching { withTimeout(10_000) { model.checkStatus() } }.map {
            when (it) { FeatureStatus.AVAILABLE -> State.Available; FeatureStatus.DOWNLOADABLE -> State.Downloadable; FeatureStatus.DOWNLOADING -> State.Downloading; else -> State.Unavailable }
        }.getOrDefault(State.Unavailable)
    }
    fun download(): Flow<DownloadStatus> = model.download()

    /** One reply. Earlier turns are folded into the prompt, since the Prompt API is single-turn. */
    fun chat(messages: List<Map<String, String>>, maxTokens: Int, temperature: Double, deadline: Long, images: List<AiClient.Image> = emptyList()): String = runBlocking(Dispatchers.IO) {
        check(state() == State.Available) { "Gemini Nano isn't ready. Open Settings → AI models to download it, if this phone supports it." }
        val system = messages.filter { it["role"] == "system" }.joinToString("\n\n") { it.getValue("content") }
        val turns = messages.filter { it["role"] != "system" }
        val prompt = if (turns.size == 1) turns[0].getValue("content") else turns.joinToString("\n") { (if (it["role"] == "assistant") "Assistant: " else "User: ") + it["content"] } + "\nAssistant:"
        val systemOk = system.isNotBlank() && runCatching { model.isSystemPromptAvailable() }.getOrDefault(false)
        // Nano's input is small: shorten the instructions (keeping their start and end) until everything fits.
        var sys = system
        fun body() = if (sys.isNotBlank() && !systemOk) "$sys\n\n$prompt" else prompt
        val limit = runCatching { model.getTokenLimit() }.getOrDefault(4000)
        repeat(6) {
            val n = runCatching { model.countTokens(if (systemOk && sys.isNotBlank()) generateContentRequest(SystemInstruction(sys), TextPart(body())) {} else generateContentRequest(TextPart(body())) {}).totalTokens }.getOrDefault(0)
            if (n == 0 || n + minOf(maxTokens, 256) <= limit || sys.length < 400) return@repeat
            val keep = (sys.length * 0.65).toInt(); sys = sys.take(keep * 2 / 3) + "\n…\n" + sys.takeLast(keep / 3)
        }
        val text = TextPart(body())
        val config: GenerateContentRequest.Builder.() -> Unit = { this.temperature = temperature.toFloat().coerceIn(0f, 1f); maxOutputTokens = maxTokens.coerceIn(1, 256) }
        val image = images.firstOrNull()?.let { ImagePart(it.bytes) }
        val request = when {
            systemOk && image != null -> generateContentRequest(SystemInstruction(sys), image, text, config)
            systemOk -> generateContentRequest(SystemInstruction(sys), text, config)
            image != null -> generateContentRequest(image, text, config)
            else -> generateContentRequest(text, config)
        }
        val millis = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1000)
        val tPrep = System.nanoTime()
        val response = try { withTimeout(millis) { model.generateContent(request) } }
            catch (e: com.google.mlkit.genai.common.GenAiException) { throw IllegalStateException("Gemini Nano: ${e.message ?: "error ${e.errorCode}"}", e) }
        android.util.Log.i("Autom8Nano", "generate ${(System.nanoTime() - tPrep) / 1_000_000} ms, prompt ${body().length} chars, system ${sys.length} chars")
        response.candidates.firstOrNull()?.text?.trim().orEmpty().also { check(it.isNotBlank()) { "Gemini Nano returned no text" } }
    }
}
