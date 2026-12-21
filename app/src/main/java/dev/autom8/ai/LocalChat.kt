package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * On-device conversational model (llama.cpp). Backends are loaded from the app's native library directory:
 * the CPU variant matching the processor, and a GPU backend when the build includes one. No AICore dependency,
 * so it works from background workers.
 */
object LocalChat {
    init { System.loadLibrary("autom8_ai") }
    private external fun nativeChat(path: String, prompt: ByteArray, maxTokens: Int, temperature: Float, timeout: Long, request: Long, accelerator: Int, threads: Int, libDir: String, grammar: ByteArray?): ByteArray
    private external fun nativeCancel(request: Long)
    private external fun nativeDevices(libDir: String): String
    private external fun nativeStats(): String
    private external fun nativeReset()
    private external fun nativeTemplate(path: String, roles: Array<ByteArray>, contents: Array<ByteArray>, accelerator: Int, threads: Int, libDir: String): ByteArray
    private val lock = ReentrantLock(); private val ids = AtomicLong()

    /** Backend used by the most recent completed request, e.g. "GPU · Adreno …" or "CPU · 6 threads · DOTPROD …". */
    @Volatile var lastBackend: String? = null; private set

    data class Stats(val backend: String, val promptTokens: Int, val promptMs: Double, val genTokens: Int, val genMs: Double) {
        val promptRate get() = if (promptMs > 0) promptTokens * 1000 / promptMs else 0.0
        val genRate get() = if (genMs > 0) genTokens * 1000 / genMs else 0.0
    }

    private fun libDir(context: Context) = context.applicationInfo.nativeLibraryDir
    private fun accelerator(context: Context) = when (context.autom8.db.get("settings", "aiAccelerator") as? String) { "gpu" -> 1; "cpu" -> 2; else -> 0 }

