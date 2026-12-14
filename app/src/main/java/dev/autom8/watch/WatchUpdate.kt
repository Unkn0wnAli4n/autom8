package dev.autom8.watch

import android.content.Context
import dev.autom8.autom8
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Keeps Autom8 on the watch in step with this app. The watch app that was built alongside this one travels inside it
 * (assets/watch/autom8-watch.apk). Whenever the watch says hello and its version is older, it is offered the newer one:
 * it fetches the file over the watch link and installs it itself. A watch app from before this existed doesn't answer
 * the offer and stays as it is until it's installed once by hand.
 */
object WatchUpdate {
    private const val ASSET = "watch/autom8-watch.apk"
    class Carried(val file: File, val version: Long, val name: String, val size: Long, val sha256: String)
    @Volatile private var carried: Carried? = null
    @Volatile private var looked = false
    @Volatile private var offeredAt = 0L
    @Volatile private var askedAt = 0L
    @Volatile private var tickedAt = 0L

    /** The watch app inside this app, unpacked once per app update. Null when this build carries none. */
    fun carried(context: Context): Carried? {
        if (looked) return carried
        synchronized(this) {
            if (looked) return carried
            carried = runCatching {
                val app = context.applicationContext
                val mine = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
                val file = File(app.cacheDir, "watch-$mine.apk")
                if (!file.exists()) { app.cacheDir.listFiles { f -> f.name.startsWith("watch-") && f.name.endsWith(".apk") }?.forEach { it.delete() }
                    val part = File(app.cacheDir, "watch.part"); app.assets.open(ASSET).use { i -> part.outputStream().use { i.copyTo(it) } }; part.renameTo(file) }
                val info = app.packageManager.getPackageArchiveInfo(file.path, 0) ?: error("unreadable")
                val digest = MessageDigest.getInstance("SHA-256"); file.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; digest.update(b, 0, n) } }
                Carried(file, info.longVersionCode, info.versionName ?: "", file.length(), digest.digest().joinToString("") { "%02x".format(it) })
            }.getOrNull()
            looked = true
            return carried
        }
    }

    fun auto(context: Context) = context.autom8.db.get("settings", "watch.autoUpdate") != false
    /** The version the watch last said it has (0 = a watch app from before it said). */
    fun watchVersion(context: Context): Long = ((context.autom8.db.get("engine", "watch.status") as? Map<*, *>)?.get("version") as? Number)?.toLong() ?: 0
    fun canUpdate(context: Context) = (context.autom8.db.get("engine", "watch.status") as? Map<*, *>)?.get("canUpdate") == true
    fun state(context: Context): Map<*, *> = (context.autom8.db.get("engine", "watch.update") as? Map<*, *>).orEmpty()

    /** Offers the watch the carried app if it's newer than what the watch has. Returns what was done, in words. */
    fun check(context: Context, byHand: Boolean = false): String {
        val c = carried(context) ?: return "This build of Autom8 doesn't carry a watch app."
        if (!canUpdate(context)) return "The watch app is too old to update itself. Update it once from Settings → Updates; after that it keeps itself up to date."
        val have = watchVersion(context)
        if (have >= c.version) return "The watch app is up to date."
        if (!byHand && !auto(context)) return "A newer watch app is ready."
        val now = System.currentTimeMillis()
        // The watch says hello often; an offer it turned down (in use, low battery) is made again after a while, not every time.
        if (!byHand && now - offeredAt < 20 * 60_000L) return "Already offered."
        offeredAt = now
        val sent = Watch.send(context, "update", JSONObject().put("version", c.version).put("size", c.size).put("sha256", c.sha256).put("force", byHand))
        if (sent) note(context, "offered", "", c.version)
        if (!sent) offeredAt = 0      // nothing was offered: try again as soon as the watch is back
        return if (sent) "Sent to the watch. It installs by itself in a minute or two." else "The watch isn't reachable."
    }

    /**
     * Called every little while by the background engine, so a watch that's behind is brought up to date without anyone
     * opening anything: straight after this app itself was updated, and again every half hour for as long as the watch
     * hasn't taken it (out of reach, in use, nearly flat). Costs one stored-value read when there's nothing to do.
     */
    fun tick(context: Context) {
        if (context.autom8.db.get("engine", "watch.status") == null || !auto(context) || !canUpdate(context)) return
        val now = System.currentTimeMillis(); if (now - tickedAt < 30 * 60_000L) return
        val c = carried(context) ?: run { tickedAt = now; return }
        if (watchVersion(context) >= c.version) return
        tickedAt = now
        runCatching { check(context) }
    }

    /**
     * Where the watch app stands, for the screens that show it. [kind] is one of: none (no watch app carried, or no watch
     * at all), missing (a watch is connected but has no Autom8), stuck (its Autom8 is older and can't fetch a new one
     * itself), ready (older, and it can), current, away (a watch with Autom8 is known but not in reach).
     */
    class Overview(val kind: String, val carried: Carried?, val watch: String, val have: Long, val haveName: String, val state: Map<*, *>)

    /** Asks Play services which watches are connected, so not on the main thread. */
    fun overview(context: Context): Overview {
        val app = context.applicationContext; val c = carried(app)
        fun <T> wait(task: com.google.android.gms.tasks.Task<T>) = runCatching { com.google.android.gms.tasks.Tasks.await(task, 5, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
        val near = wait(com.google.android.gms.wearable.Wearable.getNodeClient(app).connectedNodes).orEmpty()
        val with = wait(com.google.android.gms.wearable.Wearable.getCapabilityClient(app).getCapability("autom8_watch", com.google.android.gms.wearable.CapabilityClient.FILTER_REACHABLE))?.nodes.orEmpty()
        // What the watch last said may be from before an update: while it looks behind, ask it again now and then.
        val stale = (app.autom8.db.get("engine", "watch.status") as? Map<*, *>).isNullOrEmpty() || (c != null && watchVersion(app) < c.version)
        if (with.isNotEmpty() && stale && System.currentTimeMillis() - askedAt > 15_000) { askedAt = System.currentTimeMillis(); runCatching { Watch.status(app) } }
        val status = (app.autom8.db.get("engine", "watch.status") as? Map<*, *>).orEmpty()
        val have = watchVersion(app); val name = (with.firstOrNull() ?: near.firstOrNull())?.displayName.orEmpty()
        val kind = when {
            c == null -> "none"
            with.isEmpty() && near.isNotEmpty() -> "missing"
            with.isEmpty() -> if (status.isEmpty()) "none" else "away"
            have >= c.version -> "current"
            canUpdate(app) -> "ready"
            else -> "stuck"
        }
        return Overview(kind, c, name, have, status["versionName"]?.toString().orEmpty(), state(app))
    }

    fun note(context: Context, state: String, detail: String, version: Long) =
        context.autom8.db.set("engine", "watch.update", mapOf("state" to state, "detail" to detail, "version" to version, "at" to System.currentTimeMillis()))

    /** The watch is fetching the file: write it down the channel it opened. */
    fun serve(context: Context, channel: com.google.android.gms.wearable.ChannelClient.Channel) {
        val app = context.applicationContext; val client = com.google.android.gms.wearable.Wearable.getChannelClient(app)
        Thread({
            try {
                val c = carried(app) ?: error("no watch app carried")
                if (channel.path.substringAfterLast('/').toLongOrNull() != c.version) error("the watch asked for another version")
                com.google.android.gms.tasks.Tasks.await(client.getOutputStream(channel), 15, java.util.concurrent.TimeUnit.SECONDS).use { out -> c.file.inputStream().use { it.copyTo(out, 32 * 1024) }; out.flush() }
            } catch (e: Exception) { android.util.Log.w("Autom8Watch", "sending the watch app failed: ${e.message}"); note(app, "failed", e.message ?: "Couldn't send it", 0) }
            finally { runCatching { client.close(channel) } }
        }, "watch-apk").start()
    }
}
