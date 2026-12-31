package com.opdapk.core.connect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.opdapk.core.connect.Phone
import com.opdapk.core.connect.android.AndroidPhone

/** The phone, for a sign-in and for links, seen from the screen that asks. */
@Composable
fun rememberPhone(): Phone {
    val context = LocalContext.current
    return remember(context) { AndroidPhone(context) }
}
