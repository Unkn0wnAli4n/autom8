package dev.autom8.system

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Home Assistant through its REST API: settings → homeassistant.url, and the access token in the secret "homeassistant.token". */
object SmartHome {
    const val TOKEN = "homeassistant.token"
    fun url(context: Context) = (context.autom8.db.get("settings", "homeassistant.url") as? String)?.trimEnd('/')
    fun call(context: Context, name: String, args: Map<String, Any?>): Any? {
        val base = (args["url"] as? String)?.trimEnd('/') ?: url(context) ?: error("Set up Home Assistant in Settings → Smart home")
        val token = context.autom8.secrets.getOrNull(TOKEN) ?: error("Add your Home Assistant access token in Settings → Smart home")
        val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
        val req = when (name) {
            "homeassistant.state" -> {
                val entity = args["entity"]?.toString()?.trim().orEmpty(); require(entity.matches(Regex("[a-z_]+\\.[a-z0-9_]+"))) { "Give an entity like light.kitchen" }
                Request.Builder().url("$base/api/states/$entity").get()
            }
            else -> {
                val service = args["service"]?.toString()?.trim().orEmpty(); require(service.matches(Regex("[a-z_]+\\.[a-z0-9_]+"))) { "Give a service like light.turn_on" }
                val data = ((args["data"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()) + ((args["entity"] as? String)?.let { mapOf("entity_id" to it) } ?: emptyMap())
                Request.Builder().url("$base/api/services/${service.replace('.', '/')}").post(Json.encode(data).toRequestBody("application/json".toMediaType()))
            }
        }.header("Authorization", "Bearer $token").build()
        client.newCall(req).execute().use { r ->
            val body = r.body.string()
            check(r.isSuccessful) { "Home Assistant returned HTTP ${r.code}${if (r.code == 401) " (check the access token)" else ""}" }
            val parsed = runCatching { Json.decode(body) }.getOrNull()
            return if (name == "homeassistant.state") (parsed as? Map<*, *>)?.let { mapOf("state" to it["state"], "attributes" to it["attributes"], "changed" to it["last_changed"]) } else mapOf("ok" to true, "changed" to parsed)
        }
    }
}
