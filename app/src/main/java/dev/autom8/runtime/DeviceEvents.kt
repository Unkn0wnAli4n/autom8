package dev.autom8.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.autom8.autom8

class DeviceEvents: BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) {
        when(intent.action) {
            Intent.ACTION_POWER_CONNECTED -> {Scheduler.dispatch(context,"power.connected");Thread {runCatching {BatterySaver.plugged(context)}}.start()}
            Intent.ACTION_POWER_DISCONNECTED -> Scheduler.dispatch(context,"power.disconnected")
            // After an update (its own included) the app is started again here, and starting it brings the engine back (see Autom8App).
            Intent.ACTION_MY_PACKAGE_REPLACED -> {Scheduler.restore(context);if(RuntimeService.enabled(context))RuntimeService.start(context)}
            Intent.ACTION_BOOT_COMPLETED -> {Scheduler.restore(context);if(RuntimeService.enabled(context))RuntimeService.start(context);Scheduler.dispatch(context,"device.boot")}
            Intent.ACTION_BATTERY_CHANGED -> {
                val level=intent.getIntExtra("level",-1)
                val previous=context.autom8.db.get("engine","batteryPercent")
                context.autom8.db.set("engine","batteryPercent",level)
                if(previous!=level && previous!=null)Scheduler.dispatch(context,"battery.changed",mapOf("percent" to level))
            }
            Intent.ACTION_SCREEN_ON -> {runCatching {Gestures.onWake(context)};Scheduler.dispatch(context,"screen.on")}
            Intent.ACTION_SCREEN_OFF -> Scheduler.dispatch(context,"screen.off")
            // Switched by hand (for suggested automations); the first, sticky one is only the current state.
            android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,android.media.AudioManager.RINGER_MODE_CHANGED_ACTION -> if(!isInitialStickyBroadcast)dev.autom8.system.Habits.onBroadcast(context,intent)
        }
    }
}
class NotificationEvents: NotificationListenerService() {
    override fun onListenerConnected() {
        dev.autom8.messaging.MessageNotificationAccess.current=this
        dev.autom8.system.MediaWatch.start(this)
        activeNotifications.orEmpty().filter {it.packageName!=packageName}.forEach {capture(it)}
    }
    private fun capture(sbn:StatusBarNotification) {try {dev.autom8.messaging.NotificationMessages.receive(this,sbn)} catch(e:Exception) {autom8.db.set("integration_errors","messages",autom8.secrets.redact(e.message.orEmpty()))}}
    override fun onListenerDisconnected() {dev.autom8.system.MediaWatch.stop();if(dev.autom8.messaging.MessageNotificationAccess.current===this)dev.autom8.messaging.MessageNotificationAccess.current=null}
    override fun onDestroy() {if(dev.autom8.messaging.MessageNotificationAccess.current===this)dev.autom8.messaging.MessageNotificationAccess.current=null;super.onDestroy()}
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if(sbn.packageName==packageName) return
        if(sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY!=0) return
        val s=autom8.registry.symbols().find {it.path.startsWith("apps.") && it.canonical==sbn.packageName}
        val extras=sbn.notification.extras
        Scheduler.dispatch(this,"notification.removed",mapOf("app" to s?.let {mapOf("__symbol" to it.path)},"package" to sbn.packageName,"appName" to (s?.description ?: dev.autom8.system.PhoneFeatures.appLabel(this,sbn.packageName)),
            "title" to extras.getCharSequence("android.title")?.toString().orEmpty().take(200),"key" to sbn.key,"ongoing" to sbn.isOngoing)+dev.autom8.system.NotificationActions.live(sbn,this),"${sbn.key}:removed:${System.currentTimeMillis()/2000}")
    }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if(sbn.packageName==packageName) return // prevent self-trigger feedback loops
        val app=autom8
        capture(sbn)
        // A group's summary repeats what its notifications already said (it would run automations twice).
        if(sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY!=0) return
        val s=app.registry.symbols().find {it.path.startsWith("apps.") && it.canonical==sbn.packageName}
        val extras=sbn.notification.extras
        // The newest line of a conversation, else the expanded text, else the one-line text.
        val lines=runCatching {@Suppress("DEPRECATION") extras.getParcelableArray("android.messages")?.mapNotNull {(it as? android.os.Bundle)?.getCharSequence("text")?.toString()}}.getOrNull().orEmpty()
        val text=(lines.lastOrNull() ?: extras.getCharSequence("android.bigText")?.toString()?.takeIf {it.isNotBlank()} ?: extras.getCharSequence("android.text")?.toString()).orEmpty()
        val payload=mapOf("app" to s?.let {mapOf("__symbol" to it.path)},"package" to sbn.packageName,"appName" to (s?.description ?: dev.autom8.system.PhoneFeatures.appLabel(this,sbn.packageName)),"title" to extras.getCharSequence("android.title")?.toString().orEmpty().take(200),"text" to text.take(1000),
            "key" to sbn.key,"ongoing" to sbn.isOngoing,"category" to sbn.notification.category,"actions" to sbn.notification.actions.orEmpty().map {it.title?.toString().orEmpty()},"canReply" to sbn.notification.actions.orEmpty().any {a->a.remoteInputs.orEmpty().any {it.allowFreeFormInput}})
        val live=dev.autom8.system.NotificationActions.live(sbn,this)
        // Apps re-post the same notification (progress, "typing…"): the same words again within a few seconds count once.
        // One with a running clock or a bar re-posts as it ticks: only a new title, a clock started or stopped, or a tenth more of the bar counts.
        val ticking=live["clock"]!=null || live["progress"]!=null
        val key=if(ticking) "${sbn.key}:${payload["title"]}:${(text+live["shortText"]).hashCode()}:${live["clock"]}:${(live["progress"] as? Map<*,*>)?.let {p->((p["value"] as Int)*10/maxOf(1,p["max"] as Int))}}"
            else "${sbn.key}:${(payload["title"].toString()+text).hashCode()}:${sbn.postTime/4000}"
        Scheduler.dispatch(this,"notification.received",payload+live,key)
        Scheduler.dispatch(this,"notification.words",payload+live,key)
    }
}
