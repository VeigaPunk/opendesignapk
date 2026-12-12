package com.opdapk.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.model.Device
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The paired-device list as the settings surface needs it. */
sealed interface DevicesUiState {
    data object Loading : DevicesUiState
    data class Loaded(val devices: List<Device>) : DevicesUiState
    data class Failed(val message: String) : DevicesUiState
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
     */
    fun load(force: Boolean = false) {
        if (loadJob?.isActive == true) return
        if (!force && _devices.value is DevicesUiState.Loaded) return
        val api = gateway.api
        if (api == null) {
            _devices.value = DevicesUiState.Failed("Pair a gateway to see its devices.")
            return
        }
        loadJob = viewModelScope.launch {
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
     * Revokes [id] on the gateway and drops it from the loaded list on success. The failure keeps the
     * gateway's message so the screen can show exactly what the user is up against.
     */
    suspend fun revoke(id: String): Result<Unit> {
        val api = gateway.api
            ?: return Result.failure(IllegalStateException("Pair a gateway before removing a device."))
        _revoking.value = true
        return try {
            api.revokeDevice(id)
            _devices.update { state ->
                if (state is DevicesUiState.Loaded) {
                    DevicesUiState.Loaded(state.devices.filterNot { it.id == id })
                } else {
                    state
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            _revoking.value = false
        }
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
 * The daily paid allowance as one honest line: `12 of 40 used today` with a cap, `12 used today`
 * without one. A zero cap stays visible (`0 of 0 used today`) instead of pretending there is none.
 */
internal fun formatDailyAllowance(usedToday: Int, paidPerDay: Int?): String {
    val used = usedToday.coerceAtLeast(0)
    return if (paidPerDay == null) {
        "$used used today"
    } else {
        "$used of ${paidPerDay.coerceAtLeast(0)} used today"
    }
}

/** The paired-devices row's supporting line; null means the count is not known yet. */
internal fun pairedDevicesSubtitle(count: Int?): String = when {
    count == null -> "Manage who can reach this gateway"
    count == 0 -> "No paired devices"
    count == 1 -> "1 device can reach this gateway"
    else -> "$count devices can reach this gateway"
}
