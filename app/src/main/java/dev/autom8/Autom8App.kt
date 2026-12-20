package dev.autom8

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dev.autom8.core.Registry
import dev.autom8.data.*
import dev.autom8.runtime.*

class Autom8App: Application(), androidx.appfunctions.service.AppFunctionConfiguration.Provider {
    /** Lets assistants such as Gemini call AutomationFunctions. */
    override val appFunctionConfiguration get()=androidx.appfunctions.service.AppFunctionConfiguration.Builder().addEnclosingClassFactory(dev.autom8.agent.AutomationFunctions::class.java) {dev.autom8.agent.AutomationFunctions()}.build()
    lateinit var db: Database
    lateinit var secrets: Secrets
    lateinit var integrations: IntegrationStore
    lateinit var assets: AssetStore
    @Volatile private var current: Registry? = null
    val registry: Registry get() = current ?: refreshRegistry()
    @Synchronized fun refreshRegistry(): Registry {
        val r=Registry.builtins();AppCatalog(this).populate(r);Profiles.populate(db,r);dev.autom8.ai.IntelligenceApi.populate(this,r);db.sharedDefinitions().forEach {r.register(dev.autom8.core.Symbol("data.keys.${it.name}",it.id,it.description.ifBlank {"${it.type} · ${it.name}"},dynamic=true))}
        assets.all().forEach {a->runCatching {r.register(dev.autom8.core.Symbol("assets.${a.name}",a.id,"${a.label} · ${a.fileName}",dynamic=true))}}
        // Every automation as automations.Name, so others can run it.
        dev.autom8.data.AutomationRefs.assign(db).forEach {(a,alias)->runCatching {r.register(dev.autom8.core.Symbol("automations.$alias",a.id,a.name,dynamic=true))}}
        runCatching {dev.autom8.data.UserAddons.populate(db,r)}
        current=r;return r
    }
    override fun onCreate() {
        dev.autom8.ui.RunStory.appLabel = { dev.autom8.system.PhoneFeatures.appLabel(this, it) }
        super.onCreate();dev.autom8.runtime.Crashes.install(this);db=Database(this);Thread { db.prune(force = true) }.start()
        // Play: what was bought decides how many add-ons stay on (a refunded unlock goes back to one).
        if (Edition.play) dev.autom8.billing.Store.refresh(this) { owned -> if (!owned && dev.autom8.billing.Store.reached) Thread {
            dev.autom8.billing.Plan.over(this, db).forEach { runCatching { dev.autom8.data.UserAddons.setOn(this, it, false) { a -> a.grants } } } }.start() }
        secrets=Secrets(this);integrations=IntegrationStore(this);assets=AssetStore(this,db);db.recover(runCatching { dev.autom8.runtime.Crashes.onStart(this) }.getOrElse { "Autom8 was closed before it finished." })
        Scheduler.restore(this)
        dev.autom8.agent.RunActivity.refreshDynamic(this)
        // Questions from a run that didn't survive (the app was closed) can't be answered any more.
        runCatching {getSystemService(android.app.NotificationManager::class.java).let {nm->nm.activeNotifications.filter {it.notification.channelId==dev.autom8.system.InputRequests.CHANNEL || it.notification.channelId=="agent"}.forEach {n->nm.cancel(n.tag,n.id)}}}
        dev.autom8.system.NotificationActions.init(this)
        dev.autom8.system.PhoneFeatures.watchTorch(this); dev.autom8.system.PhoneFeatures.watchCamera(this)
        runCatching {dev.autom8.system.Updater.started(this)}
        // UI automation: reconnect it if Android left it switched on but disconnected (after the app was fully closed).
        dev.autom8.system.ScreenAdapter.appContext=this
        if(dev.autom8.system.ScreenAdapter.enabledInSettings(this))dev.autom8.system.AccessibilityKeeper.markWanted(this);dev.autom8.system.AccessibilityKeeper.watch(this)
        Thread {Thread.sleep(1500);dev.autom8.system.AccessibilityKeeper.ensure(this);runCatching {dev.autom8.system.HiddenScreen.restoreAnimations(this)}}.start()
        // After an update or a crash Android can leave notification access "died" without reconnecting: nudge it.
        android.os.Handler(mainLooper).postDelayed({ dev.autom8.system.NotificationActions.ensureConnected(this) }, 4000)
        // The engine comes back by itself after an update or a crash (not only after a reboot), so triggers don't silently stop.
        if(RuntimeService.enabled(this)) runCatching {RuntimeService.start(this)}
        if(db.get("settings","audio8KeepReady")==true) dev.autom8.speech.SpeechBackend.preload(this)
    }
}
val Context.autom8: Autom8App get() = applicationContext as Autom8App
