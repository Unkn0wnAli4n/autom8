package dev.autom8.live

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.autom8.live.FaceState as State
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** How the face looks for one emotion. All numeric values blend smoothly between emotions. */
private data class Look(
    val open: Float = 1f,        // eye openness 0..1
    val happy: Float = 0f,       // 1 = "^ ^" smiling eyes
    val eye: Float = 1f,         // eye size
    val lookX: Float = 0f, val lookY: Float = 0f,
    val smile: Float = 0.25f,    // mouth curve -1 (frown) .. 1 (big smile)
    val width: Float = 0.45f,    // mouth width (of the radius)
    val gape: Float = 0f,        // mouth open 0..1
    val blush: Float = 0f,
    val wink: Float = 0f,        // left eye closed
    val tilt: Float = 0f,        // one eye smaller (confused, skeptical)
    val wobble: Float = 1f,      // how lively the bubble's edge is
    val brow: Float = 0f,        // eyebrows shown 0..1
    val browTilt: Float = 0f,    // +1 angry (inner ends down) … -1 worried (inner ends up)
    val browY: Float = 0f,       // raise (+) / lower (-)
    val browOne: Float = 0f,     // one brow raised more (skeptical, sassy)
    val tears: Float = 0f, val sweat: Float = 0f,
    val skew: Float = 0f,        // lopsided mouth (smirk)
    val heat: Float = 0f,        // red flush (angry)
    val shape: Int = 0,          // 0 eyes, 1 stars, 2 hearts, 3 dizzy spirals, 4 cool shades
    val lids: Float = 0f,        // heavy upper eyelids 0..1 (sultry, dreamy, bored)
    val tongue: Float = 0f,      // cheeky tongue out
    val kiss: Float = 0f,        // puckered lips
    val teeth: Float = 0f,       // toothy grin (needs gape)
    val sparkle: Float = 0f,     // big shiny pupils (awe, wonder, smitten)
    val bounce: Float = 0f,      // the whole bubble bobs (giddy, excited)
    val sway: Float = 0f,        // rocks side to side (dreamy, flirty, drunk-on-love)
    val jitter: Float = 0f,      // shakes (nervous, chaotic, overwhelmed)
    val pulse: Float = 0f,       // heartbeat glow (smitten, lustful)
    val tint: Long = 0,          // a colour wash over the bubble (0 = none)
)

