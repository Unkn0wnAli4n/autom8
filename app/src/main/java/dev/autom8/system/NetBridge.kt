package dev.autom8.system

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

/**
 * Raw network for add-ons that talk to things on the local network or the internet without HTTP: smart plugs, TVs,
 * speakers, game servers, MQTT-ish brokers, home hubs. TCP, UDP (with broadcast and multicast), WebSockets and
 * finding services on the Wi-Fi (mDNS / DNS-SD).
 */
object NetBridge {
    private fun payload(s: Map<*, *>): ByteArray? = s["send"]?.let { AndroidBridge.bytes(it.toString()) } ?: s["sendText"]?.toString()?.toByteArray()
    private fun waitFor(ms: Long, cancelled: () -> Boolean, each: () -> Unit = {}) {
        var left = ms.coerceIn(0, 60_000)
        while (left > 0) { check(!cancelled()) { "Execution cancelled" }; each(); Thread.sleep(minOf(left, 50)); left -= 50 }
    }
    private fun text(b: ByteArray) = String(b, Charsets.UTF_8)

    /** Connects (optionally with TLS), runs {send = "hex"} / {sendText = "…"} / {wait = ms} steps, keeps what comes back. */
    fun tcp(m: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        val host = m["host"]?.toString() ?: error("Give the host"); val port = (m["port"] as? Number)?.toInt() ?: error("Give the port")
        val socket = if (m["tls"] == true) SSLSocketFactory.getDefault().createSocket() else Socket()
        val got = ByteArrayOutputStream()
        socket.use { s ->
            s.connect(InetSocketAddress(host, port), ((m["timeout"] as? Number)?.toInt() ?: 10_000).coerceIn(500, 30_000))
            if (s is javax.net.ssl.SSLSocket) s.startHandshake()
            s.soTimeout = 1
            val buf = ByteArray(8192)
            fun drain() { try { while (got.size() < 4_194_304) { val n = s.getInputStream().read(buf); if (n <= 0) break; got.write(buf, 0, n) } } catch (_: SocketTimeoutException) {} }
            (AndroidBridge.seq(m["steps"]) ?: emptyList()).forEach { st ->
                val step = st as? Map<*, *> ?: error("Each step is a table")
                payload(step)?.let { s.getOutputStream().write(it); s.getOutputStream().flush() }
                (step["wait"] as? Number)?.let { waitFor(it.toLong(), cancelled) { drain() } }
            }
            drain()
        }
        val b = got.toByteArray()
        return mapOf("hex" to AndroidBridge.hex(b), "text" to text(b), "received" to b.size)
    }

    /** Sends one UDP packet (to an address, the whole network with broadcast = true, or a multicast group) and keeps replies for `wait` ms. */
    fun udp(c: Context, m: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        val host = m["host"]?.toString(); val port = (m["port"] as? Number)?.toInt()
        val group = m["group"]?.toString()
        val listen = (m["listen"] as? Number)?.toInt() ?: 0
        val lock = if (group != null) c.applicationContext.getSystemService(WifiManager::class.java)?.createMulticastLock("autom8-udp")?.apply { setReferenceCounted(false); acquire() } else null
        val replies = ArrayList<Map<String, Any?>>()
        try {
            val socket: DatagramSocket = if (group != null) MulticastSocket(listen).apply { @Suppress("DEPRECATION") joinGroup(InetAddress.getByName(group)) } else DatagramSocket(listen)
            socket.use { s ->
                s.broadcast = m["broadcast"] == true; s.soTimeout = 50
                payload(m)?.let { b -> s.send(DatagramPacket(b, b.size, InetAddress.getByName(host ?: group ?: error("Give the host")), port ?: error("Give the port"))) }
                val buf = ByteArray(65535)
                waitFor(((m["wait"] as? Number)?.toLong() ?: 1000), cancelled) {
                    try { val p = DatagramPacket(buf, buf.size); s.receive(p); val b = p.data.copyOf(p.length)
                        if (replies.size < 500) replies += mapOf("from" to p.address.hostAddress, "port" to p.port, "hex" to AndroidBridge.hex(b), "text" to text(b)) } catch (_: SocketTimeoutException) {}
                }
            }
        } finally { runCatching { lock?.release() } }
        return mapOf("replies" to replies)
    }

