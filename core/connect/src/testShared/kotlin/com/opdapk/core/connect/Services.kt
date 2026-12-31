package com.opdapk.core.connect

import com.opdapk.core.model.parseObject
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.Socket
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.ByteString

/** One request as the service would have seen it. */
class Asked(val method: String, val url: HttpUrl, val headers: Headers, val body: ByteString) {
    val at: String get() = "$method ${url.host}${url.encodedPath}"
    val text: String get() = body.utf8()
    val json: JsonObject get() = parseObject(text)
    val fields: Map<String, String>
        get() = text.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    fun header(name: String): String? = headers[name]
    fun query(name: String): String? = url.queryParameter(name)
}

/**
 * Every service at once, on this computer. The client believes it talks to the real addresses; the last
 * step before the socket sends each request here and notes where it was meant to go.
 */
class Services : AutoCloseable {
    private val server = MockWebServer()
    private val routes = LinkedHashMap<String, (Asked) -> MockResponse>()
    val asked = CopyOnWriteArrayList<Asked>()
    val unexpected = CopyOnWriteArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val seen = Asked(request.method, checkNotNull(request.headers[MEANT]).toHttpUrl(), request.headers, request.body ?: ByteString.EMPTY)
                asked += seen
                val route = routes[seen.at] ?: routes.entries.firstOrNull { it.key.endsWith("*") && seen.at.startsWith(it.key.dropLast(1)) }?.value
                if (route == null) unexpected += seen.at
                return route?.invoke(seen) ?: answer(501, """{"message":"nothing is prepared for ${seen.at}"}""")
            }
        }
        server.start()
    }

    val http: OkHttpClient = serviceClient().newBuilder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val meant = request.url
        if (meant.host in unreachable) throw ConnectException("refused")
        val here = server.url("/").newBuilder().encodedPath(meant.encodedPath).encodedQuery(meant.encodedQuery).build()
        val response = chain.proceed(request.newBuilder().url(here).header(MEANT, meant.toString()).build())
        if (response.header(LOST) != null) {
            response.close()
            throw IOException("reset")
        }
        response
    }).build()

    val unreachable = CopyOnWriteArrayList<String>()

    /** What to say to `METHOD host/path`; a path may end in a star. */
    fun on(at: String, answer: (Asked) -> MockResponse) {
        routes[at] = answer
    }

    fun on(at: String, body: String) = on(at) { answer(200, body) }

    fun count(at: String): Int = asked.count { it.at == at }
    fun last(at: String): Asked = asked.last { it.at == at }

    override fun close() = server.close()

    companion object {
        private const val MEANT = "X-Meant"
        private const val LOST = "X-Lost"

        fun answer(status: Int, body: String = "", vararg headers: Pair<String, String>): MockResponse =
            MockResponse.Builder().code(status).body(body).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build()

        /** The service did what was asked, but nobody hears of it. */
        fun lost(): MockResponse = answer(200, "", LOST to "yes")
    }
}

/** Hides a text well enough for a test to notice a secret that was written down as it is. */
object TestSealer : Sealer {
    override fun seal(plain: String): String = Base64.getEncoder().encodeToString(plain.encodeToByteArray()).reversed()
    override fun open(sealed: String): String? = runCatching { Base64.getDecoder().decode(sealed.reversed()).decodeToString() }.getOrNull()
}

fun temporaryFolder(): File = File.createTempFile("connect", "").let { file ->
    file.delete()
    file.mkdirs()
    file
}

/** Steps for a sign-in that never needs the person. */
object NoSteps : SignInSteps {
    override suspend fun open(page: String) = error("no page was expected, but $page was opened")
    override suspend fun code(code: String, page: String) = error("no code was expected")
}

/** Asks an address on this computer the way a browser does, and gives the whole answer back. */
suspend fun browse(address: String): String = withContext(Dispatchers.IO) {
    val url = address.toHttpUrl()
    Socket("127.0.0.1", url.port).use { socket ->
        socket.getOutputStream().apply {
            write("GET ${url.encodedPath}${url.encodedQuery?.let { "?$it" }.orEmpty()} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".encodeToByteArray())
            flush()
        }
        socket.getInputStream().readBytes().decodeToString()
    }
}

/** A person who agrees on every sign-in page. */
class Agreeing(private val code: String = "the-code") : SignInSteps {
    val pages = mutableListOf<String>()
    override suspend fun open(page: String) {
        pages += page
        val url = page.toHttpUrl()
        browse("${url.queryParameter("redirect_uri")}?state=${url.queryParameter("state")}&code=$code")
    }

    override suspend fun code(code: String, page: String) = error("no code was expected")
}