private fun look(emotion: String, state: State): Look = when {
    state == State.Connecting -> Look(open = 0.35f, smile = 0.1f, width = 0.3f, wobble = 0.6f)
    emotion == "neutral" && state == State.Thinking -> Look(lookX = 0.22f, lookY = -0.28f, smile = 0f, width = 0.25f, wobble = 1.6f, brow = 0.5f, browOne = 0.5f)
    emotion == "neutral" && state == State.Hearing -> Look(eye = 1.12f, smile = 0.35f, wobble = 1.3f, brow = 0.4f, browY = 0.15f)
    else -> when (emotion) {
        "happy" -> Look(happy = 1f, smile = 0.85f, width = 0.5f, blush = 0.35f, wobble = 1.2f)
        "excited" -> Look(sparkle = 0.9f, eye = 1.25f, smile = 1f, width = 0.55f, gape = 0.45f, blush = 0.4f, wobble = 1.8f, brow = 0.6f, browY = 0.3f)
        "laughing" -> Look(happy = 1f, smile = 1f, width = 0.55f, gape = 0.7f, blush = 0.5f, wobble = 2f, tears = 0.4f)
        "love" -> Look(shape = 2, smile = 0.75f, blush = 1f, width = 0.42f, wobble = 1.2f)
        "grateful" -> Look(happy = 0.9f, smile = 0.7f, width = 0.4f, blush = 0.7f, brow = 0.5f, browTilt = -0.4f, tears = 0.25f)
        "proud" -> Look(happy = 0.6f, lookY = -0.12f, smile = 0.7f, width = 0.45f, blush = 0.2f, brow = 0.5f, browY = 0.1f)
        "calm", "relieved" -> Look(open = 0.5f, smile = 0.45f, width = 0.38f, wobble = 0.6f, brow = if (emotion == "relieved") 0.5f else 0f, browTilt = -0.3f)
        "curious" -> Look(sparkle = 0.6f, eye = 1.12f, lookX = 0.18f, smile = 0.1f, width = 0.2f, gape = 0.25f, tilt = 0.15f, brow = 0.7f, browOne = 0.6f)
        "thinking" -> Look(lookX = 0.22f, lookY = -0.28f, smile = 0f, width = 0.25f, wobble = 1.6f, brow = 0.6f, browOne = 0.5f, skew = 0.3f)
        "surprised" -> Look(eye = 1.35f, smile = 0f, width = 0.18f, gape = 0.9f, wobble = 1.5f, brow = 1f, browY = 0.5f)
        "mind-blown", "mindblown" -> Look(eye = 1.4f, shape = 3, smile = 0f, width = 0.22f, gape = 1f, wobble = 2.4f, brow = 1f, browY = 0.6f)
        "starstruck" -> Look(shape = 1, eye = 1.3f, smile = 1f, width = 0.5f, gape = 0.5f, blush = 0.5f, wobble = 1.8f)
        "confused" -> Look(tilt = 0.4f, lookX = -0.12f, smile = -0.25f, width = 0.32f, brow = 0.8f, browOne = 0.8f, browTilt = -0.2f, skew = -0.3f)
        "skeptical" -> Look(open = 0.7f, tilt = 0.35f, smile = -0.1f, width = 0.3f, brow = 1f, browOne = 1f, skew = 0.5f)
        "sad" -> Look(open = 0.75f, lookY = 0.18f, smile = -0.75f, width = 0.38f, wobble = 0.5f, brow = 0.8f, browTilt = -0.8f, tears = 0.35f)
        "crying" -> Look(open = 0.5f, lookY = 0.15f, smile = -0.9f, width = 0.4f, gape = 0.3f, wobble = 0.8f, brow = 1f, browTilt = -1f, tears = 1f)
        "sorry" -> Look(open = 0.85f, lookY = 0.14f, smile = -0.4f, width = 0.35f, blush = 0.35f, wobble = 0.7f, brow = 0.8f, browTilt = -0.6f, tears = 0.2f, sparkle = 0.6f)
        "worried" -> Look(sparkle = 0.5f, eye = 1.05f, lookY = 0.05f, smile = -0.35f, width = 0.3f, brow = 1f, browTilt = -0.8f, browY = 0.1f, sweat = 0.6f)
        "scared" -> Look(tears = 0.25f, eye = 1.35f, smile = -0.5f, width = 0.35f, gape = 0.5f, wobble = 2.2f, brow = 1f, browTilt = -1f, browY = 0.4f, sweat = 1f)
        "nervous" -> Look(eye = 1.05f, lookX = -0.15f, smile = -0.15f, width = 0.4f, skew = 0.3f, brow = 0.8f, browTilt = -0.5f, sweat = 1f, blush = 0.3f)
        "embarrassed", "shy" -> Look(happy = if (emotion == "shy") 0.6f else 0f, lookX = -0.2f, lookY = 0.15f, smile = 0.2f, width = 0.28f, blush = 1f, brow = 0.6f, browTilt = -0.5f, sweat = if (emotion == "embarrassed") 0.6f else 0f)
        "angry" -> Look(open = 0.8f, smile = -0.6f, width = 0.42f, wobble = 1.8f, brow = 1f, browTilt = 1f, browY = -0.2f, heat = 0.6f)
        "furious" -> Look(open = 0.7f, smile = -0.8f, width = 0.5f, gape = 0.5f, wobble = 2.6f, brow = 1f, browTilt = 1f, browY = -0.3f, heat = 1f)
        "annoyed", "frustrated" -> Look(open = 0.55f, lookX = 0.15f, smile = -0.3f, width = 0.35f, skew = -0.4f, brow = 1f, browTilt = 0.6f, browY = -0.1f, heat = if (emotion == "frustrated") 0.4f else 0.15f, wobble = 1.2f)
        "disgusted" -> Look(open = 0.6f, tilt = 0.3f, smile = -0.6f, width = 0.38f, skew = 0.6f, brow = 1f, browTilt = 0.5f, browOne = 0.4f)
        "bored" -> Look(open = 0.35f, lookX = 0.2f, smile = -0.05f, width = 0.3f, wobble = 0.3f, brow = 0.5f, browY = -0.15f)
        "sleepy" -> Look(open = 0.12f, smile = 0f, width = 0.25f, wobble = 0.4f)
        "determined" -> Look(open = 0.85f, smile = 0.15f, width = 0.4f, brow = 1f, browTilt = 0.5f, browY = -0.05f, wobble = 1.3f)
        "mischievous", "playful" -> Look(happy = if (emotion == "playful") 0.7f else 0.3f, open = 0.8f, lookX = 0.18f, smile = 0.7f, width = 0.45f, skew = 0.5f, brow = 1f, browTilt = 0.3f, browOne = 0.5f, wobble = 1.5f)
        "smug", "sassy" -> Look(open = 0.55f, lookX = -0.1f, smile = 0.55f, width = 0.38f, skew = 0.7f, brow = 1f, browOne = 0.9f, blush = 0.2f)
        "cool" -> Look(shape = 4, smile = 0.5f, width = 0.38f, skew = 0.4f)
        "hopeful" -> Look(sparkle = 0.8f, eye = 1.15f, lookY = -0.15f, smile = 0.45f, width = 0.35f, brow = 0.8f, browTilt = -0.4f, browY = 0.2f)
        "wink" -> Look(wink = 1f, smile = 0.8f, width = 0.48f, blush = 0.3f)
        // Romantic & grown-up (suggestive, never explicit)
        "flirty" -> Look(wink = 1f, open = 0.8f, lids = 0.35f, lookX = -0.08f, smile = 0.65f, width = 0.38f, skew = 0.45f, blush = 0.6f, brow = 0.9f, browOne = 0.7f, sway = 0.5f)
        "sultry" -> Look(open = 0.55f, lids = 0.75f, lookX = -0.12f, lookY = 0.05f, smile = 0.4f, width = 0.32f, skew = 0.35f, blush = 0.55f, brow = 0.8f, browOne = 0.5f, browY = -0.05f, sway = 0.35f, wobble = 0.8f, tint = 0x66B0205A)
        "lustful" -> Look(open = 0.5f, lids = 0.85f, lookY = 0.08f, smile = 0.3f, width = 0.26f, gape = 0.12f, blush = 0.95f, brow = 0.9f, browTilt = -0.15f, browOne = 0.3f, pulse = 1f, sway = 0.3f, wobble = 1.1f, tint = 0x88C2185B)
        "smitten" -> Look(shape = 2, sparkle = 1f, smile = 0.8f, width = 0.4f, blush = 1f, sway = 0.8f, pulse = 0.6f, wobble = 1.3f)
        "kissy" -> Look(happy = 0.8f, kiss = 1f, blush = 0.8f, width = 0.2f, wobble = 1.1f)
        "flustered" -> Look(eye = 1.15f, lookX = -0.18f, lookY = 0.12f, smile = 0.15f, width = 0.25f, gape = 0.2f, blush = 1f, sweat = 0.8f, brow = 0.8f, browTilt = -0.6f, jitter = 0.4f, heat = 0.25f)
        "blushing" -> Look(happy = 0.8f, lookY = 0.12f, smile = 0.5f, width = 0.3f, blush = 1f, brow = 0.5f, browTilt = -0.4f)
        "cheeky" -> Look(wink = 1f, smile = 0.7f, width = 0.42f, tongue = 1f, gape = 0.2f, blush = 0.3f, brow = 0.8f, browOne = 0.6f, bounce = 0.4f, wobble = 1.5f)
        "goofy", "silly" -> Look(happy = 0.5f, tilt = 0.45f, lookX = 0.2f, smile = 0.9f, width = 0.5f, gape = 0.35f, tongue = 0.8f, bounce = 0.7f, wobble = 2.2f, brow = 0.8f, browOne = 0.9f)
        "giddy" -> Look(happy = 1f, smile = 1f, width = 0.5f, gape = 0.4f, teeth = 1f, blush = 0.6f, bounce = 1f, wobble = 2f)
        "triumphant" -> Look(happy = 0.8f, lookY = -0.18f, smile = 1f, width = 0.55f, gape = 0.5f, teeth = 1f, brow = 0.8f, browY = 0.3f, bounce = 0.6f, wobble = 1.8f)
        "defiant" -> Look(open = 0.8f, lookY = -0.1f, smile = 0.2f, width = 0.36f, skew = 0.5f, brow = 1f, browTilt = 0.7f, browY = -0.08f, wobble = 1.4f)
        "jealous" -> Look(open = 0.5f, lids = 0.4f, lookX = 0.25f, smile = -0.35f, width = 0.3f, skew = -0.4f, brow = 1f, browTilt = 0.4f, tint = 0x5540C057)
        "guilty" -> Look(open = 0.75f, lookX = -0.2f, lookY = 0.2f, smile = -0.25f, width = 0.26f, sweat = 0.7f, brow = 0.9f, browTilt = -0.7f, wobble = 0.6f)
        "lonely" -> Look(open = 0.6f, lids = 0.3f, lookY = 0.2f, smile = -0.45f, width = 0.28f, brow = 0.7f, browTilt = -0.7f, wobble = 0.3f, tint = 0x553A5A9A, tears = 0.3f)
        // Abstract
        "awe", "wonder" -> Look(eye = 1.3f, sparkle = 1f, lookY = -0.18f, smile = if (emotion == "wonder") 0.4f else 0.05f, width = 0.22f, gape = 0.45f, brow = 0.8f, browY = 0.35f, wobble = 1.4f)
        "enchanted" -> Look(shape = 1, sparkle = 1f, smile = 0.6f, width = 0.35f, blush = 0.5f, sway = 0.6f, wobble = 1.2f, tint = 0x557C4DFF)
        "nostalgic", "bittersweet" -> Look(happy = 0.7f, lookY = -0.12f, lookX = 0.15f, smile = if (emotion == "nostalgic") 0.35f else 0.1f, width = 0.32f, brow = 0.7f, browTilt = -0.5f, tears = if (emotion == "bittersweet") 0.35f else 0f, sway = 0.25f, wobble = 0.6f, tint = 0x44C08A40)
        "melancholy" -> Look(open = 0.55f, lids = 0.45f, lookY = 0.22f, lookX = 0.12f, smile = -0.4f, width = 0.3f, brow = 0.7f, browTilt = -0.6f, wobble = 0.35f, tint = 0x55304A80)
        "serene", "zen" -> Look(happy = 1f, smile = 0.45f, width = 0.32f, wobble = 0.25f, sway = 0.15f, tint = 0x3330C9A8)
        "euphoric" -> Look(happy = 1f, smile = 1f, width = 0.55f, gape = 0.6f, blush = 0.7f, sparkle = 0.6f, bounce = 1f, sway = 0.5f, wobble = 2.6f, tint = 0x55FF7AE0)
        "dreamy" -> Look(open = 0.5f, lids = 0.6f, lookY = -0.22f, lookX = 0.15f, smile = 0.45f, width = 0.32f, blush = 0.4f, sway = 0.6f, wobble = 0.7f, tint = 0x449C8CFF)
        "yearning" -> Look(eye = 1.1f, sparkle = 0.6f, lookY = -0.15f, smile = -0.1f, width = 0.25f, gape = 0.1f, brow = 0.8f, browTilt = -0.6f, browY = 0.15f, sway = 0.3f)
        "ethereal", "cosmic" -> Look(open = 0.7f, sparkle = 1f, lookY = -0.2f, smile = 0.3f, width = 0.28f, wobble = 1.6f, sway = 0.4f, tint = if (emotion == "cosmic") 0x663A2A9A else 0x44E0F0FF)
        "existential" -> Look(eye = 0.85f, open = 0.8f, lookY = -0.3f, smile = -0.1f, width = 0.18f, gape = 0.15f, brow = 0.6f, browY = 0.1f, wobble = 0.5f, tint = 0x44202840)
        "chaotic", "unhinged" -> Look(shape = 3, eye = 1.25f, smile = 0.9f, width = 0.55f, gape = 0.55f, teeth = 1f, jitter = 1f, wobble = 3f, brow = 1f, browOne = 1f, tint = 0x55FF3D7F)
        "glitchy" -> Look(tilt = 0.5f, smile = 0.1f, width = 0.3f, jitter = 0.9f, wobble = 2.5f, tint = 0x5500FFE0)
        "overwhelmed" -> Look(shape = 3, eye = 1.1f, smile = -0.3f, width = 0.32f, gape = 0.35f, sweat = 1f, jitter = 0.6f, wobble = 2f, brow = 1f, browTilt = -0.8f)
        "inspired" -> Look(eye = 1.2f, sparkle = 1f, lookY = -0.2f, smile = 0.8f, width = 0.45f, gape = 0.3f, brow = 0.8f, browY = 0.35f, bounce = 0.4f, wobble = 1.6f)
        else -> Look()
    }
}

