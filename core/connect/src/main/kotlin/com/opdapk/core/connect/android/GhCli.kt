package com.opdapk.core.connect.android

import android.content.Context
import com.opdapk.core.connect.GhLogin
import com.opdapk.core.connect.GhResult
import com.opdapk.core.connect.GhTool
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.ServiceException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * GitHub's own command line tool. It travels in the APK as a native library, because that is the only
 * place Android lets an app start a program from. It runs without a shell and without git, and its
 * settings folder only exists while a sign-in or its renewal is under way.
 */
class GhCli(private val tool: File, private val home: File, private val limitMillis: Long = 120_000) : GhTool {

    override suspend fun signIn(show: suspend (code: String, page: String) -> Unit): GhLogin = inFolder { folder ->
        var shown = false
        var code: String? = null
        val login = start(
            listOf("auth", "login", "--hostname", HOST, "--git-protocol", "https", "--web", "--skip-ssh-key", "--no-expiring", "--insecure-storage"),
            folder, settings(folder), PATIENCE,
        ) { line ->
            CODE.find(line)?.let { code = it.value }
            val page = PAGE.find(line)?.value
            val ready = code
            if (!shown && ready != null && page != null) {
                shown = true
                show(ready, page)
            }
        }
        if (!login.worked) throw ServiceException(Problem.SIGNED_OUT, reason(login))
        read(folder)
    }

    override suspend fun renew(hosts: String): GhLogin = inFolder { folder ->
        withContext(Dispatchers.IO) { File(config(folder).apply { mkdirs() }, HOSTS).writeText(hosts) }
        read(folder)
    }

    /** The token of the sign-in in [folder], which the tool renews by itself when it is about to end. */
    private suspend fun read(folder: File): GhLogin {
        val told = start(listOf("auth", "token", "--hostname", HOST), folder, settings(folder), limitMillis)
        val token = told.output.trim()
        if (!told.worked || token.isEmpty()) throw ServiceException(if (OFFLINE.containsMatchIn(told.problems)) Problem.OFFLINE else Problem.SIGNED_OUT, reason(told))
        val hosts = withContext(Dispatchers.IO) { File(config(folder), HOSTS).takeIf { it.isFile }?.readText() }
        val renewable = hosts != null && "refresh_token:" in hosts
        return GhLogin(token, hosts.takeIf { renewable }, if (renewable) expiry(hosts.orEmpty()) else null)
    }

    override suspend fun run(arguments: List<String>, token: String, folder: File): GhResult = inFolder { own ->
        val result = start(arguments, folder, settings(own) + ("GH_TOKEN" to token), limitMillis)
        // The tool hides the token itself; this is for whatever a service sends back.
        GhResult(result.code, result.output.replace(token, "…"), result.problems.replace(token, "…"))
    }

