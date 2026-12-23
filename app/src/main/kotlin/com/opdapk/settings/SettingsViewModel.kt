package com.opdapk.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.Device
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The paired-device list as the settings surface needs it. */
sealed interface DevicesUiState {
    data object Loading : DevicesUiState
    data class Loaded(val devices: List<Device>) : DevicesUiState
    /** [needsPairing] means nothing broke: there is no gateway to ask yet. */
    data class Failed(val message: String, val needsPairing: Boolean = false) : DevicesUiState
}

/** How a revoke ended, so the screen knows whether to route this phone back to pairing. */
sealed interface RevokeOutcome {
    /**
     * The gateway revoked the device. When it was [thisPhone], the local pairing is already gone;
     * [localProblem] says why it could not be, if it could not.
     */
    data class Revoked(val thisPhone: Boolean, val localProblem: String? = null) : RevokeOutcome

    data class Failed(val message: String) : RevokeOutcome

    /** Another revoke was still running; nothing was sent. */
    data object Busy : RevokeOutcome
}

/**
 * Holds the paired-device list for the settings and devices screens. It keeps no Android context:
 * the process-wide [GatewayRepository] owns every client and token, so this survives rotation and
 * never leaks an Activity.
 */
class SettingsViewModel(private val gateway: GatewayRepository) : ViewModel() {

    private val _devices = MutableStateFlow<DevicesUiState>(DevicesUiState.Loading)
    val devices: StateFlow<DevicesUiState> = _devices.asStateFlow()

    /** True while a revoke is in flight; the row actions wait for it instead of firing twice. */
    private val _revoking = MutableStateFlow(false)
    val revoking: StateFlow<Boolean> = _revoking.asStateFlow()

    private var loadJob: Job? = null

    /**
     * Loads the device list from the gateway. A call while a load is already running is ignored. An
     * explicit [force] refresh keeps the current list on screen until the new one arrives, so the
     * list does not flash back to skeletons on every re-entry. Without a pairing there is no API,
     * and the failure message says why instead of showing an empty list.
     *
     * A screen restored after the process was killed composes before the stored pairing has been
     * read, so the load waits for it instead of calling a paired phone unpaired.
     */
    fun load(force: Boolean = false) {
        if (loadJob?.isActive == true) return
        if (!force && _devices.value is DevicesUiState.Loaded) return
        loadJob = viewModelScope.launch {
            gateway.state.first { it.loaded || it.pairing != null }
            val api = gateway.api
            if (api == null) {
                _devices.value = DevicesUiState.Failed("Pair a gateway to see its devices.", needsPairing = true)
                return@launch
            }
            if (gateway.state.value.isCloud) {
                _devices.value = DevicesUiState.Failed(
                    "This phone uses Open Design Cloud. Paired devices belong to a gateway.",
                    needsPairing = true,
                )
                return@launch
            }
            if (_devices.value !is DevicesUiState.Loaded) _devices.value = DevicesUiState.Loading
            _devices.value = try {
                DevicesUiState.Loaded(api.devices().items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DevicesUiState.Failed(
                    e.message?.takeIf { it.isNotBlank() } ?: "The device list could not be loaded.",
                )
            }
        }
    }

    /** Refreshes even when a previous list is already loaded. */
    fun refresh() {
        load(force = true)
    }

    /**
     * Revokes [id] on the gateway and drops it from the loaded list on success. Revoking this phone
     * also forgets its now dead token. One revoke runs at a time: a second tap while the first is in
     * flight sends nothing, so it cannot come back as a "not found" for a device already gone. The
     * failure keeps the gateway's message so the screen can show exactly what the user is up against.
     */
    suspend fun revoke(id: String): RevokeOutcome {
        val api = gateway.api ?: return RevokeOutcome.Failed("Pair a gateway before removing a device.")
        val connectionId = gateway.state.value.connectionId
        if (!_revoking.compareAndSet(expect = false, update = true)) return RevokeOutcome.Busy
        try {
            val device = (_devices.value as? DevicesUiState.Loaded)?.devices?.firstOrNull { it.id == id }
            val thisPhone = isCurrentDevice(device ?: Device(id = id), gateway.state.value.pairing?.deviceId)
            try {
                api.revokeDevice(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return RevokeOutcome.Failed(
                    e.message?.takeIf { it.isNotBlank() } ?: "That device could not be revoked.",
                )
            }
            _devices.update { state ->
                if (state is DevicesUiState.Loaded) {
                    DevicesUiState.Loaded(state.devices.filterNot { it.id == id })
                } else {
                    state
                }
            }
            if (!thisPhone) return RevokeOutcome.Revoked(thisPhone = false)
            return when (val forgotten = forget(connectionId).exceptionOrNull()) {
                null -> RevokeOutcome.Revoked(thisPhone = true)
                else -> RevokeOutcome.Revoked(
                    thisPhone = true,
                    localProblem = forgotten.message?.takeIf { it.isNotBlank() }
                        ?: "This phone's saved pairing could not be removed.",
                )
            }
        } finally {
            _revoking.value = false
        }
    }

    /**
     * Forgets the gateway on this phone: the stored pairing and its token. It never needs the
     * gateway, so it works the same when the gateway cannot be reached. [connectionId] is the saved
     * connection it belongs to; without one it is the connection in use.
     */
    suspend fun forget(connectionId: String? = null): Result<Unit> = try {
        if (connectionId == null) gateway.unpair() else gateway.remove(connectionId)
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** A device's display name, with the same fallback for an empty gateway label. */
internal fun deviceDisplayName(device: Device): String =
    device.name.trim().takeIf { it.isNotEmpty() } ?: "Unnamed device"

/**
 * True when [device] is the phone running this app. The gateway's `current` flag is authoritative
 * when it is present; the stored pairing's device id covers an older gateway that omits the flag.
 */
internal fun isCurrentDevice(device: Device, pairedDeviceId: String?): Boolean =
    device.current == true || (!pairedDeviceId.isNullOrBlank() && device.id == pairedDeviceId)

/**
 * The daily paid allowance as one honest line: `28 of 40 left today` with a cap, `12 used today`
 * without one. A zero cap stays visible (`0 of 0 left today`) instead of pretending there is none.
 */
internal fun formatDailyAllowance(budget: BudgetStatus): String {
    val cap = budget.paidPerDay?.coerceAtLeast(0) ?: return "${budget.usedToday.coerceAtLeast(0)} used today"
    return "${(budget.remaining ?: 0).coerceAtMost(cap)} of $cap left today"
}

/** The paired-devices row's supporting line; null means the count is not known yet. */
internal fun pairedDevicesSubtitle(count: Int?): String = when {
    count == null -> "Manage who can reach this gateway"
    count == 0 -> "No paired devices"
    count == 1 -> "1 device can reach this gateway"
    else -> "$count devices can reach this gateway"
}