/** Colours for a feeling (top-light, body, edge), used instead of the theme while it feels it (Look → Colours follow its mood). */
private fun moodColors(emotion: String): List<Color>? = when (emotion) {
    "happy", "laughing", "giddy" -> listOf(0xFFFFE066, 0xFFFFB347, 0xFFFF8C42)
    "excited", "euphoric" -> listOf(0xFFFFD166, 0xFFFF6FB5, 0xFFFF4D8D)
    "love", "smitten", "kissy", "flirty", "blushing" -> listOf(0xFFFFC2DA, 0xFFFF7EB3, 0xFFE0457B)
    "sultry", "lustful" -> listOf(0xFFFF5C8A, 0xFFC2185B, 0xFF6A0D3A)
    "grateful", "hopeful" -> listOf(0xFFFFE0C2, 0xFFFFB38A, 0xFF8EC5FF)
    "proud", "triumphant", "starstruck" -> listOf(0xFFFFF3B0, 0xFFFFC93C, 0xFFE09F1F)
    "calm", "serene", "zen", "relieved" -> listOf(0xFFB8F2E6, 0xFF4FD1C5, 0xFF2C7A7B)
    "curious", "inspired" -> listOf(0xFFB3F0FF, 0xFF38BDF8, 0xFF7C5CFF)
    "thinking" -> listOf(0xFFB4C6FF, 0xFF5B6CFF, 0xFF3A2FA8)
    "surprised", "awe", "wonder", "ethereal" -> listOf(0xFFF2F7FF, 0xFFB8D4FF, 0xFFA78BFA)
    "mind-blown", "cosmic", "enchanted" -> listOf(0xFFD6B3FF, 0xFF7C3AED, 0xFF2A1466)
    "confused", "dreamy" -> listOf(0xFFE9D5FF, 0xFFC4A7F5, 0xFFF0A6CA)
    "skeptical", "bored", "existential" -> listOf(0xFFD6D9E0, 0xFF8C93A8, 0xFF4B5166)
    "sad", "lonely", "melancholy", "sorry" -> listOf(0xFFB7D3FF, 0xFF5A8DEE, 0xFF2E4A8F)
    "crying" -> listOf(0xFF9CC3FF, 0xFF3B6FD6, 0xFF1E3A7A)
    "worried", "nervous", "guilty" -> listOf(0xFFF5EBC4, 0xFFC9B98A, 0xFF8C7F5E)
    "scared", "overwhelmed" -> listOf(0xFFC9B6E4, 0xFF6B4E9B, 0xFF2D1B4E)
    "embarrassed", "shy", "flustered" -> listOf(0xFFFFD1C1, 0xFFFF8F8F, 0xFFE85D75)
    "angry", "defiant" -> listOf(0xFFFF8A80, 0xFFE53935, 0xFF8E1B1B)
    "furious" -> listOf(0xFFFF5252, 0xFFC62828, 0xFF4A0000)
    "annoyed", "frustrated", "determined" -> listOf(0xFFFFC078, 0xFFFF7A3D, 0xFFC2410C)
    "disgusted", "jealous" -> listOf(0xFFD3F9B4, 0xFF7BC96F, 0xFF3F7D3A)
    "sleepy" -> listOf(0xFFC7CCF5, 0xFF7C83DB, 0xFF2D2F6B)
    "mischievous", "smug", "sassy" -> listOf(0xFFF0B3FF, 0xFFB44CE0, 0xFF5B1A86)
    "playful", "cheeky", "goofy" -> listOf(0xFFA7F3D0, 0xFFFF9BD2, 0xFFFFD166)
    "cool" -> listOf(0xFFD0F4FF, 0xFF4CC9F0, 0xFF3A86FF)
    "nostalgic", "bittersweet" -> listOf(0xFFF6DDB4, 0xFFD9A066, 0xFF8C5A2B)
    "yearning" -> listOf(0xFFFFC9A8, 0xFFB57BC8, 0xFF3D3B8E)
    "chaotic" -> listOf(0xFFFFF000, 0xFFFF2BD6, 0xFF00E5FF)
    "glitchy" -> listOf(0xFF00FFE0, 0xFFFF00C8, 0xFF1A1A40)
    else -> null
}?.map { Color(it) }

private val warmFeelings = setOf("happy", "excited", "laughing", "love", "grateful", "proud", "playful", "giddy", "smitten", "flirty", "kissy", "blushing", "shy", "embarrassed",
    "flustered", "cheeky", "goofy", "euphoric", "hopeful", "wink", "starstruck", "sultry", "lustful", "dreamy", "enchanted", "relieved")

/** Every emotion the face can show (the AI picks with express). */
val Emotions = listOf("neutral", "happy", "excited", "laughing", "love", "grateful", "proud", "calm", "relieved", "curious", "thinking", "surprised", "mind-blown", "starstruck",
    "confused", "skeptical", "sad", "crying", "sorry", "worried", "scared", "nervous", "embarrassed", "shy", "angry", "furious", "annoyed", "frustrated", "disgusted",
    "bored", "sleepy", "determined", "mischievous", "playful", "smug", "sassy", "cool", "hopeful", "wink",
    "flirty", "sultry", "lustful", "smitten", "kissy", "flustered", "blushing", "cheeky", "goofy", "giddy", "triumphant", "defiant", "jealous", "guilty", "lonely",
    "awe", "wonder", "enchanted", "nostalgic", "bittersweet", "melancholy", "serene", "euphoric", "dreamy", "yearning", "ethereal", "cosmic", "existential", "chaotic", "glitchy", "overwhelmed", "inspired")

/** How the assistant looks (Settings → Assistant → Look). */
/** The states a conversation moves through (what the face reacts to). */
enum class FaceState { Connecting, Listening, Hearing, Thinking, Speaking, Closed }