    /** Big cores only: mixing little cores into llama.cpp's thread pool slows every step down to their pace. */
    fun threads(): Int {
        val freqs = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i -> runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull() }
        val top = freqs.maxOrNull() ?: return 4
        return freqs.count { it >= top * 0.6 }.coerceIn(2, 8)
    }

    /** Compute devices visible to the model, e.g. ["CPU · DOTPROD MATMUL_INT8 …", "GPU · Adreno (TM) 840"]. */
    fun devices(context: Context): List<String> = nativeDevices(libDir(context)).lines().filter { it.isNotBlank() }.mapNotNull { line ->
        val (name, description, type) = line.split('\t').let { Triple(it.getOrElse(0) { "" }, it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
        when (type) { "gpu" -> "GPU · $description"; "accel" -> "Accelerator · $description"; "cpu" -> null; "info" -> "CPU · $description"; else -> "$name · $description" }
    }.ifEmpty { listOf("CPU") }

    fun reset() { if (lock.tryLock()) try { nativeReset(); loaded = null } finally { lock.unlock() } }
    /** The bundle in memory now (null when none is). */
    @Volatile var loaded: String? = null; private set
    /** True while a request is running or waiting. */
    fun busy() = lock.isLocked

    /** Special-token look-alikes in message text become plain text, so a message can't end its own turn or start a new one. */
    private val SPECIAL = Regex("<\\|[^<>|\\s]{1,40}\\|>|<\\|turn>|<turn\\|>|<(?:start|end)_of_turn>|<\\|(?:start|end)_header_id\\|>|\\[/?INST]")
    private fun clean(s: String) = SPECIAL.replace(s) { "[" + it.value.trim('<', '>', '|', '[', ']') + "]" }

    /**
     * The conversation in the model's own chat format: Gemma 4's turn format, otherwise llama.cpp's formatter for the
     * model's embedded template (ChatML, Llama 3, Phi, Granite, Gemma 3, Mistral …), otherwise ChatML. Models with a
     * thinking mode (Qwen 3.5) get an empty thinking block so they answer directly.
     */
    private fun format(path: String, messages: List<Map<String, String>>, accel: Int, threads: Int, libDir: String): String {
        val msgs = messages.map { (it["role"] ?: "user") to clean(it["content"].orEmpty()) }
        val raw = nativeTemplate(path, msgs.map { it.first.toByteArray() }.toTypedArray(), msgs.map { it.second.toByteArray() }.toTypedArray(), accel, threads, libDir).toString(Charsets.UTF_8)
        val template = raw.substringBefore('\u001e'); val formatted = raw.substringAfter('\u001e', "")
        if (template.contains("<|turn>")) return buildString {
            for ((role, content) in msgs) { append("<|turn>"); append(if (role == "assistant") "model" else role); append('\n'); append(content.trim()); append("<turn|>\n") }
            append("<|turn>model\n")
        }
        val text = formatted.ifEmpty {
            buildString { for ((role, content) in msgs) { append("<|im_start|>"); append(role); append('\n'); append(content); append("<|im_end|>\n") }; append("<|im_start|>assistant\n") }
        }
        return if (template.contains("enable_thinking") && template.contains("<think>") && text.endsWith("<|im_start|>assistant\n")) text + "<think>\n\n</think>\n\n" else text
    }

    /** Thinking blocks and stray end-of-turn markers are not part of the reply. */
    private fun tidy(reply: String) = reply.replace(Regex("(?s)<think>.*?</think>"), "").replace(Regex("(?s)^.*</think>"), "")
        .replace(Regex("(?s)<\\|channel>thought.*?<channel\\|>"), "").substringBefore("<turn|>").substringBefore("<|im_end|>").substringBefore("<|eot_id|>").substringBefore("<|end|>").trim()

    /** grammar: optional GBNF (rule "root") the reply must follow. */
    fun chat(context: Context, messages: List<Map<String, String>>, maxTokens: Int, temperature: Double, cancelled: () -> Boolean, deadline: Long, bundle: String = "chat", grammar: String? = null): String {
        val model = LocalModels.byBundle(context, bundle)
        check(ModelFiles.ready(context, bundle)) { "Download ${model?.title ?: "the local chat model"} in Settings → AI models" }
        while (!lock.tryLock(50, TimeUnit.MILLISECONDS)) check(!cancelled() && System.nanoTime() < deadline) { "AI request cancelled or timed out while queued" }
        val id = ids.incrementAndGet(); val watchdog = Executors.newSingleThreadScheduledExecutor()
        val task = watchdog.scheduleWithFixedDelay({ if (cancelled() || System.nanoTime() >= deadline) nativeCancel(id) }, 50, 50, TimeUnit.MILLISECONDS)
        try {
            val path = LocalModels.file(context, bundle).absolutePath
            val prompt = format(path, messages, accelerator(context), threads(), libDir(context))
            val reply = tidy(nativeChat(path, prompt.toByteArray(Charsets.UTF_8), maxTokens, temperature.toFloat(),
                ((deadline - System.nanoTime()) / 1000000).coerceAtLeast(1), id, accelerator(context), threads(), libDir(context), grammar?.toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8))
            lastBackend = stats().backend; loaded = bundle
            check(reply.isNotBlank()) { "Local model returned no reply" }
            return reply
        } finally { task.cancel(false); watchdog.shutdownNow(); lock.unlock(); unloadLater() }
    }

    /** The model leaves memory a few minutes after its last request, so it doesn't hold RAM or wake the CPU between uses. */
    private val idle = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "autom8-ai-idle").apply { isDaemon = true } }
    @Volatile private var unload: java.util.concurrent.ScheduledFuture<*>? = null
    private fun unloadLater() { unload?.cancel(false); unload = idle.schedule({ reset() }, 3, TimeUnit.MINUTES) }

    fun stats(): Stats = nativeStats().split('\t').let { Stats(it.getOrElse(0) { "" }, it.getOrElse(1) { "0" }.toInt(), it.getOrElse(2) { "0" }.toDouble(), it.getOrElse(3) { "0" }.toInt(), it.getOrElse(4) { "0" }.toDouble()) }

    /** Measures prompt processing and generation speed with the current compute preference. */
    fun benchmark(context: Context, bundle: String = "chat"): String {
        val filler = (1..40).joinToString(" ") { "Automation step $it checks the battery, the network and the time before sending a short notification." }
        chat(context, listOf(mapOf("role" to "user", "content" to "Say OK.")), 4, 0.0, { false }, System.nanoTime() + 120_000_000_000L, bundle) // warm-up and model load
        chat(context, listOf(mapOf("role" to "system", "content" to "Summarise briefly."), mapOf("role" to "user", "content" to filler)), 64, 0.0, { false }, System.nanoTime() + 180_000_000_000L, bundle)
        val s = stats()
        return "%s\nPrompt %.0f tok/s · Generate %.1f tok/s".format(s.backend, s.promptRate, s.genRate)
    }
}
