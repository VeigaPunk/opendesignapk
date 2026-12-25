package com.opdcode.engine.preview

import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.provider.HostRule
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI

/** An answer the WebView can be given: a project file, a refusal, or a not-found page. */
class PreviewResponse(
    val status: Int,
    val reason: String,
    val mime: String,
    val headers: Map<String, String>,
    val body: InputStream,
)

/** What to do with a request the page made. */
sealed interface PreviewDecision {
    data class Serve(val response: PreviewResponse) : PreviewDecision

    /** Let the WebView fetch it from the network itself. */
    data object Network : PreviewDecision
}

/** Where a site's files come from. */
interface SiteSource {
    fun paths(): List<String>
    fun open(path: String): InputStream?
    fun sizes(): List<Pair<String, Long>> = paths().map { it to 0L }
}

private class ProjectSource(private val files: ProjectFiles) : SiteSource {
    override fun paths() = files.list().map { it.path }
    override fun open(path: String) = files.find(path)?.inputStream()
    override fun sizes() = files.list().map { it.path to it.size }
}

/**
 * Serves one project to a WebView under an address of its own. The origin ends in `.invalid`, which
 * can never exist on the internet, and differs per project so two projects cannot read each other's
 * storage. Only the project's files are reachable; the rest of the network is a short list of script
 * and font hosts unless the person allowed more for this project.
 */
class PreviewServer(projectId: String, private val files: SiteSource, private val allowNetwork: () -> Boolean) {
    constructor(projectId: String, files: ProjectFiles, allowNetwork: () -> Boolean) : this(projectId, ProjectSource(files), allowNetwork)

    private val host = "p-" + projectId.lowercase().filter { it.isLetterOrDigit() || it == '-' } + ".opdcode.invalid"
    val origin = "https://$host"

    fun url(path: String): String = origin + "/" + path.split('/').joinToString("/") { encode(it) }

    /** The address that shows [path]: the file itself, or for a program the page that runs it. */
    fun showUrl(path: String): String = if (Runner.canRun(path)) "$origin/${Runner.address(path)}" else url(path)

    fun isOwn(url: String): Boolean = runCatching { URI(url).let { it.scheme == "https" && it.host == host } }.getOrDefault(false)

    /** The project path of one of this server's own addresses. */
    fun pathOf(url: String): String? {
        if (!isOwn(url)) return null
        val address = runCatching { URI(url) }.getOrNull()
        val path = address?.path.orEmpty().trim('/')
        return if (Runner.owns(path)) Runner.fileOf(path, address?.rawQuery) else resolve(path)
    }

    fun decide(url: String, method: String, mainFrame: Boolean): PreviewDecision {
        if (isOwn(url)) return PreviewDecision.Serve(if (method == "GET" || method == "HEAD") serve(url) else refuse(405, "Method Not Allowed"))
        if (url.startsWith("data:") || url.startsWith("blob:")) return PreviewDecision.Network
        val target = runCatching { URI(url) }.getOrNull()
        val allowed = !mainFrame && target?.scheme == "https" && target.host != null &&
            !HostRule.isPrivateHost(target.host) && (allowNetwork() || target.host in ALLOWED_HOSTS)
        return if (allowed) PreviewDecision.Network else PreviewDecision.Serve(refuse(403, "Blocked by the preview"))
    }

    private fun serve(url: String): PreviewResponse {
        val address = runCatching { URI(url).path }.getOrNull().orEmpty().trim('/')
        if (Runner.owns(address)) {
            val (mime, body) = Runner.open(address, files, allowNetwork()) ?: return notFound(address)
            return PreviewResponse(200, "OK", mime, headers(Runner.policy(allowNetwork())), body)
        }
        val path = pathOf(url)
        val file = path?.let { files.open(it) } ?: return notFound(path ?: "that address")
        return PreviewResponse(200, "OK", mimeOf(path), headers(), file)
    }