data class AssistantLook(val theme: String = "aurora", val face: String = "white", val showFace: Boolean = true, val animatedBorder: Boolean = true, val opacity: Float = 0.95f, val bubble: Int = 64,
                         val moodColors: Boolean = true, val cute: Boolean = true,
                         /** Something it wears on the bubble (Accessories), and whether holidays pick one for it. */ val accessory: String = "none", val seasonal: Boolean = true) {
    val palette: List<Color> get() = Themes[theme] ?: Themes.getValue("aurora")
    val faceColor: Color get() = FaceColors[face] ?: if (face == "accent") palette[1].let { Color(it.red * 0.35f + 0.65f, it.green * 0.35f + 0.65f, it.blue * 0.35f + 0.65f) } else Color(0xFFFDFDFF)
    /** What it's wearing today: the chosen accessory, or a holiday one. */
    fun toMap(): Map<String, Any?> = mapOf("theme" to theme, "face" to face, "showFace" to showFace, "animatedBorder" to animatedBorder, "opacity" to opacity, "bubble" to bubble, "moodColors" to moodColors, "cute" to cute, "accessory" to accessory, "seasonal" to seasonal)
    val wearing: String get() {
        if (accessory != "none" || !seasonal) return accessory
        val d = java.time.LocalDate.now()
        return when {
            d.monthValue == 12 && d.dayOfMonth >= 1 && d.dayOfMonth <= 30 -> "santa_hat"
            (d.monthValue == 12 && d.dayOfMonth == 31) || (d.monthValue == 1 && d.dayOfMonth == 1) -> "party_hat"
            d.monthValue == 10 && d.dayOfMonth >= 20 -> "witch_hat"
            d.monthValue == 2 && d.dayOfMonth == 14 -> "flower"
            else -> "none"
        }
    }
    companion object {
        val Accessories = linkedMapOf("none" to "None", "cat_ears" to "Cat ears", "bunny_ears" to "Bunny ears", "crown" to "Crown", "party_hat" to "Party hat", "witch_hat" to "Witch hat",
            "santa_hat" to "Santa hat", "halo" to "Halo", "devil_horns" to "Devil horns", "headphones" to "Headphones", "bow" to "Bow", "flower" to "Flower", "glasses" to "Glasses")
        val FaceColors = linkedMapOf("white" to Color(0xFFFDFDFF), "dark" to Color(0xFF14121F), "black" to Color(0xFF000000), "gold" to Color(0xFFFFD43B), "pink" to Color(0xFFFFB3D1),
            "red" to Color(0xFFFF4D4D), "orange" to Color(0xFFFFA94D), "lime" to Color(0xFFC0EB75), "cyan" to Color(0xFF99E9F2), "lavender" to Color(0xFFD0BFFF))
        val Themes = linkedMapOf(
            "aurora" to listOf(Color(0xFF6C5CFF), Color(0xFF2FC4C0), Color(0xFF4F8DFF), Color(0xFFE85A9E), Color(0xFFFFB86B), Color(0xFF6C5CFF)),
            "ocean" to listOf(Color(0xFF1E6BFF), Color(0xFF00C2D1), Color(0xFF3FE0C5), Color(0xFF0A4FD1), Color(0xFF1E6BFF)),
            "sunset" to listOf(Color(0xFFFF6B6B), Color(0xFFFFA94D), Color(0xFFFFD43B), Color(0xFFF06595), Color(0xFFFF6B6B)),
            "forest" to listOf(Color(0xFF2B8A3E), Color(0xFF69DB7C), Color(0xFF20C997), Color(0xFF94D82D), Color(0xFF2B8A3E)),
            "neon" to listOf(Color(0xFFFF00E5), Color(0xFF00F0FF), Color(0xFF7CFF00), Color(0xFFFF00E5)),
            "red" to listOf(Color(0xFFE03131), Color(0xFFFF6B6B), Color(0xFFC92A2A), Color(0xFFFF8787), Color(0xFFE03131)),
            "rose" to listOf(Color(0xFFF783AC), Color(0xFFE599F7), Color(0xFFFFC9DE), Color(0xFFDA77F2), Color(0xFFF783AC)),
            "mono" to listOf(Color(0xFF9AA0B4), Color(0xFFE9ECF5), Color(0xFF5C6275), Color(0xFFC5CAD8), Color(0xFF9AA0B4)),
        )
        /** From the stored settings (also how the phone hands its look to the watch). */
        fun from(m: Map<*, *>?): AssistantLook {
            m ?: return AssistantLook()
            return AssistantLook((m["theme"] as? String) ?: "aurora", (m["face"] as? String) ?: "white", m["showFace"] != false, m["animatedBorder"] != false,
                ((m["opacity"] as? Number)?.toFloat() ?: 0.95f).coerceIn(0.6f, 1f), ((m["bubble"] as? Number)?.toInt() ?: 64).coerceIn(48, 96), m["moodColors"] != false, m["cute"] != false,
                (m["accessory"] as? String) ?: "none", m["seasonal"] != false)
        }
    }
}

/**
 * The assistant's face: a soft bubble whose edge ripples like a sound wave (with your voice, with its own voice, and
 * faster while it thinks), with eyes and a mouth that show its mood, blink, look around while it thinks and move as it talks.
 */
