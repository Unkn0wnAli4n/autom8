package dev.autom8.messaging

import android.app.Notification
import android.app.RemoteInput
import android.os.Build
import androidx.core.app.NotificationCompat
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import dev.autom8.autom8
import dev.autom8.data.*
import dev.autom8.runtime.Scheduler
import java.security.MessageDigest

/** Reads only notifications from apps explicitly enabled in Integrations. Never reads another app's private DB. */
object NotificationMessages {
    fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {"%02x".format(it)}
    data class Incoming(val text:String,val sender:String,val senderId:String,val time:Long)
    data class Parsed(val conversationId:String,val title:String,val sender:String,val senderId:String,val group:Boolean,val messages:List<Incoming>,val reply:Boolean)
    fun parse(sbn:StatusBarNotification):Parsed? {
        val n=sbn.notification
        if(n.flags and Notification.FLAG_GROUP_SUMMARY != 0)return null
        val style=NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val textAction=n.actions.orEmpty().any {a->a.remoteInputs.orEmpty().any {it.allowFreeFormInput}}
        val title=(style?.conversationTitle ?: n.extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().trim()
        if(title.isBlank())return null
        val messages=if(style!=null)style.messages.mapNotNull {m->
            val person=m.person
            // MessagingStyle's null sender represents the local user. Do not reply to RemoteInput echo/history.
            if(person==null || m.text.isNullOrBlank())null else Incoming(m.text.toString().take(16000),person.name?.toString().orEmpty(),person.uri.orEmpty(),m.timestamp)
        } else {
            if(!textAction && n.category!=Notification.CATEGORY_MESSAGE)return null
            val text=(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
            if(text.isBlank())emptyList() else listOf(Incoming(text.take(16000),title,"",sbn.postTime))
        }
        if(messages.isEmpty())return null
        val latest=messages.last()
        val identity=n.shortcutId?.takeIf {it.isNotBlank()} ?: sbn.key
        val group=style?.isGroupConversation ?: false
        val participant=if(group)"group:$title" else latest.senderId.ifBlank {latest.sender}
        val id=hash(sbn.packageName+"|"+sbn.user.toString()+"|"+identity+"|"+participant)
        return Parsed(id,title,latest.sender,latest.senderId,style?.isGroupConversation ?: false,messages,textAction)
    }
    fun receive(context:Context,sbn:StatusBarNotification) {
        val app=context.autom8
        if(sbn.packageName !in app.integrations.captureApps())return
        val parsed=parse(sbn) ?: return
        val store=app.integrations
        store.observeChat(parsed.conversationId,sbn.packageName,parsed.title,parsed.sender,parsed.senderId,parsed.group,sbn.key,parsed.reply,sbn.postTime)
        app.refreshRegistry()
        for(incoming in parsed.messages) {
            val id=hash(parsed.conversationId+"|"+incoming.senderId+"|"+incoming.sender+"|"+incoming.time+"|"+incoming.text)
            val m=Message(id,parsed.conversationId,incoming.sender,incoming.text,incoming.time,"incoming",sbn.key)
            if(!store.record(m))continue
            // Reposted historic messages are captured, but only a recent new delivery can trigger an auto-reply.
            if(System.currentTimeMillis()-incoming.time !in 0..300000)continue
            val chat=store.chat(m.chatId)
            val appSymbol=app.registry.symbols().firstOrNull {it.path.startsWith("apps.") && it.canonical==sbn.packageName}
            Scheduler.dispatch(context,"messages.received",mapOf("messageId" to id,"conversationId" to m.chatId,"conversation" to mapOf("__symbol" to "chats.${chat.alias}"),"app" to appSymbol?.let {mapOf("__symbol" to it.path)},"sender" to m.sender,"text" to m.text.take(1000),"isGroup" to chat.group,"canReply" to chat.canReply),id)
        }
    }
    fun reply(context:Context,automation:Automation,messageId:String,text:String,attemptId:String=messageId):Map<String,Any?> {
        require(text.isNotBlank() && text.length<=4000) {"Reply must be 1–4000 characters"}
        val store=context.autom8.integrations;val message=store.message(messageId);store.requireTarget(automation.id,message.chatId)
        val chat=store.chat(message.chatId)
        require(chat.app in store.captureApps()) {"Message capture for this app is disabled"}
        require(System.currentTimeMillis()-message.time in 0..900000) {"This message is too old for a background notification reply"}
        val listener=MessageNotificationAccess.current ?: error("Enable notification access in Tools")
        val active=listener.activeNotifications.firstOrNull {it.key==chat.notificationKey} ?: error("The conversation notification is no longer active. This app needs an active inline-reply notification or a configured official messaging API.")
        val current=parse(active) ?: error("Notification no longer contains a supported message")
        require(current.conversationId==chat.id && current.group==chat.group) {"Conversation changed; reply cancelled"}
        if(!chat.group && chat.senderId.isNotBlank())require(current.senderId==chat.senderId) {"Sender identity changed; reply cancelled"}
        val action=active.notification.actions.orEmpty().firstOrNull {a->a.remoteInputs.orEmpty().any {it.allowFreeFormInput}} ?: error("This app did not provide an inline reply action")
        require(Build.VERSION.SDK_INT<31 || !action.isAuthenticationRequired || !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {"This reply action requires unlocking the phone"}
        require(store.claimReply(attemptId,automation.id,text)) {"This message already has a reply attempt. Unknown outcomes are never retried automatically."}
        try {
            val result=Bundle();action.remoteInputs.filter {it.allowFreeFormInput}.forEach {result.putCharSequence(it.resultKey,text)}
            val intent=Intent();RemoteInput.addResultsToIntent(action.remoteInputs,intent,result);if(Build.VERSION.SDK_INT>=28)RemoteInput.setResultsSource(intent,RemoteInput.SOURCE_FREE_FORM_INPUT)
            action.actionIntent.send(context,0,intent)
            store.finishReply(attemptId,"requested")
            store.record(Message(hash("outgoing|$attemptId"),chat.id,"You",text,System.currentTimeMillis(),"outgoing_requested",chat.notificationKey))
            return mapOf("requested" to true,"deliveryConfirmed" to false,"conversation" to mapOf("__symbol" to "chats.${chat.alias}"))
        } catch(e:Exception) {store.finishReply(attemptId,"unknown",e.message.orEmpty());throw e}
    }
}
/** The singleton handle is refreshed when Android reconnects the listener after process restart. */
object MessageNotificationAccess {
    @Volatile var current:android.service.notification.NotificationListenerService?=null
}
