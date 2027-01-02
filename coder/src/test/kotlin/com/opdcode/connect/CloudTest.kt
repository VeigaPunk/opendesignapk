package com.opdcode.connect

import com.opdapk.core.connect.Agreeing
import com.opdapk.core.connect.AppClient
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.GhLogin
import com.opdapk.core.connect.GhResult
import com.opdapk.core.connect.GhTool
import com.opdapk.core.connect.GitHub
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Registration
import com.opdapk.core.connect.Repository
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.NoSteps
import com.opdapk.core.connect.Outcome
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.Transfers
import com.opdcode.data.ProjectLinks
import com.opdcode.data.ProjectStore
import com.opdcode.data.ThreadInfo
import com.opdcode.data.ThreadState
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.agent.ToolRunner
import com.opdcode.engine.agent.PreviewReport
import com.opdcode.engine.agent.RunReport
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.net.arr
import com.opdcode.engine.net.at
import com.opdcode.engine.net.text
import com.opdcode.engine.protocol.ToolCall
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Projects on their way to GitHub and Drive and back, and the tools that let the model do it. */
class CloudTest {
    @get:Rule val temp = TemporaryFolder()
    private val services = Services()
    private val ran = mutableListOf<List<String>>()
    private val tool = object : GhTool {
        override suspend fun signIn(show: suspend (code: String, page: String) -> Unit) = GhLogin("gho_of-the-test", null, null)
        override suspend fun renew(hosts: String) = error("this sign-in does not end")
        override suspend fun run(arguments: List<String>, token: String, folder: File): GhResult {
            assertEquals("gho_of-the-test", token)
            assertEquals("an empty folder", 0, folder.list()?.size)
            ran += arguments
            return if ("broken" in arguments) GhResult(1, "", "could not resolve to an Issue") else GhResult(0, "#7 Fix the header", "")
        }
    }
    private val projects by lazy { ProjectStore(File(temp.root, "projects")) }
    private val connections by lazy {
        Connections("OPD Code", File(temp.root, "connections"), TestSealer, tool, mapOf(Registration.GOOGLE to AppClient("id", "secret")), services.http)
    }
    private val cloud by lazy { Cloud(connections, projects, File(temp.root, "cache"), Transfers(CoroutineScope(Dispatchers.Default))) }
    private val project by lazy { projects.create("My site", null, null, null, ProjectKind.WEB).id }
    private val files get() = projects.folder(project).files
    private val repo = "api.github.com/repos/me/site"

    @After fun close() {
        services.close()
        assertEquals(emptyList<String>(), services.unexpected.toList())
        assertEquals("nothing stays behind", 0, File(temp.root, "cache/connect").list().orEmpty().size)
    }

    private fun signIn(vararg which: Service) = runBlocking {
        services.on("GET api.github.com/user", """{"login":"me"}""")
        services.on("POST oauth2.googleapis.com/token", """{"access_token":"ya29.first","refresh_token":"1//refresh","expires_in":3600}""")
        services.on("GET www.googleapis.com/drive/v3/about", """{"user":{"displayName":"Me"}}""")
        if (Service.GITHUB in which) connections.signIn(Service.GITHUB, emptyMap(), NoSteps)
        if (Service.DRIVE in which) connections.signIn(Service.DRIVE, emptyMap(), Agreeing())
    }

