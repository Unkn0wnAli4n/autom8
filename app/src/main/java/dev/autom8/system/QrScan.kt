package dev.autom8.system

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.common.InputImage
import dev.autom8.autom8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * QR codes (and barcodes): scanned with the camera (Google's scanner screen, so Autom8 needs no camera permission for it),
 * or read straight off the screen or an image. A code scanned with the camera, the tile or autom8://scan runs every
 * automation with the "QR code scanned" trigger (the text is in event.text).
 */
object QrScan {
    @Volatile private var waiting: CompletableFuture<String?>? = null

    /** Codes found in an image (PNG / JPEG bytes). */
    fun fromImage(bytes: ByteArray): List<String> {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return emptyList()
        return try { Tasks.await(BarcodeScanning.getClient().process(InputImage.fromBitmap(bmp, 0)), 15, TimeUnit.SECONDS).mapNotNull { it.rawValue } } finally { bmp.recycle() }
    }
    /** Codes showing on the screen right now (needs Autom8 UI automation for the screenshot). */
    fun fromScreen(): List<String> = fromImage(ScreenAdapter.requireEnabled().screenshot())

    /** Opens the camera scanner and waits for a code (null if cancelled or nothing in [seconds]). Not on the main thread. */
    fun camera(context: Context, seconds: Int = 60): String? {
        val f = CompletableFuture<String?>(); waiting = f
        context.startActivity(Intent(context, QrActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return try { f.get(seconds.toLong(), TimeUnit.SECONDS) } catch (e: Exception) { null } finally { if (waiting === f) waiting = null }
    }

    /** A code was scanned. */
    internal fun scanned(context: Context, text: String?) {
        val w = waiting; waiting = null
        if (text == null) { w?.complete(null); return }
        dev.autom8.runtime.Scheduler.dispatch(context, "qr.scanned", mapOf("text" to text.take(8000)))
        if (w != null) { w.complete(text); return }
        // Nothing asked for it and no automation takes it: do the obvious thing.
        val handled = dev.autom8.runtime.TriggerOptions.using(context, "qr.scanned").isNotEmpty()
        if (!handled) {
            if (Regex("^(https?|mailto|tel|geo|sms|market|wifi):", RegexOption.IGNORE_CASE).containsMatchIn(text) && !text.startsWith("WIFI:", true))
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(text)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else { PhoneFeatures.setClipboard(context, text); PhoneFeatures.toast(context, "Copied: ${text.take(60)}", true) }
        }
    }
}

class QrActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        runCatching {
            GmsBarcodeScanning.getClient(this).startScan()
                .addOnSuccessListener { code -> Thread { QrScan.scanned(app, code.rawValue) }.start(); finish() }
                .addOnCanceledListener { QrScan.scanned(app, null); finish() }
                .addOnFailureListener { e -> QrScan.scanned(app, null); PhoneFeatures.toast(app, "The scanner couldn't open: ${e.message}", true); finish() }
        }.onFailure { QrScan.scanned(app, null); finish() }
    }
}
