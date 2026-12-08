package dev.autom8.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.TelecomManager
import dev.autom8.autom8
import dev.autom8.messaging.People

/** phone.call / answer / hangUp. Calls go through Android's dialer (CALL_PHONE), answering and ending through Telecom. */
object PhoneCalls {
    /** A number from people.Name, a contact's name, or a number. */
    fun number(context: Context, to: Any?, symbol: (Any?) -> String): String {
        (to as? Map<*, *>)?.let { m ->
            val p = People.get(context.autom8.db, symbol(m)) ?: error("Unknown person")
            return People.phoneNumber(p.phone.ifBlank { p.whatsappNumber }.ifBlank { error("${p.name} has no phone number saved") })
        }
        val text = to?.toString()?.trim().orEmpty()
        require(text.isNotEmpty()) { "phone.call needs to = a number, people.Name or a contact's name" }
        if (text.replace(Regex("[\\s()\\-.+]"), "").all { it.isDigit() }) return People.phoneNumber(text)
        val hit = CalendarAccess.contacts(context, text, 5).firstOrNull { (it["phones"] as? List<*>)?.isNotEmpty() == true } ?: error("No contact called “$text” with a phone number")
        return People.phoneNumber((hit["phones"] as List<*>).first().toString())
    }

    fun call(context: Context, number: String, speaker: Boolean): Map<String, Any?> {
        require(context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) { "Allow Autom8 to make calls: Settings → Permissions → Phone calls" }
        context.startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, speaker))
        return mapOf("calling" to number)
    }

    @Suppress("MissingPermission", "DEPRECATION")
    fun answer(context: Context): Map<String, Any?> {
        require(context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) { "Allow Autom8 to answer calls: Settings → Permissions → Phone calls" }
        val t = context.getSystemService(TelecomManager::class.java)
        val ringing = t.isInCall
        t.acceptRingingCall()
        return mapOf("answered" to ringing)
    }

    @Suppress("MissingPermission", "DEPRECATION")
    fun hangUp(context: Context): Map<String, Any?> {
        require(context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) { "Allow Autom8 to end calls: Settings → Permissions → Phone calls" }
        return mapOf("ended" to context.getSystemService(TelecomManager::class.java).endCall())
    }
}
