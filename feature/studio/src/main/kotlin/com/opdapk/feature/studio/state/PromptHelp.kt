package com.opdapk.feature.studio.state

/** Something to start from: two words to choose it by, and the prompt it writes. */
data class PromptIdea(val label: String, val prompt: String)

/** Words that give a prompt its look or its sound, under a name to choose them by. */
data class Look(val label: String, val words: String)

/** What the prompt field offers besides typing. Everything it does is visible in the prompt itself. */
object PromptHelp {

    fun ideas(kind: GenerationKind, audio: AudioKind?): List<PromptIdea> = when (kind) {
        GenerationKind.IMAGE -> listOf(
            PromptIdea("Product shot", "A ceramic coffee cup on a stone ledge, steam rising, soft morning light from the left, plain sand-coloured background"),
            PromptIdea("App icon", "An app icon of a folded paper crane, simple rounded shape, one strong colour on a light background, no text"),
            PromptIdea("Website hero", "A wide view of a quiet workshop with plants by a tall window, lots of empty wall on the left for a headline"),
            PromptIdea("Room", "A small reading room with a green armchair, a floor lamp and full bookshelves, rain on the window, evening"),
            PromptIdea("Pattern", "A seamless pattern of citrus slices and leaves, evenly spaced, cheerful colours"),
        )

        GenerationKind.VIDEO -> listOf(
            PromptIdea("Product turn", "A pair of running shoes turning slowly on a white stand, studio light, the camera stays still"),
            PromptIdea("Drone view", "Flying low over a pine forest at sunrise, mist between the trees, slow and steady"),
            PromptIdea("Close-up", "Coffee pouring into a glass in slow motion, seen from the side, warm backlight"),
            PromptIdea("Loop", "Ocean waves rolling onto black sand, seen straight from above, calm, begins and ends the same"),
        )

        GenerationKind.AUDIO -> when (audio) {
            AudioKind.SPEECH -> listOf(
                PromptIdea("Welcome", "Hello, and welcome. Take a look around, and tell us what you would like to make today."),
                PromptIdea("Voicemail", "Hi, you have reached the studio. We cannot take your call right now, but leave a message and we will call you back today."),
                PromptIdea("Story", "The lighthouse had been dark for eleven years. Then, on a Tuesday, someone turned it on."),
            )

            AudioKind.MUSIC -> listOf(
                PromptIdea("Focus", "Calm instrumental for working, soft electric piano and brushed drums, 80 beats per minute"),
                PromptIdea("Intro", "Short upbeat intro for a video, claps, bass and a bright guitar line, ends cleanly"),
                PromptIdea("Trailer", "Slow build from a single low note to full orchestra, tense, one big hit at the end"),
            )

            AudioKind.SOUND_EFFECTS -> listOf(
                PromptIdea("Rain", "Steady rain on a tin roof, distant thunder"),
                PromptIdea("Button", "A short, soft wooden click"),
                PromptIdea("Door", "A heavy wooden door creaks open and closes with a thud in a large hall"),
            )

            null -> emptyList()
        }
    }

    /** Looks for music; pictures and clips have their own, drawn ones. */
    val musicLooks: List<Look> = listOf(
        Look("Lo-fi", "lo-fi, warm and dusty"),
        Look("Cinematic", "cinematic, orchestral"),
        Look("Acoustic", "acoustic, close and natural"),
        Look("Electronic", "electronic, driving synths"),
        Look("Jazz", "small jazz combo"),
        Look("Ambient", "ambient, slow and spacious"),
    )

    fun has(prompt: String, words: String): Boolean = prompt.contains(words, ignoreCase = true)

    /**
     * [words] at the end of [prompt], or gone from it when they are there already. Any of [others]
     * gives way, because two looks at once ask for neither. The person's own words are not touched.
     */
    fun toggle(prompt: String, words: String, others: List<String> = emptyList()): String {
        val wasThere = has(prompt, words)
        val own = (others + words).fold(prompt) { text, look -> without(text, look) }
        return when {
            wasThere -> own
            own.isBlank() -> words.replaceFirstChar(Char::uppercase)
            else -> own.trimEnd().trimEnd(',', '.') + ", " + words
        }
    }

    private fun without(prompt: String, words: String): String {
        val at = prompt.indexOf(words, ignoreCase = true)
        if (at < 0) return prompt
        val before = prompt.substring(0, at).trimEnd().removeSuffix(",")
        val after = prompt.substring(at + words.length)
        return if (before.isBlank()) after.trimStart(' ', ',') else before + after
    }
}
