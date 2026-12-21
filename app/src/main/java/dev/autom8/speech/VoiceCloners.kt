package dev.autom8.speech

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.autom8.ai.ModelFiles
import dev.autom8.autom8
import java.io.File

/**
 * Engines that make a voice from a clip of someone speaking. Each one says what it needs downloaded, whether it is ready,
 * which voices it has made, and how to make and remove one. tts.cloneVoice, tts.cloners, tts.clonedVoices and
 * tts.deleteVoice go through this list, so another voice model is one more entry here.
 */
interface VoiceCloner {
    val id: String
    val title: String
    val detail: String
    /** The speech engine its voices are spoken with (tts.Engine id). */
    val speaks: String
    /** Model bundles it needs, in download order. */
    val models: List<String>
    /** Longest clip it reads, in seconds. */
    val maxSeconds: Double
    /** Whether it needs to be told what is said in the clip. */
    val needsTranscript: Boolean
    fun voices(context: Context): List<VoiceClone.UserVoice>
    fun clone(context: Context, clip: File, transcript: String, name: String): String
    fun delete(context: Context, name: String)
    fun sample(context: Context, name: String): File?
}

object VoiceCloners {
    private object Audio8 : VoiceCloner {
        override val id = "audio8"
        override val title = "Audio8"
        override val detail = "On-device. About 10 seconds of clear speech is enough."
        override val speaks = "audio8"
        override val models = listOf("audio8", "audio8clone")
        override val maxSeconds = VoiceClone.MAX_SECONDS
        override val needsTranscript = true
        override fun voices(context: Context) = VoiceClone.voices(context)
        override fun clone(context: Context, clip: File, transcript: String, name: String) = VoiceClone.clone(context, clip, transcript, name)
        override fun delete(context: Context, name: String) = VoiceClone.delete(context, name)
        override fun sample(context: Context, name: String) = VoiceClone.reference(context, name).takeIf { it.isFile }
    }

    val all: List<VoiceCloner> = listOf(Audio8)

    fun get(id: String?): VoiceCloner = all.firstOrNull { it.id == (id ?: "audio8") } ?: error("No voice engine called $id. Engines: ${all.joinToString { it.id }}")

    /** Model bundles still missing, and whether each is downloading now. */
    fun missing(context: Context, c: VoiceCloner): List<String> = c.models.filter { !ModelFiles.ready(context, it) }

    fun downloading(context: Context, bundle: String): Boolean = runCatching {
        WorkManager.getInstance(context).getWorkInfosForUniqueWork("models.$bundle").get().any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    }.getOrDefault(false)

    fun describe(context: Context, c: VoiceCloner): Map<String, Any?> {
        val missing = missing(context, c)
        return mapOf("id" to c.id, "title" to c.title, "detail" to c.detail, "speaks" to c.speaks, "ready" to missing.isEmpty(),
            "missing" to missing, "downloading" to missing.any { downloading(context, it) },
            "download_mb" to missing.sumOf { ModelFiles.bytes(context, it) } / 1_000_000,
            "max_seconds" to c.maxSeconds, "needs_transcript" to c.needsTranscript, "voices" to runCatching { c.voices(context).size }.getOrDefault(0),
            "error" to missing.firstNotNullOfOrNull { b -> (context.autom8.db.get("model_errors", b) as? String)?.takeIf { it.isNotBlank() } })
    }

    /** Starts downloading what [c] still needs. */
    fun download(context: Context, c: VoiceCloner): List<String> = missing(context, c).onEach { ModelFiles.request(context, it) }
}
