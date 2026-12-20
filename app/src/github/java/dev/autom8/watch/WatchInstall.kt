package dev.autom8.watch

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import java.io.Closeable
import java.io.File
import java.math.BigInteger
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Puts the watch app this build carries onto a watch that can't fetch it itself: one with no Autom8 yet, or one from
 * before the watch app could update itself. Wear OS gives a phone app exactly one way to do that outside the Play
 * Store, which is the watch's own wireless debugging: the phone pairs with the six digits the watch shows (once), then
 * sends the app and installs it, the way a computer would. After that the watch keeps itself in step through
 * [WatchUpdate] and this isn't needed again.
 */
object WatchInstall {
    private const val PAIRING = "_adb-tls-pairing._tcp"
    private const val CONNECT = "_adb-tls-connect._tcp"
    const val PACKAGE = "dev.autom8"

    class Found(val host: String, val port: Int, val name: String) { override fun toString() = "$host:$port" }

    /** "192.168.0.20:37123" as typed by hand, or null. */
    fun parse(text: String): Found? {
        val t = text.trim(); val i = t.lastIndexOf(':'); if (i <= 0) return null
        val port = t.substring(i + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = t.substring(0, i).trim().removePrefix("[").removeSuffix("]"); if (host.isBlank() || host.any { it.isWhitespace() }) return null
        return Found(host, port, "")
    }

    /** Listens on the Wi-Fi for watches (or anything else) offering wireless debugging, for as long as it's open. */
    class Finder(context: Context) : Closeable {
        private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
        private val seen = ConcurrentHashMap<String, Found>()
        private val resolver = Executors.newSingleThreadExecutor()
        private val listeners = ArrayList<NsdManager.DiscoveryListener>()
        @Volatile private var closed = false
        @Volatile var problem: String? = null; private set

        init { for (type in listOf(PAIRING, CONNECT)) runCatching { val l = listener(type); nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l); listeners += l }.onFailure { problem = it.message } }

        private fun mine(): Set<String> = runCatching { NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress?.substringBefore('%') }.toSet() }.getOrDefault(emptySet())

