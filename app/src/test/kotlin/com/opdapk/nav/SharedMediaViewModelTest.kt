package com.opdapk.nav

import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.network.BytesUploadSource
import com.opdapk.core.network.GatewayException
import com.opdapk.core.network.UploadSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedMediaViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher

    /** Uris whose grant was revoked: opening them fails the way the platform does. */
    private val revoked = mutableSetOf<Uri>()

    /** Upload outcomes by file name; a missing entry succeeds. */
    private val failures = mutableMapOf<String, GatewayException>()
    private val uploaded = mutableListOf<String>()
    private var gate: CompletableDeferred<Unit>? = null

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun uri(number: Int): Uri = Uri.parse("content://media/external/images/media/$number")

    private fun open(uri: Uri): UploadSource {
        if (uri in revoked) throw SecurityException("Permission Denial: reading $uri")
        return BytesUploadSource(byteArrayOf(1, 2, 3), fileName = uri.lastPathSegment!!, mimeType = "image/png")
    }

    private suspend fun upload(source: UploadSource): Result<Asset> {
        gate?.await()
        failures[source.fileName]?.let { return Result.failure(it) }
        uploaded += source.fileName
        return Result.success(Asset(id = "asset-${source.fileName}", kind = AssetKind.IMAGE))
    }

    private fun viewModel(store: ViewModelStore = ViewModelStore()): SharedMediaViewModel =
        ViewModelProvider.create(
            store,
            viewModelFactory { initializer { SharedMediaViewModel(::open, ::upload) } },
        )[SharedMediaViewModel::class]

    @Test
    fun `every shared file is reported, with the reason one failed`() = runTest(mainDispatcher.scheduler) {
        revoked += uri(2)
        failures["3"] = GatewayException(code = "payload_too_large", message = "That file is too large.", httpStatus = 413)
        val vm = viewModel()

        vm.share(listOf(uri(1), uri(2), uri(3), uri(4)))
        advanceUntilIdle()

        assertEquals(listOf("1", "4"), uploaded)
        assertEquals("2 added to Library · 2 failed: That file is too large.", vm.messages.first())
    }

    @Test
    fun `a share whose only file can no longer be read says so`() = runTest(mainDispatcher.scheduler) {
        revoked += uri(1)
        val vm = viewModel()

        vm.share(listOf(uri(1)))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), uploaded)
        assertEquals("That file could not be read.", vm.messages.first())
    }

    @Test
    fun `a share keeps uploading while the screen is recreated and reports to the new one`() =
        runTest(mainDispatcher.scheduler) {
            val store = ViewModelStore()
            gate = CompletableDeferred()
            val first = viewModel(store)
            first.share(listOf(uri(1), uri(2)))
            runCurrent()

            // A rotation: the screen that started the share is gone, the activity's store is not.
            val recreated = viewModel(store)
            gate!!.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("1", "2"), uploaded)
            assertEquals("2 files added to Library", recreated.messages.first())
        }
}
