// Adapted from litert-community/Audio8-TTS-Realistic-0.6b at dcf477032785f2dda4af08c89a0de8509e511c6f. Apache-2.0.
package dev.autom8.speech.audio8

import dev.autom8.BuildConfig

/**
 * Which typed texts one Speak takes. The text is cleaned as the host loop cleans it (whitespace runs, including the
 * ideographic space U+3000, become one space; ends trimmed), then counted with the model's tokenizer.
 *
 * The limit comes from the generation cap: one call makes at most 512 frames (23.8 s). The most frames per text token
 * in any measured run of these graphs was 10.4 (an Arabic sentence in the English sample voice: 15 tokens, 156 frames).
 * The runs: the model card's accuracy test (both sets, on the Mac CPU and in this app on a Pixel 11 Pro), the app's
 * speed runs, and 80-token texts on the Mac, where an English one reached the cap. At that rate 49 tokens stay within
 * the cap (49 x 10.4 = 509.6 frames). At the English median of the Mac runs, 7.5 frames per token, 49 tokens are about
 * 17 s of speech. A longer text could be cut off mid-sentence, so it is refused with a line that says so.
 */
object TextRules {
    const val MAX_TEXT_TOKENS = 49

    /** Only this many characters are tokenized for the count, so a pasted page cannot stall the screen. */
    const val MAX_CHARS = 2000

    fun check(text: String, countTokens: (String) -> Int): Audio8Tts.TextCheck {
        val cleaned = Audio8Engine.clean(text)
        if (cleaned.isEmpty()) return Audio8Tts.TextCheck.Empty
        val truncated = cleaned.length > MAX_CHARS
        val tokens = countTokens(if (truncated) cleaned.substring(0, MAX_CHARS) else cleaned)
        return if (truncated || tokens > MAX_TEXT_TOKENS) Audio8Tts.TextCheck.TooLong(tokens, truncated)
        else Audio8Tts.TextCheck.Ok(tokens)
    }
}
