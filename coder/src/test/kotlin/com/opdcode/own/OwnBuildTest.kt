package com.opdcode.own

import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.NoSteps
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.connect.Transfers
import com.opdcode.connect.Cloud
import com.opdcode.data.ProjectStore
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The app's own source on its way to GitHub, and the finished app on its way back. */
class OwnBuildTest {
    @get:Rule val temp = TemporaryFolder()
    private val services = Services()
    private val repo = "api.github.com/repos/${OwnSource.REPOSITORY}"
    private val runs = "$repo/actions/workflows/${OwnSource.WORKFLOW}/runs"
    private val start = "$repo/actions/workflows/${OwnSource.WORKFLOW}/dispatches"
    private val projects by lazy { ProjectStore(File(temp.root, "projects")) }
    private val connections by lazy { Connections("OPD Code", File(temp.root, "connections"), TestSealer, null, emptyMap(), services.http) }
    private val cache get() = File(temp.root, "cache")
    private val build by lazy { OwnBuild(connections.github, Cloud(connections, projects, cache, Transfers(CoroutineScope(Dispatchers.Default))), projects, cache, pollMillis = 1) }
    private val target get() = File(temp.root, "app.apk")

    /** What GitHub has: the branches with their commits, and the runs, the newest last. */
    private val heads = mutableMapOf("main" to "c1")
    private val made = mutableListOf<Pair<Long, String?>>()
    private var canPush = true

