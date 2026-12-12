package com.opdapk.feature.studio.ui

import androidx.compose.runtime.Composable
import com.opdapk.core.network.GatewayApi
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel

/** Placeholder until the jobs tab lands. */
@Composable
fun JobsTab(
    state: StudioUiState,
    viewModel: StudioViewModel,
    api: GatewayApi?,
    onSendToPipeline: (String) -> Unit,
) {
    Unit
}
