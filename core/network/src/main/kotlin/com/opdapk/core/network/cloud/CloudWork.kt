package com.opdapk.core.network.cloud

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the phone's own generations look like from outside: how many are unfinished for each key, and
 * which keys are saved. Keys are named by [keyFingerprint] only.
 */
interface CloudWork {
    /** Unfinished generations by the fingerprint of the key they started with. Empty before [load]. */
    val unfinished: StateFlow<Map<String, Int>>

    /** Reads the stored jobs, so [unfinished] is known after a start of the app. */
    suspend fun load()

    /**
     * Says who may finish what. A job belongs to the key it started with while that key is in [saved];
     * the [active] key looks after jobs whose key is gone.
     */
    fun setAccounts(saved: Set<String>, active: String?)

    /** No generations at all, for a build or a test without the cloud store. */
    object None : CloudWork {
        override val unfinished: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap<String, Int>()).asStateFlow()
        override suspend fun load() = Unit
        override fun setAccounts(saved: Set<String>, active: String?) = Unit
    }
}
