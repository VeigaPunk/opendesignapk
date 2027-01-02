package com.opdcode.engine.skills

import com.opdcode.engine.ProviderServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SkillShopTest {
    private val provider = ProviderServer()
    private val base = provider.server.url("/").toString().trimEnd('/')
    private val shop = SkillShop(provider.client, "$base/dir", "$base/api", "$base/raw")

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
