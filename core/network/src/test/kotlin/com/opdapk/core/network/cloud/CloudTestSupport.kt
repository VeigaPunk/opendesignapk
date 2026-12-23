package com.opdapk.core.network.cloud

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

internal const val TEST_KEY = "test-key-not-a-real-one"

/** The trimmed live catalogue from `research/cloud-fixtures`. */
internal val catalogue: JsonObject by lazy {
    val text = checkNotNull(CloudGateway::class.java.classLoader!!.getResource("catalog.json")).readText()
    OpdJson.parseToJsonElement(text) as JsonObject
}

/** What the authenticated list is assumed to answer for a workspace with [ids]. */
internal fun entitled(vararg ids: String): JsonObject = objectOf(
    "models" to JsonArray(catalogue.objects("models").filter { ids.isEmpty() || it.string("model") in ids }),
)

internal val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(60) { it.toByte() }
internal val MP4 = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(60)
internal val WAV = "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray() + ByteArray(60)

/** A pretend cloud on loopback. Routes are matched by `METHOD path`; the list answers are built in. */
internal class PretendCloud : AutoCloseable {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val routes = HashMap<String, ArrayDeque<(RecordedRequest) -> MockResponse>>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.url.encodedPath
                synchronized(routes) {
                    val queue = routes["${request.method} $path"]
                    // The last answer of a route repeats.
                    if (queue != null) return (if (queue.size > 1) queue.removeFirst() else queue.first())(request)
                }
                return when (path) {
                    "/api/v1/media/models" ->
                        if (request.headers["Authorization"] == "Bearer $TEST_KEY") json(200, entitled().toString())
                        else json(401, """{"error":{"code":"invalid_api_key","message":"no","type":"auth"}}""")
                    "/api/v1/public/media/catalog" -> json(200, catalogue.toString())
                    else -> json(404, """{"error":"not_found"}""")
                }
            }
        }
        server.start()
    }

    fun on(route: String, vararg answers: (RecordedRequest) -> MockResponse) = synchronized(routes) {
        routes[route] = ArrayDeque(answers.toList())
    }

    fun url(path: String): String = "http://127.0.0.1:${server.port}$path"

    fun sent(route: String): List<RecordedRequest> = requests.filter { "${it.method} ${it.url.encodedPath}" == route }

    fun endpoints(): CloudEndpoints = CloudEndpoints.loopback("http://127.0.0.1:${server.port}")

    override fun close() = server.close()
}

internal fun json(status: Int, body: String, vararg headers: Pair<String, String>): MockResponse =
    MockResponse.Builder().code(status).addHeader("Content-Type", "application/json")
        .apply { headers.forEach { (name, value) -> addHeader(name, value) } }.body(body).build()

internal fun bytes(body: ByteArray, mime: String): MockResponse =
    MockResponse.Builder().addHeader("Content-Type", mime).body(okio.Buffer().write(body)).build()

internal fun temporaryFolder(): File = java.nio.file.Files.createTempDirectory("cloud").toFile()
