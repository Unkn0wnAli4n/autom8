package dev.autom8.system

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy for add-ons: find what's advertising nearby, and talk to any device's GATT services (heart-rate
 * straps, scales, lights, trackers, sensors, earbuds' extra features). The device's own protocol lives in the add-on.
 */
@SuppressLint("MissingPermission")
object BluetoothLe {
    private fun adapter(c: Context): BluetoothAdapter = c.getSystemService(BluetoothManager::class.java)?.adapter ?: error("This phone has no Bluetooth")
    private fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** "180d" or "0000180d" → the full Bluetooth id; full ids pass through. */
    fun uuid(s: String): UUID {
        val t = s.trim().lowercase()
        return when {
            t.matches(Regex("[0-9a-f]{4}")) -> UUID.fromString("0000$t-0000-1000-8000-00805f9b34fb")
            t.matches(Regex("[0-9a-f]{8}")) -> UUID.fromString("$t-0000-1000-8000-00805f9b34fb")
            else -> runCatching { UUID.fromString(t) }.getOrNull() ?: error("\"$s\" isn't a Bluetooth id (like \"180d\" or a full one)")
        }
    }
    fun short(u: UUID): String = u.toString().let { if (it.endsWith("-0000-1000-8000-00805f9b34fb") && it.startsWith("0000")) it.substring(4, 8) else it }

    private fun ready(c: Context): BluetoothAdapter {
        if (Build.VERSION.SDK_INT >= 31) check(has(c, Manifest.permission.BLUETOOTH_SCAN) && has(c, Manifest.permission.BLUETOOTH_CONNECT)) { "Autom8 needs the Nearby devices permission for this" }
        else check(has(c, Manifest.permission.ACCESS_FINE_LOCATION)) { "Autom8 needs the Location permission to look for Bluetooth devices" }
        val a = adapter(c); check(a.isEnabled) { "Bluetooth is off" }; return a
    }

    /** What's advertising nearby: {name, address, rssi, connectable, services, manufacturer, serviceData, txPower, paired}[]. */
    fun scan(c: Context, m: Map<*, *>, cancelled: () -> Boolean): List<Map<String, Any?>> {
        val a = ready(c); val scanner = a.bluetoothLeScanner ?: error("Bluetooth is off")
        val seconds = ((m["seconds"] as? Number)?.toDouble() ?: 5.0).coerceIn(0.5, 30.0)
        val wantName = m["name"]?.toString()?.lowercase()
        val filters = ((AndroidBridge.seq(m["services"]) ?: emptyList()).map { ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid(it.toString()))).build() } +
            listOfNotNull(m["address"]?.toString()?.uppercase()?.let { ScanFilter.Builder().setDeviceAddress(it).build() }))
        val seen = ConcurrentHashMap<String, ScanResult>(); var failed: Int? = null
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { seen[r.device.address] = r }
            override fun onBatchScanResults(rs: MutableList<ScanResult>) { rs.forEach { seen[it.device.address] = it } }
            override fun onScanFailed(code: Int) { failed = code }
        }
        scanner.startScan(filters.ifEmpty { null }, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        try {
            var left = (seconds * 1000).toLong()
            while (left > 0 && failed == null) { check(!cancelled()) { "Execution cancelled" }; Thread.sleep(minOf(left, 100)); left -= 100 }
        } finally { runCatching { scanner.stopScan(cb) } }
        failed?.let { error(if (it == ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) "Android is busy scanning; try again in a few seconds" else "Scanning failed ($it)") }
        return seen.values.map { r -> val rec = r.scanRecord
            val maker = rec?.manufacturerSpecificData?.let { d -> (0 until d.size()).associate { d.keyAt(it).toString() to AndroidBridge.hex(d.valueAt(it)) } }
            mapOf("name" to (rec?.deviceName ?: runCatching { r.device.name }.getOrNull()), "address" to r.device.address, "rssi" to r.rssi,
                "connectable" to (if (Build.VERSION.SDK_INT >= 26) r.isConnectable else null), "txPower" to rec?.txPowerLevel?.takeIf { it != Int.MIN_VALUE },
                "services" to rec?.serviceUuids?.map { short(it.uuid) }.orEmpty(), "manufacturer" to maker,
                "serviceData" to rec?.serviceData?.entries?.associate { short(it.key.uuid) to AndroidBridge.hex(it.value) }, "paired" to (r.device.bondState == BluetoothDevice.BOND_BONDED))
        }.filter { wantName == null || (it["name"] as? String)?.lowercase()?.contains(wantName) == true }.sortedByDescending { it["rssi"] as Int }
    }

    private val open = ConcurrentHashMap<String, BluetoothGatt>()

    /**
     * Connects to a device's GATT server, runs the steps in order and disconnects. Steps:
     * {read = {service, characteristic}}, {write = {service, characteristic, hex | text, response}}, {subscribe = {…}}, {unsubscribe = {…}},
     * {readDescriptor = {service, characteristic, descriptor}}, {writeDescriptor = {…, hex}}, {mtu = 247}, {rssi = true}, {wait = ms}.
     * Returns {services = {{uuid, characteristics = {{uuid, properties}}}}, results = {…one per step…}, notifications = {{characteristic, hex, at}}}.
     */
    fun gatt(c: Context, m: Map<*, *>, cancelled: () -> Boolean): Map<String, Any?> {
        val a = ready(c)
        val address = m["address"]?.toString()?.uppercase()?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) } ?: error("Give the device's address, from bluetooth.scan() or bluetooth.devices()")
        val steps = AndroidBridge.seq(m["steps"]) ?: emptyList()
        require(steps.size <= 300) { "At most 300 steps" }
        val q = LinkedBlockingQueue<Pair<String, Any?>>(); val notes = CopyOnWriteArrayList<Map<String, Any?>>()
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) { q.put("state" to state) }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { q.put("services" to status) }
            override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) { q.put("read" to (if (status == 0) value else status)) }
            @Deprecated("Before Android 13") override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) { @Suppress("DEPRECATION") q.put("read" to (if (status == 0) ch.value ?: ByteArray(0) else status)) }
            override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) { q.put("write" to status) }
            override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) { q.put("dread" to (if (status == 0) value else status)) }
            @Deprecated("Before Android 13") override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { @Suppress("DEPRECATION") q.put("dread" to (if (status == 0) d.value ?: ByteArray(0) else status)) }
            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { q.put("dwrite" to status) }
            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { q.put("mtu" to mtu) }
            override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) { q.put("rssi" to rssi) }
            override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) { notes += mapOf("service" to short(ch.service.uuid), "characteristic" to short(ch.uuid), "hex" to AndroidBridge.hex(value), "at" to System.currentTimeMillis()) }
            @Deprecated("Before Android 13") override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) { @Suppress("DEPRECATION") onCharacteristicChanged(g, ch, ch.value ?: ByteArray(0)) }
        }
        fun await(key: String, ms: Long = 10_000): Any? {
            val until = System.currentTimeMillis() + ms
            while (true) {
                check(!cancelled()) { "Execution cancelled" }
                val e = q.poll(100, TimeUnit.MILLISECONDS)
                if (e != null) { if (e.first == "state" && e.second == BluetoothProfile.STATE_DISCONNECTED && key != "state") error("The device disconnected"); if (e.first == key) return e.second }
                if (System.currentTimeMillis() > until) error(if (key == "state") "Couldn't connect: the device may be out of range or connected to something else" else "The device didn't answer")
            }
        }
        open.remove(address)?.let { runCatching { it.disconnect(); it.close() } }
        val dev = a.getRemoteDevice(address)
        val g = if (Build.VERSION.SDK_INT >= 26) dev.connectGatt(c, false, cb, BluetoothDevice.TRANSPORT_LE) else dev.connectGatt(c, false, cb)
        open[address] = g
        try {
            check(await("state", 15_000) == BluetoothProfile.STATE_CONNECTED) { "Couldn't connect: the device may be out of range or connected to something else" }
            check(g.discoverServices()) { "Couldn't look at its services" }; await("services", 15_000)
            fun ch(spec: Any?): BluetoothGattCharacteristic {
                val s = spec as? Map<*, *> ?: error("Say which characteristic: {service = \"180d\", characteristic = \"2a37\"}")
                val cu = uuid(s["characteristic"]?.toString() ?: error("Give the characteristic"))
                val svc = s["service"]?.toString()?.let { g.getService(uuid(it)) ?: error("It has no service ${it}") }
                return (svc?.getCharacteristic(cu) ?: g.services.firstNotNullOfOrNull { it.getCharacteristic(cu) }) ?: error("It has no characteristic ${s["characteristic"]}")
            }
            fun value(s: Map<*, *>) = s["hex"]?.let { AndroidBridge.bytes(it.toString()) } ?: s["text"]?.toString()?.toByteArray() ?: error("Give hex or text to write")
            @Suppress("DEPRECATION") fun writeDesc(d: BluetoothGattDescriptor, v: ByteArray) {
                if (Build.VERSION.SDK_INT >= 33) check(g.writeDescriptor(d, v) == 0) { "Couldn't write" } else { d.value = v; check(g.writeDescriptor(d)) { "Couldn't write" } }
                await("dwrite").let { check(it == 0) { "The device refused ($it)" } }
            }
            val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
            val results = steps.map { st ->
                val s = st as? Map<*, *> ?: error("Each step is a table")
                when {
                    s["wait"] != null -> { var left = (s["wait"] as Number).toLong().coerceIn(0, 60_000); while (left > 0) { check(!cancelled()) { "Execution cancelled" }; Thread.sleep(minOf(left, 50)); left -= 50 }; mapOf("waited" to true) }
                    s["read"] != null -> { check(g.readCharacteristic(ch(s["read"]))) { "Couldn't read" }; val r = await("read"); check(r is ByteArray) { "The device refused ($r)" }; mapOf("hex" to AndroidBridge.hex(r), "text" to String(r, Charsets.UTF_8)) }
                    s["write"] != null -> { val w = s["write"] as Map<*, *>; val x = ch(w); val v = value(w)
                        val type = if (w["response"] == false) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT >= 33) check(g.writeCharacteristic(x, v, type) == 0) { "Couldn't write" } else { x.writeType = type; x.value = v; check(g.writeCharacteristic(x)) { "Couldn't write" } }
                        if (type == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) await("write").let { check(it == 0) { "The device refused ($it)" } } else Thread.sleep(20)
                        mapOf("written" to v.size) }
                    s["subscribe"] != null || s["unsubscribe"] != null -> { val on = s["subscribe"] != null; val x = ch(s["subscribe"] ?: s["unsubscribe"])
                        check(g.setCharacteristicNotification(x, on)) { "Couldn't subscribe" }
                        x.getDescriptor(cccd)?.let { d -> writeDesc(d, if (!on) BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE else if (x.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 && x.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
                        mapOf("subscribed" to on) }
                    s["readDescriptor"] != null -> { val sp = s["readDescriptor"] as Map<*, *>; val d = ch(sp).getDescriptor(uuid(sp["descriptor"].toString())) ?: error("No such descriptor")
                        check(g.readDescriptor(d)) { "Couldn't read" }; val r = await("dread"); check(r is ByteArray) { "The device refused ($r)" }; mapOf("hex" to AndroidBridge.hex(r)) }
                    s["writeDescriptor"] != null -> { val sp = s["writeDescriptor"] as Map<*, *>; val d = ch(sp).getDescriptor(uuid(sp["descriptor"].toString())) ?: error("No such descriptor"); writeDesc(d, value(sp)); mapOf("written" to true) }
                    s["mtu"] != null -> { check(g.requestMtu((s["mtu"] as Number).toInt().coerceIn(23, 517))) { "Couldn't change it" }; mapOf("mtu" to await("mtu")) }
                    s["rssi"] != null -> { check(g.readRemoteRssi()) { "Couldn't read it" }; mapOf("rssi" to await("rssi")) }
                    else -> error("Unknown step: use read, write, subscribe, unsubscribe, readDescriptor, writeDescriptor, mtu, rssi or wait")
                }
            }
            val services = g.services.map { s -> mapOf("uuid" to short(s.uuid), "characteristics" to s.characteristics.map { x -> mapOf("uuid" to short(x.uuid), "properties" to props(x.properties)) }) }
            return mapOf("services" to services, "results" to results, "notifications" to notes.toList())
        } finally { runCatching { g.disconnect() }; runCatching { g.close() }; open.remove(address, g) }
    }

    private fun props(p: Int) = listOfNotNull("read".takeIf { p and BluetoothGattCharacteristic.PROPERTY_READ != 0 }, "write".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 },
        "writeNoResponse".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 }, "notify".takeIf { p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 },
        "indicate".takeIf { p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 })
}
