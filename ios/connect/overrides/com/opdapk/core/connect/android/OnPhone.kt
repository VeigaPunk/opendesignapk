package com.opdapk.core.connect.android

import android.content.Context
import com.opdapk.core.connect.AppClient
import com.opdapk.core.connect.GhTool
import com.opdapk.core.connect.Registration
import opd.phone.Awake

/** The iPhone apps come without registrations; people bring their own. */
fun builtInClients(): Map<Registration, AppClient> = emptyMap()

/** iOS lets no app start a program, so GitHub's tool stays out and a token does its work. */
object GhCli {
    fun find(@Suppress("UNUSED_PARAMETER") context: Context): GhTool? = null
}

/** Keeps the screen on while something is sent, and the app going for the half minute iOS allows after the person left. */
object TransferService {
    private val awake = Awake { }

    fun show(@Suppress("UNUSED_PARAMETER") context: Context, what: String?) = if (what != null) awake.start() else awake.stop()
}
