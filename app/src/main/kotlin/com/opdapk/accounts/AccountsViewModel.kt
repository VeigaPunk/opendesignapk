package com.opdapk.accounts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.data.pairing.SavedConnections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** One saved connection as the account lists show it. It has no field a secret could be in. */
data class AccountRow(
    val id: String,
    val name: String,
    /** The gateway's address, or the service an Open Design key belongs to. */
    val detail: String,
    val isCloud: Boolean,
    val active: Boolean,
    /** Generations this phone still waits for under this key. */
    val running: Int = 0,
)

internal fun accountRows(saved: SavedConnections, running: Map<String, Int>): List<AccountRow> = saved.items.map {
    AccountRow(
        id = it.id,
        name = it.name,
        detail = if (it.isCloud) "Works without a gateway" else it.pairing.endpoint.displayName,
        isCloud = it.isCloud,
        active = it.id == saved.activeId,
        running = running[it.keyFingerprint] ?: 0,
    )
}

/** How removing an account ended, so the caller knows where to go next. */
sealed interface RemoveOutcome {
    /** An account that was not in use is gone; nothing else changed. */
    data object Removed : RemoveOutcome

    /** The one in use is gone and [name] took over. */
    data class SwitchedTo(val name: String) : RemoveOutcome

    /** It was the last one. */
    data object NoneLeft : RemoveOutcome

    data class Failed(val message: String) : RemoveOutcome
}

/** The saved accounts for Settings and for the switcher in the frame, over the one process-wide repository. */
class AccountsViewModel(private val gateway: GatewayRepository) : ViewModel() {

    val accounts: StateFlow<List<AccountRow>> = combine(gateway.saved, gateway.running, ::accountRows)
        .stateIn(viewModelScope, SharingStarted.Eagerly, accountRows(gateway.saved.value, gateway.running.value))

    /**
     * Uses account [id] and returns its name, or null when nothing changed: it was in use already, or
     * it could not be opened, which the repository then announces itself.
     */
    suspend fun switchTo(id: String): String? {
        if (id == gateway.saved.value.activeId) return null
        return if (gateway.switchTo(id)) gateway.saved.value.active?.name else null
    }

    /** Renames account [id]; blank gives the default name back. Returns what went wrong, or null. */
    suspend fun rename(id: String, name: String): String? = try {
        gateway.rename(id, name).exceptionOrNull()?.let { it.message ?: NOT_RENAMED }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        NOT_RENAMED
    }

    /** Forgets account [id] on this phone. It needs no network. */
    suspend fun remove(id: String): RemoveOutcome = try {
        val wasActive = gateway.saved.value.activeId == id
        gateway.remove(id)
        val next = gateway.saved.value.active
        when {
            next == null -> RemoveOutcome.NoneLeft
            wasActive -> RemoveOutcome.SwitchedTo(next.name)
            else -> RemoveOutcome.Removed
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RemoveOutcome.Failed("The account could not be removed from this phone.")
    }

    private companion object {
        const val NOT_RENAMED = "The new name could not be saved."
    }
}

/** What removing [row] does, and what stays. [next] is the account that takes over, if any does. */
internal fun removalText(row: AccountRow, next: AccountRow?): String = buildString {
    if (row.isCloud) {
        append("The key is deleted from this phone. It still works elsewhere until you delete it in the Cloud Console. ")
        append("Files and jobs you made with it stay on this phone.")
    } else {
        append("The device token is deleted from this phone. Your files stay on the gateway, and you can pair again with a new code.")
    }
    if (row.running > 0) {
        append(if (row.running == 1) " A generation is" else " ${row.running} generations are")
        append(" still running with this key. Open Design finishes and charges that work, but the result may not reach this phone.")
    }
    if (row.active && next != null) append(" The app then uses “${next.name}”.")
}
