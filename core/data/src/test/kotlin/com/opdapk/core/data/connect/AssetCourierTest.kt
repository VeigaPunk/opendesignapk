package com.opdapk.core.data.connect

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.DriveFile
import com.opdapk.core.connect.NoSteps
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Services
import com.opdapk.core.connect.Services.Companion.answer
import com.opdapk.core.connect.TestSealer
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.Transfers
import com.opdapk.core.connect.publish.Draft
import com.opdapk.core.connect.temporaryFolder
import com.opdapk.core.data.FakeGatewayApi
import com.opdapk.core.data.asset
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.string
import com.opdapk.core.network.UploadSource
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssetCourierTest {
    private val services = Services()
    private val folder = temporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connections = Connections("OPD Studio", File(folder, "files"), TestSealer, http = services.http)
    private val transfers = Transfers(scope)
    private var stored: Pair<String, String>? = null
    private val courier = AssetCourier(connections, transfers, File(folder, "cache")) { source -> store(source) }
    private val api = object : FakeGatewayApi() {
        override fun assetContentUrl(id: String) = "https://gateway.test/v1/assets/$id/content"
        override fun authHeaders() = mapOf("Authorization" to "Bearer device")
        override fun httpClient(): OkHttpClient = services.http
    }
    private val made = asset("a1", null, "harbour.png")
    private val own = made.copy(id = "a2", origin = AssetOrigin.UPLOAD, synthetic = false)
    private val bytes = "0123456789abcdef"

    private fun store(source: UploadSource): Result<Asset> {
        stored = source.fileName to source.openStream().use { it.readBytes().decodeToString() }
        return Result.success(asset("new", null, source.fileName))
    }

    @Before fun signIn() = runBlocking {
        services.on("GET gateway.test/*") { asked -> if (asked.header("Authorization") == "Bearer device") answer(200, bytes) else answer(401) }
        services.on("GET api.github.com/user", """{"login":"me"}""")
        services.on("GET api.telegram.org/bot123:abc/getMe", """{"ok":true}""")
        services.on("GET api.telegram.org/bot123:abc/getChat", """{"ok":true,"result":{"title":"News"}}""")
        services.on("POST api.telegram.org/bot123:abc/sendPhoto", """{"ok":true,"result":{"message_id":13,"chat":{"username":"news"}}}""")
        connections.signIn(Service.GITHUB, mapOf("token" to "ghp_token"), NoSteps)
        connections.signIn(Service.TELEGRAM, mapOf("token" to "123:abc", "target" to "@news"), NoSteps)
        Unit
    }

    @After fun close() {
        scope.cancel()
        services.close()
        folder.deleteRecursively()
    }

    private fun end(name: String): Transfer = runBlocking { withTimeout(10_000) { transfers.state.first { it[name] is Transfer.Done || it[name] is Transfer.Failed }.getValue(name) } }

    private fun publish(asset: Asset, draft: Draft): Transfer {
        val name = AssetCourier.publishing(asset.id, Service.TELEGRAM)
        transfers.forget(name)
        courier.publish(api, asset, Service.TELEGRAM, draft)
        return end(name)
    }

    @Test fun publishesFromThePhoneWithoutTheGatewaysHelp() {
        val done = publish(own, Draft(title = "Harbour")) as Transfer.Done
        assertEquals("https://t.me/news/13", done.outcome.link)
        assertTrue(bytes in services.last("POST api.telegram.org/bot123:abc/sendPhoto").text)
        assertEquals("the copy is gone once it is out", emptyList<File>(), File(folder, "cache/publish").listFiles().orEmpty().toList())
        assertEquals("a2", connections.publisher.records.value?.single()?.source)
    }

    @Test fun whatAModelMadeWaitsForTheAcknowledgement() {
        assertEquals("Confirm first that this was made with AI.", (publish(made, Draft(title = "Harbour")) as Transfer.Failed).message)
        courier.saveToGitHub(api, made, "me/site", "main", "harbour.png", overwrite = false, acknowledged = false)
        assertTrue(end(AssetCourier.saving("a1", Service.GITHUB)) is Transfer.Failed)
        assertEquals("nothing was sent, not even read", 0, services.asked.count { it.url.host == "gateway.test" || it.at.endsWith("sendPhoto") })
        assertTrue(publish(made, Draft(title = "Harbour", disclosed = true)) is Transfer.Done)
    }

    @Test fun aCopyServesTheNextTry() {
        services.on("POST api.telegram.org/bot123:abc/sendPhoto") { answer(400, """{"ok":false,"description":"Bad Request: chat not found"}""") }
        assertTrue(publish(own, Draft(title = "Harbour")) is Transfer.Failed)
        services.on("POST api.telegram.org/bot123:abc/sendPhoto", """{"ok":true,"result":{"message_id":14,"chat":{"username":"news"}}}""")
        assertTrue(publish(own, Draft(title = "Harbour")) is Transfer.Done)
        assertEquals(1, services.count("GET gateway.test/v1/assets/a2/content"))
    }

    @Test fun aFileThatDidNotArriveWholeIsNotPublished() {
        val failed = publish(own.copy(bytes = 17), Draft(title = "Harbour")) as Transfer.Failed
        assertTrue(failed.message, "whole" in failed.message)
        assertEquals(0, services.count("POST api.telegram.org/bot123:abc/sendPhoto"))
    }

    @Test fun savesToARepositoryAndSaysHowItWasMade() {
        val repo = "api.github.com/repos/me/site"
        services.on("GET $repo", """{"full_name":"me/site","private":true,"default_branch":"main","permissions":{"push":true}}""")
        services.on("GET $repo/git/ref/heads/main", """{"object":{"sha":"c1"}}""")
        services.on("GET $repo/git/trees/*", """{"truncated":false,"tree":[]}""")
        services.on("POST $repo/git/trees", """{"sha":"t2"}""")
        services.on("POST $repo/git/blobs", """{"sha":"b1"}""")
        services.on("POST $repo/git/commits", """{"sha":"c2"}""")
        services.on("PATCH $repo/git/refs/heads/main", "{}")
        courier.saveToGitHub(api, made, "me/site", "", "media/harbour.png", overwrite = false, acknowledged = true)
        val done = end(AssetCourier.saving("a1", Service.GITHUB))
        assertTrue((done as? Transfer.Failed)?.message.orEmpty(), done is Transfer.Done)
        assertEquals("Add harbour.png\n\nMade with AI.", services.last("POST $repo/git/commits").json.string("message"))
        assertEquals("me/site" to "main", courier.lastTarget?.let { it.repository to it.branch })
    }

    @Test fun bringsAFileFromDriveIntoTheLibrary() {
        runBlocking { com.opdapk.core.connect.Vault(File(folder, "files/connections.sealed"), TestSealer).save(Service.DRIVE, Account("me", mapOf("token" to "ya29.token"))) }
        val fresh = Connections("OPD Studio", File(folder, "files"), TestSealer, http = services.http)
        services.on("GET www.googleapis.com/drive/v3/files/d1", "a picture")
        AssetCourier(fresh, transfers, File(folder, "cache")) { store(it) }.bringIn(DriveFile("d1", "photo.jpg", "image/jpeg", 9, null, null))
        val end = end(AssetCourier.BRINGING_IN)
        assertEquals((end as? Transfer.Failed)?.message, "new", (end as? Transfer.Done)?.outcome?.opens)
        assertEquals("photo.jpg" to "a picture", stored)
        assertFalse("nothing stays in the cache", File(folder, "cache/connect").listFiles().orEmpty().isNotEmpty())
    }
}
