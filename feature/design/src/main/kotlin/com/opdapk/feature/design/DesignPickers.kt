package com.opdapk.feature.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController

/**
 * A picker hands its choice back to the screen that opened it: the id is written into the opener's
 * saved state and the picker pops itself. The opener reads it with [PickedIdEffect], which clears
 * the value so a rotation or a later visit cannot replay an old choice.
 */
internal fun deliverPick(nav: NavHostController, key: String, value: String) {
    nav.previousBackStackEntry?.savedStateHandle?.set(key, value)
    nav.popBackStack()
}

/** Runs [onPicked] once for every id a picker delivered under [key]. */
@Composable
internal fun PickedIdEffect(
    nav: NavHostController,
    key: String,
    onPicked: (String) -> Unit,
) {
    val entry = nav.currentBackStackEntry ?: return
    val handle = entry.savedStateHandle
    val picked by handle.getStateFlow<String?>(key, null).collectAsStateWithLifecycle()
    LaunchedEffect(picked) {
        val value = picked ?: return@LaunchedEffect
        handle.remove<String>(key)
        onPicked(value)
    }
}
