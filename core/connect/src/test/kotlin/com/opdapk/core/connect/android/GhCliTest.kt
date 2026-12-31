package com.opdapk.core.connect.android

import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.ServiceException
import com.opdapk.core.connect.problemOf
import com.opdapk.core.connect.temporaryFolder
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The wrapper around the tool, with a script in its place that says what the real one says. */
class GhCliTest {
    private val folder = temporaryFolder()
    private val home = File(folder, "home")
    private val work = File(folder, "work").apply { mkdirs() }

    @After fun close() {
        folder.deleteRecursively()
    }

    private fun tool(script: String, limit: Long = 20_000): GhCli {
        val file = File(folder, "gh")
        file.writeText("#!/bin/sh\nPATH=/usr/bin:/bin\n$script\n")
        file.setExecutable(true)
        return GhCli(file, home, limit)
    }

    /** What GitHub CLI 2.108.0 prints when nobody can answer its questions, and the file it leaves. */
    private fun signIn(hosts: String) = """
        if [ "$1 $2" = "auth login" ]; then
          echo "! First copy your one-time code: AB12-CD34" >&2
          echo "Open this URL to continue in your web browser: https://github.com/login/device" >&2
          mkdir -p "${'$'}GH_CONFIG_DIR"
          printf '%s' '$hosts' > "${'$'}GH_CONFIG_DIR/hosts.yml"
          echo "✓ Authentication complete." >&2
        else
          echo gho_from-the-tool
        fi
    """.trimIndent().replace("$1", "${'$'}1").replace("$2", "${'$'}2")

    @Test fun showsTheCodeAndKeepsNothingBehind() = runBlocking {
        val shown = mutableListOf<String>()
        val login = tool(signIn("github.com:\n    oauth_token: gho_from-the-tool\n    user: someone\n")).signIn { code, page -> shown += "$code at $page" }
        assertEquals(listOf("AB12-CD34 at https://github.com/login/device"), shown)
        assertEquals("gho_from-the-tool", login.token)
        assertNull("a token that lasts needs no file", login.hosts)
        assertEquals(emptyList<String>(), home.list().orEmpty().toList())
    }

    @Test fun aSignInThatEndsKeepsWhatRenewsIt() = runBlocking {
        val hosts = "github.com:\n    users:\n        someone:\n            refreshable_oauth_token:\n                refresh_token: ghr_x\n                expires_at: \"2027-01-01T08:00:00.123Z\"\n"
        val login = tool(signIn(hosts)).signIn { _, _ -> }
        assertEquals(hosts, login.hosts)
        assertEquals(1_798_790_400_123L, login.expiresAt)
        val renewed = tool("""cat "${'$'}GH_CONFIG_DIR/hosts.yml" | grep -q ghr_x && echo gho_again""").renew(hosts)
        assertEquals("gho_again", renewed.token)
        assertEquals(emptyList<String>(), home.list().orEmpty().toList())
    }

    @Test fun saysWhyASignInFailed() = runBlocking {
        suspend fun reason(words: String): Pair<Problem, String> = try {
            tool("echo '$words' >&2; exit 1").signIn { _, _ -> }
            error("signed in")
        } catch (e: ServiceException) {
            e.problem to e.message
        }
        assertEquals("GitHub was not connected, because access was not allowed.", reason("failed to authenticate via web browser: This user has denied the request. (access_denied)").second)
        assertTrue(reason("""Post "https://github.com/login/device/code": dial tcp: lookup github.com: no such host""").second.startsWith("GitHub could not be reached"))
        assertTrue(reason("""Post "https://github.com/login/device/code": net/http: TLS handshake timeout""").second.startsWith("GitHub could not be reached"))
        assertEquals("GitHub's tool says: something else", reason("X something else").second)
    }

    @Test fun runsWithTheTokenOnlyInItsOwnEnvironment() = runBlocking {
        val result = tool("""echo "$*|${'$'}GH_TOKEN|${'$'}{SECRET_OF_THE_APP:-none}|$(pwd)"; echo problem >&2; exit 3""").run(listOf("repo", "view", "a b;ls"), "gho_secret-token", work)
        assertEquals("repo view a b;ls|…|none|${work.canonicalPath}\n", result.output)
        assertEquals("problem\n", result.problems)
        assertEquals(3, result.code)
        assertFalse(result.worked)
    }

    @Test fun aToolThatHangsOrIsLeftIsStopped() = runBlocking {
        val hang = "echo ${'$'}${'$'} > '${work.path}/pid'; exec sleep 60"
        fun alive() = ProcessHandle.of(File(work, "pid").readText().trim().toLong()).map { it.isAlive }.orElse(false)
        assertEquals(Problem.OFFLINE, withTimeout(10_000) { problemOf { tool(hang, limit = 700).run(emptyList(), "gho_secret-token", work) } })
        assertFalse(alive())
        val job = async { tool(hang).signIn { _, _ -> } }
        delay(700)
        withTimeout(5_000) { job.cancelAndJoin() }
        delay(100)
        assertFalse(alive())
    }

    @Test fun aFloodOfTextIsCutOff() = runBlocking {
        val result = tool("yes 0123456789 | head -c 3000000").run(emptyList(), "gho_secret-token", work)
        assertEquals(0, result.code)
        assertTrue(result.output.length < 250_000)
        assertTrue(result.output.endsWith("(cut off here)"))
    }

    @Test fun aPhoneThatCannotStartItSaysSo() = runBlocking {
        try {
            GhCli(File(folder, "missing"), home).run(listOf("--version"), "gho_secret-token", work)
            fail("ran")
        } catch (e: ServiceException) {
            assertTrue(e.message, "with a token" in e.message)
        }
    }
}
