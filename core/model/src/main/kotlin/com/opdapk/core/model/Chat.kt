package com.opdapk.core.model

import kotlinx.serialization.Serializable

/** One message of a chat that belongs to no project: the person's ([mine]) or the model's. */
@Serializable
data class ChatLine(val mine: Boolean, val text: String)

/** A text model the person's key may use. [standard] marks the service's own default. */
data class ChatModel(val id: String, val standard: Boolean = false)
