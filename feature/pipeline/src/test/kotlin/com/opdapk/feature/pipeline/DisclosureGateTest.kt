package com.opdapk.feature.pipeline

import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.Disclosure
import com.opdapk.core.model.Platform
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate in front of an upload or a share: a synthetic asset must not start a request until the
 * user acknowledged the platform's disclosure step, and a platform without such a step must not
 * block the work.
 */
class DisclosureGateTest {

    private val vimeo = Platform(
        id = "vimeo",
        name = "Vimeo",
        disclosure = Disclosure(
            field = null,
            operatorStep = "Tick 'Includes AI-generated content that appears real'.",
        ),
    )

    private val undocumented = Platform(id = "x", name = "X")

    private fun asset(synthetic: Boolean) = Asset(
        id = "as_1",
        kind = AssetKind.VIDEO,
        name = "clip.mp4",
        origin = AssetOrigin.UPLOAD,
        synthetic = synthetic,
    )

    private fun state(
        platform: Platform,
        source: Asset,
        acknowledged: Boolean = false,
        rendered: Asset? = null,
    ) = PipelineUiState(
        platforms = listOf(platform),
        assets = listOf(source),
        selection = PipelineSelection(assetId = source.id, platformId = platform.id),
        acknowledged = acknowledged,
        renderedAsset = rendered,
    )

    @Test
    fun `a synthetic asset waits for the acknowledgement`() {
        assertTrue(state(vimeo, asset(synthetic = true)).disclosurePending)
    }

    @Test
    fun `an acknowledged asset is allowed through`() {
        assertFalse(state(vimeo, asset(synthetic = true), acknowledged = true).disclosurePending)
    }

    @Test
    fun `a plain upload is not gated`() {
        assertFalse(state(vimeo, asset(synthetic = false)).disclosurePending)
    }

    @Test
    fun `a rendered synthetic deliverable is gated even when the source is not`() {
        val rendered = Asset(
            id = "as_render",
            kind = AssetKind.VIDEO,
            name = "vimeo-landscape.mp4",
            origin = AssetOrigin.RENDER,
            synthetic = true,
        )
        val pending = state(vimeo, asset(synthetic = false), rendered = rendered)
        // The render is what a publish would send, so the gate has to look at it, not the source.
        assertTrue(pending.disclosurePending)
    }

    @Test
    fun `a platform without a documented disclosure step does not block the work`() {
        assertFalse(state(undocumented, asset(synthetic = true)).disclosurePending)
    }
}
