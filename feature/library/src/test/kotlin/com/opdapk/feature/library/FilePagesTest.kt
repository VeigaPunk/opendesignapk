package com.opdapk.feature.library

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opdapk.core.connect.NoSteps
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.string
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** From the Library to another service: the pages as a person uses them, against pretended services. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FilePagesTest {
    @get:Rule
    val compose = createComposeRule()

    private val services = Services()
    private lateinit var graph: AppGraph
    private var closed = 0
    private val api = object : FakeGatewayApi() {
        override fun assetContentUrl(id: String) = "https://gateway.test/v1/assets/$id/content"
        override fun authHeaders() = emptyMap<String, String>()
        override fun httpClient(): OkHttpClient = services.http
    }

    @Before fun start() {
        graph = AppGraph(ApplicationProvider.getApplicationContext(), { _, _ -> api }, serviceHttp = services.http, sealer = TestSealer)
        services.on("GET gateway.test/v1/assets/a1/content", "0123456789")
        services.on("GET api.telegram.org/bot123:abc/getMe", """{"ok":true}""")
        services.on("GET api.telegram.org/bot123:abc/getChat", """{"ok":true,"result":{"title":"Harbour news"}}""")
        services.on("POST api.telegram.org/bot123:abc/sendVideo", """{"ok":true,"result":{"message_id":12,"chat":{"username":"news"}}}""")
        services.on("GET api.github.com/user", """{"login":"me"}""")
        services.on("GET api.github.com/user/repos", """[{"full_name":"me/site","private":false,"default_branch":"main","permissions":{"push":true}}]""")
    }

    @After fun close() {
        graph.close()
        services.close()
    }

    private fun signIn(service: Service, vararg typed: Pair<String, String>) = runBlocking { graph.connections.signIn(service, typed.toMap(), NoSteps) }

    private fun show(page: FilePage, asset: Asset) = compose.setContent {
        OpdTheme { CompositionLocalProvider(LocalAppGraph provides graph) { FilePages(page, asset, api, { closed++ }, { _, _ -> }) } }
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
    private val clip = asset("a1", "clip.mp4", AssetKind.VIDEO, AssetOrigin.AMR, "video/mp4", 10, synthetic = true)

    @Test fun aClipGoesToAChannelOnceItsLabelIsAcknowledged() {
        signIn(Service.TELEGRAM, "token" to "123:abc", "target" to "@news")
        show(FilePage.PUBLISH, clip)
        waitFor("Harbour news")
        compose.onNodeWithText("Title").performTextInput("The harbour at night")
        tap("Telegram")
        compose.onNodeWithText("Publish to Telegram").performScrollTo().assertIsNotEnabled()
        tap("There is no label for it on Telegram. My text says that this was made with AI.")
        compose.onNodeWithText("Publish to Telegram").performScrollTo().assertIsEnabled().performClick()
        waitFor("Published")
        assertTrue("The harbour at night" in services.last("POST api.telegram.org/bot123:abc/sendVideo").text)
        assertEquals("a platform that has the file is not offered again by itself", 0, compose.onAllNodesWithText("Publish to Telegram").fetchSemanticsNodes().size)
    }

    @Test fun signingInOnTheWayComesBackToTheWords() {
        show(FilePage.PUBLISH, clip)
        waitFor("Telegram")
        compose.onNodeWithText("Title").performTextInput("Kept")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Connect").fetchSemanticsNodes().size == Service.platforms.size }
        compose.onAllNodesWithText("Connect")[Service.platforms.indexOf(Service.TELEGRAM)].performScrollTo().performClick()
        waitFor("Bot token")
        compose.onNodeWithText("Bot token").performTextInput("123:abc")
        compose.onNodeWithText("Channel or chat").performTextInput("@news")
        compose.onNode(hasText("Connect") and isEnabled()).performScrollTo().performClick()
        waitFor("Harbour news")
        compose.onNodeWithText("Kept").assertExists()
        assertEquals(0, closed)
    }

    @Test fun aPictureIsCommittedWhereThePersonSays() {
        signIn(Service.GITHUB, "token" to "ghp_token")
        val repo = "api.github.com/repos/me/site"
        services.on("GET $repo", """{"full_name":"me/site","private":false,"default_branch":"main","permissions":{"push":true}}""")
        services.on("GET $repo/git/ref/heads/main", """{"object":{"sha":"c1"}}""")
        services.on("GET $repo/git/trees/*", """{"truncated":false,"tree":[{"path":"logo.png","type":"blob","mode":"100644","sha":"another"}]}""")
        services.on("POST $repo/git/trees", """{"sha":"t2"}""")
        services.on("POST $repo/git/blobs", """{"sha":"b1"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("PATCH $repo/git/refs/heads/main") { answer(200, "{}") }
        show(FilePage.TO_GITHUB, asset("a1", "logo.png", bytes = 10))
        waitFor("Pick a repository")
        tap("Pick a repository")
        waitFor("me/site")
        compose.onNodeWithText("me/site").performClick()
        waitFor("Save")
        tap("Save")
        waitFor("Replace it with this file")
        assertEquals("a file that is there already is not touched unasked", 0, services.count("POST $repo/git/commits"))
        tap("Replace it with this file")
        waitFor("Saved as logo.png in me/site.")
        assertEquals("Add logo.png", services.last("POST $repo/git/commits").json.string("message"))
    }

    @Test fun aPictureIsToldWhereItCanGo() {
        show(FilePage.PUBLISH, asset("a1", "logo.png", bytes = 10))
        waitFor("This app sends pictures to Mastodon and Telegram, and videos to all 12 platforms.")
        assertEquals(0, compose.onAllNodesWithText("YouTube").fetchSemanticsNodes().size)
    }

    @Test fun driveAsksForTheSignInFirst() {
        show(FilePage.TO_DRIVE, clip)
        waitFor("Save to Google Drive")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Client ID").fetchSemanticsNodes().isNotEmpty() }
    }
}
