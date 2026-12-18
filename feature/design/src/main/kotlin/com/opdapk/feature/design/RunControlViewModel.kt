package com.opdapk.feature.design

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The reason codes the daemon's feedback route accepts, per rating, with plain labels. */
internal val FEEDBACK_REASONS: Map<String, List<Pair<String, String>>> = mapOf(
    "positive" to listOf(
        "matched_request" to "Matched the request",
        "strong_visual" to "Strong visuals",
        "useful_structure" to "Useful structure",
        "easy_to_continue" to "Easy to continue",
        "followed_design_system" to "Followed the design system",
        "other" to "Other",
    ),
    "negative" to listOf(
        "missed_request" to "Missed the request",
        "weak_visual" to "Weak visuals",
        "could_not_run" to "Could not run",
        "too_slow" to "Too slow",
        "incomplete_output" to "Incomplete output",
        "hard_to_use" to "Hard to use",
        "missed_design_system" to "Missed the design system",
        "other" to "Other",
    ),
)

internal const val MAX_FEEDBACK_REASON_CHARS = 2000

internal fun feedbackReasons(rating: String): List<Pair<String, String>> =
    FEEDBACK_REASONS[rating].orEmpty()

/**
 * The exact body `POST /runs/{id}/feedback` accepts. Identity fields (`projectId`, `conversationId`,
 * `assistantMessageId`) are never included: the daemon derives the run's scope from the run itself
 * and rejects any request that carries them.
 */
internal fun buildFeedbackBody(
    rating: String,
    reasonCodes: Collection<String>,
    customReason: String,
): JsonObject {
    val allowed = feedbackReasons(rating).map { it.first }.toSet()
    val codes = reasonCodes.filter { it in allowed }.distinct()
    val custom = customReason.trim().take(MAX_FEEDBACK_REASON_CHARS)
    return buildJsonObject {
        put("rating", rating)
        if (codes.isNotEmpty()) {
            put("reasonCodes", JsonArray(codes.map { JsonPrimitive(it) }))
        }
        put("hasCustomReason", custom.isNotEmpty())
        if (custom.isNotEmpty()) put("customReason", custom)
    }
}

/** Why a steer request was refused with 409. */
internal enum class SteerRefusal { UNSUPPORTED, CLOSED }

/**
 * Classifies a 409 from the steer route. The daemon distinguishes an agent runtime that can never
 * take mid-turn input ([SteerRefusal.UNSUPPORTED]) from a run whose input has already closed
 * ([SteerRefusal.CLOSED]); the gateway may pass either the daemon code or a `conflict` envelope
 * whose detail names the refusal, so both shapes are read.
 */
internal fun steerRefusal(error: Throwable): SteerRefusal? {
    val gateway = error as? GatewayException ?: return null
    if (gateway.httpStatus != 409 && gateway.code != ErrorCodes.CONFLICT) return null
    val haystack = buildString {
        append(gateway.code).append(' ')
        append(gateway.message).append(' ')
        gateway.detail?.let { append(it.toString()) }
    }.uppercase()
    return when {
        "RUN_STEERING_CLOSED" in haystack ||
            "RUN_TERMINAL" in haystack ||
            "STDIN_CLOSED" in haystack -> SteerRefusal.CLOSED

        "RUN_STEERING_UNSUPPORTED" in haystack ||
            "RUNTIME_UNSUPPORTED" in haystack ||
            "UNSUPPORTED" in haystack -> SteerRefusal.UNSUPPORTED

        else -> SteerRefusal.CLOSED
    }
}

internal data class RunFeedbackState(
    val rating: String? = null,
    val selectedReasons: Set<String> = emptySet(),
    val customReason: String = "",
    val sending: Boolean = false,
    val sent: Boolean = false,
    val error: String? = null,
)

/** One feedback submission per run: rating, allowed reason chips and an optional custom reason. */
internal class RunFeedbackViewModel(
    private val runId: String,
    private val api: () -> DesignRunApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(RunFeedbackState())
    val state: StateFlow<RunFeedbackState> = _state.asStateFlow()

    fun setRating(rating: String) {
        if (rating !in FEEDBACK_REASONS) return
        _state.update { current ->
            if (current.rating == rating) {
                current
            } else {
                current.copy(rating = rating, selectedReasons = emptySet(), sent = false, error = null)
            }
        }
    }

    fun toggleReason(code: String) {
        val current = _state.value
        val rating = current.rating ?: return
        if (feedbackReasons(rating).none { it.first == code }) return
        val next = if (code in current.selectedReasons) current.selectedReasons - code else current.selectedReasons + code
        _state.update { it.copy(selectedReasons = next, sent = false, error = null) }
    }

    fun setCustomReason(text: String) {
        _state.update {
            it.copy(customReason = text.take(MAX_FEEDBACK_REASON_CHARS), sent = false, error = null)
        }
    }

    fun submit() {
        val current = _state.value
        val rating = current.rating ?: return
        if (current.sending || current.sent) return
        val client = api()
        if (client == null) {
            _state.update { it.copy(error = "This phone is not paired with a gateway.") }
            return
        }
        val body = buildFeedbackBody(rating, current.selectedReasons, current.customReason)
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                client.feedback(runId, body)
                _state.update { it.copy(sending = false, sent = true, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(sending = false, error = describe(e)) }
            }
        }
    }
}

