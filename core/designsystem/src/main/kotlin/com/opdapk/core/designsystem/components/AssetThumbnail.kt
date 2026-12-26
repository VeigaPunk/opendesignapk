package com.opdapk.core.designsystem.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.designsystem.theme.kindHue
import com.opdapk.core.model.AssetKind

/**
 * A rounded asset preview.
 *
 * Only the explicit [model] is ever loaded; a null model or a failed load shows a per-kind glyph
 * instead of falling back to a guessed URL. Remote gateway thumbnails need the device bearer, which
 * the caller passes through [headers] and which is attached to the request, never to the composed
 * semantics.
 *
 * The caller owns the size (a grid cell, a fixed aspect ratio inside a card, …); the thumbnail fills
 * whatever it is given and clips to [cornerRadius].
 */
@Composable
fun AssetThumbnail(
    model: Any?,
    kind: AssetKind,
    headers: Map<String, String> = emptyMap(),
    contentDescription: String?,
    durationLabel: String? = null,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
) {
    val context = LocalPlatformContext.current
    val request = remember(model, headers, context) {
        model?.let { buildImageRequest(context, it, headers) }
    }
    var failed by remember(request) { mutableStateOf(false) }
    val hue = kindHue(kind)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(if (request == null || failed) hue.container else MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (request == null || failed) {
            Icon(
                imageVector = fallbackGlyph(kind),
                contentDescription = contentDescription,
                tint = hue.content,
                modifier = Modifier.size(32.dp),
            )
        } else {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { failed = false },
                onError = { failed = true },
            )
        }

        if (durationLabel != null && (kind == AssetKind.AUDIO || kind == AssetKind.VIDEO)) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(OpdSpacing.sm),
                color = Color.Black.copy(alpha = 0.68f),
                contentColor = Color.White,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = durationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

private fun buildImageRequest(
    context: Context,
    model: Any,
    headers: Map<String, String>,
): ImageRequest {
    val builder = ImageRequest.Builder(context).data(model)
    if (headers.isNotEmpty()) {
        val networkHeaders = NetworkHeaders.Builder().apply {
            for ((name, value) in headers) {
                if (name.isNotBlank()) set(name, value)
            }
        }.build()
        builder.httpHeaders(networkHeaders)
    }
    return builder.build()
}

private fun fallbackGlyph(kind: AssetKind): ImageVector = when (kind) {
    AssetKind.IMAGE -> Icons.Outlined.Image
    AssetKind.VIDEO -> Icons.Outlined.Movie
    AssetKind.AUDIO -> Icons.Outlined.GraphicEq
    AssetKind.DOCUMENT -> Icons.Outlined.Description
    AssetKind.OTHER, AssetKind.UNKNOWN -> Icons.AutoMirrored.Outlined.InsertDriveFile
}
