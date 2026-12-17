package com.opdapk.feature.design

import com.opdapk.core.model.OpdJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic behind the Open Design service, Integrations, Memory and Marketplace screens. */
class ServiceSurfacesTest {

    private fun json(text: String) = OpdJson.parseToJsonElement(text)

    @Test
    fun appConfigParsesTheProjectedShapeAndUpdateSendsOnlyAllowedKeys() {
        val config = json(
            """
            {"config":{
              "telemetry":{"metrics":true,"content":false},
              "privacyDecisionAt":"2026-12-01T00:00:00Z",
              "agentId":"agent-1",
              "customInstructions":"Use the brand colours",
              "odNextStrategyMode":"fast"
            }}
            """.trimIndent(),
        ).appConfig()
        assertTrue(config.metrics)
        assertFalse(config.content)
        assertEquals("Use the brand colours", config.customInstructions)

        val update = buildAppConfigUpdate(
            metrics = true,
            content = false,
            customInstructions = "Use the brand colours",
        )
        assertEquals(setOf("telemetry", "customInstructions"), update.keys)
        val telemetry = update.getValue("telemetry") as JsonObject
        assertEquals(setOf("metrics", "content"), telemetry.keys)
        assertTrue(telemetry.getValue("metrics").jsonPrimitive.boolean)
        assertFalse(telemetry.getValue("content").jsonPrimitive.boolean)
        assertEquals("Use the brand colours", update.getValue("customInstructions").jsonPrimitive.content)
        assertFalse(update.containsKey("privacyDecisionAt"))
        assertFalse(update.containsKey("agentId"))
        assertFalse(update.containsKey("odNextStrategyMode"))
    }

    @Test
    fun appConfigWriteAnswerOnlyAcceptsAConfigObject() {
        assertNull(json("""{"ok":true}""").appConfigOrNull())
        val saved = json("""{"config":{"telemetry":{"metrics":false,"content":true},"customInstructions":""}}""")
            .appConfigOrNull()
        assertNotNull(saved)
        assertFalse(saved!!.metrics)
        assertTrue(saved.content)
    }

    @Test
    fun velaAccountFieldsFallBackAcrossNestedAccountObjects() {
        val vela = json(
            """
            {"loggedIn":true,"sessionState":"active","loginInFlight":false,
             "user":{"plan":"pro"},"account":{"balanceUsd":12.5}}
            """.trimIndent(),
        ).velaStatus()
        assertTrue(vela.loggedIn)
        assertEquals("active", vela.sessionState)
        assertEquals("pro", vela.plan)
        assertEquals(12.5, vela.balanceUsd!!, 0.0001)
        assertEquals("$12.50", formatBalanceUsd(vela.balanceUsd))
        assertNull(formatBalanceUsd(null))

        val profile = json("""{"loggedIn":false,"profile":{"plan":"free","balanceUsd":0}}""").velaStatus()
        assertFalse(profile.loggedIn)
        assertEquals("free", profile.plan)
        assertEquals(0.0, profile.balanceUsd!!, 0.0001)
    }

    @Test
    fun mediaProvidersParseConfiguredSourceKeyTailBaseUrlAndModel() {
        val media = json(
            """
            {"providers":{
              "video":{"configured":true,"source":"env","apiKeyTail":"abcd","baseUrl":"https://api.example/v1","model":"magi-2"},
              "image":{"configured":false,"source":"none"}
            }}
            """.trimIndent(),
        ).mediaConfig()
        assertEquals(listOf("image", "video"), media.providers.map { it.id })
        val video = media.providers[1]
        assertTrue(video.configured)
        assertEquals("env", video.source)
        assertEquals("abcd", video.apiKeyTail)
        assertEquals("https://api.example/v1", video.baseUrl)
        assertEquals("magi-2", video.model)
        assertFalse(media.providers[0].configured)
        assertNull(media.providers[0].apiKeyTail)
    }

