package dev.autom8.messaging

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SmsManager
import android.os.Build
import dev.autom8.data.Chat

object SmsAdapter {
    private fun address(chat:Chat):String {require(chat.senderId.startsWith("tel:")) {"This conversation does not expose a verified SMS phone number. Choose an SMS contact."};return chat.senderId.removePrefix("tel:").also {require(it.matches(Regex("[+0-9][0-9 ()-]{2,30}"))) {"Invalid SMS address"}}}
    fun read(context:Context,chat:Chat,limit:Int):List<Map<String,Any?>> {
        require(dev.autom8.Edition.sms) {"Texts (SMS): "+dev.autom8.Edition.MISSING.lowercase()}
        require(context.checkSelfPermission(Manifest.permission.READ_SMS)==PackageManager.PERMISSION_GRANTED) {"Android READ_SMS permission is required. Some devices/installers restrict it. RCS and app-private databases are not part of the SMS provider."}
        val number=address(chat)
        return context.contentResolver.query(Telephony.Sms.CONTENT_URI,arrayOf("_id","address","body","date","type"),"address=?",arrayOf(number),"date DESC")?.use {c->buildList {while(c.moveToNext() && size<limit.coerceIn(1,200))add(mapOf("id" to c.getString(0),"sender" to c.getString(1),"text" to c.getString(2),"time" to c.getLong(3),"direction" to if(c.getInt(4)==Telephony.Sms.MESSAGE_TYPE_INBOX)"incoming" else "outgoing"))}}.orEmpty().reversed()
    }
    fun send(context:Context,chat:Chat,text:String):Map<String,Any?> {
        require(dev.autom8.Edition.sms) {"Texts (SMS): "+dev.autom8.Edition.MISSING.lowercase()}
        require(context.checkSelfPermission(Manifest.permission.SEND_SMS)==PackageManager.PERMISSION_GRANTED) {"Android SEND_SMS permission is required. Enable the SMS integration and grant it in Integrations."}
        require(text.isNotBlank() && text.length<=4000)
        val manager=if(Build.VERSION.SDK_INT>=31)context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts=manager.divideMessage(text);manager.sendMultipartTextMessage(address(chat),null,parts,null,null)
        return mapOf("requested" to true,"deliveryConfirmed" to false,"parts" to parts.size)
    }
}
