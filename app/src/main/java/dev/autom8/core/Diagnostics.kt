package dev.autom8.core

data class Diagnostic(val line: Int, val message: String)
/** Conservative lexical diagnostics. Native Lua compilation remains authoritative. */
class Diagnostics(private val registry: Registry) {
    private val tokens = Regex("--\\[\\[[\\s\\S]*?]]|--[^\\n]*|\\[\\[[\\s\\S]*?]]|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*|[{}(),=]|-?[0-9]+(?:\\.[0-9]+)?")
    fun check(source: String): List<Diagnostic> {
        val ts = tokens.findAll(source).filterNot { it.value.startsWith("--") }.toList()
        val result = mutableListOf<Diagnostic>()
        fun warn(i: Int, m: String) { result += Diagnostic(source.take(ts[i].range.first).count { it == '\n' } + 1, m) }
        val caps = registry.capabilities().associateBy { it.path }
        val addons = caps.values.mapNotNull { it.addon }.toSet()
        val roots = (caps.keys + registry.symbols().map { it.path }).map { it.substringBefore('.') }.toSet()
        ts.forEachIndexed { i, t ->
            val s = t.value
            if ('.' in s && s.substringBefore('.') in roots && !s.startsWith("\"") && !s.startsWith("'")) {
                // An add-on's settings and the values it keeps on its table aren't registered: only its functions are.
                val known = s in caps || runCatching { registry.symbol(s) }.isSuccess || s.substringBefore('.') in addons
                if (!known) warn(i, "Unknown registered API or symbolic value: $s")
                else runCatching { registry.symbol(s) }.getOrNull()?.let { v ->
                    if (!v.available) warn(i, "Unavailable application or value: $s")
                    v.deprecated?.let { warn(i, "Deprecated: $it") }
                }
            }
            val cap = caps[s] ?: return@forEachIndexed
            if (ts.getOrNull(i+1)?.value != "(" || ts.getOrNull(i+2)?.value != "{") return@forEachIndexed
            if (cap.positional) return@forEachIndexed
            var depth=1; var j=i+3; val fields=mutableMapOf<String, Pair<String,Int>>()
            while(j<ts.size && depth>0) {
                val token=ts[j].value
                if(depth==1 && ts.getOrNull(j+1)?.value=="=") fields[token] = (ts.getOrNull(j+2)?.value ?: "") to j
                if(token=="{") depth++
                if(token=="}") depth--
                j++
            }
            if(depth != 0) return@forEachIndexed
            cap.parameters.filter { it.required && it.name !in fields }.forEach { warn(i,"Missing required parameter: ${it.name}") }
            fields.forEach { (key, pair) ->
                val p=cap.parameters.find { it.name==key }
                if(p==null) warn(pair.second,"Unknown parameter: $key")
                else if(p.type.startsWith("symbol:")) {
                    val sym=runCatching { registry.symbol(pair.first) }.getOrNull()
                    if(sym!=null && sym.path.substringBeforeLast('.') != p.type.removePrefix("symbol:")) warn(pair.second,"$key expects ${p.type}")
                    if(pair.first.startsWith("\"") || pair.first.startsWith("'")) warn(pair.second,"Use a registered ${p.type.removePrefix("symbol:")} value for $key")
                } else if(p.type=="string" && pair.first.toDoubleOrNull()!=null) warn(pair.second,"$key expects string")
            }
        }
        return result.distinct()
    }
    fun expected(before: String): String? {
        Regex("events\\.on\\(\\s*([\\w.]*)$").find(before)?.let { return "symbol:events.types" }
        registry.capabilities().filter {it.positional}.forEach {c->
            val first=c.parameters.firstOrNull() ?: return@forEach
            if(first.type.startsWith("symbol:") && Regex(Regex.escape(c.path)+"\\(\\s*[\\w.]*$").containsMatchIn(before))return first.type
        }
        val field=Regex("(\\w+)\\s*=\\s*[\\w.]*$").find(before)?.groupValues?.get(1) ?: return null
        val call=Regex("([\\w.]+)\\s*\\(\\s*\\{").findAll(before).lastOrNull()?.groupValues?.get(1) ?: return null
        return registry.capabilities().find { it.path==call }?.parameters?.find { it.name==field }?.type
    }
}