    @Test
    fun orbitStatusParsesScheduleAndLastRunSummary() {
        val orbit = json(
            """
            {"config":{"enabled":true,"time":"03:30","templateSkillId":"skill_daily"},
             "running":false,"nextRunAt":"2026-12-17T03:30:00Z",
             "lastRun":{"status":"succeeded","finishedAt":"2026-12-16T03:30:10Z"}}
            """.trimIndent(),
        ).orbitStatus()
        assertTrue(orbit.enabled)
        assertEquals("03:30", orbit.time)
        assertEquals("skill_daily", orbit.templateSkillId)
        assertFalse(orbit.running)
        assertEquals("2026-12-17T03:30:00Z", orbit.nextRunAt)
        assertEquals("Succeeded · 2026-12-16T03:30:10Z", orbit.lastRunSummary)

        val empty = json("""{"config":{"enabled":false},"running":true}""").orbitStatus()
        assertFalse(empty.enabled)
        assertTrue(empty.running)
        assertNull(empty.time)
        assertNull(empty.lastRunSummary)
        assertNull(empty.nextRunAt)
    }

    @Test
    fun mcpUrlsHideHostPathsAndCredentials() {
        val servers = json(
            """
            {"servers":[
              {"id":"files","transport":"stdio","enabled":true,"authMode":"none","url":"/srv/project/.mcp/config.json"},
              {"id":"web","label":"Web","transport":"http","enabled":false,"authMode":"bearer","url":"https://user:secret@mcp.example:8443/sse?token=abc#frag"},
              {"id":"local","transport":"http","enabled":true,"url":"file:///etc/passwd"}
            ]}
            """.trimIndent(),
        ).mcpServers()
        assertEquals(3, servers.size)
        assertEquals(HIDDEN_HOST_PATH, servers[0].displayUrl)
        assertEquals("web", servers[1].id)
        assertEquals("Web", servers[1].displayName)
        assertEquals("https://mcp.example:8443/sse", servers[1].displayUrl)
        assertFalse(servers[1].enabled)
        assertEquals(HIDDEN_HOST_PATH, servers[2].displayUrl)
        assertEquals("files", servers[0].displayName)
    }

    @Test
    fun displayUrlSanitizerHandlesLocalSourcesUrlsAndOpaqueIds() {
        assertEquals(HIDDEN_HOST_PATH, sanitizeDisplayUrl("/srv/plugins/tidy"))
        assertEquals(HIDDEN_HOST_PATH, sanitizeDisplayUrl("C:\\designs\\mcp"))
        assertEquals(HIDDEN_HOST_PATH, sanitizeDisplayUrl("~/mcp/config.json"))
        assertEquals(HIDDEN_HOST_PATH, sanitizeDisplayUrl("./local-plugin"))
        assertEquals("https://example.org/docs", sanitizeDisplayUrl("  https://example.org/docs?key=1#section  "))
        assertEquals("https://example.org", sanitizeDisplayUrl("https://user:secret@example.org"))
        assertEquals("github:acme/tools", sanitizeDisplayUrl("github:acme/tools"))
        assertEquals(
            "github:nexu-io/open-design@main/plugins/community/registry-starter",
            sanitizeDisplayUrl("github:nexu-io/open-design@main/plugins/community/registry-starter"),
        )
        assertNull(sanitizeDisplayUrl("  "))
        assertNull(sanitizeDisplayUrl("secret@source"))
    }

    @Test
    fun connectorsMergeStatusOverlayAndSearchFilters() {
        val connectors = json(
            """
            {"connectors":[
              {"id":"slack","name":"Slack","provider":"slack","category":"chat","description":"Team chat","status":"disconnected","toolCount":3},
              {"id":"gmail","name":"Gmail","provider":"google","category":"email","toolCount":1}
            ]}
            """.trimIndent(),
        ).connectors()
        assertEquals(2, connectors.size)
        assertEquals("disconnected", connectors[0].status)
        assertEquals(1, connectors[1].toolCount)

        val statuses = json(
            """{"statuses":{"slack":{"status":"connected","accountLabel":"team@example.com"}}}""",
        ).connectorStatuses()
        val merged = mergeConnectorStatuses(connectors, statuses)
        assertEquals("connected", merged[0].status)
        assertEquals("team@example.com", merged[0].accountLabel)
        assertEquals("disconnected", connectors[0].status)
        assertEquals(listOf("slack"), filterConnectors(merged, "slack").map { it.id })
        assertEquals(listOf("slack"), filterConnectors(merged, "team@example").map { it.id })
        assertEquals(listOf("gmail"), filterConnectors(merged, "google").map { it.id })
        assertEquals(2, filterConnectors(merged, "  ").size)
    }

