package dev.autom8.wear

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Something an automation put on the wrist: a message, a question with up to four answers, or "find my watch". Wakes
 * the screen and buzzes. A question's answer goes back to the phone; no answer in time counts as none.
 */
class AlertActivity : ComponentActivity() {
    private val shown = mutableStateOf<Pair<String, JSONObject>?>(null)
    private var answered = false
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); close(null); show(intent) }
    private fun show(i: Intent) { answered = false; shown.value = (i.getStringExtra("kind") ?: "notify") to runCatching { JSONObject(i.getStringExtra("data") ?: "{}") }.getOrDefault(JSONObject()) }
    /** Sends the answer to a question (once). */
    private fun close(choice: String?) {
        val (kind, o) = shown.value ?: return
        if (kind == "ask" && !answered) { answered = true; val app = applicationContext; val id = o.optString("id")
            Thread { Link.send(app, "answer", JSONObject().put("id", id).put("choice", choice ?: JSONObject.NULL)) }.start() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        show(intent)
        setContent {
            val (kind, o) = shown.value ?: return@setContent
            val seconds = o.optInt("seconds", if (kind == "ask") 60 else if (kind == "find") 30 else 12).coerceIn(3, 600)
            LaunchedEffect(o) {
                if (kind == "find") repeat(seconds / 2) { PhoneListener.buzz(applicationContext, JSONObject().put("ms", 900)); delay(2000) }
                else { if (o.optBoolean("vibrate", true)) PhoneListener.buzz(applicationContext, JSONObject().put("pattern", org.json.JSONArray(listOf(120, 90, 160)))); delay(seconds * 1000L) }
                close(null); finish()
            }
            val choices = o.optJSONArray("choices")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().take(4)
            MaterialTheme {
                ScalingLazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                    val title = if (kind == "find") "Here I am" else o.optString("title")
                    if (title.isNotBlank()) item { Text(title, Modifier.fillMaxWidth().padding(horizontal = 18.dp), textAlign = TextAlign.Center, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF9FB8FF)) }
                    val text = if (kind == "ask") o.optString("prompt") else o.optString("text")
                    if (text.isNotBlank()) item { Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp), textAlign = TextAlign.Center, fontSize = 15.sp, lineHeight = 18.sp, color = Color.White) }
                    if (kind == "ask") items(choices.size) { i ->
                        Chip(onClick = { close(choices[i]); finish() }, modifier = Modifier.fillMaxWidth(),
                            colors = if (i == 0) ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF2B4A8C), endBackgroundColor = Color(0xFF3A63B8)) else ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF24262E), endBackgroundColor = Color(0xFF2E3039)),
                            label = { Text(choices[i], Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) })
                    }
                    item { Chip(onClick = { close(null); finish() }, modifier = Modifier.fillMaxWidth(), colors = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF1B1C22), endBackgroundColor = Color(0xFF1B1C22)),
                        label = { Text(if (kind == "find") "Found it" else if (kind == "ask") "Not now" else "OK", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color(0xFFB8BDCC)) }) }
                }
            }
        }
    }
    override fun onDestroy() { close(null); super.onDestroy() }
}
