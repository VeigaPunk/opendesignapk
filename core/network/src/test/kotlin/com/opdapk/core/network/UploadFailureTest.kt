package com.opdapk.core.network

import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * An upload whose local source cannot be read must surface as [GatewayException.SOURCE_UNREADABLE],
 * never as an unreachable gateway: the file, not the network, is what failed.
 */
class UploadFailureTest {

    private lateinit var server: MockWebServer
    private val clients = mutableListOf<GatewayClient>()

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stopServer() {
        clients.forEach { it.close() }
        clients.clear()
        server.close()
    }

    @Test
    fun `a revoked uri fails as an unreadable source`() {
        val error = uploadFailure(LambdaUploadSource { throw SecurityException("permission revoked") })
        assertSourceUnreadable(error)
    }

    @Test
    fun `a deleted file fails as an unreadable source`() {
        val error = uploadFailure(LambdaUploadSource { throw FileNotFoundException("upload.bin") })
        assertSourceUnreadable(error)
    }

    @Test
    fun `an upload source exception surfaces as an unreadable source`() {
        val error = uploadFailure(
            LambdaUploadSource {
                throw UploadSourceException("That file could not be read.", SecurityException("permission revoked"))
            },
        )
        assertSourceUnreadable(error)
    }

    @Test
    fun `a stream failing during the write is an unreadable source`() {
        val error = uploadFailure(ReadFailureUploadSource(SecurityException("permission revoked")))
        assertSourceUnreadable(error)
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun uploadFailure(source: UploadSource): GatewayException {
        server.enqueue(jsonResponse("""{"id":"asset-1","kind":"image","mime":"image/png"}"""))
        val error = runCatching {
            runBlocking {
                withTimeout(10_000) {
                    gateway().uploadAsset(source = source)
                }
            }
        }.exceptionOrNull()
        if (error !is GatewayException) {
            throw AssertionError("expected GatewayException, got $error")
        }
        return error
    }

    private fun assertSourceUnreadable(error: GatewayException) {
        assertEquals(GatewayException.SOURCE_UNREADABLE, error.code)
        assertFalse("a local file failure is not retryable", error.retryable)
        assertEquals(0, error.httpStatus)
        assertEquals("That file could not be read.", error.message)
        assertFalse(error.message.contains("could not be reached"))
        assertFalse(error.message.contains(server.url("/").host))
    }

    private fun gateway(): GatewayClient {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val client = GatewayClient(GatewayEndpoint(baseUrl), { TOKEN })
        clients += client
        return client
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    /** [UploadSource] whose [openStream] behaviour is the test's lambda. */
    private class LambdaUploadSource(private val open: () -> InputStream) : UploadSource {
        override val fileName: String = "upload.bin"
        override val mimeType: String = "image/png"
        override val sizeBytes: Long = 4L

        override fun openStream(): InputStream = open()
    }

    /** A source that opens fine but fails once the client reads the multipart body from it. */
    private class ReadFailureUploadSource(private val failure: SecurityException) : UploadSource {
        override val fileName: String = "upload.bin"
        override val mimeType: String = "image/png"
        override val sizeBytes: Long = 4L

        override fun openStream(): InputStream = FailingReadStream(failure)
    }

    /** A stream that fails on its first read, like a provider that dies mid-transfer. */
    private class FailingReadStream(private val failure: SecurityException) : InputStream() {
        override fun read(): Int = throw failure

        override fun read(bytes: ByteArray, offset: Int, count: Int): Int = throw failure
    }

    private companion object {
        const val TOKEN = "test-token"
    }
}