@Composable fun FaceBlob(state: State, inLevel: Float, outLevel: Float, emotion: String, size: Int, face: Boolean = true, look: AssistantLook = AssistantLook()) {
    val target = look(emotion, state).let { t ->
        // Cute: rosy cheeks always, and shiny eyes.
        // Cute: shiny eyes always; rosy cheeks only for warm feelings (never when it's cross, sad, scared or bored).
        if (!look.cute) t else t.copy(blush = if (emotion in warmFeelings) maxOf(t.blush, 0.3f) else t.blush, sparkle = if (t.shape == 0) maxOf(t.sparkle, 0.4f) else t.sparkle)
    }
    // Its colours follow its mood (blending back to the chosen theme when it's neutral).
    val moodPal = if (look.moodColors) moodColors(emotion) else null
    val theme = look.palette
    val c0 by androidx.compose.animation.animateColorAsState(moodPal?.get(1) ?: theme[0], tween(900), label = "c0")
    val c1 by androidx.compose.animation.animateColorAsState(moodPal?.get(0) ?: theme[1], tween(900), label = "c1")
    val c2 by androidx.compose.animation.animateColorAsState(moodPal?.get(2) ?: theme[2], tween(900), label = "c2")
    val Skin = listOf(c0, c1, c2)
    val spec = spring<Float>(dampingRatio = 0.7f, stiffness = 220f)
    val open by animateFloatAsState(target.open, spec, label = "open")
    val happy by animateFloatAsState(target.happy, spec, label = "happy")
    val eye by animateFloatAsState(target.eye, spec, label = "eye")
    val lookX by animateFloatAsState(target.lookX, spec, label = "lx")
    val lookY by animateFloatAsState(target.lookY, spec, label = "ly")
    val smile by animateFloatAsState(target.smile, spec, label = "smile")
    val width by animateFloatAsState(target.width, spec, label = "w")
    val gape by animateFloatAsState(target.gape, spec, label = "gape")
    val blush by animateFloatAsState(target.blush, spec, label = "blush")
    val wink by animateFloatAsState(target.wink, spec, label = "wink")
    val tilt by animateFloatAsState(target.tilt, spec, label = "tilt")
    val wobble by animateFloatAsState(target.wobble, spec, label = "wobble")
    val brow by animateFloatAsState(target.brow, spec, label = "brow")
    val browTilt by animateFloatAsState(target.browTilt, spec, label = "browTilt")
    val browY by animateFloatAsState(target.browY, spec, label = "browY")
    val browOne by animateFloatAsState(target.browOne, spec, label = "browOne")
    val tears by animateFloatAsState(target.tears, spec, label = "tears")
    val sweat by animateFloatAsState(target.sweat, spec, label = "sweat")
    val skew by animateFloatAsState(target.skew, spec, label = "skew")
    val heat by animateFloatAsState(target.heat, tween(500), label = "heat")
    val lids by animateFloatAsState(target.lids, spec, label = "lids")
    val tongue by animateFloatAsState(target.tongue, spec, label = "tongue")
    val kiss by animateFloatAsState(target.kiss, spec, label = "kiss")
    val teeth by animateFloatAsState(target.teeth, spec, label = "teeth")
    val sparkle by animateFloatAsState(target.sparkle, spec, label = "sparkle")
    val bounceAmt by animateFloatAsState(target.bounce, spec, label = "bounce")
    val swayAmt by animateFloatAsState(target.sway, spec, label = "sway")
    val jitterAmt by animateFloatAsState(target.jitter, spec, label = "jitter")
    val pulseAmt by animateFloatAsState(target.pulse, tween(600), label = "pulse")
    val tintColor by androidx.compose.animation.animateColorAsState(if (target.tint == 0L) Color.Transparent else Color(target.tint), tween(700), label = "tint")
    val voice = when (state) { State.Speaking -> outLevel; State.Listening, State.Hearing -> inLevel; else -> 0f }
    val swell by animateFloatAsState(voice, spring(dampingRatio = 0.45f, stiffness = 500f), label = "swell")
    val talk by animateFloatAsState(if (state == State.Speaking) (outLevel * 1.6f).coerceIn(0f, 0.8f) else 0f, spring(dampingRatio = 0.5f, stiffness = 900f), label = "talk")
    // Blinks every few seconds.
    var blink by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) { while (true) { delay(2200L + (Math.random() * 2600).toLong()); blink = 0.05f; delay(110); blink = 1f } }
    val blinkAnim by animateFloatAsState(blink, tween(70), label = "blink")
    val t = rememberInfiniteTransition(label = "blob")
    val phase by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(if (state == State.Thinking) 1600 else 4200, easing = LinearEasing)), label = "phase")
    val hue by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "hue")
    val breathe by t.animateFloat(0.97f, 1.03f, infiniteRepeatable(tween(1900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val hop by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(520, easing = LinearEasing)), label = "hop")
    val rock by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "rock")
    val beat by t.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "beat")
    // Playful idle moments: now and then (when nothing much is happening) a little hop, a peek around or a tongue blep.
    var idle by remember { mutableIntStateOf(0) }
    LaunchedEffect(emotion, state) { idle = 0; while (true) { delay(7000L + (Math.random() * 9000).toLong()); if (state == State.Listening && emotion in setOf("neutral", "happy", "playful", "cheeky", "goofy")) { idle = 1 + (Math.random() * 3).toInt(); delay(1300); idle = 0 } } }
    val idleHop by animateFloatAsState(if (idle == 1) 1f else 0f, spring(dampingRatio = 0.35f, stiffness = 300f), label = "idleHop")
    val idlePeek by animateFloatAsState(if (idle == 2) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 200f), label = "idlePeek")
    val idleBlep by animateFloatAsState(if (idle == 3) 1f else 0f, spring(dampingRatio = 0.5f, stiffness = 260f), label = "idleBlep")

    Canvas(Modifier.size(size.dp)) {
        val r0 = this.size.minDimension / 2
        // Body language: bob, rock, shake, and the idle hop.
        val heartbeat = (if (beat < 0.12f) beat / 0.12f else if (beat < 0.25f) 1 - (beat - 0.12f) / 0.13f else if (beat < 0.37f) (beat - 0.25f) / 0.12f * 0.6f else if (beat < 0.5f) 0.6f * (1 - (beat - 0.37f) / 0.13f) else 0f) * pulseAmt
        val jx = if (jitterAmt > 0.02f) ((Math.random() - 0.5) * r0 * 0.06 * jitterAmt).toFloat() else 0f
        val jy = if (jitterAmt > 0.02f) ((Math.random() - 0.5) * r0 * 0.06 * jitterAmt).toFloat() else 0f
        // Wearing a hat or ears: a slightly smaller bubble, lower down, so it fits inside the bubble's window.
        val dressed = look.wearing != "none" && look.wearing != "glasses"
        val c = Offset(center.x + sin(rock) * r0 * 0.07f * swayAmt + jx, center.y + (if (dressed) r0 * 0.2f else 0f) - kotlin.math.abs(sin(hop)) * r0 * 0.08f * bounceAmt - idleHop * r0 * 0.12f + jy)
        val base = this.size.minDimension / 2 * (if (dressed) 0.6f else 0.74f) * breathe * (1f + swell * 0.18f + heartbeat * 0.06f)
        val amp = 0.035f * wobble + swell * 0.16f + (if (state == State.Thinking) 0.03f else 0f)
        // Glow behind.
        drawCircle(Brush.radialGradient(listOf(Skin[0].copy(alpha = 0.4f), Color.Transparent), c, base * 1.6f), base * 1.6f, c)
        // Two layers of rippling bubble.
        // Soft, still colour: lighter towards the top-left like a lit sphere, deeper at the edge (no spinning).
        drawPath(blob(c, base * 1.04f, amp * 1.3f, phase * 0.8f + 1.7f), Skin[1].copy(alpha = 0.3f))
        drawPath(blob(c, base, amp, phase), Brush.radialGradient(listOf(Skin[1], Skin[0], Skin[2].copy(alpha = 1f)), Offset(c.x - base * 0.3f, c.y - base * 0.35f), base * 1.5f))
        drawCircle(Brush.radialGradient(listOf(Color(0x55FFFFFF), Color.Transparent), Offset(c.x - base * 0.35f, c.y - base * 0.45f), base * 0.8f), base, c)
        drawCircle(Brush.radialGradient(listOf(Color.Transparent, Color(0x55120F2A)), c, base), base, c)
        if (heat > 0.02f) drawPath(blob(c, base, amp, phase), Brush.radialGradient(listOf(Color(0xFFFF2020).copy(alpha = 0.55f * heat), Color(0xFFB00000).copy(alpha = 0.35f * heat)), c, base))
        if (tintColor.alpha > 0.01f) drawPath(blob(c, base, amp, phase), Brush.radialGradient(listOf(tintColor.copy(alpha = tintColor.alpha * 0.5f), tintColor), c, base))
        if (heartbeat > 0.02f) drawCircle(Brush.radialGradient(listOf(Color(0xFFFF4D8D).copy(alpha = 0.45f * heartbeat), Color.Transparent), c, base * 1.7f), base * 1.7f, c)
        if (face && look.showFace && size >= 30) {
            drawFace(c.copy(y = c.y + if (look.cute) base * 0.06f else 0f), base, if (target.shape == 0) open * blinkAnim else 1f, happy, eye, lookX + idlePeek * 0.3f * sin(phase * 3), lookY, smile, width, maxOf(gape, talk), blush, wink, tilt, look.faceColor, target.shape, phase, skew,
                lids, maxOf(tongue, idleBlep), kiss, teeth, sparkle, look.cute)
            drawAccessory(c, base, look.wearing, Skin, phase, c.y + (if (look.cute) base * 0.06f else 0f))
            drawExtras(c.copy(y = c.y + if (look.cute) base * 0.06f else 0f), base, look.faceColor, brow, browTilt, browY, browOne, tears, sweat, eye, lookY, phase)
        }
    }
}

private inline fun DrawScope.rotateHue(deg: Float, block: DrawScope.() -> Unit) = withTransformRotate(deg, block)
private inline fun DrawScope.withTransformRotate(deg: Float, block: DrawScope.() -> Unit) { drawContext.transform.rotate(deg, center); block(); drawContext.transform.rotate(-deg, center) }

