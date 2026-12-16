package dev.autom8.wear

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.autom8.live.AssistantLook
import dev.autom8.live.FaceBlob
import dev.autom8.live.FaceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Talking to the phone's assistant add-on from the wrist: its face, what it heard and what it says. Tap the face to cut
 * it short while it talks, or to send what you said straight away; tap it when it's finished to start again. Swipe
 * away to end. The screen stays on while it's open.
 */
class TalkActivity : ComponentActivity() {
    private var talk: LiveTalk? = null
    private val state = mutableStateOf(FaceState.Connecting)
    private val inLevel = mutableFloatStateOf(0f); private val outLevel = mutableFloatStateOf(0f)
    private val heard = mutableStateOf(""); private val said = mutableStateOf("")
    private val emotion = mutableStateOf("neutral"); private val note = mutableStateOf<String?>(null)
    private val doing = mutableStateOf("")
    private val session = mutableStateOf<JSONObject?>(null)
    private val round = mutableIntStateOf(0)
    /** The microphone question is on screen: this screen is behind it, not left. */
    private var asking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val app = applicationContext
            var allowed by remember { mutableStateOf(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> asking = false; allowed = ok; if (!ok) note.value = "Allow the microphone to talk from your watch." }
            LaunchedEffect(Unit) { if (!allowed) asking = true; if (!allowed) ask.launch(android.Manifest.permission.RECORD_AUDIO) }
            // What to start with comes from the phone each time (its instructions and tools may have changed).
            LaunchedEffect(allowed, round.intValue) {
                if (!allowed) return@LaunchedEffect
                state.value = FaceState.Connecting; note.value = null; heard.value = ""; said.value = ""; emotion.value = "neutral"
                val s = withContext(Dispatchers.IO) { Link.ask(app, "livePage", JSONObject(), 25) }
                when {
                    s == null -> { note.value = "Your phone isn't reachable."; state.value = FaceState.Closed }
                    !s.has("mode") -> { note.value = "Update Autom8 on your phone to talk from your watch."; state.value = FaceState.Closed }
                    s.optString("mode") != "live" -> { session.value = s; note.value = s.optString("why").ifBlank { "Nothing to talk to yet." }; state.value = FaceState.Closed }
                    else -> { session.value = s; begin(s) }
                }
            }
            val s = session.value
            val look = remember(s) { lookOf(s?.optJSONObject("look")) }
            val showFace = s?.optBoolean("face", true) ?: true
            val screen = LocalConfiguration.current.screenWidthDp
            MaterialTheme {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxSize().padding(horizontal = (screen * 0.1f).dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Box(Modifier.clickable(remember { MutableInteractionSource() }, null) { tapped() }, contentAlignment = Alignment.Center) {
                            FaceBlob(state.value, inLevel.floatValue, outLevel.floatValue, emotion.value, (screen * 0.42f).toInt(), face = showFace && look.showFace, look = look)
                        }
                        Spacer(Modifier.height(6.dp))
                        val line = note.value ?: when {
                            said.value.isNotBlank() && state.value != FaceState.Hearing -> said.value
                            heard.value.isNotBlank() -> heard.value
                            doing.value.isNotBlank() -> doing.value
                            else -> when (state.value) { FaceState.Connecting -> "Connecting…"; FaceState.Listening -> "Listening"; FaceState.Hearing -> "Listening…"; FaceState.Thinking -> "Thinking…"; FaceState.Speaking -> ""; FaceState.Closed -> "Tap to talk" }
                        }
                        val mine = note.value == null && heard.value.isNotBlank() && (said.value.isBlank() || state.value == FaceState.Hearing)
                        Text(line, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = if (note.value != null) 13.sp else 14.sp, lineHeight = 17.sp,
                            color = when { note.value != null -> Color(0xFFFFB4A8); mine -> Color(0xFF9FB8FF); else -> Color.White }, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    private fun lookOf(o: JSONObject?): AssistantLook {
        val m = HashMap<Any?, Any?>(); o?.keys()?.forEach { k -> m[k] = o.opt(k) }
        m.putIfAbsent("seasonal", false)
        return runCatching { AssistantLook.from(m) }.getOrDefault(AssistantLook(seasonal = false))
    }

    private fun begin(s: JSONObject) {
        talk?.close()
        val t = LiveTalk(applicationContext, s, object : LiveTalk.Listener {
            override fun onState(st: FaceState) = runOnUiThread { state.value = st; if (st == FaceState.Hearing) { said.value = ""; doing.value = "" } }
            override fun onHeard(text: String) = runOnUiThread { heard.value = text }
            override fun onSaid(text: String) = runOnUiThread { said.value = text; doing.value = "" }
            override fun onExpress(e: String) = runOnUiThread { emotion.value = e.ifBlank { "neutral" } }
            override fun onTool(name: String, done: Boolean) = runOnUiThread { doing.value = if (done) "" else "On your phone…" }
            override fun onLevels(input: Float, output: Float) { inLevel.floatValue = input; outLevel.floatValue = output }
            override fun onError(message: String) = runOnUiThread { note.value = message; state.value = FaceState.Closed }
            override fun onGoodbye() = runOnUiThread { finish() }
        })
        talk = t; t.start()
    }

    private fun tapped() {
        val t = talk
        when {
            state.value == FaceState.Closed -> { talk?.close(); talk = null; round.intValue++ }
            t == null -> {}
            t.busy -> t.interrupt()
            else -> t.finish()
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (state.value == FaceState.Closed) { talk = null; round.intValue++ } }
    // Leaving the screen ends it: the microphone never stays open out of sight.
    override fun onStop() { super.onStop(); if (!isChangingConfigurations && !asking) { talk?.close(); talk = null; finish() } }
    override fun onDestroy() { talk?.close(); talk = null; super.onDestroy() }

    companion object {
        fun open(c: Context) = c.startActivity(Intent(c, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
