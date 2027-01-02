package com.opdapk.feature.design

import com.opdapk.core.model.parseObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a run sends to the design service, with and without a plugin. */
class PluginRunTest {

    private val afgPost = OdPluginInfo(
        parseObject(
            """
            {"id":"community-afg-post","title":"AFG Post","capabilitiesGranted":["prompt:inject"],
             "manifest":{"od":{"capabilities":["prompt:inject","fs:read","fs:write","bash","network","mcp"],
             "pipeline":{"stages":[{"id":"check","atoms":["file-read"]}]}}}}
            """.trimIndent(),
        ),
    )

    @Test
    fun aPluginRunNamesThePluginAndAllowsWhatItAsksFor() {
        val body = runBody(
            projectId = "p1",
            message = " Post it ",
            agentId = "claude",
            conversationId = "c1",
            designSystemId = "ds",
            skillId = "sk",
            plugin = afgPost,
        )

        assertEquals(
            parseObject(
                """
                {"projectId":"p1","message":"Post it","agentId":"claude","conversationId":"c1",
                 "pluginId":"community-afg-post",
                 "grantCaps":["bash","fs:read","fs:write","mcp","network","pipeline:*","prompt:inject"]}
                """.trimIndent(),
            ),
            body,
        )
    }

    @Test
    fun aRunWithoutAPluginSendsOnlyTheChosenFields() {
        assertEquals(
            parseObject("""{"projectId":"p1","message":"Hi","agentId":"claude","model":"opus","skillId":"sk"}"""),
            runBody(projectId = "p1", message = "Hi", agentId = "claude", modelId = "opus", skillId = "sk"),
        )
        assertEquals(
            parseObject("""{"projectId":"p1","message":"Hi","agentId":"claude"}"""),
            runBody(projectId = "p1", message = "Hi", agentId = "claude", modelId = " "),
        )
    }

    @Test
    fun aPluginWithoutAPipelineOrAccessAsksForThePromptOnly() {
        assertEquals(listOf("prompt:inject"), OdPluginInfo(parseObject("""{"id":"kit"}""")).accessForRun())
        assertEquals(
            listOf("prompt:inject"),
            OdPluginInfo(parseObject("""{"id":"kit","manifest":{"od":{"pipeline":{"stages":[]}}}}""")).accessForRun(),
        )
    }

    @Test
    fun accessThatReachesOutsideThePluginIsSpelledOut() {
        val shown = afgPost.accessForRun().mapNotNull(::accessLabel)
        assertEquals(5, shown.size)
        assertTrue(shown.contains("Use the internet"))
        // A value this app does not know stays visible, so nothing is allowed unseen.
        assertEquals("connector:slack", accessLabel("connector:slack"))
    }

    @Test
    fun onlyThePostPluginHasASourceAndAStartingMessage() {
        assertEquals(PostPlugin.SOURCE, knownPluginSource(PostPlugin.ID))
        assertNull(pluginSourceProblem(PostPlugin.SOURCE))
        assertNull(knownPluginSource("someone-elses"))
        assertEquals("", startingMessage(null))
        assertEquals("", startingMessage("someone-elses"))
    }
}
