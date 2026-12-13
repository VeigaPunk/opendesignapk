package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The deploy call, narrowed so the state holder can be tested with a fake. */
internal fun interface ProjectDeployApi {
    suspend fun deploy(projectId: String, fileName: String): JsonElement
}

internal fun GatewayApi.asProjectDeployApi(): ProjectDeployApi = ProjectDeployApi { projectId, fileName ->
    odPost(OdPaths.projectDeploy(projectId), JsonObject(mapOf("fileName" to JsonPrimitive(fileName))))
}

internal data class DeployState(
    val deploying: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

/**
 * Publishes [projectId] to its deployment provider. A deploy is public and cannot be undone here, so
 * it lives outside the screen: a rotation while it is on its way keeps "Deploying…" on screen and
 * the buttons off, instead of offering the same deploy again with no sign the first one went out.
 */
internal class DeployViewModel(
    private val projectId: String,
    private val api: () -> ProjectDeployApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(DeployState())
    val state: StateFlow<DeployState> = _state.asStateFlow()

    fun deploy(fileName: String) {
        if (_state.value.deploying) return
        val client = api()
        if (client == null) {
            _state.value = DeployState(error = "This phone is not paired with a gateway.")
            return
        }
        _state.value = DeployState(deploying = true)
        viewModelScope.launch {
            _state.value = try {
                val answer = client.deploy(projectId, fileName)
                DeployState(
                    message = (answer as? JsonObject)?.string("message")?.takeIf { it.isNotBlank() }
                        ?: "Deployment started. Its address appears here when it finishes.",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DeployState(error = describe(e))
            }
        }
    }
}