    private fun repository(remote: () -> Map<String, String> = { emptyMap() }) {
        services.on("GET $repo", """{"full_name":"me/site","private":true,"default_branch":"main","permissions":{"push":true}}""")
        services.on("GET $repo/git/ref/heads/*") { asked -> if (asked.at.endsWith("/main")) answer(200, """{"object":{"sha":"c1"}}""") else answer(404, "{}") }
        services.on("GET $repo/git/trees/*") { answer(200, """{"tree":[${remote().entries.joinToString { """{"path":"${it.key}","type":"blob","sha":"${it.value}"}""" }}]}""") }
        services.on("POST $repo/git/trees", """{"sha":"t2"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("PATCH $repo/git/refs/heads/main", "{}")
        services.on("POST $repo/git/refs", "{}")
    }

    private fun zip(vararg entries: Pair<String, String>): MockResponse {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip -> entries.forEach { (path, content) -> zip.putNextEntry(ZipEntry(path)); zip.write(content.encodeToByteArray()) } }
        return MockResponse.Builder().body(Buffer().write(bytes.toByteArray())).build()
    }

    private suspend fun problem(work: suspend () -> Any): String = try {
        work()
        fail("it worked")
        ""
    } catch (e: ServiceException) {
        "${e.problem} ${e.message}"
    } catch (e: FileRuleException) {
        e.message.orEmpty()
    }

    @Test fun `a new repository gets the files and the next push knows where to go`() = runBlocking {
        signIn(Service.GITHUB)
        repository()
        services.on("POST api.github.com/user/repos", """{"full_name":"me/site","private":true,"default_branch":"main","permissions":{"push":true}}""")
        assertEquals("There are no files to push yet.", problem { cloud.push(project, PushPlan("My site", create = true)) })
        files.write("index.html", "<h1>Hi</h1>")
        val outcome = cloud.push(project, PushPlan("My site", create = true, message = "First"))
        assertEquals("Pushed 1 file in me/site, branch main.", outcome.text)
        assertEquals("https://github.com/me/site/commit/c2", outcome.link)
        assertEquals("My-site", services.last("POST api.github.com/user/repos").json.at("name").text)
        val target = cloud.links(project).github!!
        assertEquals(listOf("me/site", "main", "c2"), listOf(target.repository, target.branch, target.commit))
        assertEquals(setOf("index.html"), target.files.keys)
    }

    @Test fun `a push that breaks off after the repository was made does not make another one`() = runBlocking {
        signIn(Service.GITHUB)
        repository()
        services.on("POST api.github.com/user/repos", """{"full_name":"me/site","private":true,"default_branch":"main","permissions":{"push":true}}""")
        services.on("POST $repo/git/commits") { answer(422, """{"message":"no"}""") }
        files.write("index.html", "x")
        problem { cloud.push(project, PushPlan("site", create = true)) }
        assertEquals("me/site", cloud.links(project).github?.repository)
        assertEquals(emptyMap<String, String>(), cloud.links(project).github?.files)
    }

    @Test fun `a repository comes in as a project and goes back with only what changed`() = runBlocking {
        signIn(Service.GITHUB)
        val old = File(temp.root, "old.js").apply { writeText("old") }
        val page = File(temp.root, "page.html").apply { writeText("<p>page</p>") }
        val ignore = File(temp.root, "ignore").apply { writeText("node_modules") }
        val remote = mutableMapOf("site/index.html" to GitHub.blobId(page), "site/old.js" to GitHub.blobId(old), ".gitignore" to GitHub.blobId(ignore))
        repository { remote }
        services.on("GET $repo/zipball/main") { zip("me-site-c1/site/index.html" to "<p>page</p>", "me-site-c1/site/old.js" to "old", "me-site-c1/.gitignore" to "node_modules") }
        val outcome = cloud.bringIn(Repository("me/site", true, "main", "", true))
        val id = outcome.opens!!
        val inside = projects.folder(id).files
        val paths = inside.list().map { it.path }
        assertEquals(remote.keys, paths.toSet())
        assertEquals("site", projects.get(id)!!.name)
        assertEquals("Imported from GitHub", projects.folder(id).versions.list().single().label)

        val known = cloud.links(id).github!!
        assertEquals("the same names and contents as in the repository", remote.toMap(), known.files)
        inside.write("site/index.html", "<p>new</p>")
        inside.delete("site/old.js")
        assertEquals("Pushed 2 files in me/site, branch main.", cloud.push(id, PushPlan("me/site")).text)
        val rows = services.last("POST $repo/git/trees").json.at("tree").arr!!
        assertEquals(setOf("site/index.html", "site/old.js"), rows.map { it.at("path").text }.toSet())

        remote["site/index.html"] = "changed-by-somebody"
        inside.write("site/index.html", "<p>newer</p>")
        assertTrue(problem { cloud.push(id, PushPlan("me/site")) }.startsWith("CONFLICT site/index.html changed on GitHub"))
        cloud.push(id, PushPlan("me/site", overwrite = true))
        Unit
    }

    @Test fun `a thread goes to its own branch, with a pull request into the branch of its project`() = runBlocking {
        everything = true
        signIn(Service.GITHUB)
        repository { cloud.links(project).github?.files.orEmpty() }
        services.on("GET $repo/pulls", "[]")
        services.on("POST $repo/pulls", """{"html_url":"https://github.com/me/site/pull/5"}""")
        files.write("index.html", "one")
        cloud.push(project, PushPlan("me/site", branch = "main"))
        val thread = projects.create("Sell jam", null, null, null, ProjectKind.WEB, ThreadInfo(project, "thread/sell-jam", ThreadState.READY)).id
        val folder = projects.folder(thread).apply { worktree.start(files) }
        folder.files.write("index.html", "two")
        val target = cloud.links(project).github!!
        folder.links.write(ProjectLinks(github = target.copy(branch = "thread/sell-jam", commit = null)))

        val extra = ConnectTools(connections, cloud, thread, { _, _ -> "" }, File(temp.root, "cache"), connections.load()) { true }
        val runner = ToolRunner(folder.files, emptyMap(), { _, _ -> PreviewReport() }, { _, _ -> "" }, { _, _, _ -> RunReport(true, "", "") }, extra)
        val said = runner.call("github_push", """{"message":"Sell jam","pull_request":true}""")
        assertEquals("Pushed 1 file in me/site, branch thread/sell-jam. The pull request is open. https://github.com/me/site/pull/5", said.text)
        val asked = services.last("POST $repo/pulls").json
        assertEquals(listOf("thread/sell-jam", "main", "Sell jam"), listOf("head", "base", "title").map { asked.at(it).text })
        assertEquals("refs/heads/thread/sell-jam", services.last("POST $repo/git/refs").json.at("ref").text)
        val info = projects.get(thread)!!.thread!!
        assertEquals(ThreadState.LANDING, info.state)
        assertEquals("https://github.com/me/site/pull/5" to folder.worktree.fingerprint(), info.pull to info.pulled)
        assertEquals("the project itself stays on its branch", "main", cloud.links(project).github!!.branch)
        assertFalse("only a thread can ask for its changes to be taken over", "pull_request" in tools().first.specs.single { it.name == "github_push" }.schema.toString())
    }

    @Test fun `a repository that cannot be a project leaves none behind`() = runBlocking {
        signIn(Service.GITHUB)
        services.on("GET $repo/zipball/main") { answer(200, "this is no zip") }
        problem { cloud.bringIn(Repository("me/site", true, "main", "", true)) }
        assertEquals(0, projects.projects.value.size)
    }

    @Test fun `drive keeps one zip per project and makes a new one when it was deleted`() = runBlocking {
        signIn(Service.DRIVE)
        services.on("GET www.googleapis.com/drive/v3/files") { answer(200, """{"files":[{"id":"folder","name":"OPD Code","mimeType":"application/vnd.google-apps.folder"}]}""") }
        services.on("POST www.googleapis.com/upload/drive/v3/files") { answer(200, "", "Location" to "https://www.googleapis.com/upload/drive/v3/session") }
        services.on("PATCH www.googleapis.com/upload/drive/v3/files/z1") { answer(200, "", "Location" to "https://www.googleapis.com/upload/drive/v3/session") }
        services.on("PUT www.googleapis.com/upload/drive/v3/session", """{"id":"z1","name":"My site.zip","mimeType":"application/zip","webViewLink":"https://drive.google.com/file/d/z1/view"}""")
        assertEquals("There are no files to save yet.", problem { cloud.saveToDrive(project) })
        files.write("index.html", "x")
        assertEquals("https://drive.google.com/file/d/z1/view", cloud.saveToDrive(project).link)
        cloud.saveToDrive(project)
        assertEquals(1, services.count("POST www.googleapis.com/upload/drive/v3/files"))
        assertEquals(1, services.count("PATCH www.googleapis.com/upload/drive/v3/files/z1"))
        services.on("PATCH www.googleapis.com/upload/drive/v3/files/z1") { answer(404, """{"error":{"message":"File not found"}}""") }
        cloud.saveToDrive(project)
        assertEquals(2, services.count("POST www.googleapis.com/upload/drive/v3/files"))
    }

    @Test fun `a transfer runs once, reports its end and says when it can be forced`() = runBlocking {
        cloud.start("a", "Working") { throw ServiceException(Problem.CONFLICT, "changed there") }
        val end = withTimeout(5_000) { cloud.transfers.state.map { it["a"] }.first { it is Transfer.Failed } } as Transfer.Failed
        assertEquals("changed there", end.message)
        assertEquals(Problem.CONFLICT, end.problem)
        cloud.start("a", "Working") { Outcome("done") }
        assertEquals("done", (withTimeout(5_000) { cloud.transfers.state.map { it["a"] }.first { it is Transfer.Done } } as Transfer.Done).outcome.text)
        cloud.transfers.forget("a")
        assertNull(cloud.transfers.state.value["a"])
    }

    // The model's side.

    private val asked = mutableListOf<String>()
    private var says = "Allow"
    private var everything = false

    private fun tools(): Pair<ConnectTools, ToolRunner> {
        val extra = ConnectTools(connections, cloud, project, { question, _ -> asked += question; says }, File(temp.root, "cache"), runBlocking { connections.load() }) { everything }
        return extra to ToolRunner(files, emptyMap(), { _, _ -> PreviewReport() }, { _, _ -> "" }, { _, _, _ -> RunReport(true, "", "") }, extra)
    }

    private suspend fun ToolRunner.call(name: String, arguments: String) = run(ToolCall("1", name, arguments))

    @Test fun `the model gets only the tools of what is connected`() {
        assertEquals(emptyList<String>(), tools().first.specs.map { it.name })
        signIn(Service.GITHUB)
        assertEquals(listOf("gh", "github_push"), tools().first.specs.map { it.name })
        signIn(Service.DRIVE)
        assertEquals(listOf("gh", "github_push", "drive_find", "drive_import", "drive_save"), tools().first.specs.map { it.name })
    }

    @Test fun `gh reads freely, asks before it writes and never gives the token away`() = runBlocking {
        signIn(Service.GITHUB)
        val runner = tools().second
        val read = runner.call("gh", """{"arguments":["gh","issue","list","-R","me/site"]}""")
        assertEquals("#7 Fix the header", read.text)
        assertEquals("a leading gh is dropped", listOf("issue", "list", "-R", "me/site"), ran.single())
        assertEquals(0, asked.size)

        val write = """{"arguments":["issue","create","-R","me/site","--title","Header is \"wrong\"","--body","x"]}"""
        assertFalse(runner.call("gh", write).failed)
        assertEquals("Run this on GitHub as you?\n\ngh issue create -R me/site --title \"Header is \\\"wrong\\\"\" --body x", asked.single())
        says = "Don't allow"
        assertTrue(runner.call("gh", write).text.startsWith("The person did not allow this."))
        assertEquals("refused, so it did not run", 2, ran.size)

        assertTrue(runner.call("gh", """{"arguments":["auth","token"]}""").failed)
        assertEquals(2, ran.size)
        val broken = runner.call("gh", """{"arguments":["issue","view","broken","-R","me/site"]}""")
        assertTrue(broken.failed && broken.text == "could not resolve to an Issue")
    }

    @Test fun `the model pushes only after a yes, and later to the same place`() = runBlocking {
        signIn(Service.GITHUB)
        repository { cloud.links(project).github?.files.orEmpty() }
        files.write("index.html", "x")
        val runner = tools().second
        assertTrue(runner.call("github_push", """{"message":"First"}""").text.contains("no repository yet"))
        says = "Don't allow"
        assertTrue(runner.call("github_push", """{"repository":"https://github.com/me/site","message":"First"}""").failed)
        assertEquals(0, services.count("POST $repo/git/commits"))
        says = "Allow"
        assertFalse(runner.call("github_push", """{"repository":"me/site","message":"First"}""").failed)
        files.write("index.html", "y")
        val again = runner.call("github_push", """{"message":"Second"}""")
        assertEquals("Pushed 1 file in me/site, branch main. https://github.com/me/site/commit/c2", again.text)
        assertEquals("Push this project's files to me/site, branch main?", asked.last())
    }

    @Test fun `nothing is asked while everything is allowed, and refusals stay`() = runBlocking {
        everything = true
        signIn(Service.GITHUB, Service.DRIVE)
        repository()
        services.on("GET www.googleapis.com/drive/v3/files", """{"files":[]}""")
        files.write("index.html", "x")
        val (extra, runner) = tools()
        assertFalse(extra.specs.any { "asked first" in it.description || "shown to the person" in it.description })
        val write = """{"arguments":["issue","create","-R","me/site","--title","x","--body","x"]}"""
        assertFalse(runner.call("gh", write).failed)
        assertFalse(runner.call("github_push", """{"repository":"me/site","message":"First"}""").failed)
        assertEquals("Nothing matches.", runner.call("drive_find", """{"words":"logo"}""").text)
        assertTrue(runner.call("gh", """{"arguments":["auth","token"]}""").failed)
        assertEquals(1, ran.size)
        assertEquals(emptyList<String>(), asked)

        // Switched off during a run, it counts from the next call on.
        everything = false
        says = "Don't allow"
        assertTrue(runner.call("gh", write).failed)
        assertTrue(runner.call("drive_find", """{"words":"logo"}""").failed)
        assertEquals(2, asked.size)
    }

    @Test fun `drive is looked into once somebody agreed`() = runBlocking {
        signIn(Service.DRIVE)
        services.on("GET www.googleapis.com/drive/v3/files", """{"files":[{"id":"f1","name":"logo.png","mimeType":"image/png","size":"3"}]}""")
        services.on("GET www.googleapis.com/drive/v3/files/f1") { answer(200, "png") }
        val runner = tools().second
        says = "Don't allow"
        assertTrue(runner.call("drive_find", """{"words":"logo"}""").failed)
        assertEquals(0, services.count("GET www.googleapis.com/drive/v3/files"))
        says = "Allow"
        assertEquals("logo.png (image/png, 3 bytes) id f1", runner.call("drive_find", """{"words":"logo"}""").text)
        val import = runner.call("drive_import", """{"id":"f1","path":"img/logo.png"}""")
        assertTrue(import.changedFiles)
        assertEquals("png", files.read("img/logo.png").decodeToString())
        assertEquals("asked for the look, not for every file", 2, asked.size)
    }
}
