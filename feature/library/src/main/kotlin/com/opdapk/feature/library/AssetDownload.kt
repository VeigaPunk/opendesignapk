package com.opdapk.feature.library

import android.content.Context
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi

/**
 * Copies an asset's bytes into the device's Downloads collection through the authenticated,
 * streaming client. [onProgress] gets 0..1 while the total size is known, and null otherwise.
 * Returns the name the file was saved under.
 */
internal suspend fun downloadAssetToDevice(
    context: Context,
    api: GatewayApi,
    asset: Asset,
    onProgress: (Float?) -> Unit,
): Result<String> = Result.failure(UnsupportedOperationException("not implemented"))
