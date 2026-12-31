package com.opdapk.core.connect

import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private val github = GitHub(services.http) { "gho_token-of-the-test" }
    private val repo = "api.github.com/repos/me/site"

    /** What the pretended repository holds: path to blob id. */
    private val remote = linkedMapOf("README.md" to "readme-1")

    @After fun close() {
        services.close()
        folder.deleteRecursively()
    }

    private fun file(name: String, text: String) = Upload(name, File(folder, name).apply { parentFile?.mkdirs(); writeText(text) })

    private fun prepare(branches: MutableMap<String, String> = mutableMapOf("main" to "c1")) {
        branches.forEach { (branch, commit) -> services.on("GET $repo/git/ref/heads/$branch", """{"object":{"sha":"$commit"}}""") }
        services.on("GET $repo/git/ref/heads/*") { answer(404, """{"message":"Not Found"}""") }
        services.on("GET $repo/git/trees/*") {
            answer(200, """{"truncated":false,"tree":[{"path":"css","type":"tree","sha":"t"},${remote.entries.joinToString(",") { """{"path":"${it.key}","type":"blob","sha":"${it.value}"}""" }}]}""")
        }
        services.on("POST $repo/git/trees", """{"sha":"new-tree"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("POST $repo/git/blobs", """{"sha":"blob-of-the-picture"}""")
        services.on("PATCH $repo/git/refs/heads/main", "{}")
        services.on("POST $repo/git/refs", "{}")
    }

    @Test fun knowsWhatGitCallsAFile() {
        // printf 'hello\n' | git hash-object --stdin
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", GitHub.blobId(file("hello.txt", "hello\n").file))
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", GitHub.blobId(file("empty.txt", "").file))
    }

    @Test fun pushesOnlyWhatChangedOnTopOfTheBranch() = runBlocking {
        prepare()
        val index = file("index.html", "<h1>Grüße</h1>")
        val same = file("same.css", "a{}")
        remote["same.css"] = GitHub.blobId(same.file)
        val picture = Upload("img/a.png", File(folder, "a.png").apply { writeBytes(ByteArray(100_000) { (it % 251).toByte() }) })
        val pushed = github.push(PushTarget("me/site", "main"), "main", "First version", listOf(index, same, picture))

        assertEquals(2, pushed.changed)
        assertEquals("https://github.com/me/site/commit/c2", pushed.link)
        assertEquals("c2", pushed.target.commit)
        assertEquals(setOf("index.html", "same.css", "img/a.png"), pushed.target.files.keys)

        val tree = services.last("POST $repo/git/trees").json
        assertEquals("c1", tree.string("base_tree"))
        val rows = tree.objects("tree")
        assertEquals(listOf("index.html", "img/a.png"), rows.map { it.string("path") })
        assertEquals("<h1>Grüße</h1>", rows[0].string("content"))
        assertEquals("blob-of-the-picture", rows[1].string("sha"))
        val blob = services.last("POST $repo/git/blobs").json
        assertArrayEquals(picture.file.readBytes(), Base64.getDecoder().decode(blob.string("content").orEmpty()))
        val commit = services.last("POST $repo/git/commits").json
        assertEquals("First version", commit.string("message"))
        assertEquals("false", services.last("PATCH $repo/git/refs/heads/main").json["force"].toString())
        assertTrue(services.asked.all { it.header("Authorization") == "Bearer gho_token-of-the-test" })
    }

    @Test fun removesOnlyFilesItPushedItself() = runBlocking {
        prepare()
        remote["old.html"] = "old-1"
        remote["theirs.txt"] = "x"
        val index = file("index.html", "new")
        github.push(PushTarget("me/site", "main", mapOf("old.html" to "old-1")), "main", "Update", listOf(index))
        val rows = services.last("POST $repo/git/trees").json.objects("tree")
        assertEquals(listOf("index.html", "old.html"), rows.map { it.string("path") })
        assertEquals(JsonNull, rows[1]["sha"])
    }

    @Test fun stopsWhenSomebodyElseChangedAFile() = runBlocking {
        prepare()
        remote["index.html"] = "edited-on-github"
        val index = file("index.html", "mine")
        val target = PushTarget("me/site", "main", mapOf("index.html" to "what-i-pushed"))
        try {
            github.push(target, "main", "Update", listOf(index))
            fail("pushed")
        } catch (e: ServiceException) {
            assertEquals(Problem.CONFLICT, e.problem)
            assertTrue(e.message, e.message.startsWith("index.html changed on GitHub"))
        }
        assertEquals(0, services.count("POST $repo/git/trees"))
        assertEquals(1, github.push(target, "main", "Update", listOf(index), overwrite = true).changed)
    }

    @Test fun aScriptStaysExecutable() = runBlocking {
        prepare()
        services.on("GET $repo/git/trees/*", """{"tree":[{"path":"run.sh","type":"blob","mode":"100755","sha":"old"}]}""")
        github.push(PushTarget("me/site", "main", mapOf("run.sh" to "old")), "main", "", listOf(file("run.sh", "echo"), file("b.txt", "b")))
        assertEquals(listOf("100755", "100644"), services.last("POST $repo/git/trees").json.objects("tree").map { it.string("mode") })
    }

    @Test fun aFirstPushReplacesNothingByItself() = runBlocking {
        prepare()
        val files = listOf(file("README.md", "mine"), file("index.html", "x"))
        try {
            github.push(PushTarget("me/site", "main"), "main", "First", files)
            fail("pushed")
        } catch (e: ServiceException) {
            assertEquals("README.md is already in me/site with other content.", e.message)
        }
        assertEquals(2, github.push(PushTarget("me/site", "main"), "main", "First", files, overwrite = true).changed)
    }

    @Test fun aFileNobodyTouchedIsNoConflict() = runBlocking {
        prepare()
        val index = file("index.html", "mine")
        remote["index.html"] = GitHub.blobId(index.file)
        remote["other.html"] = "theirs"
        val pushed = github.push(PushTarget("me/site", "main", mapOf("index.html" to "older")), "main", "Update", listOf(index))
        assertEquals(0, pushed.changed)
        assertEquals("https://github.com/me/site/tree/main", pushed.link)
        assertEquals(0, services.count("POST $repo/git/commits"))
    }

    @Test fun makesANewBranchFromTheBase() = runBlocking {
        prepare()
        github.push(PushTarget("me/site", "opd/first try"), "main", "Update", listOf(file("index.html", "x")))
        val made = services.last("POST $repo/git/refs").json
        assertEquals("refs/heads/opd/first try", made.string("ref"))
        assertEquals("c2", made.string("sha"))
        assertEquals(1, services.count("GET $repo/git/ref/heads/opd/first%20try"))
    }

    @Test fun saysWhenTheBaseIsMissingOrTheRepositoryIsEmpty() = runBlocking {
        prepare(mutableMapOf())
        assertEquals(Problem.NOT_FOUND, problemOf { github.push(PushTarget("me/site", "x"), "main", "m", listOf(file("a", "b"))) })
        services.on("GET $repo/git/ref/heads/*") { answer(409, """{"message":"Git Repository is empty."}""") }
        assertEquals(Problem.CONFLICT, problemOf { github.push(PushTarget("me/site", "x"), "main", "m", listOf(file("a", "b"))) })
    }

    @Test fun refusesNamesThatAreNoRepository() = runBlocking {
        for (name in listOf("site", "me/../you", "me/..", "me/site?x", "me/si te", "-me/site")) assertEquals(name, Problem.INVALID, problemOf { github.repository(name) })
        assertTrue(services.asked.isEmpty())
        assertEquals("My-Shop-2", GitHub.repositoryName("My Shop & 2!"))
        assertEquals("opd-project", GitHub.repositoryName("网站"))
    }

    @Test fun createsARepositoryThatCanBePushedTo() = runBlocking {
        services.on("POST api.github.com/user/repos", """{"full_name":"me/site","private":true,"default_branch":"main"}""")
        val made = github.create("site", private = true)
        assertEquals("me/site", made.name)
        val asked = services.asked.single().json
        assertEquals(JsonPrimitive(true), asked["auto_init"])
        assertEquals(JsonPrimitive(true), asked["private"])
    }

    @Test fun findsAnOpenPullRequestBeforeItMakesOne() = runBlocking {
        var open = "[]"
        services.on("GET $repo/pulls") { answer(200, open) }
        services.on("POST $repo/pulls", """{"html_url":"https://github.com/me/site/pull/1"}""")
        assertEquals("https://github.com/me/site/pull/1", github.pullRequest("me/site", "opd", "main", "Title", "Text"))
        assertEquals("me:opd", services.last("GET $repo/pulls").query("head"))
        open = """[{"html_url":"https://github.com/me/site/pull/1"}]"""
        github.pullRequest("me/site", "opd", "main", "Title", "Text")
        assertEquals(1, services.count("POST $repo/pulls"))
    }

    @Test fun theDownloadGoesToAnotherHostWithoutTheToken() = runBlocking {
        services.on("GET $repo/zipball/main") { answer(302, "", "Location" to "https://codeload.github.com/me/site/legacy.zip/main?token=abc") }
        services.on("GET codeload.github.com/me/site/legacy.zip/main", "PK-zip")
        val target = File(folder, "repo.zip")
        github.zip("me/site", "main", target, 1000)
        assertEquals("PK-zip", target.readText())
        assertNull(services.asked.last().header("Authorization"))
        assertEquals(Problem.INVALID, problemOf { github.zip("me/site", "main", target, 3) })
        assertFalse(target.exists())
    }

    @Test fun aMessageNeverHoldsTheToken() = runBlocking {
        services.on("GET api.github.com/user") { answer(401, """{"message":"Bad credentials gho_token-of-the-test"}""") }
        try {
            github.login()
            fail("signed in")
        } catch (e: ServiceException) {
            assertEquals(Problem.SIGNED_OUT, e.problem)
            assertFalse(e.message, "gho_token-of-the-test" in e.message)
        }
    }

    @Test fun listsRepositories() = runBlocking {
        services.on("GET api.github.com/user/repos", """[{"full_name":"me/a","private":false,"default_branch":"trunk","description":null,"permissions":{"push":false}},{"full_name":"me/b","private":true}]""")
        val all = github.repositories()
        assertEquals(listOf("me/a", "me/b"), all.map { it.name })
        assertEquals("trunk", all[0].branch)
        assertFalse(all[0].canPush)
        assertTrue(all[1].private && all[1].canPush)
    }
}

/** The problem [action] ends with, or null when it worked. */
suspend fun problemOf(action: suspend () -> Any?): Problem? = try {
    action()
    null
} catch (e: ServiceException) {
    e.problem
}