    @Test
    fun composioConfigParsesConfiguredStateAndKeyTail() {
        val config = json("""{"configured":true,"apiKeyTail":"wxyz"}""").composioConfig()
        assertTrue(config.configured)
        assertEquals("wxyz", config.apiKeyTail)
        val missing = json("""{}""").composioConfig()
        assertFalse(missing.configured)
        assertNull(missing.apiKeyTail)
    }

    @Test
    fun memoryIdAndNameValidationFollowServiceRules() {
        assertTrue(isValidMemoryId("pref_1"))
        assertTrue(isValidMemoryId("a".repeat(96)))
        assertFalse(isValidMemoryId("a".repeat(97)))
        assertFalse(isValidMemoryId("has-dash"))
        assertFalse(isValidMemoryId("Upper"))
        assertFalse(isValidMemoryId(""))
        assertFalse(isValidMemoryId("a/b"))
        assertNull(memoryEditProblem("pref_1", "Prefers dark"))
        assertNotNull(memoryEditProblem("pref_1", "   "))
        assertNotNull(memoryEditProblem("bad id", "Prefers dark"))
    }

    @Test
    fun memoryListDetailAndUpdateParseAndBuild() {
        val list = json(
            """
            {"enabled":true,"chatExtractionEnabled":true,"profileEnabled":false,
             "entries":[{"id":"pref_1","name":"Prefers dark","description":"UI preference",
                         "type":"preference","source":"chat","updatedAt":"2026-12-15T10:00:00Z"}]}
            """.trimIndent(),
        ).memoryList()
        assertTrue(list.enabled)
        assertEquals(true, list.chatExtractionEnabled)
        assertEquals(false, list.profileEnabled)
        assertEquals(1, list.entries.size)
        assertEquals("pref_1", list.entries[0].id)
        assertEquals("Prefers dark", list.entries[0].name)

        val detail = json(
            """
            {"entry":{"id":"pref_1","name":"Prefers dark","description":"UI preference",
                      "type":"preference","body":"Use dark surfaces."}}
            """.trimIndent(),
        ).memoryEntryDetail()
        assertNotNull(detail)
        assertEquals("Use dark surfaces.", detail!!.body)
        assertEquals("preference", detail.type)

        val update = buildMemoryUpdate("preference", "Prefers dark", "UI preference", "Use dark surfaces.")
        assertEquals(setOf("type", "name", "description", "body"), update.keys)
        assertEquals("preference", update.getValue("type").jsonPrimitive.content)
        assertEquals("Prefers dark", update.getValue("name").jsonPrimitive.content)
        assertEquals("UI preference", update.getValue("description").jsonPrimitive.content)
        assertEquals("Use dark surfaces.", update.getValue("body").jsonPrimitive.content)

        val filtered = filterMemories(list.entries, "dark")
        assertEquals(1, filtered.size)
        assertTrue(filterMemories(list.entries, "chat").isNotEmpty())
        assertTrue(filterMemories(list.entries, "preference").isNotEmpty())
        assertTrue(filterMemories(list.entries, "missing").isEmpty())
    }