    @Before fun prepare() = runBlocking {
        services.on("GET api.github.com/user") { answer(200, """{"login":"me"}""", "X-OAuth-Scopes" to "repo") }
        connections.signIn(Service.GITHUB, mapOf("token" to "ghp_of-the-test"), NoSteps)
        services.on("GET $repo") { answer(200, """{"full_name":"${OwnSource.REPOSITORY}","default_branch":"main","permissions":{"push":$canPush}}""") }
        services.on("GET $repo/git/ref/heads/*") { asked -> heads[asked.at.substringAfter("/heads/")]?.let { answer(200, """{"object":{"sha":"$it"}}""") } ?: answer(404, "{}") }
        services.on("POST $repo/git/refs") { asked ->
            heads[asked.json.at("ref").text!!.removePrefix("refs/heads/")] = asked.json.at("sha").text!!
            answer(201, "{}")
        }
        services.on("PATCH $repo/git/refs/heads/*") { asked ->
            heads[asked.at.substringAfter("/heads/")] = asked.json.at("sha").text!!
            answer(200, "{}")
        }
        services.on("GET $repo/git/trees/*") { asked -> answer(200, """{"tree":[{"path":"coder/App.kt","type":"blob","sha":"${blob(if ("/trees/c1" in asked.at) "old" else "new")}"},{"path":"gateway/main.py","type":"blob","sha":"g"}]}""") }
        services.on("POST $repo/git/trees", """{"sha":"t2"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("GET $repo/zipball/*") { zip("repo-c1/coder/App.kt" to "old", "repo-c1/gateway/main.py" to "x", "repo-c1/coder/src/main/assets/od/big.html" to "x", "repo-c1/index.html" to "x") }
        services.on("GET $runs") {
            answer(200, """{"workflow_runs":[${made.joinToString { (id, end) -> """{"id":$id,"status":"${if (end == null) "in_progress" else "completed"}","conclusion":${end?.let { "\"$it\"" }},"html_url":"https://github.com/run/$id"}""" }}]}""")
        }
        services.on("GET $repo/actions/runs/*") { answer(200, """{"artifacts":[{"id":5,"name":"${OwnSource.ARTIFACT}","expired":false}]}""") }
        services.on("GET $repo/actions/artifacts/5/zip") { zip("coder-release-unsigned.apk" to "the app") }
    }

    @After fun close() {
        services.close()
        assertEquals(emptyList<String>(), services.unexpected.toList())
        assertEquals("nothing stays behind", emptyList<String>(), File(cache, "own").list().orEmpty().toList())
    }

    private fun blob(text: String) = com.opdapk.core.connect.GitHub.blobId(File(temp.root, "blob").apply { writeText(text) })

    private fun zip(vararg entries: Pair<String, String>): MockResponse {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip -> entries.forEach { (path, content) -> zip.putNextEntry(ZipEntry(path)); zip.write(content.encodeToByteArray()) } }
        return MockResponse.Builder().body(Buffer().write(bytes.toByteArray())).build()
    }

    /** A start makes a run that ends as [end] after it was looked at once. */
    private fun ends(end: String) = services.on("POST $start") {
        made += (made.size + 1L) to end
        answer(204)
    }

    private fun changed(): String = runBlocking { build.bringIn().opens!! }.also { projects.folder(it).files.write("coder/App.kt", "new") }

    private fun refused(work: suspend () -> Unit): String = try {
        runBlocking { work() }
        fail("it worked")
        ""
    } catch (e: ServiceException) {
        e.message
    }

    @Test fun `the source comes in without the rest of the repository and on a branch of its own`() = runBlocking {
        val id = build.bringIn().opens!!
        assertEquals(listOf("coder/App.kt"), projects.folder(id).files.list().map { it.path })
        val project = projects.get(id)!!
        assertTrue(project.own)
        assertEquals(ProjectKind.CODE, project.kind)
        assertEquals(id, build.project())
        val branch = heads.keys.single { it != "main" }
        assertTrue(branch, branch.startsWith(OwnSource.BRANCHES))
        assertEquals("c1", heads[branch])
        assertEquals(branch, projects.folder(id).links.read().github!!.branch)
    }

    @Test fun `an account that may not push is told so and nothing is made`() {
        canPush = false
        assertTrue(refused { build.bringIn() }.contains("may push"))
        assertEquals(setOf("main"), heads.keys)
        assertEquals(0, projects.projects.value.size)
    }

    @Test fun `a change is pushed to its branch, built and fetched`() = runBlocking {
        val id = changed()
        ends("success")
        val end = build.build(id, "Bigger text", target) as BuildEnd.Built
        assertEquals("the app", target.readText())
        assertEquals("https://github.com/${OwnSource.REPOSITORY}/commit/c2", end.link)
        assertEquals("main is left alone", "c1", heads["main"])
        val asked = services.last("POST $start").json.at("ref").text
        assertEquals(heads.keys.single { it != "main" }, asked)
        assertEquals("c2", services.last("GET $runs").query("head_sha"))

        // Nothing changed since, so the finished build is taken again.
        build.build(id, "Bigger text", target)
        assertEquals(1, services.count("POST $start"))
    }

    @Test fun `a broken build comes back with its reasons and the next one is a new run`() = runBlocking {
        val id = changed()
        ends("failure")
        services.on("GET $repo/actions/runs/1/jobs", """{"jobs":[{"id":9,"conclusion":"failure"}]}""")
        services.on("GET $repo/actions/jobs/9/logs") { answer(200, "2027-01-02T03:04:05.123Z > Task :coder:compileDebugKotlin FAILED\n2027-01-02T03:04:05.123Z e: file:///home/runner/work/opendesignapk/opendesignapk/coder/App.kt:3:5 Unresolved reference 'x'.\n") }
        assertEquals("e: coder/App.kt:3:5 Unresolved reference 'x'.", (build.build(id, "x", target) as BuildEnd.Broken).problems)
        assertFalse(target.exists())
        ends("success")
        assertTrue(build.build(id, "x", target) is BuildEnd.Built)
        assertEquals("the old run is not taken for the new one", 2, services.count("POST $start"))
    }

    @Test fun `a build that is still going is waited for instead of started again`() = runBlocking {
        val id = changed()
        made += 1L to null
        var looks = 0
        build.build(id, "x", target) { if (++looks == 3) made[0] = 1L to "success" }
        assertEquals(0, services.count("POST $start"))
        assertEquals("the app", target.readText())
    }

    @Test fun `a build that never shows up ends the wait`() {
        val id = changed()
        services.on("POST $start") { answer(204) }
        assertTrue(refused { build.build(id, "x", target) }.startsWith("GitHub started no build."))
    }
}
