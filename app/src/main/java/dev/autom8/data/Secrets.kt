package dev.autom8.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Secrets(context: Context) {
    private val prefs=context.getSharedPreferences("encrypted_secrets",Context.MODE_PRIVATE)
    @Synchronized private fun key(): SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        return (ks.getKey("autom8.credentials.v1",null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("autom8.credentials.v1",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun put(name: String,value: String) { require(name.matches(Regex("[A-Za-z0-9_.-]{1,80}")) && value.length in 1..8192); val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());check(prefs.edit().putString(name,Base64.encodeToString(c.iv+c.doFinal(value.toByteArray()),Base64.NO_WRAP)).commit()) }
    fun get(name: String): String { val encoded=prefs.getString(name,null) ?: error("Secret '$name' is not configured. Open Settings → Secrets."); val bytes=Base64.decode(encoded,Base64.NO_WRAP);val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)));return String(c.doFinal(bytes.copyOfRange(12,bytes.size))) }
    /** The secret, or null if it isn't saved. */
    fun getOrNull(name: String): String? = if (prefs.contains(name)) get(name) else null

    /**
     * A secret for an automation or add-on to use: only ones the person made themselves (Settings → Secrets). The app's own
     * keys never reach scripts: the Library sign-in (whoever holds it can publish as you), the backup password, the mail
     * password and other tokens kept for built-in features, and add-ons' secret settings (each add-on gets its own through
     * its settings, never another's).
     */
    fun forScript(name: String): String { require(scriptable(name)) { "Secret “$name” belongs to Autom8 itself and can't be used by automations" }; return get(name) }
    fun forScriptOrNull(name: String): String? { require(scriptable(name)) { "Secret “$name” belongs to Autom8 itself and can't be used by automations" }; return getOrNull(name) }
    fun scriptable(name: String): Boolean = name !in RESERVED && !RESERVED_PREFIXES.any { name.startsWith(it) }
    private val RESERVED = setOf("library.token", "backup.password", "mail.password", "discord.botToken", "elevenlabs.key")
    private val RESERVED_PREFIXES = listOf("addon.", "autom8.", "library.", "backup.")
    fun names()=prefs.all.keys.sorted()
    fun delete(name: String) {prefs.edit().remove(name).commit()}
    fun redact(text: String): String {
        var out=text
        names().forEach { n -> runCatching {get(n)}.getOrNull()?.takeIf {it.isNotEmpty()}?.let { secret ->
            listOf(secret, java.net.URLEncoder.encode(secret,"UTF-8"), Base64.encodeToString(secret.toByteArray(),Base64.NO_WRAP), JSONObjectQuote(secret)).distinct().forEach { out=out.replace(it,"[REDACTED]") }
        } }
        return out.replace(Regex("(?i)(Bearer\\s+)[^\\s\"']+"),"$1[REDACTED]")
    }
    private fun JSONObjectQuote(s: String)=org.json.JSONObject.quote(s).removeSurrounding("\"")
}