internal data class RunSteerState(
    val sending: Boolean = false,
    val delivered: Boolean = false,
    val deliveredMessageId: String? = null,
    /** The runtime cannot take mid-turn input; the steer control should disappear. */
    val unsupported: Boolean = false,
    /** The run's input already closed; the caller can offer a new message in the conversation. */
    val closed: Boolean = false,
    val error: String? = null,
)

/** Sends one mid-run instruction and classifies a 409 refusal without retrying it. */
internal class RunSteerViewModel(
    private val runId: String,
    private val api: () -> DesignRunApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(RunSteerState())
    val state: StateFlow<RunSteerState> = _state.asStateFlow()

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val current = _state.value
        if (current.sending || current.unsupported || current.closed) return
        val client = api()
        if (client == null) {
            _state.update { it.copy(error = "This phone is not paired with a gateway.") }
            return
        }
        _state.update {
            it.copy(sending = true, delivered = false, deliveredMessageId = null, error = null)
        }
        viewModelScope.launch {
            try {
                val answer = client.steer(runId, buildJsonObject { put("text", trimmed) })
                _state.update {
                    it.copy(
                        sending = false,
                        delivered = true,
                        deliveredMessageId = answer.string("messageId"),
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                when (steerRefusal(e)) {
                    SteerRefusal.UNSUPPORTED -> _state.update {
                        it.copy(sending = false, unsupported = true, error = null)
                    }

                    SteerRefusal.CLOSED -> _state.update {
                        it.copy(sending = false, closed = true, error = null)
                    }

                    null -> _state.update { it.copy(sending = false, error = describe(e)) }
                }
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun clearDelivered() {
        _state.update { it.copy(delivered = false, deliveredMessageId = null) }
    }
}

internal data class RunCritiqueInterruptState(
    val busy: Boolean = false,
    val done: Boolean = false,
    val error: String? = null,
)

/** Interrupts the in-process critique run for one project behind an explicit confirmation. */
internal class RunCritiqueInterruptViewModel(
    private val projectId: String,
    private val runId: String,
    private val api: () -> DesignRunApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(RunCritiqueInterruptState())
    val state: StateFlow<RunCritiqueInterruptState> = _state.asStateFlow()

    fun interrupt() {
        val current = _state.value
        if (current.busy || current.done) return
        val client = api()
        if (client == null) {
            _state.update { it.copy(error = "This phone is not paired with a gateway.") }
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                client.interruptCritique(projectId, runId)
                _state.update { it.copy(busy = false, done = true, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busy = false, error = describe(e)) }
            }
        }
    }
}

internal const val RUN_NOTICES_POLL_MS = 20_000L
internal const val RUN_NOTICES_MAX = 20

internal data class RunNoticesState(
    val notices: List<OdRunNotice> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val cursor: Long = 0L,
    val epoch: String? = null,
    val loaded: Boolean = false,
)

/**
 * The daemon's in-memory run notice feed. Each refresh asks with `after=<cursor>`; the cursor
 * advances to the answer's `latestSeq`, so a notice is not replayed twice. When the daemon's epoch
 * changes (a restart), the accumulated list is dropped and the cursor jumps to `latestSeq` without
 * replaying pre-restart notices.
 */
internal class RunNoticesViewModel(
    private val api: () -> DesignRunApi?,
) : ViewModel() {

    private val _state = MutableStateFlow(RunNoticesState())
    val state: StateFlow<RunNoticesState> = _state.asStateFlow()

    fun refresh() {
        if (_state.value.loading) return
        val client = api() ?: return
        val after = _state.value.cursor
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val answer = client.notices(after).runNotices()
                _state.update { state ->
                    if (state.epoch != null && answer.hasRealEpoch && answer.epoch != state.epoch) {
                        state.copy(
                            notices = emptyList(),
                            cursor = answer.latestSeq.coerceAtLeast(0L),
                            epoch = answer.epoch,
                            loading = false,
                            error = null,
                            loaded = true,
                        )
                    } else {
                        val merged = (state.notices + answer.notices)
                            .distinctBy { it.seq to it.runId }
                            .sortedBy { it.seq }
                            .takeLast(RUN_NOTICES_MAX)
                        val nextCursor = maxOf(
                            state.cursor,
                            answer.latestSeq,
                            merged.maxOfOrNull { it.seq } ?: 0L,
                        )
                        state.copy(
                            notices = merged,
                            cursor = nextCursor,
                            epoch = answer.epoch.takeIf { answer.hasRealEpoch } ?: state.epoch,
                            loading = false,
                            error = null,
                            loaded = true,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = describe(e), loaded = true) }
            }
        }
    }

    /** Hides the shown notices locally; the cursor stays where it was so new ones still arrive. */
    fun clear() {
        _state.update { it.copy(notices = emptyList()) }
    }
}
