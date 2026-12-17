package dev.autom8.system

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.autom8.runtime.Scheduler
import java.util.concurrent.ConcurrentHashMap

/**
 * Bluetooth devices in general (earbuds, headphones, speakers, cars, watches, keyboards): which are connected, what kind
 * they are, their battery when they report one, and where the sound is going. Nothing here is specific to one brand, so
 * an add-on for any earbuds works from the same few functions.
 *
 * Battery comes from the headset's own reports (most earbuds and headphones send one; the lower of the two buds on most
 * pairs). Left, right and case separately, and whether they're in your ears, are only told to the maker's own app.
 */
object BluetoothDevices {
    const val TRIGGER = "bluetooth.battery"
    private const val BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
    private const val LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
    /** Profiles that carry sound: A2DP, headset, hearing aid, LE audio. */
    private val SOUND = intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 21, 22)
    private val levels = ConcurrentHashMap<String, Int>()
    private val acl = ConcurrentHashMap<String, Long>()
    private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()
    @Volatile private var started = false

    private fun allowed(c: Context) = Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    private fun adapter(c: Context) = runCatching { c.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()

    /** Starts listening for connections and battery reports (once; again later if Bluetooth access wasn't there yet). */
    @Synchronized fun start(context: Context) {
        if (started) return
        val app = context.applicationContext
        if (!allowed(app)) return
        val adapter = adapter(app) ?: return
        started = true
        for (p in SOUND) runCatching {
            adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { proxies[profile] = proxy }
                override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
            }, p)
        }
        runCatching {
            ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val dev = device(i) ?: return
                    when (i.action) {
                        BluetoothDevice.ACTION_ACL_CONNECTED -> acl[dev.address] = System.currentTimeMillis()
                        BluetoothDevice.ACTION_ACL_DISCONNECTED -> { acl.remove(dev.address); levels.remove(dev.address) }
                        BATTERY -> {
                            val level = i.getIntExtra(LEVEL, -1); if (level !in 0..100) return
                            val before = levels.put(dev.address, level)
                            if (before == level) return
                            val payload = describe(app, dev) + mapOf("device" to name(dev), "percent" to level, "before" to before)
                            Thread { Scheduler.dispatch(app, TRIGGER, payload) }.start()
                        }
                    }
                }
            }, IntentFilter().apply { addAction(BATTERY); addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED) }, ContextCompat.RECEIVER_EXPORTED)
        }
    }

    private fun device(i: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    @SuppressLint("MissingPermission")
    fun name(d: BluetoothDevice): String = runCatching { d.alias ?: d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.address

    /** What sort of device it is, from the class it announces. */
    @SuppressLint("MissingPermission")
    fun kind(d: BluetoothDevice?): String {
        val k = runCatching { d?.bluetoothClass }.getOrNull() ?: return "other"
        return when (k.majorDeviceClass) {
            BluetoothClass.Device.Major.AUDIO_VIDEO -> when (k.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> "car"
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO -> "speaker"
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR, BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX -> "tv"
                else -> "headphones"
            }
            BluetoothClass.Device.Major.WEARABLE -> "watch"
            BluetoothClass.Device.Major.PHONE -> "phone"
            BluetoothClass.Device.Major.COMPUTER -> "computer"
            BluetoothClass.Device.Major.PERIPHERAL -> "input"
            BluetoothClass.Device.Major.HEALTH -> "health"
            else -> "other"
        }
    }

    /** Battery percent, when the device has reported one. */
    fun battery(d: BluetoothDevice): Int? = levels[d.address] ?: runCatching {
        (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(d) as? Int)?.takeIf { it in 0..100 }?.also { levels[d.address] = it }
    }.getOrNull()

    private fun soundAddresses(): Set<String> = proxies.values.flatMap { p -> runCatching { @SuppressLint("MissingPermission") p.connectedDevices }.getOrDefault(emptyList()) }.map { it.address }.toSet()

    @SuppressLint("MissingPermission")
    private fun connectedNow(d: BluetoothDevice, sound: Set<String>): Boolean = d.address in sound || acl.containsKey(d.address) ||
        runCatching { BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as? Boolean }.getOrNull() == true

    private fun describe(c: Context, d: BluetoothDevice): Map<String, Any?> = mapOf("address" to d.address, "kind" to kind(d), "battery" to battery(d))

    /** The connected Bluetooth devices: name, address, kind, battery (or nil), audio (it carries sound), playing (sound goes to it now). */
    @SuppressLint("MissingPermission")
    fun list(c: Context): List<Map<String, Any?>> {
        start(c)
        if (!allowed(c)) throw IllegalStateException("Autom8 needs the Nearby devices permission to see Bluetooth devices")
        val adapter = adapter(c) ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val sound = soundAddresses(); val out = output(c)["address"]
        return adapter.bondedDevices.orEmpty().filter { connectedNow(it, sound) }.map { d ->
            mapOf("name" to name(d), "address" to d.address, "kind" to kind(d), "battery" to battery(d), "audio" to (d.address in sound || kind(d) in setOf("headphones", "speaker", "car")),
                "playing" to (out != null && out == d.address), "services" to runCatching { d.uuids?.map { it.uuid.toString() } }.getOrNull().orEmpty())
        }.sortedByDescending { (it["playing"] == true).compareTo(false) * 2 + (it["audio"] == true).compareTo(false) }
    }

    // ------------------------------------------------------------ Talking to a device

    private val talking = ConcurrentHashMap<String, android.bluetooth.BluetoothSocket>()

    private fun bytes(hex: String): ByteArray {
        val h = hex.filter { !it.isWhitespace() && it != ':' }
        require(h.length % 2 == 0 && h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { "send must be hex, two digits a byte, like \"fd0a00\"" }
        return ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    /**
     * Talks to a paired device over one of its Bluetooth serial (RFCOMM) services, the way makers' own apps talk to their
     * earbuds, watches and speakers: connects to [uuid], runs the steps in order ({send = "hex"} or {wait = ms}), keeps
     * everything the device sends meanwhile, and disconnects. One at a time per device: starting another ends the one
     * before, so a "stop" can follow a long "start".
     */
    @SuppressLint("MissingPermission")
    fun exchange(c: Context, args: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        if (!allowed(c)) throw IllegalStateException("Autom8 needs the Nearby devices permission to talk to Bluetooth devices")
        val adapter = adapter(c) ?: error("This phone has no Bluetooth")
        check(adapter.isEnabled) { "Bluetooth is off" }
        val address = (args["address"] as? String)?.uppercase()?.takeIf { BluetoothAdapterCompat.valid(it) } ?: error("address must be the device's Bluetooth address, from bluetooth.devices()")
        val uuid = runCatching { java.util.UUID.fromString(args["uuid"] as? String) }.getOrNull() ?: error("uuid must be the service's id, like 00001101-0000-1000-8000-00805f9b34fb")
        val dev = adapter.getRemoteDevice(address)
        check(dev.bondState == BluetoothDevice.BOND_BONDED) { "${name(dev)} isn't paired with this phone" }
        val raw = args["steps"]
        val steps = (raw as? Map<*, *>)?.entries?.sortedBy { (it.key as? Number)?.toInt() ?: 0 }?.map { it.value } ?: (raw as? List<*>) ?: emptyList<Any?>()
        require(steps.size <= 200) { "At most 200 steps" }
        val plan = steps.map { st -> val m = st as? Map<*, *> ?: error("Each step is {send = \"hex\"} or {wait = ms}")
            (m["send"] as? String)?.let(::bytes) to (m["wait"] as? Number)?.toLong()?.coerceIn(0, 30_000) }
        require(plan.sumOf { it.second ?: 0 } <= 60_000) { "The waits add up to more than a minute" }

        talking.remove(address)?.let { runCatching { it.close() } }
        runCatching { adapter.cancelDiscovery() }
        val socket = dev.createRfcommSocketToServiceRecord(uuid)
        talking[address] = socket
        val got = java.io.ByteArrayOutputStream()
        var ended = false
        try {
            try { socket.connect() } catch (e: java.io.IOException) {
                error("Couldn't reach ${name(dev)}'s service: it may be out of range, in its case, or busy with another app")
            }
            val input = socket.inputStream; val output = socket.outputStream
            Thread { val buf = ByteArray(1024); runCatching { while (true) { val n = input.read(buf); if (n < 0) break; synchronized(got) { got.write(buf, 0, n) } } } }.apply { isDaemon = true }.start()
            run steps@{
                for ((send, wait) in plan) {
                    if (send != null) { output.write(send); output.flush() }
                    var left = wait ?: 0
                    while (left > 0) {
                        check(!cancelled()) { "Execution cancelled" }
                        if (talking[address] !== socket) { ended = true; return@steps }
                        Thread.sleep(minOf(left, 50)); left -= 50
                    }
                }
            }
        } finally { runCatching { socket.close() }; talking.remove(address, socket) }
        val data = synchronized(got) { got.toByteArray() }
        return mapOf("received" to data.joinToString("") { "%02x".format(it) }, "ended" to ended)
    }

    /** Where media sound is going now: type (speaker, bluetooth, wired, usb, hdmi, hearing aid, other), name, and for Bluetooth its address, kind and battery. */
    @SuppressLint("MissingPermission")
    fun output(c: Context): Map<String, Any?> {
        val am = c.getSystemService(AudioManager::class.java)
        val dev: AudioDeviceInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= 33) am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).firstOrNull() else null
        }.getOrNull() ?: runCatching {
            val all = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val order = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            order.firstNotNullOfOrNull { t -> all.firstOrNull { it.type == t } }
        }.getOrNull()
        val type = when (dev?.type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth"
            AudioDeviceInfo.TYPE_HEARING_AID -> "hearing aid"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "usb"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "hdmi"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, null -> "speaker"
            else -> "other"
        }
        val address = dev?.address?.takeIf { type == "bluetooth" || type == "hearing aid" }?.takeIf { it.isNotBlank() }
        val bt = address?.let { a -> runCatching { adapter(c)?.getRemoteDevice(a) }.getOrNull() }
        return mapOf("type" to type, "name" to (bt?.let { name(it) } ?: dev?.productName?.toString()?.takeIf { it.isNotBlank() && type != "speaker" } ?: if (type == "speaker") "Phone speaker" else null),
            "address" to address, "kind" to bt?.let { kind(it) }, "battery" to bt?.let { battery(it) })
    }
}

private object BluetoothAdapterCompat { fun valid(a: String) = android.bluetooth.BluetoothAdapter.checkBluetoothAddress(a) }
