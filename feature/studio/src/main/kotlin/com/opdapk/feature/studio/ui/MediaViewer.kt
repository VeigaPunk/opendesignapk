package com.opdapk.feature.studio.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.opdapk.core.model.Asset
import okhttp3.OkHttpClient

/** Placeholder until the result viewer lands. */
@Composable
fun MediaViewer(
    asset: Asset,
    contentUrl: String?,
    headers: Map<String, String>,
    httpClient: OkHttpClient?,
    modifier: Modifier = Modifier,
) {
    Unit
}
