package com.opdapk.feature.studio.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptHelpTest {
    private val film = "cinematic film still"
    private val line = "ink line drawing"

    @Test
    fun aLookIsAddedAfterThePersonsWordsAndTakenOutAgain() {
        val with = PromptHelp.toggle("A fox in snow.", film, listOf(line))
        assertEquals("A fox in snow, cinematic film still", with)
        assertTrue(PromptHelp.has(with, film))
        assertEquals("A fox in snow", PromptHelp.toggle(with, film, listOf(line)))
    }

    @Test
    fun anotherLookTakesThePlaceOfTheFirst() {
        val first = PromptHelp.toggle("A fox", film, listOf(line))
        assertEquals("A fox, ink line drawing", PromptHelp.toggle(first, line, listOf(film)))
    }

    @Test
    fun wordsTypedAfterTheLookStay() {
        assertEquals("A fox, at night", PromptHelp.toggle("A fox, cinematic film still, at night", film))
    }

    @Test
    fun aLookCanComeFirst() {
        val only = PromptHelp.toggle("", film)
        assertEquals("Cinematic film still", only)
        assertEquals("", PromptHelp.toggle(only, film))
    }

    @Test
    fun everyKindThatCanBeWrittenHasIdeasWithinTheShortestLimit() {
        val kinds = listOf(GenerationKind.IMAGE to null, GenerationKind.VIDEO to null) +
            AudioKind.entries.map { GenerationKind.AUDIO to it }
        kinds.forEach { (kind, audio) ->
            val ideas = PromptHelp.ideas(kind, audio)
            assertTrue("$kind $audio", ideas.size >= 3)
            assertTrue("$kind $audio", ideas.all { it.prompt.length < 300 })
        }
    }

    @Test
    fun shapesKeepTheResolutionWhenTheyCan() {
        val pairs = listOf("1:1" to "1K", "1:1" to "2K", "16:9" to "1K", "9:16" to "2K").map { (a, r) -> OutputPair(a, r) }
        assertEquals(OutputPair("16:9", "1K"), StudioModels.pairFor(pairs, "16:9", "1K"))
        assertEquals(OutputPair("9:16", "2K"), StudioModels.pairFor(pairs, "9:16", "1K"))
        assertEquals(null, StudioModels.pairFor(pairs, "3:2", "1K"))
        assertEquals(1.7777778f, OutputPair("16:9", "1K").ratio!!, 0.0001f)
        assertEquals(null, OutputPair("auto", "1K").ratio)
    }
}
