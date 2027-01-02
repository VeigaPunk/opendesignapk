package com.opdapk.core.voice

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    @Test fun `final words stay and the last ones change`() {
        val transcript = Transcript()
        transcript.take("""[{"type":"partial","open":[{"text":"Make"}],"tail":[{"text":"up"}]}]""")
        assertEquals("Make up", transcript.text)
        transcript.take("""[{"type":"commit","words":[{"text":"Make","start":0.1,"end":0.3},{"text":"a"}]},{"type":"partial","open":[{"text":"page"}],"tail":[]},{"type":"eou","at":3.1,"p":0.9}]""")
        assertEquals("Make a page", transcript.text)
        transcript.take("""[{"type":"commit","words":[{"text":"page"},{"text":".","join":true}]},{"type":"partial","open":[],"tail":[]}]""")
        assertEquals("Make a page.", transcript.text)
        transcript.take("""[{"type":"replace","words":[{"text":"Made"}]}]""")
        assertEquals("Made", transcript.text)
    }

    @Test fun `speech goes behind what is written`() {
        assertEquals("Hello", continued("", "Hello"))
        assertEquals("One two", continued("One", "two"))
        assertEquals("One\ntwo", continued("One\n", "two"))
        assertEquals("One", continued("One", ""))
    }

    @Test fun `a field's own echo is not a change by the person`() {
        val echo = Echo("")
        assertTrue(echo.saw(""))
        echo.wrote("a")
        echo.wrote("a page")
        assertTrue(echo.saw("a"))
        assertTrue(echo.saw("a page"))
        assertFalse("sending empties the field", echo.saw(""))
        assertFalse(Echo("x").saw("y"))
    }

    @Test fun `every language has a name and one file, and every file a checksum`() {
        val all = Languages.all
        assertEquals(all.size, all.map { it.base }.toSet().size)
        all.forEach { assertTrue(it.base, it.name.length > 2) }
        (Packs.languages + Packs.speech + Packs.detector).forEach {
            assertTrue(it.name, Regex("[0-9a-f]{64}").matches(it.sha256) && it.size > 1_000_000)
        }
        assertTrue(Packs.ADDRESS.startsWith("https://") && Packs.COMMIT in Packs.ADDRESS)
        // Nothing shown to a person is a bare code.
        val codes = Regex("Usual|[A-Z]{2}|Latn|Cyrl|Deva|Hans|Hant|Hira|Kana")
        all.filter { it.codes.size > 1 }.flatMap { it.codes }.forEach { assertFalse(it, codes.matches(Languages.variant(it))) }
    }

    @Test fun `the phone's own languages come first`() {
        val sorted = Languages.sorted(listOf(Locale.forLanguageTag("pt-BR"), Locale.forLanguageTag("nb-NO"), Locale.forLanguageTag("eo"), Locale.forLanguageTag("pt-PT"), Locale.forLanguageTag("he-IL")))
        assertEquals(listOf("pt", "no", "he"), sorted.take(3).map { it.base })
        assertEquals(Languages.all.size, sorted.size)
        assertEquals("Português", sorted[0].ownName)
        assertEquals("Portuguese", Languages.label("pt"))
        assertEquals("Uzbek (Cyrillic)", Languages.label("uz-Cyrl"))
        assertNull(Languages.of("xx"))
    }

    @Test fun `the language changes only when it is clear enough`() {
        val guesses = ArrayDeque(listOf(Guess("pt", 0.8f), Guess("pt", 0.76f), Guess("en", 0.5f)))
        val guess = LanguageGuess(FakeSpeech(guesses).detector(java.io.File(""), java.io.File("")), listOf("en", "pt"), "en")
        val sound = ShortArray(SAMPLE_RATE * 20)
        assertFalse(guess.hear(sound, SAMPLE_RATE / 2))
        assertFalse("0.8 is too little after one second", guess.hear(sound, SAMPLE_RATE))
        assertTrue(guess.hear(sound, SAMPLE_RATE * 2))
        assertEquals("pt", guess.code)
        assertFalse("nothing to check between two and five seconds", guess.hear(sound, SAMPLE_RATE * 3))
        assertFalse(guess.hear(sound, SAMPLE_RATE * 20))
        assertEquals("pt", guess.code)
        assertFalse(guess.open)
    }
}
