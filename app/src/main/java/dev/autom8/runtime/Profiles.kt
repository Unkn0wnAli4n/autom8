package dev.autom8.runtime

import dev.autom8.core.Registry
import dev.autom8.core.Symbol
import dev.autom8.data.Database
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Declarative extensions add values and HTTPS endpoints, never executable native code. */
object Profiles {
    fun validate(source: String): JSONObject {
        require(source.length<=128_000) { "Profile exceeds 128 KB" }
        val o=JSONObject(source)
        require(o.getInt("schema")==1) { "Profile schema must be 1" }
        require(o.getString("name").matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) { "Profile name must be a Lua identifier" }
        val url=o.getString("url").toHttpUrl();require(url.isHttps && url.username.isEmpty() && url.password.isEmpty()) { "Use HTTPS; credentials belong in Secrets" }
        require(!url.queryParameterNames.any { it.contains("token",true)||it.contains("key",true)||it.contains("secret",true) }) { "Use a secret reference instead of URL credentials" }
        val headers=o.optJSONObject("headers")
        headers?.keys()?.forEach { require(it.lowercase() !in setOf("authorization","proxy-authorization","cookie","x-api-key")) { "Use the secret field; do not embed credentials" } }
        require(o.optString("method","GET") in setOf("GET","POST","PUT","PATCH","DELETE")) { "Unsupported method" }
        return o
    }
    fun populate(db: Database,r: Registry) {
        db.documents("profiles").values.forEach { source -> val o=validate(source);r.register(Symbol("endpoints.${o.getString("name")}",o.getString("name"),o.optString("description","Saved HTTPS endpoint"),dynamic=true)) }
        db.documents("extensions").values.forEach { source ->
            val o=validateExtension(source)
            val list=o.getJSONArray("values")
            for(i in 0 until list.length()) { val s=list.getJSONObject(i);r.register(Symbol("extensions.${o.getString("name")}.${s.getString("name")}",s.getString("id"),s.optString("description","Extension value"),version=1)) }
        }
    }
    fun validateExtension(source: String): JSONObject {
        require(source.length<=128_000);val o=JSONObject(source);require(o.getInt("schema")==1 && o.getInt("sdk")==1) {"Extension requires a different SDK version"}
        require(o.getString("name").matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")))
        val list=o.getJSONArray("values");require(list.length()<=200)
        val names=mutableSetOf<String>()
        for(i in 0 until list.length()) { val v=list.getJSONObject(i);val n=v.getString("name");require(n.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) && names.add(n));require(v.getString("id").length<=1000) }
        return o
    }
}
