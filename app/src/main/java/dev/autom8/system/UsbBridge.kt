package dev.autom8.system

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** USB accessories plugged into the phone (serial adapters, microcontrollers, meters, MIDI and HID gadgets): list, ask, talk. */
object UsbBridge {
    private fun manager(c: Context) = c.getSystemService(UsbManager::class.java) ?: error("This phone has no USB host support")

    private fun kind(t: Int) = when (t) { UsbConstants.USB_ENDPOINT_XFER_BULK -> "bulk"; UsbConstants.USB_ENDPOINT_XFER_INT -> "interrupt"; UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "control"; else -> "isochronous" }

    fun describe(d: UsbDevice, um: UsbManager?): Map<String, Any?> = mapOf("device" to d.deviceName, "vendor" to d.vendorId, "product" to d.productId,
        "manufacturer" to d.manufacturerName, "name" to d.productName, "serial" to runCatching { d.serialNumber }.getOrNull(), "class" to d.deviceClass,
        "permitted" to um?.hasPermission(d),
        "interfaces" to (0 until d.interfaceCount).map { i -> val f = d.getInterface(i)
            mapOf("id" to f.id, "class" to f.interfaceClass, "subclass" to f.interfaceSubclass, "protocol" to f.interfaceProtocol,
                "endpoints" to (0 until f.endpointCount).map { e -> val ep = f.getEndpoint(e)
                    mapOf("address" to ep.address, "direction" to (if (ep.direction == UsbConstants.USB_DIR_IN) "in" else "out"), "type" to kind(ep.type), "maxPacket" to ep.maxPacketSize) }) })

    fun devices(c: Context): List<Map<String, Any?>> { val um = manager(c); return um.deviceList.values.map { describe(it, um) } }

    private fun find(c: Context, m: Map<*, *>): UsbDevice {
        val um = manager(c); val name = m["device"]?.toString()
        val vendor = (m["vendor"] as? Number)?.toInt(); val product = (m["product"] as? Number)?.toInt()
        return um.deviceList.values.firstOrNull { d -> (name == null || d.deviceName == name) && (vendor == null || d.vendorId == vendor) && (product == null || d.productId == product) }
            ?: error("That USB device isn't plugged in")
    }

    /** Asks you to let Autom8 use the device (Android shows its own dialog). Returns whether it's allowed. */
    fun request(c: Context, m: Map<*, *>, cancelled: () -> Boolean): Boolean {
        val um = manager(c); val d = find(c, m)
        if (um.hasPermission(d)) return true
        val action = c.packageName + ".USB_PERMISSION"
        val done = CountDownLatch(1); var ok = false
        val r = object : BroadcastReceiver() { override fun onReceive(x: Context, i: Intent) { ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false); done.countDown() } }
        ContextCompat.registerReceiver(c, r, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            um.requestPermission(d, PendingIntent.getBroadcast(c, d.deviceId, Intent(action).setPackage(c.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            val until = System.currentTimeMillis() + 120_000
            while (!done.await(200, TimeUnit.MILLISECONDS)) { check(!cancelled()) { "Execution cancelled" }; if (System.currentTimeMillis() > until) return false }
            return ok
        } finally { runCatching { c.unregisterReceiver(r) } }
    }

    /**
     * Opens the device, claims an interface and runs steps: {send = "hex", endpoint}, {receive = bytes, endpoint, timeout},
     * {control = {requestType, request, value, index, hex | length}}, {wait = ms}. Returns {results = {…one per step…}}.
     */
    fun exchange(c: Context, m: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        val um = manager(c); val d = find(c, m)
        check(um.hasPermission(d)) { "Not allowed yet: call usb.request first" }
        val iface = (m["interface"] as? Number)?.toInt()?.let { n -> (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.id == n } ?: error("It has no interface $n") } ?: d.getInterface(0)
        val conn = um.openDevice(d) ?: error("Couldn't open the device")
        try {
            check(conn.claimInterface(iface, m["force"] != false)) { "Another app is using it" }
            fun ep(dir: Int, address: Any?): UsbEndpoint = (0 until iface.endpointCount).map { iface.getEndpoint(it) }.firstOrNull {
                if (address != null) it.address == (address as Number).toInt() else it.direction == dir && it.type != UsbConstants.USB_ENDPOINT_XFER_CONTROL } ?: error("No ${if (dir == UsbConstants.USB_DIR_IN) "in" else "out"} endpoint there")
            val results = (AndroidBridge.seq(m["steps"]) ?: emptyList()).map { st ->
                check(!cancelled()) { "Execution cancelled" }
                val s = st as? Map<*, *> ?: error("Each step is a table")
                val timeout = ((s["timeout"] as? Number)?.toInt() ?: 1000).coerceIn(1, 30_000)
                when {
                    s["send"] != null -> { val b = AndroidBridge.bytes(s["send"].toString()); val n = conn.bulkTransfer(ep(UsbConstants.USB_DIR_OUT, s["endpoint"]), b, b.size, timeout); check(n >= 0) { "Sending failed" }; mapOf("sent" to n) }
                    s["receive"] != null -> { val b = ByteArray(((s["receive"] as Number).toInt()).coerceIn(1, 65536)); val n = conn.bulkTransfer(ep(UsbConstants.USB_DIR_IN, s["endpoint"]), b, b.size, timeout)
                        mapOf("hex" to if (n > 0) AndroidBridge.hex(b.copyOf(n)) else "", "received" to maxOf(n, 0)) }
                    s["control"] != null -> { val x = s["control"] as Map<*, *>; fun i(k: String) = (x[k] as? Number)?.toInt() ?: 0
                        val out = x["hex"]?.let { AndroidBridge.bytes(it.toString()) }; val buf = out ?: ByteArray(i("length").coerceIn(0, 4096))
                        val n = conn.controlTransfer(i("requestType"), i("request"), i("value"), i("index"), buf, buf.size, timeout); check(n >= 0) { "The device refused" }
                        mapOf("hex" to if (out == null) AndroidBridge.hex(buf.copyOf(n)) else null, "length" to n) }
                    s["wait"] != null -> { var left = (s["wait"] as Number).toLong().coerceIn(0, 60_000); while (left > 0) { check(!cancelled()) { "Execution cancelled" }; Thread.sleep(minOf(left, 50)); left -= 50 }; mapOf("waited" to true) }
                    else -> error("Unknown step: use send, receive, control or wait")
                }
            }
            return mapOf("results" to results)
        } finally { runCatching { conn.releaseInterface(iface) }; conn.close() }
    }
}
