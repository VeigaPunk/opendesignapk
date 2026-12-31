package com.opdapk.core.connect

import com.opdapk.core.connect.Services.Companion.answer
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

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

class OAuthTest {
    private val services = Services()
    private val client = AppClient("app-id", "app-secret")

    @After fun close() = services.close()

    private fun challenge(verifier: String) = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())

    @Test fun signsInThroughTheBrowserAndProvesItWasThisApp() = runBlocking {
        services.on("POST oauth2.googleapis.com/token", """{"access_token":"at","refresh_token":"rt","expires_in":3600,"scope":"a b"}""")
        val person = Agreeing()
        val tokens = OAuth(services.http, OAuth.DRIVE, client) { 1_000 }.signIn("OPD Code", person::open)
        assertEquals("at", tokens.access)
        assertEquals("rt", tokens.refresh)
        assertEquals(3_601_000L, tokens.expiresAt)

        val page = person.pages.single().toHttpUrl()
        assertEquals("accounts.google.com", page.host)
        assertEquals("offline", page.queryParameter("access_type"))
        assertEquals("S256", page.queryParameter("code_challenge_method"))
        assertEquals("https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.file", page.queryParameter("scope"))
        assertNull("the secret never goes through the browser", page.queryParameter("client_secret"))

        val asked = services.asked.single().fields
        assertEquals("the-code", asked["code"])
        assertEquals(page.queryParameter("redirect_uri"), asked["redirect_uri"])
        assertEquals("app-secret", asked["client_secret"])
        assertEquals(page.queryParameter("code_challenge"), Base64.getUrlEncoder().withoutPadding().encodeToString(challenge(asked.getValue("code_verifier"))))
    }

    @Test fun tikTokGetsItsOwnNamesAndAHexChallenge() = runBlocking {
        services.on("POST open.tiktokapis.com/v2/oauth/token/", """{"access_token":"at","refresh_token":"rt","expires_in":86400,"scope":"user.info.basic,video.upload"}""")
        val person = Agreeing()
        OAuth(services.http, OAuth.TIKTOK, client) { 0 }.signIn("OPD Studio", person::open)
        val page = person.pages.single().toHttpUrl()
        assertEquals("app-id", page.queryParameter("client_key"))
        assertEquals(OAuth.FIXED_REDIRECT, page.queryParameter("redirect_uri"))
        assertEquals("user.info.basic,video.upload,video.publish", page.queryParameter("scope"))
        val asked = services.asked.single().fields
        assertEquals("app-id", asked["client_key"])
        assertEquals(page.queryParameter("code_challenge"), challenge(asked.getValue("code_verifier")).joinToString("") { "%02x".format(it) })
    }

    @Test fun aSecretForXGoesIntoTheHeaderAndAPublicClientSendsNone() = runBlocking {
        services.on("POST api.x.com/2/oauth2/token", """{"access_token":"at","expires_in":7200}""")
        OAuth(services.http, OAuth.X, client) { 0 }.renew("old")
        assertEquals("Basic " + Base64.getEncoder().encodeToString("app-id:app-secret".encodeToByteArray()), services.asked.last().header("Authorization"))
        assertFalse("client_secret" in services.asked.last().fields)
        OAuth(services.http, OAuth.X, AppClient("app-id")) { 0 }.renew("old")
        assertNull(services.asked.last().header("Authorization"))
        assertEquals("app-id", services.asked.last().fields["client_id"])
    }

    @Test fun onlyTheAnswerWithTheRightStateEndsTheWait() = runBlocking {
        Loopback.open().use { receiver ->
            val waiting = async(Dispatchers.IO) { receiver.await("/callback", "right", "OPD Code") }
            val base = "http://127.0.0.1:${receiver.port}"
            assertTrue(browse("$base/callback?state=wrong&code=1").startsWith("HTTP/1.1 404"))
            assertTrue(browse("$base/favicon.ico").startsWith("HTTP/1.1 404"))
            assertTrue(browse("$base/callback?code=1").startsWith("HTTP/1.1 404"))
            assertTrue(waiting.isActive)
            // A connection that says nothing holds up nobody.
            val silent = withContext(Dispatchers.IO) { Socket("127.0.0.1", receiver.port) }
            val page = browse("$base/callback?state=right&code=a%2Bb")
            assertTrue(page, page.startsWith("HTTP/1.1 200") && "Go back to OPD Code" in page)
            assertEquals("a+b", withTimeout(5_000) { waiting.await() }["code"])
            silent.close()
        }
    }

    @Test fun sayingNoIsNotAnError() = runBlocking {
        try {
            OAuth(services.http, OAuth.YOUTUBE, client) { 0 }.signIn("OPD Studio") { page ->
                val url = page.toHttpUrl()
                assertTrue("Not signed in" in browse("${url.queryParameter("redirect_uri")}?state=${url.queryParameter("state")}&error=access_denied"))
            }
            fail("signed in")
        } catch (e: ServiceException) {
            assertEquals(Problem.SIGNED_OUT, e.problem)
            assertEquals("Google was not connected, because access was not allowed.", e.message)
        }
        assertTrue(services.asked.isEmpty())
    }

    @Test fun leavingTheScreenFreesTheAddress() = runBlocking {
        repeat(2) {
            val job = async(Dispatchers.IO) { runCatching { OAuth(services.http, OAuth.X, client) { 0 }.signIn("OPD Studio") {} } }
            delay(200)
            job.cancel()
            job.join()
        }
        Loopback.open(OAuth.FIXED_PORT).close()
    }

    @Test fun aRefusedCodeShowsTheReasonWithoutTheSecret() = runBlocking {
        services.on("POST oauth2.googleapis.com/token") { answer(400, """{"error":"invalid_client","error_description":"bad app-secret for app"}""") }
        try {
            OAuth(services.http, OAuth.DRIVE, client) { 0 }.signIn("OPD Code", Agreeing()::open)
            fail("signed in")
        } catch (e: ServiceException) {
            assertFalse(e.message, "app-secret" in e.message)
            assertTrue(e.message, "bad … for app" in e.message)
        }
    }
}
