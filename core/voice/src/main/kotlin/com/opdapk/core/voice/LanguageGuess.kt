package com.opdapk.core.voice

/**
 * Decides when to believe the [Detector]. The first seconds say little, so the less was said, the surer
 * it must be; later answers may correct earlier ones. The numbers are those TinyASR's guide gives.
 */
internal class LanguageGuess(private val detector: Detector, private val codes: List<String>, fallback: String) {
    var code = fallback
        private set

    /** Whether [code] was heard, and not only taken over from the last time. */
    var sure = false
        private set

    private var checks = listOf(1, 2, 5, 10, 20)

    /** False once enough was said and nothing will change any more. */
    val open get() = checks.isNotEmpty()

    /** Listens to everything recorded so far. True when the language changed. */
    fun hear(samples: ShortArray, count: Int): Boolean {
        val spoken = detector.speech(samples, count) / SAMPLE_RATE.toFloat()
        if (!open || spoken < checks.first()) return false
        checks = checks.dropWhile { it <= spoken }
        return settle(samples, count, if (spoken < 2) 0.85f else if (spoken < 5) 0.75f else 0.6f)
    }

    /** The last word when the recording is over. True when the language changed. */
    fun end(samples: ShortArray, count: Int): Boolean = open && !sure && settle(samples, count, 0.4f, trust = false)

    /** Stays with [code] for the rest of the recording. */
    fun close() {
        checks = emptyList()
    }

    private fun settle(samples: ShortArray, count: Int, least: Float, trust: Boolean = true): Boolean {
        val guess = detector.detect(samples, count, codes) ?: return false
        if (guess.sure < least || guess.code !in codes) return false
        sure = trust
        val changed = guess.code != code
        code = guess.code
        return changed
    }
}
