package com.opdapk.core.model

/**
 * Open Design's hosted web app. It needs no gateway and no computer: the person signs in with their
 * own Open Design account in a browser tab, so this app never sees that session or its credentials.
 */
const val OPEN_DESIGN_CLOUD_URL: String = "https://open-design.ai/"

/** Where a person signs in to Open Design and creates the workspace API key this app can use. */
const val OPEN_DESIGN_CONSOLE_URL: String = "https://open-design.ai/cloud/dashboard"

/**
 * Where a person without an Open Design account can create one. This is the referral link of this app's
 * maker, so every screen that offers it says so beside it.
 */
const val OPEN_DESIGN_SIGN_UP_URL: String =
    "https://go.open-design.ai/?utm_source=affiliate&utm_medium=creator&utm_campaign=affiliate_evergreen" +
        "&utm_content=aff_043&ref=88c238593f8e430784a0777a6ea27868"

/** The name of the connection that needs no gateway, as every screen spells it. */
const val OPEN_DESIGN_CLOUD_NAME: String = "Open Design Cloud"
