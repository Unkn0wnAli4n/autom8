package dev.autom8.messaging

import android.Manifest
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.view.accessibility.AccessibilityNodeInfo
import dev.autom8.autom8
import dev.autom8.data.Database
import dev.autom8.system.ScreenAdapter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Someone saved on this device so automations can message them first. Any field may be empty. */
data class Person(val id: String, val name: String, val phone: String = "", val whatsapp: String = "", val discord: String = "", val notes: String = "") {
    /** Registry name: people.<Alias> */
    val alias: String get() = name.replace(Regex("[^A-Za-z0-9_]"), "").ifEmpty { "Person" }.let { if (it.first().isDigit()) "P$it" else it }.take(48)
    val whatsappNumber: String get() = whatsapp.ifBlank { phone }
    fun view() = mapOf("id" to id, "name" to name, "phone" to phone.ifBlank { null }, "whatsapp" to whatsappNumber.ifBlank { null }, "discord" to discord.ifBlank { null }, "notes" to notes.ifBlank { null })
}

object People {
    private const val NS = "people"
    fun all(db: Database): List<Person> = db.values(NS).mapNotNull { (k, v) -> (v as? Map<*, *>)?.let { fromMap(k, it) } }.sortedBy { it.name.lowercase() }
    fun get(db: Database, id: String): Person = (db.get(NS, id) as? Map<*, *>)?.let { fromMap(id, it) } ?: error("That person is no longer saved. Check Settings → Messaging → People.")
    fun save(db: Database, p: Person): Person {
        require(p.name.isNotBlank()) { "Give the person a name" }
        if (p.phone.isNotBlank()) phoneNumber(p.phone)
        if (p.whatsapp.isNotBlank()) phoneNumber(p.whatsapp)
        if (p.discord.isNotBlank()) require(p.discord.matches(Regex("\\d{15,21}"))) { "A Discord user ID is a long number. In Discord: Settings → Advanced → Developer mode, then long-press the person → Copy user ID." }
        require(p.phone.isNotBlank() || p.whatsapp.isNotBlank() || p.discord.isNotBlank()) { "Add a phone number, WhatsApp number or Discord user ID" }
        require(all(db).none { it.id != p.id && it.alias == p.alias }) { "Someone called ${p.alias} is already saved" }
        db.set(NS, p.id, mapOf("name" to p.name.trim().take(80), "phone" to p.phone.trim(), "whatsapp" to p.whatsapp.trim(), "discord" to p.discord.trim(), "notes" to p.notes.take(300)))
        return p
    }
    fun delete(db: Database, id: String) = db.removeValue(NS, id)
    fun newId() = UUID.randomUUID().toString()
    private fun fromMap(id: String, m: Map<*, *>) = runCatching { Person(id, m["name"].toString(), m["phone"]?.toString().orEmpty(), m["whatsapp"]?.toString().orEmpty(), m["discord"]?.toString().orEmpty(), m["notes"]?.toString().orEmpty()) }.getOrNull()

    /** Digits with an optional leading +, e.g. "+44 7700 900123" → "+447700900123". */
    fun phoneNumber(raw: String): String {
        val n = raw.trim().replace(Regex("[\\s()\\-.]"), "")
        require(n.matches(Regex("\\+?[0-9]{3,20}"))) { "“$raw” isn't a phone number" }
        return n
    }
    /**
     * The number with its country code (+44…), which WhatsApp insists on. Contacts are mostly saved the local way
     * (07700 900123): the country comes from the SIM, then the network, then the phone's region.
     */
    fun international(context: Context, raw: String): String {
        val n = phoneNumber(raw)
        if (n.startsWith("+")) return n
        if (n.startsWith("00")) return "+" + n.drop(2)
        val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
        val country = listOf(tm?.simCountryIso, tm?.networkCountryIso, java.util.Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }?.uppercase() ?: return n
        android.telephony.PhoneNumberUtils.formatNumberToE164(n, country)?.let { return it }
        // Android only converts numbers it believes are real; for the rest, swap the leading 0 for the country's code.
        val code = mapOf("GB" to "44", "IE" to "353", "FR" to "33", "DE" to "49", "NL" to "31", "BE" to "32", "AU" to "61", "NZ" to "64", "PK" to "92", "IN" to "91", "ZA" to "27")[country]
        return if (code != null && n.startsWith("0") && n.length >= 9) "+" + code + n.drop(1) else n
    }

    // ------------------------------------------------------------ SMS

