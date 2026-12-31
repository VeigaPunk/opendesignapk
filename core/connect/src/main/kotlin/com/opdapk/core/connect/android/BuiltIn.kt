package com.opdapk.core.connect.android

import com.opdapk.core.connect.AppClient
import com.opdapk.core.connect.BuildConfig
import com.opdapk.core.connect.Registration

/** The app registrations this build came with, from `connect.properties`; none in a fresh clone. */
fun builtInClients(): Map<Registration, AppClient> = mapOf(
    Registration.GOOGLE to AppClient(BuildConfig.GOOGLE_ID, BuildConfig.GOOGLE_SECRET),
    Registration.X to AppClient(BuildConfig.X_ID),
).filterValues { it.id.isNotEmpty() }
