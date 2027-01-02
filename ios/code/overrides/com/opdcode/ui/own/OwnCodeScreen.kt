package com.opdcode.ui.own

import androidx.compose.runtime.Composable

/** Only Android can do this; see OwnCode. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun OwnCodeRow(onOpen: () -> Unit) = Unit

@Composable
fun UpdateBar() = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
fun OwnCodeScreen(onBack: () -> Unit, onConnect: () -> Unit, onOpen: (String) -> Unit) = Unit
