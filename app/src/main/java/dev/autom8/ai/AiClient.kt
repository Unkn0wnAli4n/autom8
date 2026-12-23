package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AiClient(private val context:Context,private val builder:()->OkHttpClient.Builder={OkHttpClient.Builder()}) {
    /** Models whose endpoint rejected reasoning_effort (so fast mode stops sending it). */
    private val refusesEffort get()=AiClientState.refusesEffort
    /** For jobs that need the whole SDK reference in the prompt and a long answer back (the automation builder): much higher limits. */
    var roomy=false
    /** An image for vision models: raw bytes and their mime type. */
    data class Image(val bytes:ByteArray,val mime:String)
    /**
     * One AI reply. When a cloud model is rate limited or out of quota, the same request goes to an on-device model
     * instead (Gemini Nano, which can also see pictures, or the best downloaded model), unless that's turned off in
     * Settings → AI models. The result then has fellBack = true and fallbackFrom = the profile's model.
     */
    fun chat(profile:AiProfile,messages:List<Map<String,String>>,tokens:Int=192,temperature:Double=0.3,cancelled:()->Boolean={false},deadline:Long=System.nanoTime()+120_000_000_000L,images:List<Image> = emptyList(),fast:Boolean=false,grammar:String?=null):Map<String,Any?> {
        val owner=dev.autom8.runtime.LuaEngine.RunContext.automation.get()
        // Over this automation's AI budget: fail the step, or answer with a free model instead.
        val free=profile.kind=="local" || profile.kind=="gemini-nano" || profile.kind=="gemini-app"
        if(owner!=null && !free) Spend.overBudget(context,owner)?.let {why->
            if(dev.autom8.runtime.RunPolicy.get(context,owner).overBudget=="stop") error("AI budget reached: $why. Raise it in the automation's settings.")
            (localFallback(messages,tokens,temperature,cancelled,deadline,images) ?: freeGeminiApp(messages,deadline))?.let {return it+mapOf("fellBack" to true,"fallbackFrom" to profile.model,"budget" to true)}
            error("AI budget reached: $why, and there's no free model to use instead (download an on-device model, or install the Gemini app)")
        }
        AiClientState.usage.remove()
        val out=chatMeasured(profile,messages,tokens,temperature,cancelled,deadline,images,fast,grammar)
        val u=AiClientState.usage.get(); AiClientState.usage.remove()
        val provider=out["provider"]?.toString() ?: profile.kind; val model=out["model"]?.toString() ?: profile.model
        runCatching {Spend.record(context,owner,provider,model,u?.first ?: Spend.estimate(messages.joinToString("") {it["content"].orEmpty()},images.size),u?.second ?: Spend.estimate(out["text"]?.toString().orEmpty()))}
        return out
    }

    /** The Gemini app as a free stand-in, when it's installed. */
    private fun freeGeminiApp(messages:List<Map<String,String>>,deadline:Long):Map<String,Any?>? =
        if(!dev.autom8.ai.GeminiApp.installed(context)) null else runCatching {mapOf("text" to dev.autom8.ai.GeminiApp.chat(context,messages,((deadline-System.nanoTime())/1_000_000_000L).toInt().coerceIn(20,120)),"provider" to "gemini-app","model" to "gemini-app")}.getOrNull()

    private fun chatMeasured(profile:AiProfile,messages:List<Map<String,String>>,tokens:Int,temperature:Double,cancelled:()->Boolean,deadline:Long,images:List<Image>,fast:Boolean,grammar:String?):Map<String,Any?> =
        try { chatOnce(profile,messages,tokens,temperature,cancelled,deadline,images,fast,grammar).also {if(profile.kind!="local" && profile.kind!="gemini-nano" && profile.kind!="gemini-app" && context.autom8.db.get("engine","ai.problem")!=null)clearProblem(context)} } catch(e:Exception) {
            if(profile.kind=="local" || profile.kind=="gemini-nano" || profile.kind=="gemini-app" || !isRateLimit(e.message)) throw e
            // "Try again in 8s": a short wait is better than a weaker model.
            val wait=retryAfterSeconds(e.message)
            if(wait!=null && wait<=20 && System.nanoTime()+(wait+5)*1_000_000_000L<deadline) {
                var left=wait*10; while(left-->0) {check(!cancelled()) {"AI request cancelled"};Thread.sleep(100)}
                runCatching {return chatOnce(profile,messages,tokens,temperature,cancelled,deadline,images,fast,grammar)}
            }
            noteProblem(context,profile.name,profile.model,e.message.orEmpty())
            val fallback=if(context.autom8.db.get("settings","aiFallbackLocal")==false) null else localFallback(messages,tokens,temperature,cancelled,deadline,images)
            if(fallback==null) retryLater(profile,messages,tokens,temperature,cancelled,deadline,images,fast,e,grammar)
            else {android.util.Log.w("Autom8AI","${profile.name} (${profile.model}) rate limited; answered on device (${fallback["model"]}): ${context.autom8.secrets.redact(e.message.orEmpty()).take(300)}");fallback+mapOf("fellBack" to true,"fallbackFrom" to profile.model,"fallbackWhy" to context.autom8.secrets.redact(e.message.orEmpty()).take(300))}
        }

    /** "try again in 7s", "retry after 12 seconds", "Please try again in 1m30s" → seconds. */
    private fun retryAfterSeconds(m:String?):Int? {
        m ?: return null
        Regex("(?i)(?:try again|retry)(?: after| in)?\\s*(?:(\\d+)h)?(?:(\\d+)m)?(\\d+(?:\\.\\d+)?)\\s*s").find(m)?.let {g-> return ((g.groupValues[1].toIntOrNull() ?: 0)*3600+(g.groupValues[2].toIntOrNull() ?: 0)*60+(g.groupValues[3].toDoubleOrNull() ?: 0.0)).toInt()+1 }
        return null
    }

    /** No on-device model: keep trying the cloud model with growing pauses (10, 20, 40 s…) until the run's time is nearly up. */
    private fun retryLater(profile:AiProfile,messages:List<Map<String,String>>,tokens:Int,temperature:Double,cancelled:()->Boolean,deadline:Long,images:List<Image>,fast:Boolean,first:Exception,grammar:String?):Map<String,Any?> {
        var pause=10L; var last:Exception=first
        while(System.nanoTime()+(pause+10)*1_000_000_000L<deadline) {
            var left=pause*10; while(left-->0) {check(!cancelled()) {"AI request cancelled"};Thread.sleep(100)}
            try {return chatOnce(profile,messages,tokens,temperature,cancelled,deadline,images,fast,grammar)+mapOf("retried" to true)} catch(e:Exception) {if(!isRateLimit(e.message)) throw e;last=e}
            pause=minOf(pause*2,120)
        }
        throw IllegalStateException((last.message ?: "Rate limited")+". It stayed rate limited; download an on-device model in Settings → AI models so automations can carry on.",last)
    }

    private fun localFallback(messages:List<Map<String,String>>,tokens:Int,temperature:Double,cancelled:()->Boolean,deadline:Long,images:List<Image>):Map<String,Any?>? {
        val bounded=messages.map {mapOf("role" to it.getValue("role"),"content" to it.getValue("content").take(4000))}
        // A real downloaded model first when there are no pictures: it runs quietly in the background. Gemini Nano needs
        // Autom8 on screen (an invisible activity that takes focus from what the person is doing), so it's second choice.
        if(images.isEmpty()) dev.autom8.ai.OnDevice.downloaded(context).filter {it.bundle!="chat"}.maxByOrNull {it.ramGb}?.let {m->
            runCatching {return mapOf("text" to LocalChat.chat(context,bounded,tokens,temperature,cancelled,deadline,m.bundle),"provider" to "local","model" to m.bundle)}
        }
        if(dev.autom8.ai.OnDevice.nanoAvailable(context)) runCatching {
            return mapOf("text" to NanoBridge.whileForeground(context) {GeminiNano.chat(bounded,minOf(tokens,256),temperature,deadline,images)},"provider" to "gemini-nano","model" to "gemini-nano")
        }
        if(images.isNotEmpty()) return null   // downloaded models can't see pictures
        val m=dev.autom8.ai.OnDevice.downloaded(context).maxByOrNull {it.ramGb} ?: return null
        return mapOf("text" to LocalChat.chat(context,bounded,tokens,temperature,cancelled,deadline,m.bundle),"provider" to "local","model" to m.bundle)
    }

    private fun chatOnce(profile:AiProfile,messages:List<Map<String,String>>,tokens:Int,temperature:Double,cancelled:()->Boolean,deadline:Long,images:List<Image>,fast:Boolean,grammar:String?):Map<String,Any?> {
        require(profile.enabled) {"AI profile is disabled"};require(tokens in 1..(if(roomy)8192 else 1024) && temperature.isFinite() && temperature in 0.0..2.0)
        require(messages.isNotEmpty() && messages.size<=100 && messages.all {it["role"] in setOf("system","user","assistant") && it["content"].orEmpty().length<=(if(roomy)120_000 else 16000)}) {"Invalid AI messages"}
        val bounded=messages.map {mapOf("role" to it.getValue("role"),"content" to it.getValue("content").take(if(roomy)100_000 else 5000))}.toMutableList()
        while(bounded.sumOf {it.getValue("content").length}>(if(roomy)150_000 else 12000) && bounded.size>2)bounded.removeAt(if(bounded.first()["role"]=="system")1 else 0)
        if(profile.kind=="gemini-app")return mapOf("text" to dev.autom8.ai.GeminiApp.chat(context,bounded,((deadline-System.nanoTime())/1_000_000_000L).toInt().coerceIn(20,120)).take(16000),"provider" to "gemini-app","model" to "gemini-app")
        if(profile.kind=="gemini-nano")return mapOf("text" to NanoBridge.whileForeground(context) {GeminiNano.chat(bounded,tokens,temperature,deadline,images)}.take(16000),"provider" to "gemini-nano","model" to "gemini-nano")
        val localBundle=if(profile.model.endsWith(".gguf") || profile.model.startsWith("qwen2.5-0.5b"))"chat" else profile.model
        require(images.isEmpty() || profile.kind!="local" || (images.size==1 && LocalModels.sees(context,localBundle))) {if(images.size>1 && LocalModels.sees(context,localBundle)) "The on-device model sees one picture at a time" else "This on-device model can't see pictures. Gemma 4 E2B can once its vision file is downloaded (Settings → AI models), or use a cloud vision model."}
        val text=if(profile.kind=="local")LocalChat.chat(context,bounded,tokens,temperature,cancelled,deadline,localBundle,grammar,images.firstOrNull()?.bytes) else if(profile.kind=="anthropic")anthropic(profile,bounded,cancelled,deadline,images) else {
            val url=endpoint(profile.url,"chat/completions")
            // Fast mode (screen agent): ask reasoning models to skip or minimise thinking. Gemini 2.5 accepts "none", newer ones "minimal".
            val effort=if(!fast) null else profile.model.lowercase().let {m->when {"gemini-2.5" in m->"none";"gemini" in m->"minimal";m.startsWith("gpt-5") || m.startsWith("o")->"minimal";else->null}}
            fun body(withEffort:Boolean,completionTokens:Boolean=AiClientState.completionTokens.contains(profile.model))=JSONObject().put("model",profile.model).put("messages",openAiMessages(bounded,images))
                .put(if(completionTokens)"max_completion_tokens" else "max_tokens",tokens).apply {if(!AiClientState.defaultTemperature.contains(profile.model))put("temperature",temperature)}.put("stream",false)
                .apply {if(withEffort && effort!=null)put("reasoning_effort",effort)}.toString().toRequestBody("application/json".toMediaType())
            var useEffort=effort!=null && !refusesEffort.contains(profile.model)
            val request=Request.Builder().url(url).post(body(useEffort))
            if(profile.secret.isNotBlank())request.header("Authorization","Bearer "+context.autom8.secrets.get(profile.secret))
            val client=builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(((deadline-System.nanoTime())/1000000).coerceIn(1,120000),TimeUnit.MILLISECONDS).build()
            val call=client.newCall(request.build());val watchdog=Executors.newSingleThreadScheduledExecutor();val task=watchdog.scheduleWithFixedDelay({if(cancelled() || System.nanoTime()>=deadline)call.cancel()},50,50,TimeUnit.MILLISECONDS)
            try {call.execute().use {r0->
                // A provider that doesn't understand reasoning_effort: remember that and send the plain request again.
                var r=r0
                // Providers differ in the options they accept. Learn from a 400 and resend once with what they ask for.
                if(!r.isSuccessful && r.code==400) {
                    val err=runCatching {r.peekBody(4096).string()}.getOrDefault("")
                    var changed=false
                    if(err.contains("max_completion_tokens") && AiClientState.completionTokens.add(profile.model)) changed=true
                    if(err.contains("temperature") && AiClientState.defaultTemperature.add(profile.model)) changed=true
                    if(!changed && useEffort) {refusesEffort.add(profile.model);useEffort=false;changed=true}
                    if(changed) {r.close();r=client.newCall(request.post(body(useEffort)).build()).execute()}
                    // One more round for providers that report one problem at a time.
                    if(!r.isSuccessful && r.code==400) {
                        val err2=runCatching {r.peekBody(4096).string()}.getOrDefault("")
                        var again=false
                        if(err2.contains("max_completion_tokens") && AiClientState.completionTokens.add(profile.model)) again=true
                        if(err2.contains("temperature") && AiClientState.defaultTemperature.add(profile.model)) again=true
                        if(again) {r.close();r=client.newCall(request.post(body(useEffort)).build()).execute()}
                    }
                }
                r.use {r->if(!r.isSuccessful) {
                    val detail=runCatching {r.body.string().let {b->runCatching {JSONObject(if(b.trimStart().startsWith("["))org.json.JSONArray(b).getJSONObject(0).toString() else b).getJSONObject("error").optString("message")}.getOrNull()?.ifBlank {null} ?: b}.take(300)}.getOrNull()
                    error("${profile.name} (${profile.model}) returned HTTP ${r.code}${detail?.let {": $it"} ?: ". Check profile/model/credentials."}")
                };val bytes=r.body.byteStream().readBounded(1_048_576);require(bytes.size<=1_048_576);val o=JSONObject(String(bytes,Charsets.UTF_8));o.optJSONObject("usage")?.let {u->AiClientState.usage.set(u.optLong("prompt_tokens") to u.optLong("completion_tokens"))};o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim().also {check(it.isNotBlank()) {"AI returned empty content"}}}}} finally {task.cancel(false);watchdog.shutdownNow();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
        }
        check(!cancelled() && System.nanoTime()<deadline) {"AI request cancelled or timed out"}
        require(text.length<=16000) {"AI response exceeds limit"}
        return mapOf("text" to text,"provider" to profile.kind,"model" to profile.model)
    }
    private fun key(profile:AiProfile)=if(profile.secret.isNotBlank())context.autom8.secrets.get(profile.secret) else error("Add an API key to ${profile.name}")

    /** Claude through the official Anthropic SDK (Messages API). */
    /** OpenAI-style messages; images attach to the last user turn as data URLs. */
    private fun openAiMessages(messages:List<Map<String,String>>,images:List<Image>):JSONArray {
        val last=messages.indexOfLast {it["role"]=="user"}
        return JSONArray(messages.mapIndexed {i,m->
            if(i!=last || images.isEmpty())JSONObject(m) else JSONObject().put("role","user").put("content",JSONArray(listOf(JSONObject().put("type","text").put("text",m["content"]))+
                images.map {JSONObject().put("type","image_url").put("image_url",JSONObject().put("url","data:${it.mime};base64,"+android.util.Base64.encodeToString(it.bytes,android.util.Base64.NO_WRAP)))}))
        })
    }
    private fun anthropic(profile:AiProfile,messages:List<Map<String,String>>,cancelled:()->Boolean,deadline:Long,images:List<Image> = emptyList()):String {
        val client=anthropicClient(profile.url,key(profile),deadline)
        val system=messages.filter {it["role"]=="system"}.joinToString("\n\n") {it.getValue("content")}
        // The Messages API alternates user/assistant turns starting with the user: merge repeats, lead with a user turn.
        val turns=mutableListOf<Pair<String,String>>()
        messages.filter {it["role"]!="system"}.forEach {m->val role=m.getValue("role");val text=m.getValue("content")
            if(turns.lastOrNull()?.first==role)turns[turns.lastIndex]=role to turns.last().second+"\n\n"+text else turns+=role to text}
        if(turns.firstOrNull()?.first=="assistant")turns.add(0,"user" to "(Earlier conversation follows.)")
        val params=com.anthropic.models.beta.messages.MessageCreateParams.builder().model(profile.model).maxTokens(16000L)
            .outputConfig(com.anthropic.models.beta.messages.BetaOutputConfig.builder().effort(com.anthropic.models.beta.messages.BetaOutputConfig.Effort.LOW).build())
            .apply {
                if(system.isNotBlank())system(system)
                val lastUser=turns.indexOfLast {it.first=="user"}
                turns.forEachIndexed {i,(role,text)->
                    if(i==lastUser && images.isNotEmpty())addMessage(com.anthropic.models.beta.messages.BetaMessageParam.ofUserOfContentBlockParams(images.map {img->
                        com.anthropic.models.beta.messages.BetaContentBlockParam.ofImage(com.anthropic.models.beta.messages.BetaBase64ImageSource.builder().data(android.util.Base64.encodeToString(img.bytes,android.util.Base64.NO_WRAP))
                            .mediaType(com.anthropic.models.beta.messages.BetaBase64ImageSource.MediaType.of(img.mime)).build())}+com.anthropic.models.beta.messages.BetaContentBlockParam.ofText(text)))
                    else if(role=="user")addUserMessage(text) else addAssistantMessage(text)
                }
                // Server-side refusal fallbacks, on the models that support them.
                if(profile.model in fallbackModels) {addBeta("server-side-fallback-2026-07-01");fallbacksDefault()}
            }.build()
        val pool=Executors.newSingleThreadExecutor()
        try {
            val future=pool.submit<com.anthropic.models.beta.messages.BetaMessage> {client.beta().messages().create(params)}
            while(!future.isDone) {if(cancelled() || System.nanoTime()>=deadline) {future.cancel(true);error("AI request cancelled or timed out")};Thread.sleep(50)}
            val response=try {future.get()} catch(e:java.util.concurrent.ExecutionException) {throw IllegalStateException("Claude request failed: "+(e.cause?.message ?: e.message),e.cause)}
            if(response.stopReason().orElse(null)==com.anthropic.models.beta.messages.BetaStopReason.REFUSAL)error("Claude declined this request")
            runCatching {AiClientState.usage.set(response.usage().inputTokens() to response.usage().outputTokens())}
            return response.content().mapNotNull {it.text().orElse(null)?.text()}.joinToString("").trim().also {check(it.isNotBlank()) {"Claude returned no text"}}
        } finally {pool.shutdownNow();client.close()}
    }

    /** Model ids offered by a provider, for the model picker. */
    fun models(kind:String,url:String,apiKey:String):List<String> {
        if(kind=="anthropic") {val client=anthropicClient(url,apiKey,System.nanoTime()+20_000_000_000L);try {return client.models().list().autoPager().map {it.id()}.toList()} finally {client.close()}}
        val request=Request.Builder().url(endpoint(url,"models")).get().apply {if(apiKey.isNotBlank())header("Authorization","Bearer $apiKey")}.build()
        val client=builder().callTimeout(20,TimeUnit.SECONDS).build()
        client.newCall(request).execute().use {r->
            require(r.isSuccessful) {"Model list returned HTTP ${r.code}. Check the URL and key."}
            val bytes=r.body.byteStream().readBounded(2_000_000)
            val data=JSONObject(String(bytes,Charsets.UTF_8)).optJSONArray("data") ?: JSONArray()
            return (0 until data.length()).map {data.getJSONObject(it).getString("id").removePrefix("models/")}.sorted()
        }
    }
    private fun anthropicClient(url:String,apiKey:String,deadline:Long)=com.anthropic.client.okhttp.AnthropicOkHttpClient.builder().apiKey(apiKey).maxRetries(1)
        .timeout(java.time.Duration.ofMillis(((deadline-System.nanoTime())/1_000_000).coerceIn(1000,600_000)))
        .apply {val base=url.trim().trimEnd('/');if(base.isNotBlank() && base!="https://api.anthropic.com")baseUrl(endpoint(base,"").toString().trimEnd('/'))}.build()

    companion object {
        /** Rate limits and spent quotas across providers (HTTP 429/529, "rate limit", "quota", "resource exhausted", "overloaded"). */
        /**
         * A cloud model refused because of quota, billing or a spending cap: remembered so the app can say so plainly
         * (otherwise everything quietly runs on the small on-device model and just seems worse).
         */
        fun noteProblem(context:Context,name:String,model:String,message:String) {
            val m=context.autom8.secrets.redact(message)
            val kind=when {Regex("(?i)spending cap|spend cap").containsMatchIn(m)->"cap";Regex("(?i)billing|payment|insufficient|credit").containsMatchIn(m)->"billing";Regex("(?i)quota|exhausted|per day|daily").containsMatchIn(m)->"quota";else->"rate"}
            runCatching {context.autom8.db.set("engine","ai.problem",mapOf("name" to name,"model" to model,"kind" to kind,"message" to m.take(400),"time" to System.currentTimeMillis()))}
        }
        /** The latest such refusal if it's recent: (provider name, what to tell the person, a link to fix it or null). */
        fun problem(context:Context):Triple<String,String,String?>? {
            val p=context.autom8.db.get("engine","ai.problem") as? Map<*,*> ?: return null
            val age=System.currentTimeMillis()-((p["time"] as? Number)?.toLong() ?: 0)
            val kind=p["kind"].toString();val name=p["name"].toString()
            if(age>(if(kind=="rate")10*60_000L else 12*3_600_000L)) return null
            val gemini=name.contains("gemini",true) || p["model"].toString().contains("gemini",true)
            return when(kind) {
                "cap"->Triple(name,"$name is refusing every request: the project has reached its monthly spending cap. Until the cap is raised (or next month), the screen agent and the automation builder fall back to the small on-device model, which is far less capable.",if(gemini)"https://ai.studio/spend" else null)
                "billing"->Triple(name,"$name is refusing requests because of billing (no credit, or no payment method). Until that's sorted, AI features fall back to the small on-device model.",if(gemini)"https://aistudio.google.com/apikey" else null)
                "quota"->Triple(name,"$name has run out of quota for now, so AI features are falling back to the small on-device model until it resets.",null)
                else->Triple(name,"$name is rate limited at the moment; AI features may use the small on-device model for a few minutes.",null)
            }
        }
        fun clearProblem(context:Context)=runCatching {context.autom8.db.set("engine","ai.problem",null)}
        fun isRateLimit(message:String?)=message!=null && Regex("(?i)HTTP 429|HTTP 529|rate.?limit|quota|resource.?exhausted|too many requests|overloaded|used up").containsMatchIn(message)
        /** Models that accept `fallbacks: "default"` (server-side refusal fallback). */
        private val fallbackModels=setOf("claude-fable-5-2","claude-fable-5-1","claude-opus-5-5","claude-opus-5","claude-sonnet-5-5")
        fun endpoint(base:String,path:String):HttpUrl {
            val url=base.toHttpUrl();require(url.username.isEmpty() && url.password.isEmpty()) {"Store credentials in Secrets"}
            require(url.isHttps || url.host in setOf("127.0.0.1","localhost","::1")) {"AI endpoints require HTTPS; only on-device loopback may use HTTP"}
            val prefix=url.toString().trimEnd('/')
            return (if(prefix.endsWith("/chat/completions") && path=="chat/completions")prefix else if(path.isEmpty())prefix else "${prefix.removeSuffix("/chat/completions")}/$path").toHttpUrl()
        }
    }
}

internal object AiClientState {
    /** Tokens (input, output) the provider reported for the last call on this thread. */
    val usage=ThreadLocal<Pair<Long,Long>>()
    val refusesEffort: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Models whose endpoint wants max_completion_tokens instead of max_tokens. */
    val completionTokens: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Models that only accept their default temperature. */
    val defaultTemperature: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
}
