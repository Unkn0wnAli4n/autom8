package dev.autom8.system

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A see-through screen for the few things Android only does from an activity: opening another app for an answer,
 * asking for permissions, and reading or writing an NFC tag. Opened by [run], which waits for the answer.
 */
class BridgeActivity : ComponentActivity() {
    companion object {
        private val waiting = ConcurrentHashMap<String, CompletableFuture<Map<String, Any?>>>()
        private val targets = ConcurrentHashMap<String, Intent>()
        private val asks = ConcurrentHashMap<String, Map<*, *>>()

        fun run(context: Context, mode: String, payload: Intent, timeoutMs: Long, cancelled: () -> Boolean, ask: Map<*, *>? = null): Map<String, Any?> {
            val id = UUID.randomUUID().toString(); val f = CompletableFuture<Map<String, Any?>>()
            waiting[id] = f; if (mode == "result") targets[id] = payload; ask?.let { asks[id] = it }
            val open = Intent(context, BridgeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra("id", id).putExtra("mode", mode).apply { if (mode != "result") putExtras(payload) }
            try {
                context.startActivity(open)
                val until = System.currentTimeMillis() + timeoutMs
                while (true) {
                    try { return f.get(200, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) {}
                    if (cancelled() || System.currentTimeMillis() > until) {
                        f.complete(mapOf("cancelled" to true))
                        check(!cancelled()) { "Execution cancelled" }
                        error(if (mode.startsWith("nfc")) "No tag came near the phone in time" else "Nothing came back in time")
                    }
                }
            } finally { waiting.remove(id); targets.remove(id); asks.remove(id) }
        }
    }

    private lateinit var id: String
    private val future get() = waiting[id]
    private fun answer(m: Map<String, Any?>) { future?.complete(m); finish() }

    private val forResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        answer(mapOf("code" to r.resultCode, "ok" to (r.resultCode == Activity.RESULT_OK), "data" to r.data?.let { AndroidBridge.describe(it) }))
    }
    private val forPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> answer(r.mapValues { it.value }) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra("id").orEmpty()
        if (future == null) { finish(); return }
        if (savedInstanceState != null) return
        when (intent.getStringExtra("mode")) {
            "result" -> targets[id]?.let { runCatching { forResult.launch(it) }.onFailure { e -> answer(mapOf("error" to (e.message ?: "Couldn't open it"))) } } ?: finish()
            "permissions" -> forPermissions.launch(intent.getStringArrayExtra("names") ?: emptyArray())
            "nfcRead", "nfcWrite" -> nfc(intent.getStringExtra("mode") == "nfcWrite")
            else -> finish()
        }
    }

    override fun onDestroy() { if (::id.isInitialized && isFinishing) future?.complete(mapOf("cancelled" to true)); super.onDestroy() }

    // ------------------------------------------------------------ NFC

    private fun nfc(write: Boolean) {
        val adapter = NfcAdapter.getDefaultAdapter(this)
        if (adapter == null) { answer(mapOf("error" to "This phone has no NFC")); return }
        if (!adapter.isEnabled) { answer(mapOf("error" to "NFC is off")); return }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(64, 64, 64, 64); setBackgroundColor(0xCC000000.toInt())
            addView(TextView(context).apply { text = if (write) "Hold the tag to the back of the phone to write it" else "Hold the tag to the back of the phone"; textSize = 20f; setTextColor(-1); gravity = Gravity.CENTER })
            addView(TextView(context).apply { text = "Tap anywhere to cancel"; textSize = 14f; setTextColor(0xB3FFFFFF.toInt()); gravity = Gravity.CENTER; setPadding(0, 32, 0, 0) })
            setOnClickListener { answer(mapOf("cancelled" to true)) }
        })
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NFC_BARCODE
        adapter.enableReaderMode(this, { tag ->
            val result = runCatching { if (write) write(tag) else read(tag) }.getOrElse { mapOf("error" to (it.message ?: "The tag moved away too soon")) }
            runOnUiThread { runCatching { adapter.disableReaderMode(this) }; answer(result) }
        }, flags, null)
    }

    private fun read(tag: Tag): Map<String, Any?> {
        val ndef = Ndef.get(tag)
        val message = ndef?.let { n -> runCatching { n.connect(); n.ndefMessage }.getOrNull().also { runCatching { n.close() } } ?: n.cachedNdefMessage }
        return mapOf("id" to AndroidBridge.hex(tag.id ?: ByteArray(0)), "tech" to tag.techList.map { it.substringAfterLast('.') },
            "ndef" to (ndef != null), "writable" to (ndef?.isWritable ?: (NdefFormatable.get(tag) != null)), "maxSize" to ndef?.maxSize, "type" to ndef?.type,
            "records" to message?.records?.map { record(it) }.orEmpty())
    }

    private fun record(r: NdefRecord): Map<String, Any?> {
        val type = String(r.type, Charsets.US_ASCII); val p = r.payload
        val text = if (r.tnf == NdefRecord.TNF_WELL_KNOWN && type == "T" && p.isNotEmpty()) {
            val lang = p[0].toInt() and 0x3f; String(p, 1 + lang, p.size - 1 - lang, if (p[0].toInt() and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8)
        } else null
        return mapOf("tnf" to r.tnf.toInt(), "type" to type, "id" to AndroidBridge.hex(r.id), "payload" to AndroidBridge.hex(p), "text" to text,
            "uri" to r.toUri()?.toString(), "mime" to r.toMimeType(), "app" to (if (r.tnf == NdefRecord.TNF_EXTERNAL_TYPE && type == "android.com:pkg") String(p) else null))
    }

    private fun write(tag: Tag): Map<String, Any?> {
        val spec = asks[id] ?: error("Nothing to write")
        val records = (AndroidBridge.seq(spec["records"]) ?: error("Give records to write")).map { r ->
            val m = r as? Map<*, *> ?: error("Each record is a table")
            when {
                m["text"] != null -> NdefRecord.createTextRecord(m["lang"]?.toString() ?: "en", m["text"].toString())
                m["uri"] != null -> NdefRecord.createUri(m["uri"].toString())
                m["app"] != null -> NdefRecord.createApplicationRecord(m["app"].toString())
                m["mime"] != null -> NdefRecord.createMime(m["mime"].toString(), m["hex"]?.let { AndroidBridge.bytes(it.toString()) } ?: m["data"]?.toString()?.toByteArray() ?: ByteArray(0))
                else -> error("A record is {text = …}, {uri = …}, {app = \"package\"} or {mime = \"type\", data = …}")
            }
        }
        val msg = NdefMessage(records.toTypedArray())
        Ndef.get(tag)?.let { n -> n.connect(); try { check(n.isWritable) { "This tag is locked" }; check(msg.byteArrayLength <= n.maxSize) { "That's too much for this tag (${n.maxSize} bytes)" }; n.writeNdefMessage(msg) } finally { runCatching { n.close() } }
            return mapOf("written" to true, "id" to AndroidBridge.hex(tag.id ?: ByteArray(0)), "size" to msg.byteArrayLength) }
        NdefFormatable.get(tag)?.let { f -> f.connect(); try { f.format(msg) } finally { runCatching { f.close() } }; return mapOf("written" to true, "formatted" to true, "id" to AndroidBridge.hex(tag.id ?: ByteArray(0))) }
        error("This tag can't hold NFC records")
    }
}
