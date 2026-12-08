package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8

/** On-device models: Gemini Nano (Android AICore, no download, runs on the phone's AI chip) or a downloaded GGUF model. */
object OnDevice {
    const val NANO = "gemini-nano"
    fun nanoAvailable(context: Context) = context.autom8.db.get("settings", "geminiNano") == "Available"
    val nanoModel = dev.autom8.ai.LocalModels.Model(NANO, "GeminiNano", "Gemini Nano", "Google's on-device model (AICore)", 0.0, "Google")

    /** Downloaded GGUF models (Gemini Nano excluded). */
    fun downloaded(context: Context) = dev.autom8.ai.LocalModels.all(context).filter { dev.autom8.ai.ModelFiles.ready(context, it.bundle) }

    fun chat(context: Context, model: String, messages: List<Map<String, String>>, maxTokens: Int, temperature: Double, cancelled: () -> Boolean, deadline: Long): String {
        if (model == GeminiApp.ID) return GeminiApp.chat(context, messages)
        if (model != NANO) return dev.autom8.ai.LocalChat.chat(context, messages, maxTokens, temperature, cancelled, deadline, model)
        return try { dev.autom8.ai.NanoBridge.whileForeground(context) { dev.autom8.ai.GeminiNano.chat(messages, maxTokens, temperature, deadline) } } catch (e: Exception) {
            // Android only lets apps use Gemini Nano while they're on screen; otherwise a downloaded model is used.
            if (e.message?.contains("Background", true) != true) throw e
            val other = downloaded(context).maxByOrNull { it.ramGb } ?: throw IllegalStateException("Android wouldn't let Gemini Nano run just now (it only answers apps on screen). Try again, use Autom8 Chat, or download another on-device model in Settings → AI models.")
            dev.autom8.ai.LocalChat.chat(context, messages, maxTokens, temperature, cancelled, deadline, other.bundle)
        }
    }
}
