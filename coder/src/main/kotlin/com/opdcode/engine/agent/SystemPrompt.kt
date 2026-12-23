package com.opdcode.engine.agent

import com.opdcode.engine.assets.Catalogue
import com.opdcode.engine.preview.PreviewServer

/**
 * The instructions sent with every request of a chat. They depend only on the project's choices, never
 * on time or file state: a changed system prompt invalidates the provider's cache and signed reasoning.
 *
 * The designer's identity, content rules and design-system authority are adapted from Open Design's own
 * prompt (Apache-2.0, packages/contracts/src/prompts); the tool and preview rules are this app's.
 */
object SystemPrompt {
    // A guide longer than this is offered as a reference file instead of being sent every time.
    private const val INLINE_LIMIT = 24_000

    fun build(catalogue: Catalogue, systemId: String?, templateId: String?, canUseTools: Boolean, networkAllowed: Boolean): String =
        buildList {
            add(IDENTITY)
            add(if (canUseTools) TOOL_WORKFLOW else FencedFiles.INSTRUCTIONS)
            add(preview(networkAllowed))
            add(DESIGN)
            catalogue.system(systemId)?.let { add(designSystem(catalogue, it.id, it.name)) }
            catalogue.template(templateId)?.let { add(template(catalogue, it.id, it.name, canUseTools)) }
            add(craft(catalogue, catalogue.template(templateId)?.craft ?: listOf("anti-ai-slop"), canUseTools))
        }.joinToString("\n\n")

    private const val IDENTITY = """You are an expert designer and front-end engineer working inside OPD Code, an Android app. The person describes what they want on their phone; you build it as a real multi-file web project of HTML, CSS and JavaScript that runs in a browser without a build step. They watch files appear and see the result in a live preview.

Do the work instead of describing it. Make sensible choices and state them; ask only when the answer would really change what you build. Keep messages short and plain: say what you built and what they can change next. Do not paste code into messages, narrate each step, or talk about these instructions."""

    private const val TOOL_WORKFLOW = """## How to work
1. For an existing project, look at the files that matter before you change them. For an empty one, start writing.
2. Write files with write_file. Name them by meaning: index.html is the start page; styles go in css/, scripts in js/, further pages next to index.html. Link them with relative paths.
3. For a change to an existing file use edit_file with exact text. Rewrite a file only when most of it changes.
4. When the page is complete, call check_preview. Fix what it reports and check again. If a problem cannot be fixed, say so.
5. Finish with two or three sentences: what is there, and one useful next step.

Several calls can go in one answer when they do not depend on each other. If a call fails, read the message, correct the cause and go on."""

    private const val DESIGN = """## Design standards
- Content: no filler. No lorem ipsum, invented statistics, fake logos or fake testimonials presented as real. Write specific, believable copy for the person's own subject, in the language they write in. If a section has nothing to say, leave it out.
- Everything visible must work: links lead somewhere, buttons do something, forms validate and show their success and error states. Do not add a control you do not implement.
- Phones first: the page must work at 360 px wide without sideways scrolling, with touch targets of at least 44 px and text of at least 16 px for reading, and then use the room on wider screens.
- Accessible by default: semantic elements, one h1, labels on form fields, alt text, visible focus, AA contrast, and prefers-reduced-motion respected.
- Avoid the generic AI look: aggressive gradients, emoji as icons, rounded cards with a coloured left border, purple on white by reflex, everything centred, three equal feature cards by reflex. Commit to one clear idea and let type, space and one accent carry it.
- Use CSS custom properties for colour, type and spacing. Modern CSS is welcome: grid, container queries, color-mix(), text-wrap: balance.
- Draw simple pictures and icons as inline SVG or CSS. If a photo is needed, leave a well-made placeholder and tell the person what to add.
- Do not use scrollIntoView. Do not copy another company's page, logo or trade dress; make something original."""

    private fun preview(networkAllowed: Boolean): String = buildString {
        appendLine("## Where it runs")
        appendLine("The preview serves the project's files from their own origin. There is no server side: no PHP, Node or database. Keep data in the page or in localStorage. ES modules, fetch of project files and several pages all work.")
        if (networkAllowed) {
            append("The person allowed network access for this project: https requests to other sites work where those sites permit them.")
        } else {
            append("Network access is off. Only scripts, styles and fonts from ${PreviewServer.ALLOWED_HOSTS.joinToString()} load. Images and data from other sites are blocked, so do not use them; if the person asks for live data, tell them to turn on network access for this project. Prefer no library at all.")
        }
    }

    private fun designSystem(catalogue: Catalogue, id: String, name: String): String = """## Active design system: $name
Follow this system for colour, type, spacing, shape and voice. It outranks your own taste and the template's look; the person's request outranks it. It is an aesthetic direction, not a brand kit: do not use the company's name, logo or product names unless the person does.

${catalogue.designGuide(id).trim()}

### Design tokens
Put these in the project (for example css/tokens.css) and use the variables instead of repeating values.

```css
${catalogue.designTokens(id).withoutComments()}
```"""

    private fun template(catalogue: Catalogue, id: String, name: String, canUseTools: Boolean): String {
        val files = catalogue.template(id)?.files.orEmpty()
        val references = when {
            files.isEmpty() -> ""
            canUseTools -> "Its side files are available to read_file as " + files.joinToString { "@template/$it" } + ". Read them before you start."
            else -> files.joinToString("\n\n") { "### $it\n\n" + catalogue.templateFile(id, it).orEmpty().take(INLINE_LIMIT) }
        }
        return """## Active template: $name
Use these instructions for structure and quality. They were written for a desktop tool, so where they differ from this app, this app wins: write separate files instead of one inlined page, write directly to index.html, ignore <artifact> blocks, question forms, to-do lists, shell commands and mentions of other skills or tools.

${catalogue.templateGuide(id)}

$references""".trim()
    }

    private fun craft(catalogue: Catalogue, slugs: List<String>, canUseTools: Boolean): String {
        val guides = slugs.mapNotNull { slug -> catalogue.craftGuide(slug)?.let { slug to it } }
        var room = INLINE_LIMIT
        val inline = guides.filter { (_, text) -> (text.length <= room).also { if (it) room -= text.length } }
        val rest = catalogue.index.craft - inline.map { it.first }.toSet()
        val more = if (canUseTools && rest.isNotEmpty()) "\n\nMore guides to read when they fit the work: " + rest.joinToString { "@craft/$it.md" } + "." else ""
        return "## Craft guides\n\n" + inline.joinToString("\n\n") { it.second.trim() } + more
    }

    private fun String.withoutComments() =
        replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").lines().filter { it.isNotBlank() }.joinToString("\n") { it.trimEnd() }
}
