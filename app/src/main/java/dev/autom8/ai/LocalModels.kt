package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.AiProfile
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * On-device chat models (GGUF, run by llama.cpp through [LocalChat]). The catalog's files are pinned in
 * assets/models.json (bundle = [Model.bundle]); models the person adds from Hugging Face are kept in
 * settings → customModels and pinned to the SHA-256 Hugging Face reports for the file.
 * Every model is the profile ai.profiles.<name>; names start with "Local" (the screen agent skips those: they can't see images).
 */
object LocalModels {
    data class Model(val bundle: String, val name: String, val title: String, val description: String, val ramGb: Double, val license: String, val custom: Boolean = false)

    val catalog = listOf(
        Model("chat", "LocalSmall", "Qwen 2.5 0.5B", "The original small model: simple replies, very fast.", 1.0, "Apache-2.0"),
        Model("llm-lfm25-350m", "LocalLFM350M", "LFM2.5 350M", "Tiny and very fast. Good for classifying, short rewrites and extracting values.", 0.6, "LFM Open License (free under US$10M revenue)"),
        Model("llm-lfm25-1.2b", "LocalLFM1_2B", "LFM2.5 1.2B", "Fast, built for phones. Good everyday replies and summaries.", 1.2, "LFM Open License (free under US$10M revenue)"),
        Model("llm-llama32-1b", "LocalLlama1B", "Llama 3.2 1B", "Meta's small model. Quick replies in English and other major languages.", 1.3, "Llama 3.2 Community License"),
        Model("llm-qwen35-2b", "LocalQwen35_2B", "Qwen 3.5 2B", "Strong for its size; many languages. A good default.", 2.0, "Apache-2.0"),
        Model("llm-granite4-micro", "LocalGranite3B", "Granite 4.0 Micro 3B", "IBM's hybrid model: follows instructions closely, long inputs stay fast.", 2.6, "Apache-2.0"),
        Model("llm-llama32-3b", "LocalLlama3B", "Llama 3.2 3B", "Better writing and reasoning than 1B; still quick.", 2.8, "Llama 3.2 Community License"),
        Model("llm-phi4-mini", "LocalPhi4Mini", "Phi-4 mini 3.8B", "Microsoft's small model: good at maths, logic and structured answers.", 3.2, "MIT"),
        Model("llm-qwen35-4b", "LocalQwen35_4B", "Qwen 3.5 4B", "Noticeably smarter replies; many languages.", 3.4, "Apache-2.0"),
        Model("llm-gemma4-e2b", "LocalGemma4_E2B", "Gemma 4 E2B", "Google's on-device model. Natural, helpful replies in 140+ languages.", 3.6, "Apache-2.0"),
        Model("llm-gemma4-e4b", "LocalGemma4_E4B", "Gemma 4 E4B", "Larger Gemma 4: the best quality that's still comfortable on a phone.", 5.6, "Apache-2.0"),
        Model("llm-qwen35-9b", "LocalQwen35_9B", "Qwen 3.5 9B", "The biggest: closest to a cloud model, but slower and uses a lot of memory. Needs 12 GB+ RAM.", 6.5, "Apache-2.0"),
    )

    fun custom(context: Context): List<Model> = customSpecs(context).mapNotNull { m ->
        val bundle = m["bundle"] as? String ?: return@mapNotNull null
        Model(bundle, m["name"] as? String ?: return@mapNotNull null, m["title"] as? String ?: bundle, "Added from ${m["repo"] ?: "Hugging Face"}", ((m["bytes"] as? Number)?.toDouble() ?: 0.0) / 1e9 * 1.2, "See the model's page", custom = true)
    }

    fun all(context: Context) = catalog + custom(context)

    /** Downloaded models best at building automations first (measured on the planner; the rest by size). */
    private val BUILDERS = listOf("llm-gemma4-e4b", "llm-gemma4-e2b", "llm-qwen35-4b", "llm-qwen35-9b", "llm-granite4-micro", "llm-qwen35-2b", "llm-llama32-3b", "llm-phi4-mini", "llm-lfm25-1.2b", "llm-llama32-1b", "llm-lfm25-350m", "chat")

    /** This phone's memory in GB. */
    fun memoryGb(context: Context): Double = runCatching { android.app.ActivityManager.MemoryInfo().also { context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.totalMem / 1e9 }.getOrDefault(8.0)

    /**
     * The on-device model to use when nobody picked one: [fast] the quickest that still plans well (about 1B), otherwise
     * the best downloaded one that fits comfortably in this phone's memory; Gemini Nano when nothing is downloaded.
     */
    fun best(context: Context, fast: Boolean = false): AiProfile? {
        val ready = all(context).filter { ModelFiles.ready(context, it.bundle) && it.ramGb <= memoryGb(context) * 0.4 }
        val pick = if (fast) ready.filter { it.ramGb in 1.1..1.5 }.minByOrNull { it.ramGb } ?: ready.minByOrNull { it.ramGb }
            else ready.minByOrNull { m -> BUILDERS.indexOf(m.bundle).let { if (it < 0) BUILDERS.size else it } }
        return pick?.let { profile(it) } ?: IntelligenceApi.NANO.takeIf { OnDevice.nanoAvailable(context) }
    }

    /** "Best quality" and "Fastest" choices for screens, when they are different models. Ids are [AUTO_BEST] / [AUTO_FAST]. */
    fun autoChoices(context: Context): List<Pair<String, String>> {
        val best = best(context) ?: return emptyList(); val fast = best(context, fast = true)
        fun title(p: AiProfile) = all(context).firstOrNull { profile(it).id == p.id }?.title ?: "Gemini Nano"
        return listOf(AUTO_BEST to "On this phone, best quality (${title(best)})") + (if (fast != null && fast.id != best.id) listOf(AUTO_FAST to "On this phone, fastest (${title(fast)})") else emptyList())
    }
    const val AUTO_BEST = "auto:best"
    const val AUTO_FAST = "auto:fast"
    /** A profile id from a screen's choice, with the automatic ones resolved. */
    fun resolve(context: Context, id: String?, profiles: List<AiProfile>): AiProfile? = when (id) { AUTO_BEST -> best(context); AUTO_FAST -> best(context, fast = true); else -> profiles.find { it.id == id } }
    fun byBundle(context: Context, bundle: String) = all(context).firstOrNull { it.bundle == bundle }

    /** The profile for a local model. LocalSmall keeps its original id. */
    fun profile(m: Model) = AiProfile(if (m.bundle == "chat") "local-small" else "local:${m.bundle}", m.name, "local", "", m.bundle, "")
    fun profiles(context: Context) = all(context).map { profile(it) }
    fun profileFor(context: Context, id: String): AiProfile? = all(context).map { profile(it) }.firstOrNull { it.id == id }

    /** Models that can see pictures once their vision file (a second, optional download) is on the phone. */
    val VISION = mapOf("llm-gemma4-e2b" to "llm-gemma4-e2b-vision")
    /** Whether [bundle] can see pictures now. */
    fun sees(context: Context, bundle: String) = VISION[bundle]?.let { ModelFiles.ready(context, it) } == true

    /** The GGUF file of a bundle (each local model bundle holds exactly one). */
    fun file(context: Context, bundle: String): File {
        val spec = ModelFiles.specifications(context, bundle).firstOrNull { it.getString("path").endsWith(".gguf") } ?: error("Unknown local model $bundle")
        return File(ModelFiles.root(context), "$bundle/${spec.getString("path")}")
    }

    // ---------------- models added from Hugging Face ----------------

    @Suppress("UNCHECKED_CAST")
    fun customSpecs(context: Context): List<Map<String, Any?>> = (context.autom8.db.get("settings", "customModels") as? List<*>).orEmpty().mapNotNull { it as? Map<String, Any?> }

    data class Candidate(val repo: String, val revision: String, val file: String, val bytes: Long, val sha256: String)

    /**
     * The GGUF files in a Hugging Face repository ("owner/name", a model page link, or a link to one file).
     * Split files (-00001-of-0000N) and vision projectors (mmproj) are left out: one file must hold the whole model.
     */
    fun candidates(input: String): List<Candidate> {
        val text = input.trim().removeSuffix("/")
        val m = Regex("(?:https?://)?(?:www\\.)?(?:huggingface\\.co|hf\\.co)/([^/\\s]+/[^/\\s]+)(?:/(?:resolve|blob)/([^/\\s]+)/(\\S+))?").find(text)
        val repo = m?.groupValues?.get(1) ?: text.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) } ?: error("Paste a Hugging Face model link or owner/name")
        val wantFile = m?.groupValues?.get(3)?.ifEmpty { null }?.substringBefore('?')
        val api = JSONObject(get("https://huggingface.co/api/models/$repo?blobs=true"))
        if (api.optBoolean("gated", false) || api.opt("gated") is String) error("That model needs a Hugging Face login (gated). Pick a version that isn't gated.")
        val revision = api.getString("sha")
        val files = api.getJSONArray("siblings").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .filter { it.getString("rfilename").endsWith(".gguf", true) && !it.getString("rfilename").contains("mmproj", true) && !Regex("-\\d{5}-of-\\d{5}").containsMatchIn(it.getString("rfilename")) }
            .mapNotNull { f -> val lfs = f.optJSONObject("lfs") ?: return@mapNotNull null; Candidate(repo, revision, f.getString("rfilename"), f.optLong("size", lfs.optLong("size")), lfs.getString("sha256")) }
            .filter { wantFile == null || it.file == wantFile }
        check(files.isNotEmpty()) { if (wantFile != null) "That file isn't a single-file GGUF model" else "No single-file GGUF models in $repo" }
        return files.sortedBy { it.bytes }
    }

    /** Adds [c] as a downloadable local model called ai.profiles.<name>; returns its bundle. */
    fun addCustom(context: Context, c: Candidate, name: String): String {
        require(name.matches(Regex("Local[A-Za-z0-9_]{1,40}"))) { "Name: Local followed by letters, numbers or underscores" }
        require(all(context).none { it.name == name }) { "There's already a model called $name" }
        val bundle = "llm-custom-" + c.sha256.take(12)
        require(all(context).none { it.bundle == bundle }) { "That file is already added" }
        val entry = mapOf("bundle" to bundle, "name" to name, "title" to c.file.removeSuffix(".gguf"), "repo" to c.repo, "path" to c.file,
            "url" to "https://huggingface.co/${c.repo}/resolve/${c.revision}/${c.file}", "bytes" to c.bytes, "sha256" to c.sha256)
        context.autom8.db.set("settings", "customModels", customSpecs(context) + entry)
        context.autom8.refreshRegistry()
        return bundle
    }

    fun removeCustom(context: Context, bundle: String) {
        context.autom8.db.set("settings", "customModels", customSpecs(context).filter { it["bundle"] != bundle })
        context.autom8.refreshRegistry()
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 20000
        try {
            check(c.responseCode == 200) { if (c.responseCode == 404) "Not found on Hugging Face" else "Hugging Face returned HTTP ${c.responseCode}" }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