    /** `/` and folders open their index page; everything else has to exist by name. */
    private fun resolve(urlPath: String): String? {
        val path = urlPath.trim('/')
        if (path.isEmpty()) return entryPage(files.paths())
        val safe = runCatching { ProjectPath.normalise(path) }.getOrNull() ?: return null
        val paths = files.paths().toSet()
        return listOf(safe, "$safe/index.html", "$safe.html").firstOrNull { it in paths } ?: safe
    }

    private fun headers(policy: String = contentPolicy(allowNetwork())): Map<String, String> = mapOf(
        "Content-Security-Policy" to policy,
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer",
        "Permissions-Policy" to "camera=(), microphone=(), geolocation=()",
    )

    private fun refuse(status: Int, reason: String) =
        PreviewResponse(status, reason, "text/plain", headers(), ByteArrayInputStream(ByteArray(0)))

    private fun notFound(path: String): PreviewResponse {
        val name = path.replace("&", "&amp;").replace("<", "&lt;")
        val page = """<!doctype html><meta name="viewport" content="width=device-width"><title>Not found</title>
            <body style="font:16px system-ui;padding:32px;background:#111a19;color:#e4e9e6">
            <h1 style="font-size:20px">There is no $name in this project</h1>
            <p>Ask for it in Chat, or check the link that led here.</p>""".trimIndent()
        return PreviewResponse(404, "Not Found", "text/html", headers(), ByteArrayInputStream(page.toByteArray()))
    }

    private fun encode(segment: String) = java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        /** Script, style and font hosts a small site commonly links to. */
        val ALLOWED_HOSTS = setOf(
            "cdn.jsdelivr.net", "unpkg.com", "cdnjs.cloudflare.com", "cdn.tailwindcss.com", "esm.sh",
            "fonts.googleapis.com", "fonts.gstatic.com",
        )

        /** The page to open first: the root index, or the only sensible stand-in for it. */
        fun entryPage(paths: List<String>): String? {
            val pages = paths.filter { ProjectPath.extension(it) in setOf("html", "htm") }
            return pages.firstOrNull { it == "index.html" }
                ?: pages.filter { '/' !in it }.let { top -> top.singleOrNull() ?: top.firstOrNull() }
                ?: pages.firstOrNull { it.endsWith("/index.html") }
                ?: pages.firstOrNull()
        }

        fun contentPolicy(allowNetwork: Boolean): String {
            val cdn = ALLOWED_HOSTS.joinToString(" ") { "https://$it" }
            return if (allowNetwork) {
                "default-src 'self' https: data: blob: 'unsafe-inline' 'unsafe-eval'; connect-src 'self' https: wss: data: blob:; " +
                    "object-src 'none'; base-uri 'self'; form-action 'self'"
            } else {
                "default-src 'self' data: blob:; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: $cdn; " +
                    "style-src 'self' 'unsafe-inline' $cdn; font-src 'self' data: $cdn; img-src 'self' data: blob:; " +
                    "connect-src 'self' data: blob:; object-src 'none'; base-uri 'self'; form-action 'self'"
            }
        }

        fun mimeOf(path: String): String = MIME[ProjectPath.extension(path)] ?: "application/octet-stream"

        private val MIME = mapOf(
            "html" to "text/html", "htm" to "text/html", "css" to "text/css", "js" to "text/javascript",
            "mjs" to "text/javascript", "cjs" to "text/javascript", "jsx" to "text/javascript",
            "json" to "application/json", "map" to "application/json", "webmanifest" to "application/manifest+json",
            "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
            "gif" to "image/gif", "webp" to "image/webp", "avif" to "image/avif", "ico" to "image/x-icon",
            "bmp" to "image/bmp", "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
            "mp3" to "audio/mpeg", "wav" to "audio/wav", "ogg" to "audio/ogg", "mp4" to "video/mp4", "webm" to "video/webm",
            "txt" to "text/plain", "md" to "text/plain", "csv" to "text/csv", "xml" to "application/xml",
            "wasm" to "application/wasm", "pdf" to "application/pdf",
        )
    }
}
