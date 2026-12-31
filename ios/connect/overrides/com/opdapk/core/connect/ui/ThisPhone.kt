package com.opdapk.core.connect.ui

import androidx.compose.runtime.Composable
import com.opdapk.core.connect.Phone
import opd.phone.Awake
import opd.phone.Browser
import opd.phone.onMain
import platform.UIKit.UIPasteboard

private object ThisPhone : Phone {
    private val awake = Awake { }

    /** A page inside the app: iOS would stop an app behind another one, and with it the address the page has to come back to. */
    override fun open(page: String): Boolean = Browser.open(page)

    override fun copy(text: String) {
        UIPasteboard.generalPasteboard.string = text
    }

    override fun comeBack() = onMain { Browser.close() }

    override fun stayAwake(on: Boolean) = if (on) awake.start() else awake.stop()
}

/** The phone, for a sign-in and for links. */
@Composable
fun rememberPhone(): Phone = ThisPhone
