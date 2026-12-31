package com.opdapk.core.connect

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TransfersTest {
    private val said = mutableListOf<String?>()
    private fun TestScope.transfers() = Transfers(TestScope(UnconfinedTestDispatcher(testScheduler))) { said += it }

    @Test fun showsHowFarItIsAndWhatCameOfIt() = runTest {
        val transfers = transfers()
        val gate = CompletableDeferred<Unit>()
        transfers.start("a", "Saving") { progress ->
            progress(0.5f)
            gate.await()
            Outcome("Saved.", opens = "x")
        }
        val running = transfers.state.value["a"] as Transfer.Running
        assertEquals("Saving", running.what)
        assertEquals(0.5f, running.share)
        transfers.start("a", "Saving") { error("a second one of the same name must wait for the first") }
        gate.complete(Unit)
        assertEquals("x", (transfers.state.value["a"] as Transfer.Done).outcome.opens)
        assertEquals("the phone may sleep again once nothing runs", listOf("Saving", null), said)
    }

    @Test fun saysWhyItFailed() = runTest {
        val transfers = transfers()
        transfers.start("a", "Saving") { throw ServiceException(Problem.CONFLICT, "It is there already.") }
        transfers.start("b", "Saving") { throw IOException("ENOSPC") }
        assertEquals(Problem.CONFLICT, (transfers.state.value["a"] as Transfer.Failed).problem)
        assertTrue((transfers.state.value["b"] as Transfer.Failed).message.contains("ENOSPC"))
    }

    @Test fun aCancelledOneLeavesNothingBehind() = runTest {
        val transfers = transfers()
        var late: ((Float) -> Unit)? = null
        transfers.start("a", "One") { late = it; awaitCancellation() }
        transfers.start("b", "Two") { awaitCancellation() }
        transfers.forget("a")
        late?.invoke(0.9f)
        assertNull(transfers.state.value["a"])
        transfers.forget("b")
        assertEquals(listOf("One", "2 transfers", "Two", null), said)
    }
}
