package dev.autom8.ai

import android.content.Context
import dev.autom8.core.*
import dev.autom8.data.Json
import org.json.JSONObject
import org.json.JSONArray

/** Small retrieved catalogues keep Needle inside its actual context budget. Proposals are never auto-executed. */
object NeedleRouter {
    data class Proposal(val capability:Capability,val arguments:Map<String,Any?>)
    fun route(context:Context,registry:Registry,prompt:String):List<Proposal> {
        val words=prompt.lowercase().split(Regex("[^a-z0-9]+" )).filter {it.length>2}.toSet()
        val eligible=registry.capabilities().filter {c->c.path!="needle.route" && c.path!="events.on" && c.parameters.all {it.type in setOf("string","number","boolean","any") || it.type.startsWith("symbol:")}}
        val available=eligible.filter {c->c.parameters.filter {it.required && it.type.startsWith("symbol:")}.all {p->registry.symbols().any {it.path.substringBeforeLast('.')==p.type.removePrefix("symbol:") && it.available}}}
        val defaults=listOf("tts.speak","log.info","device.battery","apps.launch","notifications.post","audio.setVolume")
        fun score(c:Capability):Int {
            val text=(c.path+" "+c.description).lowercase();var score=words.count {it in text}
            if(c.path=="tts.speak" && words.any {it in setOf("say","speak","speech","read","aloud")})score+=8
            if(c.path=="apps.launch" && words.any {it in setOf("open","launch")})score+=5
            return score
        }
        val candidates=(available.sortedByDescending {score(it)}.filter {score(it)>0}.take(4)+defaults.mapNotNull {p->available.find {it.path==p}}).distinctBy {it.path}.take(6)
        val tools=JSONArray()
        val symbolChoices=mutableMapOf<String,List<Symbol>>()
        candidates.forEach {c->val properties=JSONObject();c.parameters.filter {it.required || c.path=="tts.speak" && it.name=="text"}.forEach {p->
            val type=if(p.type.startsWith("symbol:"))"string" else if(p.type=="any")"string" else p.type
            val property=JSONObject().put("type",type).put("description",p.description.take(100))
            if(p.type.startsWith("symbol:")) {
                val ns=p.type.removePrefix("symbol:");val values=registry.symbols().filter {it.path.substringBeforeLast('.')==ns && it.available}.sortedByDescending {s->words.count {s.description.lowercase().contains(it)||s.path.lowercase().contains(it)}}.take(8)
                require(values.isNotEmpty()) {"Create the required $ns references first"};symbolChoices[p.type]=values;property.put("enum",JSONArray(values.map {it.path}))
            }
            properties.put(p.name,property)
        }
            tools.put(JSONObject().put("name",c.path.replace('.','_')).put("description",c.description.take(180)).put("parameters",JSONObject().put("type","object").put("properties",properties).put("required",JSONArray(c.parameters.filter {it.required}.map {it.name})).put("additionalProperties",false)))
        }
        val result=NeedleEngine.complete(context,prompt,tools.toString()).getJSONObject("model")
        require(result.optBoolean("success",true)) {"Needle could not route this request"}
        require(result.optJSONObject("validation")?.optJSONArray("ungrounded")?.length().let {it==null || it==0}) {"Needle produced ungrounded arguments"}
        val calls=result.optJSONArray("function_calls") ?: JSONArray();require(calls.length()<=4)
        return (0 until calls.length()).map {i->val call=calls.getJSONObject(i);val c=candidates.firstOrNull {it.path.replace('.','_')==call.getString("name")} ?: error("Needle selected an unregistered tool")
            @Suppress("UNCHECKED_CAST") val raw=Json.unwrap(call.getJSONObject("arguments")) as Map<String,Any?>
            val args=raw.mapValues {(key,v)->val p=c.parameters.first {it.name==key};if(p.type.startsWith("symbol:"))mapOf("__symbol" to v.toString()) else v}
            registry.validate(c.path,args,setOfNotNull(c.permission));Proposal(c,args)
        }
    }
    fun json(proposals:List<Proposal>)=proposals.map {mapOf("function" to it.capability.path,"arguments" to it.arguments)}
}