    /** Opens a WebSocket, runs {send = "text"} / {sendHex = "…"} / {wait = ms} steps and keeps the messages that come in. */
    fun websocket(m: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        val url = m["url"]?.toString() ?: error("Give the url (ws:// or wss://)")
        val req = Request.Builder().url(url).apply { (m["headers"] as? Map<*, *>)?.forEach { (k, v) -> header(k.toString(), v.toString()) } }.build()
        val messages = CopyOnWriteArrayList<Map<String, Any?>>(); val opened = CountDownLatch(1)
        var closed: Map<String, Any?>? = null; var failure: String? = null
        val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) { opened.countDown() }
            override fun onMessage(w: WebSocket, t: String) { if (messages.size < 2000) messages += mapOf("text" to t, "at" to System.currentTimeMillis()) }
            override fun onMessage(w: WebSocket, b: ByteString) { if (messages.size < 2000) messages += mapOf("hex" to b.hex(), "at" to System.currentTimeMillis()) }
            override fun onClosing(w: WebSocket, code: Int, reason: String) { closed = mapOf("code" to code, "reason" to reason); w.close(code, null) }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { failure = t.message ?: "Connection failed"; opened.countDown() }
        })
        try {
            check(opened.await(15, TimeUnit.SECONDS)) { "Couldn't connect in time" }
            failure?.let { error(it) }
            (AndroidBridge.seq(m["steps"]) ?: emptyList()).forEach { st ->
                val s = st as? Map<*, *> ?: error("Each step is a table")
                s["send"]?.let { ws.send(it.toString()) }
                s["sendHex"]?.let { ws.send(AndroidBridge.bytes(it.toString()).toByteString()) }
                (s["wait"] as? Number)?.let { waitFor(it.toLong(), cancelled) }
            }
        } finally { ws.close(1000, null); client.dispatcher.executorService.shutdown() }
        return mapOf("messages" to messages.toList(), "closed" to closed, "error" to failure)
    }

    /** Services announced on the local network: {name, type, host, port, attributes}[]. type like "_http._tcp" or "_googlecast._tcp". */
    @Suppress("DEPRECATION")
    fun discover(c: Context, m: Map<*, *>, cancelled: () -> Boolean): List<Map<String, Any?>> {
        val nsd = c.getSystemService(NsdManager::class.java) ?: error("Service discovery isn't available")
        val type = m["type"]?.toString()?.trim()?.removeSuffix(".")?.let { if (it.endsWith("._tcp") || it.endsWith("._udp")) it else "$it._tcp" } ?: "_http._tcp"
        val found = CopyOnWriteArrayList<NsdServiceInfo>(); var failed: Int? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) { failed = code }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) { if (found.none { it.serviceName == s.serviceName }) found += s }
            override fun onServiceLost(s: NsdServiceInfo) {}
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try { waitFor(((m["seconds"] as? Number)?.toDouble() ?: 4.0).coerceIn(1.0, 30.0).times(1000).toLong(), cancelled) { failed?.let { error("Couldn't look on this network ($it)") } } }
        finally { runCatching { nsd.stopServiceDiscovery(listener) } }
        // One at a time: older Android resolves only one service at once.
        return found.take(30).map { s ->
            val done = CountDownLatch(1); var r: NsdServiceInfo? = null
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(x: NsdServiceInfo, code: Int) { done.countDown() }
                override fun onServiceResolved(x: NsdServiceInfo) { r = x; done.countDown() }
            })
            done.await(3, TimeUnit.SECONDS)
            val x = r ?: s
            mapOf("name" to x.serviceName, "type" to type, "host" to x.host?.hostAddress, "port" to x.port.takeIf { it > 0 },
                "attributes" to runCatching { x.attributes.mapValues { (_, v) -> v?.let { text(it) } } }.getOrNull())
        }
    }
}
