package dev.autom8.system

import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/** On-device OCR of a screenshot: every line of text with where it is (screen pixels), for tapping text accessibility can't see. */
object ScreenOcr {
    @Volatile private var last: ByteArray? = null
    @Volatile private var lastAt = 0L
    /** The screenshot just taken for the AI, so OCR doesn't need another (Android rate-limits screenshots). */
    fun remember(png: ByteArray) { last = png; lastAt = System.currentTimeMillis() }
    fun recent(): ByteArray? = last?.takeIf { System.currentTimeMillis() - lastAt < 1500 }

    /** A small JPEG of the screen for a run's replay (files/runshots/<run>/<step>.jpg); keeps the last 30 runs. */
    fun stepShot(context: android.content.Context, run: String, step: Int, png: ByteArray) {
        val dir = java.io.File(context.filesDir, "runshots/$run").apply { mkdirs() }
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return
        val w = 360; val h = (bmp.height * w.toFloat() / bmp.width).toInt().coerceAtLeast(1)
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
        java.io.File(dir, "%03d.jpg".format(step)).outputStream().use { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, it) }
        java.io.File(context.filesDir, "runshots").listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.deleteRecursively() }
    }
    fun stepShots(context: android.content.Context, run: String): List<java.io.File> = java.io.File(context.filesDir, "runshots/$run").listFiles()?.filter { it.extension == "jpg" }?.sortedBy { it.name }.orEmpty()

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    fun lines(png: ByteArray): List<Map<String, Any?>> {
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return emptyList()
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 8, TimeUnit.SECONDS)
        val out = ArrayList<Map<String, Any?>>()
        for (block in text.textBlocks) for (line in block.lines) {
            val b = line.boundingBox ?: continue
            if (line.text.isBlank()) continue
            out += mapOf("text" to line.text, "x" to b.centerX(), "y" to b.centerY(), "bounds" to listOf(b.left, b.top, b.right, b.bottom), "confidence" to line.confidence.toDouble())
        }
        return out
    }
}
