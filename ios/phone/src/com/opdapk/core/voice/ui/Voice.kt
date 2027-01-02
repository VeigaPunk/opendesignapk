package com.opdapk.core.voice.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// Voice typing is not in the iPhone apps, so the prompts have no microphone and the settings no row for it.

@Suppress("UNUSED_PARAMETER")
@Composable
fun VoiceButton(text: String, onText: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) = Unit

@Composable
fun voiceSummary(): String? = null

@Composable
fun VoicePage() = Unit