    fun sms(context: Context, number: String, text: String): Map<String, Any?> {
        require(dev.autom8.Edition.sms) { "Texts (SMS): " + dev.autom8.Edition.MISSING.lowercase() }
        require(context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) { "Autom8 isn't allowed to send texts yet. Open the add-on and tap Finish setting up, or allow SMS in Settings → Messaging → Carrier SMS." }
        require(text.isNotBlank() && text.length <= 4000) { "SMS text must be 1–4000 characters" }
        val manager = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = manager.divideMessage(text); manager.sendMultipartTextMessage(phoneNumber(number), null, parts, null, null)
        return mapOf("requested" to true, "deliveryConfirmed" to false, "parts" to parts.size, "to" to phoneNumber(number))
    }

    // ------------------------------------------------------------ WhatsApp

    /**
     * Opens the chat with [text] typed in. With [send] it presses WhatsApp's send button through Autom8's
     * accessibility service, then goes back to the home screen if [close].
     *
     * A locked phone can't show WhatsApp, so then the chat is opened on Autom8's hidden
     * background screen instead and sent from there; that needs Shizuku. [press] = false stops short of pressing Send.
     */
    fun whatsapp(context: Context, number: String, text: String, send: Boolean, business: Boolean, close: Boolean, press: Boolean = true, background: Boolean? = null, check: () -> Unit): Map<String, Any?> {
        require(text.isNotBlank() && text.length <= 65_000) { "Message text is empty" }
        val digits = international(context, number).removePrefix("+")
        require(digits.length >= 8 && !digits.startsWith("0")) { "WhatsApp needs the number with its country code, and “$number” couldn't be turned into one. Save it as e.g. +447700900123." }
        val pkg = if (business) "com.whatsapp.w4b" else "com.whatsapp"
        val screen = if (send) ScreenAdapter.requireEnabled() else null
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val link = "https://api.whatsapp.com/send?phone=$digits&text=" + Uri.encode(text)
        // Locked (or asked to): on the hidden screen, where the lock screen isn't in the way.
        val hidden = if (send && (background ?: locked)) try {
            dev.autom8.system.HiddenScreen.start(context, "whatsapp.send", "WhatsApp message", java.util.UUID.randomUUID().toString())
        } catch (e: Exception) {
            error(if (locked) "The phone is locked, and WhatsApp can only send from a locked phone through Autom8's background screen, which isn't available (${e.message}). Unlock the phone, or send it as a text message (SMS) instead."
                else "The background screen isn't available: ${e.message}")
        } else null
        try {
            // A sleeping phone's background screen is asleep too: the phone is woken with its own panel kept dark (nothing lights up), as for other background runs.
            if (hidden != null) { runCatching { dev.autom8.system.HiddenScreen.screenOff(context) }; Thread.sleep(700) }
            if (hidden != null) dev.autom8.system.HiddenScreen.input("view", mapOf("uri" to link, "package" to pkg))
            else {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { error(if (business) "WhatsApp Business isn't installed" else "WhatsApp isn't installed") }
            }
            if (screen == null) return mapOf("requested" to true, "opened" to true, "sent" to false)
            fun root() = if (hidden != null) screen.rootFor(hidden.displayId) else screen.rootInActiveWindow
            fun back() { if (hidden != null) runCatching { dev.autom8.system.HiddenScreen.input("key", mapOf("key" to "BACK")) } else screen.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            // Wait for the chat to open with the send button, press it, then confirm the text box emptied.
            val end = System.currentTimeMillis() + (if (hidden != null) 18_000 else 12_000)
            var button: AccessibilityNodeInfo? = null; var seen = ""
            while (System.currentTimeMillis() < end) {
                check(); Thread.sleep(250)
                val root = root() ?: continue
                seen = root.packageName?.toString().orEmpty()
                if (seen != pkg) continue
                button = root.findAccessibilityNodeInfosByViewId("$pkg:id/send").firstOrNull { it.isEnabled && (hidden != null || it.isVisibleToUser) }
                    ?: root.findAccessibilityNodeInfosByText("Send").firstOrNull { it.isClickable && it.className?.contains("Image") == true && (hidden != null || it.isVisibleToUser) }
                if (button != null) break
                // "This number isn't on WhatsApp" dialog
                if (root.findAccessibilityNodeInfosByText("isn't on WhatsApp").isNotEmpty() || root.findAccessibilityNodeInfosByText("not on WhatsApp").isNotEmpty()) { back(); error("+$digits isn't on WhatsApp") }
                if (root.findAccessibilityNodeInfosByText("not a valid phone number").isNotEmpty()) { back(); error("WhatsApp says +$digits is not a valid phone number") }
                // WhatsApp's own lock (fingerprint to open the app) can't be passed in the background.
                if (hidden != null && (root.findAccessibilityNodeInfosByText("WhatsApp is locked").isNotEmpty() || root.findAccessibilityNodeInfosByText("Unlock").isNotEmpty() && root.findAccessibilityNodeInfosByViewId("$pkg:id/entry").isEmpty()))
                    error("WhatsApp is locked with its own fingerprint lock, so it can't be opened while the phone is locked. Unlock the phone, or send it as a text message (SMS) instead.")
            }
            if (button == null && hidden != null) {
                // What was there instead, for the log (so a failure can be understood afterwards).
                val words = ArrayList<String>(); fun walk(n: AccessibilityNodeInfo?, depth: Int) { if (n == null || depth > 14 || words.size > 14) return; (n.text ?: n.contentDescription)?.toString()?.takeIf { it.isNotBlank() }?.let { words += it.take(40) }; for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1) }
                runCatching { walk(root(), 0) }
                android.util.Log.w("Autom8Msg", "WhatsApp on the background screen: showing “$seen”, words on it: $words; windows there: ${runCatching { screen.windowsOnAllDisplays.get(hidden.displayId)?.map { "${it.type}:${it.root?.packageName}" } }.getOrNull()}; screens with windows: ${runCatching { val all = screen.windowsOnAllDisplays; (0 until all.size()).map { "${all.keyAt(it)}=${all.valueAt(it).size}" } }.getOrElse { it.message }} (the background screen is ${hidden.displayId})")
            }
            checkNotNull(button) { if (hidden != null) "WhatsApp didn't open its chat on the background screen" + (if (seen.isNotBlank() && seen != pkg) " ($seen was showing instead)" else "") + ". Unlock the phone, or send it as a text message (SMS) instead."
                else "WhatsApp opened but its Send button didn't appear. The chat is left open with your text typed in." }
            if (!press) return mapOf("requested" to true, "sent" to false, "ready" to true, "background" to (hidden != null))
            check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "WhatsApp didn't accept the Send tap" }
            var confirmed = false
            val confirmEnd = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < confirmEnd) {
                Thread.sleep(200)
                val entry = root()?.findAccessibilityNodeInfosByViewId("$pkg:id/entry")?.firstOrNull() ?: continue
                if (entry.text.isNullOrEmpty() || entry.text.toString() != text) { confirmed = true; break }
            }
            if (close && hidden == null) { Thread.sleep(300); screen.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) }
            return mapOf("requested" to true, "sent" to true, "deliveryConfirmed" to false, "textBoxCleared" to confirmed, "to" to "+$digits", "background" to (hidden != null))
        } finally {
            if (hidden != null) { Thread.sleep(400); runCatching { dev.autom8.system.HiddenScreen.stop(context) } }
        }
    }

    // ------------------------------------------------------------ Discord

    const val DISCORD_TOKEN = "discord.botToken"

    /** DMs a user (or posts in a channel) as your Discord bot. The bot must share a server with the user. */
    fun discord(context: Context, userId: String?, channelId: String?, text: String, deadlineMs: Long): Map<String, Any?> {
        require(text.isNotBlank() && text.length <= 2000) { "Discord messages are 1–2000 characters" }
        val token = context.autom8.secrets.getOrNull(DISCORD_TOKEN) ?: error("Add your Discord bot token in Settings → Messaging → Discord bot first")
        val client = OkHttpClient.Builder().callTimeout(deadlineMs.coerceIn(1000, 30_000), TimeUnit.MILLISECONDS).followRedirects(false).build()
        fun call(path: String, body: JSONObject): JSONObject {
            val req = Request.Builder().url("https://discord.com/api/v10$path").header("Authorization", "Bot $token").header("User-Agent", "DiscordBot (https://autom8.dev, 1)")
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { r ->
                val raw = r.body.string()
                if (!r.isSuccessful) {
                    val msg = runCatching { JSONObject(raw).optString("message") }.getOrNull().orEmpty()
                    error(when (r.code) {
                        401 -> "Discord rejected the bot token. Check it in Settings → Messaging → Discord bot."
                        403 -> "Discord refused ($msg). The bot must share a server with this person, and they must allow DMs from server members."
                        404 -> "Discord couldn't find that user or channel"
                        429 -> "Discord rate limit: try again shortly"
                        else -> "Discord returned HTTP ${r.code} $msg"
                    })
                }
                return JSONObject(raw)
            }
        }
        try {
            val channel = channelId?.takeIf { it.isNotBlank() } ?: call("/users/@me/channels", JSONObject().put("recipient_id", userId ?: error("Choose who to message"))).getString("id")
            val m = call("/channels/$channel/messages", JSONObject().put("content", text).put("allowed_mentions", JSONObject().put("parse", org.json.JSONArray())))
            return mapOf("requested" to true, "sent" to true, "deliveryConfirmed" to true, "messageId" to m.optString("id"), "channel" to channel)
        } finally { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
}