        private fun listener(type: String) = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { problem = "Couldn't look for the watch on the Wi-Fi (error $errorCode)." }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceLost(info: NsdServiceInfo) { seen.remove("$type|${info.serviceName}") }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (closed) return
                // Android resolves one service at a time, so they queue.
                runCatching { resolver.execute {
                    repeat(3) { attempt ->
                        if (closed) return@execute
                        val done = CountDownLatch(1); var ok = false
                        @Suppress("DEPRECATION")
                        runCatching { nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(i: NsdServiceInfo?, errorCode: Int) { done.countDown() }
                            override fun onServiceResolved(i: NsdServiceInfo) {
                                @Suppress("DEPRECATION") val host = i.host?.hostAddress?.substringBefore('%')
                                // The phone's own wireless debugging shows up here too; it isn't the watch.
                                if (host != null && i.port > 0 && host !in mine()) seen["$type|${info.serviceName}"] = Found(host, i.port, info.serviceName ?: "")
                                ok = true; done.countDown()
                            }
                        }) }.onFailure { done.countDown() }
                        done.await(6, TimeUnit.SECONDS)
                        if (ok) return@execute
                        Thread.sleep(400L * (attempt + 1))
                    }
                } }
            }
        }

        /** Watches showing a pairing code right now. */
        fun pairing(): List<Found> = seen.filterKeys { it.startsWith(PAIRING) }.values.toList()
        /** Watches with wireless debugging on. */
        fun connect(): List<Found> = seen.filterKeys { it.startsWith(CONNECT) }.values.toList()

        override fun close() { closed = true; listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }; resolver.shutdownNow() }
    }

    /** This phone's identity towards the watch: made once, so the watch only has to be paired once. */
    private class Manager(context: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate
        init {
            val dir = File(context.applicationContext.filesDir, "watch-adb").apply { mkdirs() }
            val keyFile = File(dir, "key.der"); val certFile = File(dir, "cert.der")
            val stored = runCatching {
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes())) to CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
            }.getOrNull()
            if (stored != null) { key = stored.first; cert = stored.second } else {
                val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
                val name = X500Name("CN=Autom8"); val now = System.currentTimeMillis()
                val alg = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
                val tbs = V3TBSCertificateGenerator().apply {
                    setSerialNumber(ASN1Integer(BigInteger(63, SecureRandom()).add(BigInteger.ONE))); setSignature(alg); setIssuer(name); setSubject(name)
                    setStartDate(Time(Date(now - 86_400_000L))); setEndDate(Time(Date(now + 30L * 365 * 86_400_000L)))
                    setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
                }.generateTBSCertificate()
                val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(tbs.getEncoded("DER")); sign() }
                val der = DERSequence(ASN1EncodableVector().apply { add(tbs); add(alg); add(DERBitString(signature)) }).getEncoded("DER")
                key = pair.private; cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
                keyFile.writeBytes(pair.private.encoded); certFile.writeBytes(der)
            }
            setApi(30); setTimeout(20, TimeUnit.SECONDS); setThrowOnUnauthorised(true)
        }
        override fun getPrivateKey() = key
        override fun getCertificate() = cert
        override fun getDeviceName() = "Autom8"
    }

    /** Whether this phone has been paired with some watch before (so a code may not be needed). */
    fun pairedBefore(context: Context) = File(context.applicationContext.filesDir, "watch-adb/paired").exists()

    /** Runs one command on the watch and returns what it printed. */
    private fun shell(adb: Manager, command: String, seconds: Long = 30): String {
        val out = java.io.ByteArrayOutputStream()
        adb.openStream("shell:$command").use { s ->
            val reader = Thread({ runCatching { val b = ByteArray(16 * 1024); while (true) { val n = s.read(b, 0, b.size); if (n < 0) break; synchronized(out) { out.write(b, 0, n) } } } }, "watch-adb-read").apply { isDaemon = true; start() }
            reader.join(seconds * 1000)
        }
        return synchronized(out) { out.toString("UTF-8") }.trim()
    }

    /**
     * Pairs if a code was given, then sends and installs the carried watch app, lets it update itself from then on, and
     * opens it so it says hello. [pairAt] is where the watch shows its code; [connectAt] is its wireless debugging
     * address when already known. Either may be null: [finder] fills in what it has heard. Returns a sentence for the
     * person; throws with one when something goes wrong.
     */
    fun run(context: Context, code: String, pairAt: Found?, connectAt: Found?, finder: Finder?, file: File? = null, step: (String, Float) -> Unit): String {
        val app = context.applicationContext
        val apk = file ?: WatchUpdate.carried(app)?.file ?: error("This build of Autom8 doesn't carry a watch app.")
        val digits = code.filter { it.isDigit() }
        var host = connectAt?.host
        Manager(app).use { adb ->
            if (digits.isNotEmpty()) {
                val at = pairAt ?: finder?.pairing()?.let { all -> all.firstOrNull { it.host == host } ?: all.firstOrNull() }
                    ?: error("The watch isn't showing a pairing code that this phone can see. On the watch, open Wireless debugging and tap Pair new device, and keep that screen open.")
                step("Pairing with the watch", 0f)
                try { adb.pair(at.host, at.port, digits) } catch (e: Exception) {
                    error(if (e is java.net.ConnectException || e is java.net.SocketTimeoutException) "Couldn't reach the watch at $at. Are the phone and the watch on the same Wi-Fi?"
                        else "The watch didn't accept that code. Tap Pair new device again for a fresh code and type the six digits it shows.")
                }
                File(app.filesDir, "watch-adb/paired").writeText(at.host)
                host = host ?: at.host
            }
            step("Connecting to the watch", 0f)
            // Straight after pairing the watch takes a moment to announce where it listens.
            var target = connectAt; val until = System.currentTimeMillis() + 15_000
            while (target == null && finder != null) {
                val all = finder.connect(); target = all.firstOrNull { it.host == host } ?: all.takeIf { host == null }?.firstOrNull()
                if (target != null || System.currentTimeMillis() > until) break
                Thread.sleep(500)
            }
            target ?: error(if (digits.isNotEmpty()) "Paired, but the watch's wireless debugging didn't show up on the Wi-Fi. Type the address it shows under Wireless debugging (like 192.168.0.20:37123) and try again without a code."
                else "No watch with wireless debugging on was found on this Wi-Fi. Switch it on on the watch, or type the address it shows.")
            try { adb.connect(target.host, target.port) }
            catch (e: AdbPairingRequiredException) { error("The watch doesn't know this phone yet. On the watch tap Pair new device, and type the six digits it shows.") }
            catch (e: Exception) {
                error(if (e is javax.net.ssl.SSLException) "The watch doesn't know this phone yet. On the watch tap Pair new device, and type the six digits it shows."
                    else "Couldn't connect to the watch at $target (${e.message ?: e.javaClass.simpleName}). Is wireless debugging still on?")
            }
            if (!adb.isConnected) error("Couldn't connect to the watch at $target.")
            val size = apk.length()
            step("Sending the watch app", 0f)
            val reply = java.io.ByteArrayOutputStream()
            adb.openStream("exec:cmd package install -r -S $size").use { s ->
                apk.inputStream().use { input ->
                    val b = ByteArray(64 * 1024); var sent = 0L
                    while (true) { val n = input.read(b); if (n < 0) break; s.write(b, 0, n); sent += n; step("Sending the watch app", sent.toFloat() / size) }
                    s.flush()
                }
                step("Installing on the watch", 1f)
                val reader = Thread({ runCatching { val b = ByteArray(4096); while (true) { val n = s.read(b, 0, b.size); if (n < 0) break; synchronized(reply) { reply.write(b, 0, n) } } } }, "watch-adb-read").apply { isDaemon = true; start() }
                val end = System.currentTimeMillis() + 180_000
                while (reader.isAlive && System.currentTimeMillis() < end) { reader.join(300); val t = synchronized(reply) { reply.toString("UTF-8") }; if ("Success" in t || "Failure" in t || "Error" in t || "Exception" in t) break }
            }
            val said = synchronized(reply) { reply.toString("UTF-8") }.trim()
            if ("Success" !in said) error("The watch refused the app: " + (said.lineSequence().firstOrNull { "Failure" in it || "Error" in it || "Exception" in it } ?: said.take(200)).ifBlank { "it didn't answer" })
            step("Finishing", 1f)
            // From here on the watch may take newer versions from this phone without asking, and it starts so it says hello.
            runCatching { shell(adb, "appops set $PACKAGE REQUEST_INSTALL_PACKAGES allow", 10) }
            runCatching { shell(adb, "am start -n $PACKAGE/dev.autom8.wear.MainActivity", 10) }
            runCatching { adb.disconnect() }
        }
        WatchUpdate.carried(app)?.takeIf { file == null }?.let { WatchUpdate.note(app, "installed", "", it.version) }
        return "Autom8 is on your watch. You can switch wireless debugging off on the watch again."
    }
}
