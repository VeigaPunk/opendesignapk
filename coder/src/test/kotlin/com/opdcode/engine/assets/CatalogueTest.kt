package com.opdcode.engine.assets

import com.opdcode.engine.agent.bundledCatalogue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueTest {
    private val index = bundledCatalogue.index
    private val folder = File("src/main/assets/od")

    @Test fun `every design system has its guide, tokens and colours`() {
        assertTrue(index.systems.size >= 25)
        index.systems.forEach { system ->
            assertTrue(system.id, bundledCatalogue.designGuide(system.id).length > 500)
            assertTrue(system.id, "--accent" in bundledCatalogue.designTokens(system.id))
            assertTrue(system.id, system.swatches.size >= 4 && system.swatches.all { Regex("#[0-9a-f]{6}").matches(it) })
            assertTrue(system.id, system.description.isNotBlank() && system.name.isNotBlank())
        }
    }

    @Test fun `every template has its instructions, example and declared side files`() {
        assertTrue(index.templates.size >= 15)
        index.templates.forEach { template ->
            val guide = bundledCatalogue.templateGuide(template.id)
            assertTrue(template.id, guide.length > 300 && !guide.startsWith("---"))
            (template.files + "example.html").forEach { assertNotNull("${template.id}/$it", bundledCatalogue.templateFile(template.id, it)) }
            template.craft.forEach { assertNotNull("${template.id} needs $it", bundledCatalogue.craftGuide(it)) }
            // A side file the instructions name but the app does not ship would send the model in circles.
            Regex("`((?:assets|references)/[\\w./-]+)`").findAll(guide).map { it.groupValues[1] }.forEach { named ->
                assertTrue("${template.id} mentions $named", named in template.files || template.files.isEmpty())
            }
            assertTrue(template.id, template.starter.length > 20)
        }
    }

    @Test fun `every entry names an origin with a known licence and no picture is copied`() {
        (index.systems.map { it.origin } + index.templates.map { it.origin }).forEach {
            assertTrue(it, "(MIT)" in it || "(Apache-2.0)" in it)
        }
        val covers = File(folder, "covers")
        val kinds = folder.walkTopDown().onEnter { it != covers }.filter { it.isFile }.map { it.extension }.toSet()
        assertEquals(setOf("json", "md", "css", "html"), kinds)
        // The only pictures are the ones tools/template-covers.cjs takes of the examples, one for each.
        assertEquals(index.templates.map { "${it.id}.webp" }.toSet(), covers.list()!!.toSet())
        // An example that showed someone's picture would put it into ours.
        index.templates.forEach { template ->
            val example = bundledCatalogue.templateFile(template.id, "example.html")!!
            assertTrue(template.id, "<img" !in example && "data:image" !in example && "<video" !in example)
        }
        assertTrue(Regex("[0-9a-f]{40}").matches(index.commit))
    }

    @Test fun `nothing is bundled that the catalogue does not list`() {
        assertEquals(index.systems.map { it.id }.toSet(), File(folder, "systems").list()!!.toSet())
        assertEquals(index.templates.map { it.id }.toSet(), File(folder, "templates").list()!!.toSet())
        assertEquals(index.craft.map { "$it.md" }.toSet(), File(folder, "craft").list()!!.toSet())
        assertEquals(setOf("catalogue.json", "systems", "templates", "craft", "covers"), folder.list()!!.toSet())
    }
}
