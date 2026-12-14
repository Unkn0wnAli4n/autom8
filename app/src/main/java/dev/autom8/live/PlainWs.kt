package dev.autom8.live

import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * A small WebSocket client over a bare socket, for the live line to the user's own PC on the home network. (Android's
 * own clients refuse an unencrypted address; what travels here is already sealed, piece by piece, by the caller.)
 * Binary messages only matter here; text ones are passed along too.
 */
class PlainWs(private val host: String, private val port: Int) {
    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val random = SecureRandom()
    @Volatile var open = false; private set

    fun connect(timeoutMs: Int = 2500) {
        val s = Socket(); s.tcpNoDelay = true; s.connect(InetSocketAddress(host, port), timeoutMs); s.soTimeout = 0
        val key = android.util.Base64.encodeToString(ByteArray(16).also { random.nextBytes(it) }, android.util.Base64.NO_WRAP)
        s.getOutputStream().apply { write("GET / HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n".toByteArray()); flush() }
        // The answer's header, a byte at a time up to the blank line (what follows it is already messages).
        val head = StringBuilder(); val input = s.getInputStream()
        while (!head.endsWith("\r\n\r\n")) { val b = input.read(); check(b >= 0 && head.length < 4096) { "the PC closed the live line" }; head.append(b.toChar()) }
        check(head.startsWith("HTTP/1.1 101")) { "the PC refused the live line (${head.lineSequence().firstOrNull().orEmpty().take(40)})" }
        socket = s; out = s.getOutputStream(); open = true
    }

    /** One binary message (masked, as a client's must be). */
    @Synchronized fun send(data: ByteArray, opcode: Int = 2) {
        val o = out ?: return
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val head = java.io.ByteArrayOutputStream(14)
        head.write(0x80 or opcode)
        when { data.size < 126 -> head.write(0x80 or data.size)
            data.size < 65536 -> { head.write(0x80 or 126); head.write(data.size shr 8); head.write(data.size and 0xFF) }
            else -> { head.write(0x80 or 127); for (i in 7 downTo 0) head.write(((data.size.toLong() shr (8 * i)) and 0xFF).toInt()) } }
        head.write(mask)
        val body = ByteArray(data.size) { (data[it].toInt() xor mask[it % 4].toInt()).toByte() }
        o.write(head.toByteArray()); o.write(body); o.flush()
    }

    /** Reads messages until the line closes; [onMessage] gets each whole one. Blocks: call from its own thread. */
    fun read(onMessage: (ByteArray, Boolean) -> Unit) {
        val input = DataInputStream(socket?.getInputStream() ?: return)
        val whole = java.io.ByteArrayOutputStream(); var binary = true
        try {
            while (open) {
                val b0 = input.readUnsignedByte(); val b1 = input.readUnsignedByte()
                val fin = b0 and 0x80 != 0; val op = b0 and 0x0F
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = input.readUnsignedShort().toLong() else if (len == 127L) len = input.readLong()
                val mask = if (b1 and 0x80 != 0) ByteArray(4).also { input.readFully(it) } else null
                val payload = ByteArray(len.toInt()).also { input.readFully(it) }
                if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (op) {
                    8 -> { open = false; return }                    // close
                    9 -> send(payload, 10)                           // ping -> pong
                    10 -> {}
                    else -> { if (op != 0) { whole.reset(); binary = op == 2 }; whole.write(payload); if (fin) onMessage(whole.toByteArray(), binary) }
                }
            }
        } catch (_: Exception) {} finally { open = false }
    }

    fun close() { open = false; runCatching { send(ByteArray(0), 8) }; runCatching { socket?.close() }; socket = null; out = null }
}