    @Test
    fun memoryTreeGroupsFoldersEntriesOrphansAndFiltersByQuery() {
        val tree = json(
            """
            {"enabled":true,"rootDir":"/srv/project/memory","tree":[
              {"id":"folder:user","parentId":null,"path":"/user","name":"User","description":"User memory",
               "kind":"folder","type":"user","scope":"global","childrenCount":1,
               "updatedAt":"2026-12-15T09:00:00Z"},
              {"id":"pref_1","parentId":"folder:user","path":"/user/pref_1","name":"Prefers dark",
               "description":"UI preference","kind":"entry","type":"user","scope":"global",
               "updatedAt":"2026-12-15T10:00:00Z","childrenCount":0},
              {"id":"folder:feedback","parentId":null,"name":"Feedback","description":"Feedback memory",
               "kind":"folder","type":"feedback","scope":"global","childrenCount":0},
              {"id":"orphan_1","parentId":null,"name":"Loose memory","description":"Unfiled note",
               "kind":"entry","type":"reference","updatedAt":"2026-12-14T08:00:00Z"},
              {"id":"bad-id","parentId":"folder:user","name":"Bad id","kind":"entry","type":"user"},
              {"id":"","name":"Blank id","kind":"entry"}
            ]}
            """.trimIndent(),
        ).memoryTree()
        assertTrue(tree.enabled)
        assertEquals(5, tree.nodes.size)

        val sections = tree.sections()
        assertEquals(listOf("folder:user", "folder:feedback", "orphans"), sections.map { it.id })
        assertEquals("User memory", sections[0].description)
        assertEquals(listOf("pref_1"), sections[0].entries.map { it.id })
        assertEquals("Prefers dark", sections[0].entries[0].name)
        assertEquals("UI preference", sections[0].entries[0].description)
        assertEquals(0, sections[0].entries[0].childrenCount)
        assertTrue(sections[1].entries.isEmpty())
        assertEquals("Other memories", sections[2].title)
        assertEquals(listOf("orphan_1"), sections[2].entries.map { it.id })

        val dark = tree.sections("dark")
        assertEquals(listOf("folder:user"), dark.map { it.id })
        assertEquals(listOf("pref_1"), dark[0].entries.map { it.id })
        assertEquals(listOf("folder:feedback"), tree.sections("feedback").map { it.id })
        val unfiled = tree.sections("unfiled")
        assertEquals(listOf("orphans"), unfiled.map { it.id })
        assertEquals(listOf("orphan_1"), unfiled[0].entries.map { it.id })
        assertTrue(tree.sections("nothing-matches").isEmpty())

        val minimal = json("""{"tree":[{"id":"folder:user","name":"User"}]}""").memoryTree()
        assertFalse(minimal.enabled)
        assertEquals(listOf("folder:user"), minimal.sections().map { it.id })
        assertEquals("User", minimal.sections()[0].title)
        assertTrue(json("null").memoryTree().nodes.isEmpty())
    }

    @Test
    fun marketplaceAndPluginsParseAndResolveInstallSource() {
        val marketplaces = json(
            """
            {"marketplaces":[
              {"id":"official","url":"/srv/project/marketplaces/official","trust":"verified","pluginCount":2,
               "manifest":{"name":"official","title":"Official plugins","description":"Curated plugins"}},
              {"id":"plain","url":"https://market.example/index.json?token=secret","trust":"community","pluginCount":1,
               "manifest":{"name":"Plain"}}
            ]}
            """.trimIndent(),
        ).marketplaces()
        assertEquals("Official plugins", marketplaces[0].displayName)
        assertEquals(HIDDEN_HOST_PATH, marketplaces[0].displayUrl)
        assertEquals("verified", marketplaces[0].trust)
        assertEquals(2, marketplaces[0].pluginCount)
        assertEquals("https://market.example/index.json", marketplaces[1].displayUrl)
        assertEquals("Plain", marketplaces[1].displayName)
        assertEquals("1 plugin", pluginCountLabel(1))
        assertEquals("2 plugins", pluginCountLabel(2))

        val plugins = json(
            """
            {"plugins":[
              {"name":"acme/tidy","title":"Tidy","version":"1.2.0","source":"github:acme/tidy",
               "description":"Formats markup","tags":["formatting","html"],"installSource":"acme/tidy"}
            ]}
            """.trimIndent(),
        ).marketplacePlugins()
        assertEquals(1, plugins.size)
        val plugin = plugins[0]
        assertEquals("Tidy", plugin.displayName)
        assertEquals("1.2.0", plugin.version)
        assertEquals(listOf("formatting", "html"), plugin.tags)
        assertEquals("acme/tidy", marketplacePluginSource(plugin))
        assertEquals("github:acme/tidy", marketplacePluginSource(plugin.copy(installSource = null)))
        assertEquals("acme/tidy", marketplacePluginSource(plugin.copy(installSource = " ", source = null)))
        assertNull(marketplacePluginSource(plugin.copy(installSource = null, source = null, name = "  ")))
    }
}
