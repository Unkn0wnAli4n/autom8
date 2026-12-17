package dev.autom8.core

import dev.autom8.system.AndroidBridge
import dev.autom8.system.BluetoothLe
import org.junit.Assert.*
import org.junit.Test

class BridgeTest {
    @Test fun shortBluetoothIdsExpand() {
        assertEquals("0000180d-0000-1000-8000-00805f9b34fb", BluetoothLe.uuid("180D").toString())
        assertEquals("12345678-0000-1000-8000-00805f9b34fb", BluetoothLe.uuid("12345678").toString())
        assertEquals("2e73a4ad-332d-41fc-90e2-16bef06523f2", BluetoothLe.uuid("2e73a4ad-332d-41fc-90e2-16bef06523f2").toString())
        assertEquals("180d", BluetoothLe.short(BluetoothLe.uuid("180d")))
        assertThrows(IllegalStateException::class.java) { BluetoothLe.uuid("nope") }
    }

    @Test fun hexRoundTrips() {
        assertEquals("0aff10", AndroidBridge.hex(AndroidBridge.bytes("0A:FF 10")))
        assertThrows(IllegalArgumentException::class.java) { AndroidBridge.bytes("abc") }
        assertThrows(IllegalArgumentException::class.java) { AndroidBridge.bytes("zz") }
    }

    @Test fun luaListsAreRecognised() {
        assertEquals(listOf("a", "b"), AndroidBridge.seq(mapOf(2L to "b", 1L to "a")))
        assertNull(AndroidBridge.seq(mapOf("x" to 1)))
        assertNull(AndroidBridge.seq(mapOf(1L to "a", 3L to "c")))
        assertEquals(listOf(1, 2), AndroidBridge.seq(listOf(1, 2)))
    }

    @Test fun newFunctionsNeedTheirAccess() {
        val r = Registry.builtins()
        assertEquals("android", r.capability("android.open").permission)
        assertEquals("android", r.capability("android.query").permission)
        assertEquals("devices", r.capability("bluetooth.gatt").permission)
        assertEquals("devices", r.capability("usb.exchange").permission)
        assertEquals("devices", r.capability("nfc.write").permission)
        assertEquals("network", r.capability("net.tcp").permission)
        assertNull(r.capability("app.has").permission)
        // Intent fields are all accepted; unknown ones still aren't.
        r.validate("android.open", mapOf("action" to "x", "data" to "y", "extras" to mapOf("a" to 1), "flags" to listOf("clear_top")), setOf("android"))
        assertThrows(IllegalArgumentException::class.java) { r.validate("android.open", mapOf("actoin" to "x"), setOf("android")) }
        assertThrows(IllegalArgumentException::class.java) { r.validate("android.open", mapOf("action" to "x"), emptySet()) }
    }
}
