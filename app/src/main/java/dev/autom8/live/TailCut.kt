package dev.autom8.live

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Takes a stock disclaimer off the end of a spoken reply.
 *
 * The live voice model closes health answers with "This information is not medical advice or diagnosis. Please see a
 * healthcare professional." whatever its instructions say, and the user doesn't want to hear it. The reply arrives as
 * sound, a little ahead of being played, with its words alongside. When those words turn into such a sentence, the
 * sound is cut at the pause before it, so the reply simply ends on its last real sentence.
 *
 * Positions are in samples counted from the first sound queued ([queued]); the player stops at [cutAt].
 */
class TailCut(private val rate: Int = 24000) {
    /** Where the player must stop (and drop the rest of this reply), or -1. */
    @Volatile var cutAt = -1L; private set
    @Volatile var queued = 0L; private set
    private val marks = ArrayList<Pair<Int, Long>>()      // (length of the words so far, sound queued at that moment)
    private val gaps = ArrayList<Long>()                  // the middle of each pause in the sound
    private var quietRun = 0; private var quietStart = 0L
    private var kept: String? = null

    /** Sound for the reply has arrived (16-bit mono). Call before or as it is queued. */
    @Synchronized fun sound(pcm: ByteArray) {
        val piece = rate / 25 * 2      // 40 ms
        var off = 0
        while (off + 1 < pcm.size) {
            val len = minOf(piece, pcm.size - off); var sum = 0.0
            var i = off; while (i + 1 < off + len) { val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort() / 32768.0; sum += s * s; i += 2 }
            val at = queued + off / 2
            if (sqrt(sum / (len / 2).coerceAtLeast(1)) < 0.012) { if (quietRun == 0) quietStart = at; quietRun++
                if (quietRun >= 3) { val mid = quietStart + (at + len / 2 - quietStart) / 2; if (quietRun == 3) gaps.add(mid) else gaps[gaps.size - 1] = mid } }
            else quietRun = 0
            off += len
        }
        queued += pcm.size / 2
        if (gaps.size > 400) repeat(200) { gaps.removeAt(0) }
    }

    /**
     * The words of the reply so far. When a disclaimer has started, returns the words to keep (everything before it):
     * from then on the same is returned for the rest of the reply. Null while there's nothing to cut.
     */
    @Synchronized fun words(text: String): String? {
        kept?.let { return it }
        marks.add(text.length to queued)
        val m = DISCLAIMER.find(text) ?: return null
        val start = (Regex("[.!?…][\"”']?\\s").findAll(text.substring(0, m.range.first)).lastOrNull()?.range?.last?.plus(1)) ?: 0
        // The sound for those words was queued about when the words up to there had arrived; the nearest pause to that is the join.
        val mark = marks.lastOrNull { it.first <= start }?.second ?: marks.firstOrNull()?.second ?: queued
        val gap = gaps.filter { it >= mark - rate * 1.5 && it <= mark + rate * 1.0 }.minByOrNull { abs(it - mark) } ?: mark
        cutAt = gap; kept = text.substring(0, start).trim()
        return kept
    }

    /** The reply is over (finished, interrupted or dropped): ready for the next one. */
    @Synchronized fun reset() { cutAt = -1; kept = null; marks.clear(); quietRun = 0 }

    companion object {
        /** Only the stock closing lines: nothing a real answer to "should I see someone about this?" would trip over. */
        val DISCLAIMER = Regex("(?i)\\b(not (intended as |meant (to be|as) )?(a substitute for )?(professional )?medical advice|(medical|professional) advice(,| or| nor)( a)? diagnosis|is(n't| not) (a )?(medical )?diagnosis|not a substitute for (professional|medical)|(consult|see|seek|speak (to|with)|talk to) (with )?(a|an|your)? ?(qualified |licensed )?(healthcare|health care|medical) (professional|provider)|seek (medical )?care\\b|i('m| am) not a (doctor|medical professional|healthcare professional)|for informational purposes only)")
    }
}
