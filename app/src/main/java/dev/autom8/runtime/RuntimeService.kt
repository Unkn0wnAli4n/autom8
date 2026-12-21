package dev.autom8.runtime

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.*
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.autom8.MainActivity
import dev.autom8.R
import dev.autom8.autom8

/** User-visible continuous monitoring. WorkManager owns durable individual executions. */
class RuntimeService: Service() {
    private val receiver=DeviceEvents()
    private var network: ConnectivityManager.NetworkCallback?=null
    private var vpnNetwork: ConnectivityManager.NetworkCallback?=null
    private val handler=Handler(Looper.getMainLooper())
    private var lastApp=""
    private var monitors: EngineMonitors?=null
    private var lastSsid: String?=null
        set(v) {field=v;currentSsid=v}
    /** Engine clock: time-based triggers and starting/stopping optional monitors, once a minute (plus a doze-proof alarm). */
    private val clock=object: Runnable {
        override fun run() {
            Thread {
                runCatching {TriggerOptions.tick(this@RuntimeService)};runCatching {monitors?.refresh()};Clock.schedule(this@RuntimeService)
                // The newer watchers: each returns at once when it has nothing to do.
                val c=applicationContext
                runCatching {PhoneWatch.tick(c)}
                val n=++ticks
                runCatching {Gestures.sync(c)};runCatching {dev.autom8.system.BluetoothDevices.start(c)};runCatching {dev.autom8.watch.Watch.tick(c)};runCatching {dev.autom8.messaging.Mail.tick(c)};runCatching {Gestures.syncAnywhere(c)}
                // Every couple of minutes is plenty for these (they read the calendar and the notification list).
                if(n%4==0 && screenOn()) runCatching {dev.autom8.system.RunWidget.refresh(c)}
                if(n%2==0 && screenOn()) runCatching {dev.autom8.system.ValuesWidget.refresh(c)}      // nobody sees the widget with the screen off
                if(n%4==0) runCatching {dev.autom8.health.Health.tick(c)}
                if(n%40==0) {runCatching {dev.autom8.safety.Backup.tick(c)}}
                if(n%60==0) runCatching {Energy.check(c)}   // about once an hour: warn about anything using a lot of battery
            }.start()
            lastTick=System.currentTimeMillis()
            // With the screen off nothing here is urgent to the half minute (timed triggers have their own alarm), so it looks half as often.
            handler.postDelayed(this,if(screenOn()) 30_000 else 60_000)
        }
    }
    private var ticks=0
    private var wantedAt=0L;private var wantedWas=false
    /** Does anything use "app opened/closed"? (Looked up at most every ten seconds.) */
    private fun wanted(): Boolean {val now=System.currentTimeMillis();if(now-wantedAt>10_000) {wantedAt=now;wantedWas=runCatching {TriggerSlots.all(this).any {it.enabled && (it.trigger=="app.foreground" || it.trigger=="app.closed")}}.getOrDefault(false)};return wantedWas}
    private var lastTick=0L
    private fun screenOn()=runCatching {getSystemService(PowerManager::class.java).isInteractive}.getOrDefault(true)
    /** The screen came on: pick the faster pace back up at once (the app-in-front watcher stops entirely while it's off). */
    private val screen=object: BroadcastReceiver() {
        override fun onReceive(c: Context,i: Intent) {
            handler.removeCallbacks(appWatch);handler.post(appWatch)
            if(System.currentTimeMillis()-lastTick>30_000) {handler.removeCallbacks(clock);handler.post(clock)}
        }
    }
    private val appWatch=object: Runnable {
        override fun run() {
            val following=PhoneWatch.needsFront(this@RuntimeService)
            val on=screenOn()
            if(following) runCatching {PhoneWatch.onFront(this@RuntimeService,lastApp,on)}
            // No app comes to the front while the screen is off: stop asking until it's back on.
            if(!on) return
            // The accessibility service is told the moment an app comes to the front, so while it's connected nothing is asked of
            // Android here at all (see frontSeen). Without it: the old way, asking every two seconds.
            val told=dev.autom8.system.ScreenAdapter.current!=null
            if(!told && (following || TriggerSlots.all(this@RuntimeService).any {it.enabled && (it.trigger=="app.foreground" || it.trigger=="app.closed")})) {
                try {
                    val usage=getSystemService(android.app.usage.UsageStatsManager::class.java)
                    val events=usage.queryEvents(System.currentTimeMillis()-5000,System.currentTimeMillis())
                    val event=android.app.usage.UsageEvents.Event();var pkg=""
                    while(events.hasNextEvent()) {events.getNextEvent(event);if(event.eventType==android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED)pkg=event.packageName.orEmpty()}
                    front(pkg)
                } catch(e: Exception) {lastError=e.message}
            }
            // Timing how long an app has been in front still needs a regular beat; otherwise this only checks back now and then.
            handler.postDelayed(this,if(following || !told) 2000 else 30_000)
        }
    }
    /** An app came to the front: "app closed" for the one before it, "app opened" for this one. */
    private fun front(pkg: String) {
        if(pkg.isEmpty() || pkg==lastApp) return
        if(lastApp.isNotEmpty())Scheduler.dispatch(this,"app.closed",mapOf("package" to lastApp,"app" to autom8.registry.symbols().firstOrNull {it.path.startsWith("apps.") && it.canonical==lastApp}?.let {mapOf("__symbol" to it.path)}))
        lastApp=pkg
        val symbol=autom8.registry.symbols().firstOrNull {it.path.startsWith("apps.") && it.canonical==pkg}
        Scheduler.dispatch(this,"app.foreground",mapOf("app" to symbol?.let {mapOf("__symbol" to it.path)},"package" to pkg))
    }
    override fun onCreate() {
        super.onCreate()
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("engine","Automation engine",NotificationManager.IMPORTANCE_MIN))
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,RuntimeService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Android needs a notification while the engine runs: kept minimised, swipeable, with Hide (turns this notification off; the engine keeps working).
        val hide=PendingIntent.getActivity(this,2,Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName).putExtra(android.provider.Settings.EXTRA_CHANNEL_ID,"engine").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_IMMUTABLE)
        val notification=NotificationCompat.Builder(this,"engine").setSmallIcon(R.drawable.ic_autom8).setContentTitle("Autom8 is watching your triggers").setSilent(true).setPriority(NotificationCompat.PRIORITY_MIN).setOngoing(false).setContentIntent(open).addAction(0,"Pause engine",stop).addAction(0,"Hide",hide).build()
        if(Build.VERSION.SDK_INT>=34)startForeground(40,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(40,notification)
        running=true;lastError=null
        // Device events, and what is switched by hand (for suggested automations).
        ContextCompat.registerReceiver(this,receiver,IntentFilter().apply {addAction(Intent.ACTION_POWER_CONNECTED);addAction(Intent.ACTION_POWER_DISCONNECTED);addAction(Intent.ACTION_BATTERY_CHANGED);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);addAction(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION)},ContextCompat.RECEIVER_NOT_EXPORTED)
        val callback=object: ConnectivityManager.NetworkCallback(if(Build.VERSION.SDK_INT>=31) FLAG_INCLUDE_LOCATION_INFO else 0) {
            override fun onAvailable(network: Network) {Scheduler.dispatch(this@RuntimeService,"connectivity.changed")}
            override fun onLost(network: Network) {Scheduler.dispatch(this@RuntimeService,"connectivity.changed");lastSsid?.let {Scheduler.dispatch(this@RuntimeService,"wifi.disconnected",mapOf("ssid" to it))};lastSsid=null}
            override fun onCapabilitiesChanged(network: Network,caps: NetworkCapabilities) {
                // Wi-Fi network name (Android shares it only with location permission).
                val wifi=if(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) (caps.transportInfo as? android.net.wifi.WifiInfo)?.ssid?.trim('"')?.takeIf {it.isNotBlank() && it!="<unknown ssid>"} else null
                if(wifi!=lastSsid) {
                    lastSsid?.let {Scheduler.dispatch(this@RuntimeService,"wifi.disconnected",mapOf("ssid" to it))}
                    if(wifi!=null)Scheduler.dispatch(this@RuntimeService,"wifi.connected",mapOf("ssid" to wifi))
                    lastSsid=wifi
                }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback);network=callback
        // VPN up / down (any app's).
        val vpnCallback=object: ConnectivityManager.NetworkCallback() {
            val up=java.util.Collections.synchronizedSet(HashSet<Network>())
            val since=System.currentTimeMillis()   // a VPN that's already up when the engine starts isn't a "connected" event
            override fun onAvailable(n: Network) {if(up.isEmpty() && System.currentTimeMillis()-since>3000)Scheduler.dispatch(this@RuntimeService,"vpn.connected",dev.autom8.system.Vpn.status(this@RuntimeService));up+=n}
            override fun onLost(n: Network) {up-=n;if(up.isEmpty())Scheduler.dispatch(this@RuntimeService,"vpn.disconnected")}
        }
        runCatching {getSystemService(ConnectivityManager::class.java).registerNetworkCallback(android.net.NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),vpnCallback);vpnNetwork=vpnCallback}
        live=this
        handler.post(appWatch)
        ContextCompat.registerReceiver(this,screen,IntentFilter(Intent.ACTION_SCREEN_ON),ContextCompat.RECEIVER_NOT_EXPORTED)
        monitors=EngineMonitors(this);handler.post(clock)
    }
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        if(intent?.action=="stop") {autom8.db.set("settings","engineEnabled",false);stopSelf();return START_NOT_STICKY}
        return START_STICKY
    }
    override fun onBind(intent: Intent?)=null
    override fun onDestroy() {
        live=null;running=false;handler.removeCallbacks(appWatch);handler.removeCallbacks(clock);runCatching {unregisterReceiver(screen)};monitors?.stopAll();monitors=null
        unregisterReceiver(receiver);network?.let {getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)};vpnNetwork?.let {runCatching {getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)}}
        super.onDestroy()
    }
    companion object {
        @Volatile private var live: RuntimeService?=null
        /** From the accessibility service: this app's screen just came to the front on the real display. */
        fun frontSeen(pkg: String) {val s=live ?: return;s.handler.post {if(s.wanted()) s.front(pkg) else s.lastApp=pkg}}
        /** The Wi-Fi network the engine last saw (null when not on Wi-Fi or the name is hidden). */
        @Volatile var currentSsid: String?=null
        // Compose snapshot state, so every screen showing the engine updates the moment it starts or stops.
        private val runningState=androidx.compose.runtime.mutableStateOf(false)
        private val errorState=androidx.compose.runtime.mutableStateOf<String?>(null)
        var running: Boolean get()=runningState.value; set(v) {runningState.value=v}
        var lastError: String? get()=errorState.value; set(v) {errorState.value=v}
        fun enabled(context: Context)=context.autom8.db.get("settings","engineEnabled")!=false
        fun start(context: Context): Boolean = try {
            context.autom8.db.set("settings","engineEnabled",true)
            ContextCompat.startForegroundService(context,Intent(context,RuntimeService::class.java));true
        } catch(e: Exception) {lastError=e.message;false}
        fun stop(context: Context) {context.autom8.db.set("settings","engineEnabled",false);context.stopService(Intent(context,RuntimeService::class.java))}
    }
}