/** A closed wavy circle: the radius rides three sine waves so the edge looks like a moving sound wave. */
private fun blob(c: Offset, r: Float, amp: Float, ph: Float): Path {
    val p = Path(); val n = 120
    for (i in 0..n) {
        val a = (2 * PI * i / n).toFloat()
        val k = 1f + amp * (sin(3 * a + ph) * 0.9f + sin(5 * a - ph * 1.3f) * 0.6f + sin(8 * a + ph * 2.1f) * 0.35f)
        val x = c.x + cos(a) * r * k; val y = c.y + sin(a) * r * k
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.close(); return p
}

/** Eyebrows, tears and a sweat drop. */
private fun DrawScope.drawExtras(c: Offset, r: Float, color: Color, brow: Float, tilt: Float, browY: Float, one: Float, tears: Float, sweat: Float, eye: Float, lookY: Float, phase: Float) {
    val ey = c.y - r * 0.12f + lookY * r * 0.25f
    if (brow > 0.03f) for (side in listOf(-1, 1)) {
        val x = c.x + side * r * 0.3f
        val y = ey - r * 0.27f * eye - browY * r * 0.12f - (if (side == 1) one * r * 0.1f else 0f)
        val inner = Offset(x - side * r * 0.14f, y + tilt * r * 0.08f)
        val outer = Offset(x + side * r * 0.14f, y - tilt * r * 0.05f)
        drawLine(color.copy(alpha = brow), inner, outer, strokeWidth = r * 0.065f, cap = StrokeCap.Round)
    }
    if (tears > 0.03f) for (side in listOf(-1, 1)) {
        val fall = ((phase / (2 * PI).toFloat()) * 2 % 1f)
        val x = c.x + side * r * 0.33f; val y = ey + r * 0.15f + fall * r * 0.45f
        drawOval(Color(0xFF74C0FC).copy(alpha = tears * (1 - fall * 0.7f)), Offset(x - r * 0.045f, y), Size(r * 0.09f, r * 0.14f))
    }
    if (sweat > 0.03f) {
        val x = c.x + r * 0.62f; val y = c.y - r * 0.5f
        val drop = Path().apply { moveTo(x, y); quadraticTo(x + r * 0.11f, y + r * 0.2f, x, y + r * 0.23f); quadraticTo(x - r * 0.11f, y + r * 0.2f, x, y); close() }
        drawPath(drop, Color(0xFFA5D8FF).copy(alpha = sweat))
    }
}

private fun DrawScope.drawFace(c: Offset, r: Float, open: Float, happy: Float, eye: Float, lookX: Float, lookY: Float, smile: Float, width: Float, gape: Float, blush: Float, wink: Float, tilt: Float, white: Color, shape: Int = 0, phase: Float = 0f, skew: Float = 0f,
                                lids: Float = 0f, tongue: Float = 0f, kiss: Float = 0f, teeth: Float = 0f, sparkle: Float = 0f, cute: Boolean = false) {
    val skewX = skew * 0.45f
    fun skewY(@Suppress("UNUSED_PARAMETER") curve: Float, side: Float) = -side * skew * r * 0.07f
    val ex = r * 0.3f; val ey = c.y - r * 0.12f + lookY * r * 0.25f
    val dx = lookX * r * 0.22f
    // Cute: bigger, rounder eyes set a little wider, and a smaller mouth.
    val ew = r * (if (cute) 0.16f else 0.13f) * eye; val eh = r * (if (cute) 0.24f else 0.22f) * eye
    val stroke = Stroke(r * 0.07f, cap = StrokeCap.Round)
    if (shape == 4) {
        // Sunglasses.
        val y = ey - r * 0.02f
        for (side in listOf(-1, 1)) drawRoundRect(Color(0xFF0B0B10), Offset(c.x + side * ex - r * 0.17f, y - r * 0.1f), Size(r * 0.34f, r * 0.2f), androidx.compose.ui.geometry.CornerRadius(r * 0.06f))
        drawLine(Color(0xFF0B0B10), Offset(c.x - ex + r * 0.15f, y - r * 0.05f), Offset(c.x + ex - r * 0.15f, y - r * 0.05f), strokeWidth = r * 0.05f)
        drawLine(Color(0x55FFFFFF), Offset(c.x - ex - r * 0.1f, y - r * 0.06f), Offset(c.x - ex - r * 0.02f, y - r * 0.06f), strokeWidth = r * 0.03f, cap = StrokeCap.Round)
    }
    for (side in listOf(-1, 1)) {
        val x = c.x + side * ex + dx
        if (shape == 4) continue
        if (shape == 1 || shape == 2 || shape == 3) {
            val sz = r * 0.17f * eye
            when (shape) {
                1 -> drawPath(Path().apply { for (k in 0 until 10) { val a = -PI / 2 + k * PI / 5; val rr = if (k % 2 == 0) sz else sz * 0.45f; val px = x + cos(a).toFloat() * rr; val py = ey + sin(a).toFloat() * rr; if (k == 0) moveTo(px, py) else lineTo(px, py) }; close() }, Color(0xFFFFE066))
                2 -> drawPath(Path().apply { moveTo(x, ey + sz * 0.8f); cubicTo(x - sz * 1.3f, ey - sz * 0.1f, x - sz * 0.6f, ey - sz * 1.0f, x, ey - sz * 0.35f); cubicTo(x + sz * 0.6f, ey - sz * 1.0f, x + sz * 1.3f, ey - sz * 0.1f, x, ey + sz * 0.8f); close() }, Color(0xFFFF4D7E))
                else -> { val sp = Path(); for (k in 0..40) { val t = k / 40f; val a = t * 4 * PI + phase * 2 + side; val rr = sz * t; val px = x + cos(a).toFloat() * rr; val py = ey + sin(a).toFloat() * rr; if (k == 0) sp.moveTo(px, py) else sp.lineTo(px, py) }; drawPath(sp, white, style = Stroke(r * 0.04f, cap = StrokeCap.Round)) }
            }
            continue
        }
        val shut = if (side == -1) wink else 0f
        val o = (open * (1 - shut)).coerceIn(0f, 1f) * (if (side == 1) 1f - tilt * 0.45f else 1f)
        if (happy > 0.5f || shut > 0.5f) {
            // "^" smiling eye, or a closed wink line.
            val path = Path().apply {
                moveTo(x - ew * 1.1f, ey + eh * 0.15f)
                quadraticTo(x, ey - eh * (if (shut > 0.5f) 0.05f else 0.55f) * happy.coerceAtLeast(shut * 0.2f), x + ew * 1.1f, ey + eh * 0.15f)
            }
            drawPath(path, white, style = stroke)
        } else {
            // Heavy lids lower the top of the eye (a sultry / sleepy half-closed look) and draw the lid line.
            val h = (eh * o * (1 - lids * 0.55f)).coerceAtLeast(r * 0.035f)
            val top = ey - h / 2 + lids * eh * 0.18f
            drawRoundRect(white, Offset(x - ew / 2, top), Size(ew, h), androidx.compose.ui.geometry.CornerRadius(ew / 2))
            if (lids > 0.1f) drawPath(Path().apply { moveTo(x - ew * 0.85f, top + h * 0.15f); quadraticTo(x, top - h * 0.18f, x + ew * 0.85f, top + h * 0.15f) }, white.copy(alpha = lids), style = Stroke(r * 0.04f, cap = StrokeCap.Round))
            if (o > 0.4f) drawCircle(if (white.red > 0.5f) Color(0x99FFFFFF) else Color(0x66FFFFFF), ew * 0.18f, Offset(x - ew * 0.15f, top + h * 0.28f))
            if (sparkle > 0.05f && o > 0.3f) {
                // Big shiny pupils: two highlights that twinkle.
                val tw = 0.75f + 0.25f * sin(phase * 4 + side)
                drawCircle(Color(0xFF1A1033).copy(alpha = 0.55f * sparkle), ew * 0.42f, Offset(x, top + h * 0.55f))
                drawCircle(Color.White.copy(alpha = sparkle * tw), ew * 0.2f, Offset(x - ew * 0.14f, top + h * 0.4f))
                drawCircle(Color.White.copy(alpha = sparkle * 0.8f), ew * 0.09f, Offset(x + ew * 0.16f, top + h * 0.68f))
            }
        }
    }
    if (blush > 0.02f) for (side in listOf(-1, 1)) {
        // Soft round cheeks (a gradient, not a flat oval), with a tiny shine when cute.
        val cc = Offset(c.x + side * r * 0.5f, c.y + r * 0.16f); val cr = r * (if (cute) 0.15f else 0.13f)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFF7FAA).copy(alpha = 0.6f * blush), Color(0xFFFF7FAA).copy(alpha = 0f)), cc, cr * 1.3f), cr * 1.3f, cc)
        if (cute && blush > 0.5f) for (k in 0..2) drawLine(Color.White.copy(alpha = 0.5f * blush), Offset(cc.x - cr * 0.5f + k * cr * 0.4f, cc.y - cr * 0.15f), Offset(cc.x - cr * 0.65f + k * cr * 0.4f, cc.y + cr * 0.2f), strokeWidth = r * 0.018f, cap = StrokeCap.Round)
    }
    // Mouth: a curve that smiles or frowns, and opens to talk or gasp.
    val my = c.y + r * (if (cute) 0.27f else 0.3f); val mw = r * width * (if (cute) 0.8f else 1f)
    val curve = smile * r * 0.22f
    if (kiss > 0.3f) {
        // Puckered lips, a little off to one side.
        val kx = c.x + r * 0.04f; val ky = my + r * 0.02f
        drawOval(Color(0xFFFF4D7E).copy(alpha = 0.85f * kiss), Offset(kx - r * 0.09f, ky - r * 0.07f), Size(r * 0.18f, r * 0.14f))
        drawOval(white, Offset(kx - r * 0.09f, ky - r * 0.07f), Size(r * 0.18f, r * 0.14f), style = Stroke(r * 0.04f))
        drawLine(white, Offset(kx - r * 0.06f, ky), Offset(kx + r * 0.06f, ky), strokeWidth = r * 0.025f, cap = StrokeCap.Round)
        return
    }
    if (gape > 0.05f) {
        val open2 = gape * r * 0.28f
        val m = Path().apply {
            moveTo(c.x - mw, my)
            quadraticTo(c.x, my + curve - open2 * 0.15f, c.x + mw, my)
            quadraticTo(c.x, my + curve + open2 * 1.6f, c.x - mw, my)
            close()
        }
        drawPath(m, Color(0xFF1A1033))
        if (teeth > 0.1f) drawRect(white.copy(alpha = 0.9f * teeth), Offset(c.x - mw * 0.7f, my + curve * 0.2f - open2 * 0.05f), Size(mw * 1.4f, open2 * 0.35f))
        if (tongue > 0.1f) drawOval(Color(0xFFFF6F91).copy(alpha = tongue), Offset(c.x + mw * 0.05f, my + curve * 0.5f + open2 * 0.3f), Size(mw * 0.6f, open2 * 0.9f + r * 0.08f * tongue))
        drawPath(m, white, style = Stroke(r * 0.05f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    } else {
        drawPath(Path().apply { moveTo(c.x - mw, my + skewY(curve, -1f)); quadraticTo(c.x + mw * skewX, my + curve * 2, c.x + mw, my + skewY(curve, 1f)) }, white, style = stroke)
        // Tongue poking out of a closed smile ("blep").
        if (tongue > 0.1f) drawPath(Path().apply { val tx = c.x + mw * 0.25f; val ty = my + curve * 1.2f; moveTo(tx - r * 0.08f, ty); quadraticTo(tx, ty + r * 0.2f * tongue, tx + r * 0.08f, ty); close() }, Color(0xFFFF6F91).copy(alpha = tongue))
    }
}

/** Three small bars bouncing, for "in progress" (instead of a spinner). */
@Composable fun WaveDots(color: Color, height: Int = 16) {
    val t = rememberInfiniteTransition(label = "dots")
    val p by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(900, easing = LinearEasing)), label = "p")
    Canvas(Modifier.size((height * 1.2f).dp, height.dp)) {
        val w = this.size.width / 5
        for (i in 0..2) {
            val h = this.size.height * (0.35f + 0.65f * ((sin(p - i * 0.9f) + 1) / 2))
            drawRoundRect(color, Offset(w * (i * 2), (this.size.height - h) / 2), Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2))
        }
    }
}


