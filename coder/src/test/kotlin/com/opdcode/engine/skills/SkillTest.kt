package com.opdcode.engine.skills

import com.opdcode.engine.agent.json
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.obj
import com.opdcode.engine.net.parseJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SkillTest {
    private val landing = Skill("landing-page", "Use for landing pages: one offer, one button", "Write one headline.")
    private val review = Skill("review", "Use to look for bugs", "Look for bugs in \$ARGUMENTS.", mapOf("references/list.md" to "1. Nulls"), automatic = false)
    private val both = listOf(landing, review)

    @Test fun `a skill file is read in the ways people write it`() {
        val plain = SkillFile.parse("---\r\nname: Landing Page\r\ndescription: Use it: always\r\nlicense: MIT\r\n---\r\n\r\n# Do\r\n---\r\nmore\r\n")!!
        assertEquals("landing-page", plain.name)
        assertEquals("Use it: always", plain.description)
        assertEquals("# Do\n---\nmore", plain.instructions)
        assertTrue(plain.automatic)

        val folded = SkillFile.parse("---\nname: x\ndescription: >-\n  One line\n  and another\nmetadata:\n  description: not this\ndisable-model-invocation: true\n---\nGo")!!
        assertEquals("One line and another", folded.description)
        assertFalse(folded.automatic)

        assertEquals("Say \"hi\"", SkillFile.parse("---\nname: x\ndescription: \"Say \\\"hi\\\"\"\n---\nGo")!!.description)
        assertEquals("It's", SkillFile.parse("---\nname: x\ndescription: 'It''s'\n---\nGo")!!.description)
        assertEquals("Goes on over lines", SkillFile.parse("---\nname: x\ndescription: Goes on\n  over lines\n---\nGo")!!.description)
        assertNull(SkillFile.parse("# Just text"))
        assertNull(SkillFile.parse("---\nname: never closed"))
        assertNull(SkillFile.parse(""))
    }

    @Test fun `what is written can be read again`() {
        val skill = Skill("x", "Quotes \" and \\ and: colons", "Do it", automatic = false)
        assertEquals(skill, SkillFile.parse(SkillFile.write(skill)))
    }

    @Test fun `names become what can be typed after a slash`() {
        assertEquals("landing-page", Skill.cleanName("  Landing Page! "))
        assertEquals("revisão", Skill.cleanName("Revisão"))
        assertEquals("", Skill.cleanName("../"))
        assertNull(landing.problem())
        assertNotNull(landing.copy(name = "../x").problem())
        assertNotNull(landing.copy(description = " ").problem())
        assertNull("without a description it can still be called", landing.copy(description = "", automatic = false).problem())
        assertNotNull(landing.copy(instructions = "").problem())
        assertNotNull(landing.copy(files = mapOf("a.md" to "x".repeat(Skill.MOST_TEXT))).problem())
    }

    @Test fun `commands count only at the start and only for skills that exist`() {
        fun read(text: String) = SlashCommands.read(text, both).let { called -> called.skills.map { it.name } to called.rest }
        assertEquals(listOf("landing-page") to "for a bakery", read("/landing-page for a bakery"))
        assertEquals(listOf("landing-page", "review") to "my\ntext", read(" /Landing-Page /review\nmy\ntext"))
        assertEquals(listOf("review") to "", read("/review"))
        assertEquals(emptyList<String>() to "/about needs a photo", read("/about needs a photo"))
        assertEquals(emptyList<String>() to "see /review", read("see /review"))
    }

    @Test fun `the menu opens while a command is typed and closes after it`() {
        fun typing(text: String) = SlashCommands.typing(text, both)
        assertEquals("", typing("/"))
        assertEquals("land", typing("/land"))
        assertEquals("r", typing("/landing-page /r"))
        assertNull(typing("/landing-page "))
        assertNull(typing("and/or"))
        assertNull(typing("see /r"))
        assertNull(typing(""))
        assertEquals(listOf("review"), SlashCommands.matches("bugs", both).map { it.name })
        assertEquals(listOf("review", "landing-page"), SlashCommands.matches("", both.reversed()).map { it.name })
        assertEquals("/landing-page /review ", SlashCommands.complete("/landing-page /r", review))
    }

    @Test fun `a called skill goes to the model with the request in its place`() {
        val text = SlashCommands.forModel(SlashCommands.read("/review the cart", both))
        assertTrue("Look for bugs in the cart." in text)
        assertTrue("references/list.md" in text)
        assertEquals("", SlashCommands.forModel(SlashCommands.read("the cart", both)))
    }

    @Test fun `the tool lists what the model may pick and hands over the rest when asked`() = runBlocking {
        val tool = SkillTool(both)
        val about = tool.specs.single().description
        assertTrue("- landing-page: Use for landing pages" in about)
        assertFalse("a skill that is off is not offered", "look for bugs" in about)
        suspend fun use(vararg fields: Pair<String, String>) = tool.run(SkillTool.NAME, parseJson(json(*fields)).obj!!)!!
        assertEquals("Used the skill landing-page", use("name" to "landing-page").summary)
        assertTrue("Write one headline." in use("name" to "/Landing-Page").text)
        assertEquals("1. Nulls", use("name" to "review", "file" to "./references/list.md").text)
        listOf(arrayOf("name" to "nothing"), arrayOf("name" to "review", "file" to "../secret")).forEach {
            try {
                use(*it)
                fail("there is no such thing")
            } catch (e: FileRuleException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
        assertNull(tool.run("web_search", parseJson("{}").obj!!))
        assertTrue(SkillTool(emptyList()).specs.isEmpty())
        assertTrue(SkillTool(listOf(review.copy(files = emptyMap()))).specs.isEmpty())
    }

    @Test fun `many skills still leave room for the work`() {
        val many = (1..200).map { Skill("s$it", "word ".repeat(200), "x") }
        assertTrue(SkillTool(many).specs.single().description.length < 25_000)
    }
}
