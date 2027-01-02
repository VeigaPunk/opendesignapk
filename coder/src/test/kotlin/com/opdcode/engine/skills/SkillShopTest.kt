package com.opdcode.engine.skills

import com.opdcode.engine.ProviderServer
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SkillShopTest {
    private val provider = ProviderServer()
    private val base = provider.server.url("/").toString().trimEnd('/')
    private val shop = SkillShop(provider.client, "$base/dir", "$base/api", "$base/raw", "$base/zip")

    @After fun close() = provider.close()

    private fun path() = provider.next().url.let { it.encodedPath + (it.encodedQuery?.let { query -> "?$query" } ?: "") }

    private fun tree(vararg paths: String) = provider.answer(200, """{"tree":[${paths.joinToString { """{"path":"$it","type":"blob"}""" }},{"path":"skills","type":"tree"}]}""")

    @Test fun `words are searched in the directory`() = runBlocking {
        provider.answer(200, """{"skills":[{"id":"a/b/c","source":"a/b","skillId":"c","name":"C","installs":12},{"id":"site.example/x","source":"site.example","skillId":"x"}]}""")
        assertEquals(listOf(SkillOffer("c", "a/b", 12)), shop.find(" ui/ux pages "))
        assertEquals("/dir/api/search?q=ui%2Fux%20pages&limit=30", path())
    }

    @Test fun `a skill is fetched with its texts and says what it left out`() = runBlocking {
        val main = "---\nname: c\ndescription: Use it\n---\nDo it"
        provider.answer(
            200,
            """{"files":[{"path":"SKILL.md","contents":${JsonPrimitive(main)}},{"path":"references/a.md","contents":"A"},{"path":"logo.png","contents":"x"},{"path":"../../settings.json","contents":"{}"}]}""",
        )
        val fetched = shop.fetch(SkillOffer("c", "a/b"))
        assertEquals("/dir/api/download/a/b/c", path())
        assertEquals(Skill("c", "Use it", "Do it", mapOf("references/a.md" to "A"), "a/b"), fetched.skill)
        assertEquals(listOf("logo.png", "../../settings.json"), fetched.left)
    }

    @Test fun `links lead to a skill or to all skills of a repository`() = runBlocking {
        assertEquals(listOf(SkillOffer("c", "a/b")), shop.find("https://skills.sh/a/b/c"))
        tree("README.md", "skills/one/SKILL.md", "skills/one/x.md", "skills/two/SKILL.md")
        assertEquals(listOf("one", "two"), shop.find("https://github.com/a/b").map { it.name })
        assertEquals("/api/repos/a/b/git/trees/HEAD?recursive=1", path())
        tree("skills/one/SKILL.md", "skills/two/SKILL.md")
        assertEquals(SkillOffer("two", "a/b", path = "skills/two/SKILL.md", ref = "dev"), shop.find("github.com/a/b/blob/dev/skills/two/SKILL.md").single())
        assertEquals("/api/repos/a/b/git/trees/dev?recursive=1", path())
    }

    @Test fun `a skill in a repository brings its own files only`() = runBlocking {
        tree("skills/one/SKILL.md", "skills/one/pic.png", "skills/one/inner/SKILL.md", "skills/two/SKILL.md")
        provider.answer(200, "Just do it")
        val fetched = shop.fetch(SkillOffer("one", "a/b", path = "skills/one/SKILL.md"))
        path()
        assertEquals("/raw/a/b/HEAD/skills/one/SKILL.md", path())
        assertEquals(Skill("one", "", "Just do it", source = "a/b"), fetched.skill)
        assertEquals(listOf("pic.png"), fetched.left)
    }

    @Test fun `a link is read in every form people copy it in`() {
        val plain = SkillLink("a/b-c")
        listOf(
            "github.com/a/b-c", "https://github.com/a/b-c", "http://www.github.com/a/b-c/", "https://github.com/a/b-c.git", "git@github.com:a/b-c.git", "https://github.com/a/b-c?tab=readme#top",
            "See https://github.com/a/b-c.", "<https://github.com/a/b-c>", "https://github.com/a/b-c/issues/3", "\n github.com/a/b-c \n",
        ).forEach { assertEquals(it, plain, SkillShop.link(it)) }
        assertEquals(SkillLink("a/b", "dev", "/x/y"), SkillShop.link("https://github.com/a/b/tree/dev/x/y"))
        assertEquals(SkillLink("a/b", "main", "x/SKILL.md"), SkillShop.link("https://raw.githubusercontent.com/a/b/refs/heads/main/x/SKILL.md"))
        assertEquals(SkillLink("a/b", skill = "c", inDirectory = true), SkillShop.link("https://www.skills.sh/a/b/c"))
        assertEquals(SkillLink("a/b", skill = "c"), SkillShop.link("npx skills add https://github.com/a/b --skill c"))

        listOf("a/b-c", " a/b-c ", "a/b-c/", "npx skills add a/b-c", "npx -y skills add a/b-c").forEach { assertEquals(it, plain, SkillShop.link(it, short = true)) }
        listOf("a/b/c", "a/b@c", "npx skills add a/b --skill c").forEach { assertEquals(it, SkillLink("a/b", skill = "c"), SkillShop.link(it, short = true)) }
        assertEquals(SkillLink("a/b", path = "x/y"), SkillShop.link("a/b/x/y", short = true))
        listOf("ui/ux", "a/b", "notgithub.com/a/b").forEach { assertEquals(it, null, SkillShop.link(it)) }
        listOf("", "landing pages", "ui/ux pages", "github.com/a", "https://example.org/a/b").forEach { assertEquals(it, null, SkillShop.link(it, short = true)) }
    }

    @Test fun `the skill made for this app comes first, then the one named like its repository`() = runBlocking {
        tree("tower/SKILL.md", "b/SKILL.md", "opdcode/tower-mode/SKILL.md")
        val found = shop.open(SkillLink("a/b"))
        assertEquals(listOf("tower-mode", "b", "tower"), found.map { it.name })
        assertEquals(listOf(true, false, false), found.map { it.forThisApp })
        assertEquals(listOf("tower"), shop.open(SkillLink("a/b", skill = "Tower")).map { it.name })
        // The same list again within a moment is not asked for again.
        assertEquals(1, provider.server.requestCount)
    }

    @Test fun `a repository is downloaded whole when GitHub counts too many questions`() = runBlocking {
        provider.answer(403, "{}")
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                mapOf("SKILL.md" to "---\nname: one\ndescription: Use it\n---\nDo it", "assets/a.py" to "print('é')", "pic.png" to "x", "../../b.md" to "x").forEach { (name, text) ->
                    zip.putNextEntry(ZipEntry("b-HEAD/opdcode/one/$name"))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
        }
        provider.server.enqueue(MockResponse.Builder().body(Buffer().write(zip.toByteArray())).build())
        val offer = shop.find("github.com/a/b").single { it.name == "one" }
        path()
        assertEquals("/zip/a/b/zip/HEAD", path())
        val fetched = shop.fetch(offer)
        assertEquals(Skill("one", "Use it", "Do it", mapOf("assets/a.py" to "print('é')"), "a/b"), fetched.skill)
        assertEquals(setOf("pic.png", "../../b.md"), fetched.left.toSet())
        assertEquals(2, provider.server.requestCount)
    }

    @Test fun `failures are explained`() = runBlocking {
        fun failure(action: suspend () -> Unit): String = try {
            runBlocking { action() }
            fail("it should fail")
            ""
        } catch (e: SkillShopFailed) {
            e.message.orEmpty()
        }
        provider.answer(429, "{}")
        assertTrue("pause" in failure { shop.find("pages") })
        provider.answer(404, "{}")
        assertTrue("private" in failure { shop.find("https://github.com/a/b") })
        provider.answer(200, "<html>")
        assertTrue("does not understand" in failure { shop.find("pages") })
        provider.answer(200, """{"files":[{"path":"README.md","contents":"x"}]}""")
        assertTrue("SKILL.md" in failure { shop.fetch(SkillOffer("c", "a/b")) })
    }
}