/** Something it wears on top of the bubble (or, for glasses, over its eyes). [faceY] is where its face is centred. */
private fun DrawScope.drawAccessory(c: Offset, r: Float, kind: String, skin: List<Color>, phase: Float, faceY: Float) {
    if (kind == "none") return
    val top = Offset(c.x, c.y - r)
    fun at(angleDeg: Float, k: Float = 1f) = Offset(c.x + sin(Math.toRadians(angleDeg.toDouble())).toFloat() * r * k, c.y - cos(Math.toRadians(angleDeg.toDouble())).toFloat() * r * k)
    when (kind) {
        "cat_ears", "devil_horns" -> for (side in listOf(-1f, 1f)) {
            val base0 = at(side * 30f, 0.92f); val base1 = at(side * 58f, 0.9f); val tip = at(side * 40f, 1.42f)
            if (kind == "cat_ears") {
                drawPath(Path().apply { moveTo(base0.x, base0.y); lineTo(tip.x, tip.y); lineTo(base1.x, base1.y); close() }, skin[2])
                val i0 = Offset((base0.x * 3 + tip.x) / 4, (base0.y * 3 + tip.y) / 4); val i1 = Offset((base1.x * 3 + tip.x) / 4, (base1.y * 3 + tip.y) / 4); val it = Offset((tip.x * 3 + c.x) / 4, (tip.y * 3 + c.y) / 4)
                drawPath(Path().apply { moveTo(i0.x, i0.y); lineTo(Offset((it.x + tip.x) / 2, (it.y + tip.y) / 2).x, Offset((it.x + tip.x) / 2, (it.y + tip.y) / 2).y); lineTo(i1.x, i1.y); close() }, Color(0xFFFFA8C8))
            } else {
                val t2 = at(side * 36f, 1.35f)
                drawPath(Path().apply { moveTo(base0.x, base0.y); quadraticTo(t2.x + side * r * 0.15f, t2.y + r * 0.05f, t2.x, t2.y - r * 0.08f); lineTo(base1.x, base1.y); close() }, Color(0xFFD32F2F))
            }
        }
        "bunny_ears" -> for (side in listOf(-1f, 1f)) {
            val wob = sin(phase + side) * 4f
            rotateAround(side * 14f + wob, at(side * 22f, 0.95f)) {
                val b = at(side * 22f, 0.95f)
                drawOval(Color.White, Offset(b.x - r * 0.16f, b.y - r * 0.95f), Size(r * 0.32f, r * 1.0f))
                drawOval(Color(0xFFFFB3CF), Offset(b.x - r * 0.08f, b.y - r * 0.82f), Size(r * 0.16f, r * 0.74f))
            }
        }
        "crown" -> {
            val w = r * 0.9f; val y = c.y - r * 0.92f
            val p = Path().apply { moveTo(c.x - w / 2, y); lineTo(c.x - w / 2, y - r * 0.32f); lineTo(c.x - w / 4, y - r * 0.14f); lineTo(c.x, y - r * 0.4f); lineTo(c.x + w / 4, y - r * 0.14f); lineTo(c.x + w / 2, y - r * 0.32f); lineTo(c.x + w / 2, y); close() }
            drawPath(p, Brush.verticalGradient(listOf(Color(0xFFFFE680), Color(0xFFF2B300)), y - r * 0.4f, y))
            for (k in listOf(-0.25f, 0f, 0.25f)) drawCircle(Color(0xFFE91E63), r * 0.045f, Offset(c.x + w * k, y - r * 0.08f))
        }
        "party_hat", "witch_hat", "santa_hat" -> rotateAround(if (kind == "witch_hat") -8f else 12f, top) {
            val h = r * (if (kind == "witch_hat") 0.85f else 0.7f); val w = r * (if (kind == "witch_hat") 0.75f else 0.6f); val y = top.y + r * 0.1f
            val cone = Path().apply { moveTo(c.x - w / 2, y); lineTo(c.x + (if (kind == "santa_hat") w * 0.55f else 0f), y - h); lineTo(c.x + w / 2, y); close() }
            when (kind) {
                "party_hat" -> { drawPath(cone, Brush.linearGradient(listOf(Color(0xFF7C4DFF), Color(0xFF26C6DA), Color(0xFFFF4081)), Offset(c.x - w, y), Offset(c.x + w, y - h))); drawCircle(Color(0xFFFFD54F), r * 0.09f, Offset(c.x, y - h)) }
                "witch_hat" -> { drawOval(Color(0xFF2A1B3D), Offset(c.x - w * 0.85f, y - r * 0.08f), Size(w * 1.7f, r * 0.2f)); drawPath(cone, Color(0xFF2A1B3D)); drawRect(Color(0xFF9C27B0), Offset(c.x - w * 0.42f, y - r * 0.18f), Size(w * 0.84f, r * 0.08f)) }
                else -> { drawPath(cone, Color(0xFFE53935)); drawRoundRect(Color.White, Offset(c.x - w * 0.6f, y - r * 0.1f), Size(w * 1.2f, r * 0.2f), androidx.compose.ui.geometry.CornerRadius(r * 0.1f)); drawCircle(Color.White, r * 0.1f, Offset(c.x + w * 0.55f, y - h)) }
            }
        }
        "halo" -> { val y = c.y - r * 1.18f + sin(phase) * r * 0.03f
            drawOval(Color(0x55FFE680), Offset(c.x - r * 0.52f, y - r * 0.14f), Size(r * 1.04f, r * 0.28f))
            drawOval(Color(0xFFFFE680), Offset(c.x - r * 0.45f, y - r * 0.1f), Size(r * 0.9f, r * 0.2f), style = Stroke(r * 0.06f)) }
        "headphones" -> {
            drawArc(Color(0xFF263238), 200f, 140f, false, Offset(c.x - r * 1.0f, c.y - r * 1.12f), Size(r * 2.0f, r * 1.7f), style = Stroke(r * 0.1f, cap = StrokeCap.Round))
            for (side in listOf(-1f, 1f)) drawRoundRect(Color(0xFF37474F), Offset(c.x + side * r * 0.95f - r * 0.14f, c.y - r * 0.32f), Size(r * 0.28f, r * 0.45f), androidx.compose.ui.geometry.CornerRadius(r * 0.12f))
        }
        "bow" -> { val b = at(38f, 0.92f)
            for (side in listOf(-1f, 1f)) drawPath(Path().apply { moveTo(b.x, b.y); lineTo(b.x + side * r * 0.3f, b.y - r * 0.18f); lineTo(b.x + side * r * 0.3f, b.y + r * 0.18f); close() }, Color(0xFFFF4D8D))
            drawCircle(Color(0xFFE0457B), r * 0.07f, b) }
        "flower" -> { val f = at(-40f, 0.95f)
            for (k in 0 until 5) { val a = k * 72.0 + phase * 10; drawCircle(Color(0xFFFFB3D1), r * 0.1f, Offset(f.x + cos(Math.toRadians(a)).toFloat() * r * 0.1f, f.y + sin(Math.toRadians(a)).toFloat() * r * 0.1f)) }
            drawCircle(Color(0xFFFFD54F), r * 0.06f, f) }
        "glasses" -> { val ey = faceY - r * 0.12f
            for (side in listOf(-1f, 1f)) drawCircle(Color(0xFF3E2723), r * 0.17f, Offset(c.x + side * r * 0.3f, ey), style = Stroke(r * 0.04f))
            drawLine(Color(0xFF3E2723), Offset(c.x - r * 0.13f, ey), Offset(c.x + r * 0.13f, ey), strokeWidth = r * 0.035f) }
    }
}

