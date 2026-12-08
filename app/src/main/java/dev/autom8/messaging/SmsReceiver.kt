package dev.autom8.messaging

import android.content.*
import android.provider.Telephony
import dev.autom8.autom8
import dev.autom8.data.Message
import dev.autom8.runtime.Scheduler

/** Carrier SMS only. No RCS, default-app reassignment or private-app database access. */
class SmsReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action!=Telephony.Sms.Intents.SMS_RECEIVED_ACTION || "sms" !in context.autom8.integrations.captureApps())return
        val parts=Telephony.Sms.Intents.getMessagesFromIntent(intent);if(parts.isEmpty())return
        val number=parts.first().originatingAddress.orEmpty().replace(Regex("[^+0-9]"),"")
        if(!number.matches(Regex("[+0-9][0-9]{2,20}")))return
        val store=context.autom8.integrations
        val chatId=NotificationMessages.hash("sms|$number")
        val time=parts.first().timestampMillis;val text=parts.joinToString("") {it.messageBody.orEmpty()}.take(16000)
        val old=store.chats().find {it.id==chatId}
        val chat=store.observeChat(chatId,"sms",old?.title ?: number,number,"tel:$number",false,"",true,time)
        val id=NotificationMessages.hash("$chatId|$time|$text")
        if(!store.record(Message(id,chat.id,number,text,time,"incoming","")))return
        context.autom8.refreshRegistry()
        Scheduler.dispatch(context,"messages.received",mapOf("messageId" to id,"conversationId" to chat.id,"conversation" to mapOf("__symbol" to "chats.${chat.alias}"),"sender" to number,"text" to text.take(1000),"isGroup" to false,"canReply" to true),id)
    }
}
