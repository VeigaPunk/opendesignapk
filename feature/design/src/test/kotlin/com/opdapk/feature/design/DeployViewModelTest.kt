package com.opdapk.feature.design

import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A public deploy goes out once per confirmation, and its outcome is what the gateway said. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeployViewModelTest {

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
    fun aSecondConfirmationWhileTheDeployIsOnItsWaySendsNothing() = runTest(dispatcher) {
        val calls = mutableListOf<String>()
        val answer = CompletableDeferred<JsonElement>()
        val viewModel = DeployViewModel("p1") {
            ProjectDeployApi { projectId, fileName ->
                calls += "$projectId/$fileName"
                answer.await()
            }
        }

        viewModel.deploy("index.html")
        advanceUntilIdle()
        viewModel.deploy("index.html")
        answer.complete(parseObject("""{"message":"Queued on the provider."}"""))
        advanceUntilIdle()

        assertEquals(listOf("p1/index.html"), calls)
        assertFalse(viewModel.state.value.deploying)
        assertEquals("Queued on the provider.", viewModel.state.value.message)
    }

    @Test
    fun aRefusedDeployIsAnErrorNotAStartedMessage() = runTest(dispatcher) {
        val viewModel = DeployViewModel("p1") {
            ProjectDeployApi { _, _ -> throw GatewayException("upstream_error", "The provider token is missing.") }
        }

        viewModel.deploy("index.html")
        advanceUntilIdle()

        assertNull(viewModel.state.value.message)
        assertEquals("The provider token is missing.", viewModel.state.value.error)
        assertFalse(viewModel.state.value.deploying)
    }
}
