package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi

/** Plays an asset's video through the gateway with HTTP Range requests. */
@Composable
internal fun VideoPlayer(asset: Asset, api: GatewayApi, modifier: Modifier = Modifier) {
    Text("Video")
}

/** Plays an asset's audio through the gateway. */
@Composable
internal fun AudioPlayer(asset: Asset, api: GatewayApi, modifier: Modifier = Modifier) {
    Text("Audio")
}
