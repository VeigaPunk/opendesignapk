package com.opdapk.feature.design

import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.parseObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Installing and removing a plugin: one install per request, sources checked, answers read. */
@OptIn(ExperimentalCoroutinesApi::class)
class PluginInstallViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    @Test
    fun aSecondInstallWhileOneIsStreamingSendsNothing() = runTest(dispatcher) {
        val sent = mutableListOf<String>()
        val frames = Channel<OdEvent>(Channel.UNLIMITED)
        val viewModel = PluginInstallViewModel {
            PluginInstallApi { source ->
                sent += source
                frames.consumeAsFlow()
            }
        }

        viewModel.install(" github:acme/kit ")
        advanceUntilIdle()
        viewModel.install("github:acme/kit")
        frames.trySend(OdEvent(event = "progress", data = """{"kind":"progress","message":"Fetching"}"""))
        advanceUntilIdle()
        assertEquals(listOf("github:acme/kit"), sent)
        assertTrue(viewModel.state.value.installing)
        assertEquals("Fetching", viewModel.state.value.progress)

        frames.trySend(OdEvent(event = "success", data = """{"kind":"success","plugin":{"id":"kit"}}"""))
        advanceUntilIdle()
        assertFalse(viewModel.state.value.installing)
        assertEquals("kit", viewModel.state.value.installedId)
        viewModel.installedShown()
        assertNull(viewModel.state.value.installedId)
    }

    @Test
    fun aNetworkShareShapedFolderIsRefusedBeforeAnythingIsSent() = runTest(dispatcher) {
        val sent = mutableListOf<String>()
        val viewModel = PluginInstallViewModel {
            PluginInstallApi { source ->
                sent += source
                flowOf()
            }
        }

        viewModel.install("//fileserver/share/plugin")
        advanceUntilIdle()
        viewModel.install("./plugins\\kit")
        advanceUntilIdle()

        assertTrue(sent.isEmpty())
        assertTrue(viewModel.state.value.error.orEmpty().contains("no leading //"))
    }

    @Test
    fun stoppingTheWaitLetsAnotherInstallStart() = runTest(dispatcher) {
        var calls = 0
        val viewModel = PluginInstallViewModel {
            PluginInstallApi {
                calls++
                Channel<OdEvent>().consumeAsFlow()
            }
        }

        viewModel.install("kit")
        advanceUntilIdle()
        viewModel.stopWaiting()
        advanceUntilIdle()
        assertFalse(viewModel.state.value.installing)

        viewModel.install("kit")
        advanceUntilIdle()
        assertEquals(2, calls)
    }

    @Test
    fun onlyFolderSourcesGetTheFolderShapeCheck() {
        assertNull(pluginSourceProblem("/srv/plugins/kit"))
        assertNull(pluginSourceProblem("./kit"))
        assertNull(pluginSourceProblem("~/plugins/kit"))
        assertNull(pluginSourceProblem("github:acme/kit"))
        assertNull(pluginSourceProblem("https://example.com/kit.tgz"))
        assertNull(pluginSourceProblem("open-design/kit"))
        assertTrue(pluginSourceProblem("//fileserver/share") != null)
        assertTrue(pluginSourceProblem("/srv\\kit") != null)
        assertTrue(pluginSourceProblem("~/kit\u0000") != null)
    }

    @Test
    fun anUninstallTheServiceCouldNotFinishIsNotReportedAsDone() {
        assertEquals(
            "Kit was not fully removed. The folder is still in use.",
            pluginUninstallMessage("Kit", parseObject("""{"ok":false,"removedFolder":true,"warning":"The folder is still in use."}""")),
        )
        assertEquals("Kit was uninstalled.", pluginUninstallMessage("Kit", parseObject("""{"ok":true}""")))
    }
}
