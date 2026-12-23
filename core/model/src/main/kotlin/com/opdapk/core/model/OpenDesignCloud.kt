package com.opdapk.core.model

/**
 * Open Design's hosted web app. It needs no gateway and no computer: the person signs in with their
 * own Open Design account in a browser tab, so this app never sees that session or its credentials.
 */
const val OPEN_DESIGN_CLOUD_URL: String = "https://open-design.ai/"

/** Where a person signs in to Open Design and creates the workspace API key this app can use. */
const val OPEN_DESIGN_CONSOLE_URL: String = "https://open-design.ai/cloud/dashboard"

/** The name of the connection that needs no gateway, as every screen spells it. */
const val OPEN_DESIGN_CLOUD_NAME: String = "Open Design Cloud"
