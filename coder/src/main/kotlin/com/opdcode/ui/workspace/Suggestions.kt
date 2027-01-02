package com.opdcode.ui.workspace

import com.opdcode.engine.agent.ProjectKind

/** A next step in two words, and the request it stands for. */
data class Suggestion(val label: String, val request: String)

/**
 * What to offer once something has been built. [restyle] is the name of a design system that was picked
 * after the pages were made: the choice alone changes nothing on them, so doing it comes first.
 */
fun suggestions(kind: ProjectKind, restyle: String?): List<Suggestion> = buildList {
    // Nothing has been built in a chat yet.
    if (kind == ProjectKind.CHAT) return@buildList
    if (kind == ProjectKind.CODE) {
        add(Suggestion("Explain it", "Explain in plain words how this works and how I use it. Do not change any files."))
        add(Suggestion("Find bugs", "Look for bugs and cases that are not handled, and fix what you find."))
        add(Suggestion("Add tests", "Add tests for the parts that matter most."))
        add(Suggestion("Write a README", "Write a README that says what this is, how to run it and how to change it."))
        return@buildList
    }
    if (restyle != null) add(Suggestion("Restyle with $restyle", "Restyle every page with the $restyle design system. Keep the content and everything that works."))
    add(Suggestion("Refine the design", "Look at the page the way a demanding designer would. Improve the hierarchy, the spacing and the type. Keep the content."))
    add(Suggestion("Perfect it on phones", "Check the page at phone width and fix anything that is cramped, cut off or hard to tap."))
    add(Suggestion("Add a dark mode", "Add a dark mode that follows the phone's setting, with a switch on the page."))
    add(Suggestion("Bring it to life", "Add a few small animations that explain what changes on the page. Leave them out for people who prefer reduced motion."))
    add(Suggestion("Sharpen the words", "Rewrite the text so that every line is short, specific and useful to the reader."))
}
