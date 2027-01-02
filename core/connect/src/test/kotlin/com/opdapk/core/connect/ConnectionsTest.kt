package com.opdapk.core.connect

import com.opdapk.core.connect.Services.Companion.answer
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ConnectionsTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private var clock = 1_000_000L

    private val tool = object : GhTool {
        var renewed = 0
        override suspend fun signIn(show: suspend (code: String, page: String) -> Unit): GhLogin {
            show("ABCD-1234", "https://github.com/login/device")
            return GhLogin("gho_first", "hosts-1", clock + 3_600_000)
        }

        override suspend fun renew(hosts: String): GhLogin {
            renewed++
            assertEquals("hosts-1", hosts)
            return GhLogin("gho_second", "hosts-2", clock + 3_600_000)
        }

        override suspend fun run(arguments: List<String>, token: String, folder: File) = GhResult(0, "", "")
    }

    private fun connections(gh: GhTool? = tool, builtIn: Map<Registration, AppClient> = emptyMap()) =
        Connections("OPD Studio", folder, TestSealer, gh, builtIn, services.http) { clock }

    @After fun close() {
        services.close()
        folder.deleteRecursively()
        assertEquals(emptyList<String>(), services.unexpected.toList())
    }

    private fun prepareGoogle() {
        services.on("POST oauth2.googleapis.com/token") { asked ->
            when (asked.fields["grant_type"]) {
                "refresh_token" -> answer(200, """{"access_token":"ya29.renewed-${services.count(asked.at)}","expires_in":3600}""")
                else -> answer(200, """{"access_token":"ya29.first","refresh_token":"1//refresh","expires_in":3600}""")
            }
        }
        services.on("POST oauth2.googleapis.com/revoke", "{}")
        services.on("GET www.googleapis.com/drive/v3/about", """{"user":{"displayName":"Someone","emailAddress":"someone@example.com"}}""")
        services.on("GET www.googleapis.com/youtube/v3/channels", """{"items":[{"snippet":{"title":"Trend Channel"}}]}""")
    }

    @Test fun gitHubSignsInWithTheToolAndRenewsBeforeItEnds() = runBlocking {
        services.on("GET api.github.com/user", """{"login":"someone"}""")
        val shown = mutableListOf<String>()
        val steps = object : SignInSteps {
            override suspend fun open(page: String) = fail("nothing to open")
            override suspend fun code(code: String, page: String) { shown += "$code $page" }
        }
        val all = connections()
        assertEquals("someone", all.signIn(Service.GITHUB, emptyMap(), steps).label)
        assertEquals(listOf("ABCD-1234 https://github.com/login/device"), shown)
        assertEquals("gho_first", all.fresh(Service.GITHUB).secret("token"))
        clock += 3_500_000
        assertEquals("gho_second", all.fresh(Service.GITHUB).secret("token"))
        assertEquals("hosts-2", all.fresh(Service.GITHUB).secret("hosts"))
        assertEquals(1, tool.renewed)
    }

    @Test fun gitHubTakesATokenWhereTheToolCannotRun() = runBlocking {
        services.on("GET api.github.com/user") { asked -> if (asked.header("Authorization") == "Bearer ghp_good") answer(200, """{"login":"someone"}""") else answer(401) }
        val all = connections(gh = null)
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.GITHUB, emptyMap(), NoSteps) })
        assertEquals(Problem.SIGNED_OUT, problemOf { all.signIn(Service.GITHUB, mapOf("token" to "ghp_bad"), NoSteps) })
        assertNull("a refused sign-in is not kept", all.load().account(Service.GITHUB))
        all.signIn(Service.GITHUB, mapOf("token" to " ghp_good "), NoSteps)
        assertEquals("ghp_good", all.fresh(Service.GITHUB).secret("token"))
    }

    @Test fun nothingReadableIsWrittenAndEverythingIsThereAfterARestart() = runBlocking {
        prepareGoogle()
        val all = connections()
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.DRIVE, emptyMap(), NoSteps) })
        all.saveClient(Registration.GOOGLE, AppClient("my-client-id", "my-client-secret"))
        assertEquals("someone@example.com", all.signIn(Service.DRIVE, emptyMap(), Agreeing()).label)
        val text = File(folder, "connections.sealed").readText()
        for (secret in listOf("ya29.first", "1//refresh", "my-client-secret", "someone@example.com")) assertFalse(secret, secret in text)
        assertFalse("ya29" in all.load().account(Service.DRIVE).toString())

        val again = connections()
        assertNull(again.state.value)
        assertEquals("ya29.first", again.fresh(Service.DRIVE).secret("token"))
        assertEquals("my-client-id", again.client(Registration.GOOGLE)?.id)
    }

    @Test fun manyRequestsAtOnceRenewASignInOnce() = runBlocking {
        prepareGoogle()
        val all = connections(builtIn = mapOf(Registration.GOOGLE to AppClient("built-in", "secret-of-it")))
        all.signIn(Service.DRIVE, emptyMap(), Agreeing())
        clock += 3_590_000
        val tokens = List(8) { async { all.fresh(Service.DRIVE).secret("token") } }.awaitAll().toSet()
        assertEquals(1, tokens.size)
        assertEquals(2, services.count("POST oauth2.googleapis.com/token"))
        assertEquals("1//refresh", services.asked.last { it.at == "POST oauth2.googleapis.com/token" }.fields["refresh_token"])
    }

    @Test fun anEndedSignInSaysSo() = runBlocking {
        prepareGoogle()
        val all = connections(builtIn = mapOf(Registration.GOOGLE to AppClient("built-in", "secret-of-it")))
        all.signIn(Service.DRIVE, emptyMap(), Agreeing())
        services.on("POST oauth2.googleapis.com/token") { answer(400, """{"error":"invalid_grant"}""") }
        clock += 3_600_000
        try {
            all.fresh(Service.DRIVE)
            fail("renewed")
        } catch (e: ServiceException) {
            assertEquals("The sign-in to Google Drive has ended. Sign in again, under Connections.", e.message)
        }
        services.on("POST oauth2.googleapis.com/token") { answer(503) }
        assertEquals("a server that is down does not end a sign-in", Problem.FAILED, problemOf { all.fresh(Service.DRIVE) })
    }

    @Test fun signingOutOfDriveKeepsYouTubeWorking() = runBlocking {
        prepareGoogle()
        val all = connections(builtIn = mapOf(Registration.GOOGLE to AppClient("built-in", "secret-of-it")))
        all.signIn(Service.DRIVE, emptyMap(), Agreeing())
        assertEquals("Trend Channel", all.signIn(Service.YOUTUBE, emptyMap(), Agreeing()).label)
        all.signOut(Service.DRIVE)
        assertEquals(0, services.count("POST oauth2.googleapis.com/revoke"))
        assertEquals(setOf(Service.YOUTUBE), all.load().services)
        services.unreachable += "oauth2.googleapis.com"
        all.signOut(Service.YOUTUBE)
        assertEquals("it is forgotten here even without a connection", emptySet<Service>(), all.load().services)
    }

    @Test fun untickedPermissionsAreNoticed() = runBlocking {
        services.on("POST oauth2.googleapis.com/token", """{"access_token":"ya29.first","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive.file"}""")
        val all = connections(builtIn = mapOf(Registration.GOOGLE to AppClient("built-in", "secret-of-it")))
        assertEquals(Problem.SIGNED_OUT, problemOf { all.signIn(Service.DRIVE, emptyMap(), Agreeing()) })
        assertTrue(all.load().services.isEmpty())
    }

    @Test fun xAndTikTok() = runBlocking {
        services.on("POST api.x.com/2/oauth2/token", """{"access_token":"x-access","refresh_token":"x-refresh","expires_in":7200,"scope":"tweet.read tweet.write users.read media.write offline.access"}""")
        services.on("GET api.x.com/2/users/me", """{"data":{"id":"1","username":"trend"}}""")
        services.on("POST open.tiktokapis.com/v2/oauth/token/", """{"access_token":"t-access","refresh_token":"t-refresh","expires_in":86400,"scope":"user.info.basic,video.upload,video.publish"}""")
        services.on("GET open.tiktokapis.com/v2/user/info/", """{"data":{"user":{"display_name":"Trend"}},"error":{"code":"ok"}}""")
        val all = connections()
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.X, emptyMap(), NoSteps) })
        all.saveClient(Registration.X, AppClient("x-client"))
        all.saveClient(Registration.TIKTOK, AppClient("t-key", "t-secret"))
        assertEquals("@trend", all.signIn(Service.X, emptyMap(), Agreeing()).label)
        assertEquals("Trend", all.signIn(Service.TIKTOK, emptyMap(), Agreeing()).label)
        // X gives a new renewal key each time, and the old one stops working.
        services.on("POST api.x.com/2/oauth2/token", """{"access_token":"x-access-2","refresh_token":"x-refresh-2","expires_in":7200}""")
        clock += 7_200_000
        assertEquals("x-refresh-2", all.fresh(Service.X).secret("refresh"))
    }

    @Test fun mastodonRegistersTheAppByItself() = runBlocking {
        services.on("POST mastodon.example/api/v1/apps", """{"client_id":"m-id","client_secret":"m-secret"}""")
        services.on("POST mastodon.example/oauth/token", """{"access_token":"m-access","scope":"read:accounts write:media write:statuses"}""")
        services.on("GET mastodon.example/api/v1/accounts/verify_credentials", """{"username":"trend"}""")
        val all = connections()
        for (wrong in listOf("mastodon", "http://mastodon.example", "mastodon.example/@me", "")) assertEquals(wrong, Problem.INVALID, problemOf { all.signIn(Service.MASTODON, mapOf("target" to wrong), NoSteps) })
        assertEquals("@trend@mastodon.example", all.signIn(Service.MASTODON, mapOf("target" to "https://mastodon.example/"), Agreeing()).label)
        assertEquals("https://mastodon.example", all.fresh(Service.MASTODON).detail("server"))
    }

    @Test fun servicesThatWorkWithATokenOrAKey() = runBlocking {
        val all = connections()
        services.on("GET api.vimeo.com/oauth/verify", """{"scope":"public private upload edit"}""")
        services.on("GET api.vimeo.com/me", """{"name":"Trend on Vimeo"}""")
        assertEquals("Trend on Vimeo", all.signIn(Service.VIMEO, mapOf("token" to "v-token"), NoSteps).label)
        services.on("GET api.vimeo.com/oauth/verify", """{"scope":"public private"}""")
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.VIMEO, mapOf("token" to "v-token"), NoSteps) })

        services.on("GET api.linkedin.com/v2/userinfo", """{"sub":"abc","name":"Trend Person"}""")
        assertEquals("Trend Person", all.signIn(Service.LINKEDIN, mapOf("token" to "l-token"), NoSteps).label)
        assertEquals("urn:li:person:abc", all.fresh(Service.LINKEDIN).detail("target"))
        services.on("GET api.linkedin.com/v2/userinfo") { answer(403) }
        assertEquals("urn:li:organization:5", all.signIn(Service.LINKEDIN, mapOf("token" to "l-token", "target" to "urn:li:organization:5"), NoSteps).detail("target"))

        services.on("POST bsky.social/xrpc/com.atproto.server.createSession", """{"handle":"trend.bsky.social"}""")
        assertEquals("@trend.bsky.social", all.signIn(Service.BLUESKY, mapOf("target" to "@trend.bsky.social", "token" to "aaaa-bbbb"), NoSteps).label)
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.BLUESKY, mapOf("target" to "trend", "token" to "aaaa-bbbb"), NoSteps) })

        services.on("GET api.telegram.org/bot12345:abc/getMe", """{"ok":true}""")
        services.on("GET api.telegram.org/bot12345:abc/getChat", """{"ok":true,"result":{"title":"Trend News"}}""")
        assertEquals("Trend News", all.signIn(Service.TELEGRAM, mapOf("token" to "12345:abc", "target" to "@trend_news"), NoSteps).label)
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.TELEGRAM, mapOf("token" to "12345", "target" to "@trend_news"), NoSteps) })
        assertEquals(Service.platforms.size - 8, all.load().services.size)
    }

    @Test fun dailymotionGetsANewTokenFromItsKey() = runBlocking {
        services.on("POST oauth2.dailymotion.com/v2/token") { answer(200, """{"access_token":"d-${services.count("POST oauth2.dailymotion.com/v2/token")}","expires_in":1800}""") }
        val all = connections()
        all.signIn(Service.DAILYMOTION, mapOf("key" to "k", "secret" to "s-e-c-r-e-t", "target" to "x1"), NoSteps)
        assertEquals("d-1", all.fresh(Service.DAILYMOTION).secret("token"))
        clock += 1_700_000
        assertEquals("d-2", all.fresh(Service.DAILYMOTION).secret("token"))
        assertEquals("video.manage", services.asked.last().fields["scope"])
    }

    @Test fun peerTubeForgetsThePasswordAndFindsTheChannel() = runBlocking {
        services.on("GET tube.example/api/v1/oauth-clients/local", """{"client_id":"p-id","client_secret":"p-secret"}""")
        services.on("POST tube.example/api/v1/users/token") { asked ->
            answer(200, """{"access_token":"p-${asked.fields["grant_type"]}","refresh_token":"p-refresh","expires_in":14400}""")
        }
        services.on("GET tube.example/api/v1/users/me", """{"videoChannels":[{"id":1,"name":"main","displayName":"Main"},{"id":7,"name":"trends","displayName":"Trends"}]}""")
        val all = connections()
        val typed = mapOf("server" to "tube.example", "user" to "me", "password" to "correct horse", "code" to "123456")
        val account = all.signIn(Service.PEERTUBE, typed + ("target" to "Trends"), NoSteps)
        assertEquals("Trends on tube.example", account.label)
        assertEquals("7", account.detail("channel"))
        assertEquals("123456", services.last("POST tube.example/api/v1/users/token").header("x-peertube-otp"))
        assertFalse("correct horse" in account.secrets.values)
        assertEquals("p-password", account.secret("token"))
        clock += 14_300_000
        assertEquals("p-refresh_token", all.fresh(Service.PEERTUBE).secret("token"))
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.PEERTUBE, typed + ("target" to "Other"), NoSteps) })
    }

    @Test fun metaFindsThePageAndItsInstagramAccount() = runBlocking {
        services.on("GET graph.facebook.com/v27.0/oauth/access_token", """{"access_token":"long-token"}""")
        services.on("GET graph.facebook.com/v27.0/me/accounts") { asked ->
            assertEquals("Bearer long-token", asked.header("Authorization"))
            answer(200, """{"data":[{"id":"10","name":"Empty Page","access_token":"page-10"},{"id":"20","name":"Trend Page","access_token":"page-20","instagram_business_account":{"id":"99","username":"trend"}}]}""")
        }
        val all = connections()
        val typed = mapOf("token" to "short-token", "app_id" to "1", "app_secret" to "meta-secret")
        val instagram = all.signIn(Service.INSTAGRAM, typed, NoSteps)
        assertEquals("@trend", instagram.label)
        assertEquals("99", instagram.detail("target"))
        assertEquals("page-20", instagram.secret("token"))
        assertEquals("Empty Page", all.signIn(Service.FACEBOOK, typed, NoSteps).label)
        assertEquals("page-20", all.signIn(Service.FACEBOOK, typed + ("target" to "20"), NoSteps).secret("token"))
        assertEquals(Problem.INVALID, problemOf { all.signIn(Service.FACEBOOK, typed + ("target" to "30"), NoSteps) })
        assertFalse("the app secret is not kept", "meta-secret" in instagram.secrets.values)
    }

    @Test fun aMissingFieldIsNamedAndAnUnknownServiceNeedsASignIn() = runBlocking {
        val all = connections()
        try {
            all.signIn(Service.TELEGRAM, mapOf("token" to "1:a", "target" to " "), NoSteps)
            fail("signed in")
        } catch (e: ServiceException) {
            assertEquals("Enter “Channel or chat”.", e.message)
        }
        assertEquals(Problem.SIGNED_OUT, problemOf { all.fresh(Service.YOUTUBE) })
        assertTrue(services.asked.isEmpty())
    }
}