private inline fun DrawScope.rotateAround(deg: Float, pivot: Offset, block: DrawScope.() -> Unit) { drawContext.transform.rotate(deg, pivot); block(); drawContext.transform.rotate(-deg, pivot) }


/**
 * A tap on the face, acknowledged. Two different moves so you can tell what the tap did without reading anything,
 * both made of the face's own colours and its own softness (springs and fading light; nothing sharp or flashing):
 *  - "send" (it was hearing you: that's all, off it goes): it swells towards you and two ripples of light travel out.
 *  - "stop" (it was talking: cut short): it ducks and springs back while its light is drawn in and goes out.
 */
object TapDebug { @Volatile var hold: Float? = null }
class TapFx { var n by mutableIntStateOf(0); var kind by mutableStateOf("send"); fun fire(k: String) { kind = k; n++ } }

@Composable fun TapBurst(fx: TapFx, size: Int, look: AssistantLook = AssistantLook(), reach: Float = 1f, emotion: String = "neutral", content: @Composable () -> Unit) {
    // Two clocks: the face moves on a spring (it's soft, so it should wobble and settle, not tick), the light around it eases out.
    val squash = remember { Animatable(0f) }; val glow = remember { Animatable(1f) }
    LaunchedEffect(fx.n) {
        if (fx.n == 0) return@LaunchedEffect
        glow.snapTo(0f); squash.snapTo(if (fx.kind == "send") 1f else -1f)
        kotlinx.coroutines.coroutineScope {
            launch { squash.animateTo(0f, spring(dampingRatio = 0.38f, stiffness = 260f)) }
            launch { glow.animateTo(1f, tween(if (fx.kind == "send") 900 else 650, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f))) }
        }
    }
    // (For looking at one moment of it while designing: TapDebug.hold freezes the light at that point.)
    val held = TapDebug.hold?.takeIf { fx.n > 0 }
    val send = fx.kind == "send"; val p = held ?: glow.value; val q = if (held != null) (if (send) 1f else -1f) * (1f - held) else squash.value
    // The light is the face's own colour: its most vivid shade, warmed towards white just enough to glow (a pale grey ring looked like it belonged to something else).
    fun glowOf(c: Color, white: Float) = Color(c.red + (1f - c.red) * white, c.green + (1f - c.green) * white, c.blue + (1f - c.blue) * white)
    val vivid = ((if (look.moodColors) moodColors(emotion) else null) ?: look.palette).maxByOrNull { (maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue)) * maxOf(it.red, it.green, it.blue) } ?: Color(0xFF7C6CFF)
    val a = glowOf(vivid, 0.2f); val b = glowOf(vivid, 0.45f); val core = glowOf(vivid, 0.78f)
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
        // The light sits behind the face, so the face is never covered.
        if (p < 1f) Canvas(Modifier.fillMaxSize()) {
            val c = Offset(this.size.width / 2, this.size.height / 2); val r = this.size.minDimension / 2 * reach
            /** A fine ripple of light at [at] (0..1 of the reach): a bright thread with a soft falloff either side, added to what's behind it. */
            fun ripple(at: Float, width: Float, color: Color, alpha: Float) {
                if (alpha <= 0.01f || at <= 0.05f) return
                val outer = at + width; val inner = (at - width * 1.6f).coerceAtLeast(0f)
                drawCircle(Brush.radialGradient(0f to Color.Transparent, (inner / outer) to Color.Transparent, ((at - width * 0.15f) / outer) to color.copy(alpha = alpha * 0.7f), (at / outer) to core.copy(alpha = alpha),
                    ((at + width * 0.2f) / outer) to color.copy(alpha = alpha * 0.65f), 1f to Color.Transparent, center = c, radius = r * outer), r * outer, c, blendMode = BlendMode.Plus)
            }
            fun halo(radius: Float, color: Color, alpha: Float) { if (alpha > 0.01f) drawCircle(Brush.radialGradient(listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * 0.35f), Color.Transparent), c, r * radius), r * radius, c, blendMode = BlendMode.Plus) }
            if (send) {
                // Your words leaving: the face's own glow flares, and three fine ripples travel out one after another, each fainter.
                halo(0.62f + 0.3f * p, a, 0.6f * (1f - p) * (1f - p))
                for (k in 0..2) { val pk = ((p - k * 0.16f) / (1f - k * 0.16f)).coerceIn(0f, 1f); if (p > k * 0.16f) ripple(0.5f + 0.48f * pk, 0.07f - 0.012f * k, if (k == 1) b else a, (0.85f - 0.25f * k) * (1f - pk) * (1f - pk * 0.3f)) }
            } else {
                // Cut short: one ripple is drawn back in to the face and its glow dips, then recovers. Quiet, not an alarm.
                val back = 1f - p
                ripple(0.5f + 0.42f * back * back, 0.06f, b, 0.8f * back * minOf(1f, p * 6f))
                halo(0.72f, a, 0.35f * back * back)
                drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.3f * back), Color.Transparent), c, r * 0.55f), r * 0.55f, c)
            }
        }
        // Send: it swells towards you and settles. Stop: it ducks (wider and shorter, as a soft thing does) and springs back.
        val sx = if (send) 1f + 0.10f * q else 1f + 0.07f * -q
        val sy = if (send) 1f + 0.10f * q else 1f - 0.11f * -q
        Box(Modifier.graphicsLayer(scaleX = sx, scaleY = sy, transformOrigin = if (send) TransformOrigin.Center else TransformOrigin(0.5f, 0.85f))) { content() }
    }
}