    /** A folder of the tool's own, which holds the sign-in in the clear and is gone afterwards. */
    private suspend fun <T> inFolder(work: suspend (File) -> T): T {
        val folder = File(home, UUID.randomUUID().toString())
        return try {
            withContext(Dispatchers.IO) { folder.mkdirs() }
            work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun config(folder: File) = File(folder, "config")

    private fun settings(folder: File): Map<String, String> = buildMap {
        put("HOME", folder.path)
        put("TMPDIR", folder.path)
        put("GH_CONFIG_DIR", config(folder).path)
        put("XDG_STATE_HOME", File(folder, "state").path)
        put("XDG_CACHE_HOME", File(folder, "cache").path)
        put("XDG_DATA_HOME", File(folder, "data").path)
        put("PATH", "/system/bin")
        put("GH_PROMPT_DISABLED", "1")
        put("GH_NO_UPDATE_NOTIFIER", "1")
        put("GH_NO_EXTENSION_UPDATE_NOTIFIER", "1")
        put("GH_TELEMETRY", "false")
        put("DO_NOT_TRACK", "1")
        put("NO_COLOR", "1")
        put("GH_PAGER", "cat")
        put("GH_EDITOR", "false")
        put("GH_BROWSER", "true")
        // Go does not know where newer Android versions keep the certificates that system updates bring.
        put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
        proxy()?.let { put("HTTPS_PROXY", it) }
    }

    /** The proxy of the phone's network, which only programs that ask Android find out about. */
    private fun proxy(): String? {
        val host = System.getProperty("https.proxyHost")?.takeIf { it.isNotBlank() } ?: return null
        return "http://$host:${System.getProperty("https.proxyPort")?.takeIf { it.isNotBlank() } ?: "443"}"
    }

    private suspend fun start(arguments: List<String>, folder: File, environment: Map<String, String>, limit: Long, onProblem: suspend (String) -> Unit = {}): GhResult {
        val process = withContext(Dispatchers.IO) {
            try {
                ProcessBuilder(listOf(tool.path) + arguments).directory(folder).apply {
                    environment().clear()
                    environment().putAll(environment)
                }.start()
            } catch (_: IOException) {
                throw ServiceException(Problem.FAILED, "GitHub's tool could not be started on this phone. Sign in with a token instead.")
            }
        }
        return try {
            withTimeout(limit) {
                // Reading blocks until the tool ends, so leaving early has to end the tool first.
                val guard = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        process.destroyForcibly()
                    }
                }
                val output = async(Dispatchers.IO) { process.inputStream.text {} }
                val problems = async(Dispatchers.IO) { process.errorStream.text(onProblem) }
                runInterruptible(Dispatchers.IO) { process.outputStream.close() }
                val result = GhResult(runInterruptible(Dispatchers.IO) { process.waitFor() }, output.await(), problems.await())
                guard.cancel()
                result
            }
        } catch (_: TimeoutCancellationException) {
            throw ServiceException(Problem.OFFLINE, "GitHub's tool did not finish in time. Check the connection and try again.")
        } finally {
            process.destroyForcibly()
            // Its folder goes next, so it has to be gone and not only told to go.
            withContext(NonCancellable + Dispatchers.IO) { process.waitFor(5, TimeUnit.SECONDS) }
        }
    }

    /** Everything the stream says, up to a limit; what follows is read and dropped so that the tool can end. */
    private suspend fun InputStream.text(onLine: suspend (String) -> Unit): String {
        val kept = StringBuilder()
        try {
            bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                    if (kept.length < TEXT_LIMIT) kept.append(line.take(TEXT_LIMIT)).append('\n')
                }
            }
        } catch (_: IOException) {
            // The tool was stopped in the middle of a line.
        }
        return if (kept.length < TEXT_LIMIT) kept.toString() else kept.take(TEXT_LIMIT).toString() + "\n… (cut off here)"
    }

    private fun reason(result: GhResult): String {
        val said = result.problems.lines().map { it.trim().removePrefix("X ").removePrefix("! ") }.lastOrNull { it.isNotEmpty() }.orEmpty()
        return when {
            OFFLINE.containsMatchIn(result.problems) -> "GitHub could not be reached. Check the connection and try again."
            "denied" in said -> "GitHub was not connected, because access was not allowed."
            "expired" in said -> "The code ran out before it was entered. Try again."
            said.isEmpty() -> "GitHub's tool ended without a reason (${result.code}). Try again, or sign in with a token."
            else -> "GitHub's tool says: ${said.take(300)}"
        }
    }

    companion object {
        /** The tool in this APK; null on a phone whose processor it was not built for. */
        fun find(context: Context): GhCli? {
            val tool = File(context.applicationInfo.nativeLibraryDir, "libgh.so")
            return if (tool.canExecute()) GhCli(tool, File(context.noBackupFilesDir, "gh").apply { deleteRecursively() }) else null
        }

        private const val HOST = "github.com"
        private const val HOSTS = "hosts.yml"
        private const val PATIENCE = 16 * 60_000L
        private const val TEXT_LIMIT = 200_000
        private val CODE = Regex("\\b[A-Z0-9]{4}-[A-Z0-9]{4}\\b")
        private val PAGE = Regex("https://github\\.com/login/device\\S*")
        private val OFFLINE = Regex("dial tcp|no such host|network is unreachable|connection refused|connection reset|i/o timeout|handshake timeout|deadline exceeded|unexpected EOF|lookup ")
        private val EXPIRES = Regex("""^\s*expires_at:\s*"?([^"\s]+)""", RegexOption.MULTILINE)

        internal fun expiry(hosts: String): Long? = EXPIRES.find(hosts)?.groupValues?.get(1)?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
    }
}
