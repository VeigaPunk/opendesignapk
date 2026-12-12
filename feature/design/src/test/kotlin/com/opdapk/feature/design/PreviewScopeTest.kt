package com.opdapk.feature.design

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Preview capabilities and what a preview may navigate to. The rules matter: only files under the
 * minted capability stay inside the WebView, and no other scheme is ever followed.
 */
class PreviewScopeTest {

    private fun scope(url: String = "http://127.0.0.1:8790/v1/od/preview/abc/index.html", expiry: Long? = null) =
        OdScope(scope = "abc", url = url, expiresAtEpochMillis = expiry)

    @Test
    fun anIsoExpiryIsReadAsAnInstant() {
        val raw = buildJsonObject {
            put("scope", JsonPrimitive("abc"))
            put("url", JsonPrimitive("http://127.0.0.1:8790/v1/od/preview/abc/index.html"))
            put("expiresAt", JsonPrimitive("2026-12-12T00:53:05.075025Z"))
        }
        val parsed = parseScope(raw)
        assertEquals(1797036785075L, parsed?.expiresAtEpochMillis)
    }

    @Test
    fun anEpochExpiryFromAnOlderGatewayIsAlsoRead() {
        val raw = buildJsonObject {
            put("url", JsonPrimitive("http://host/v1/od/preview/abc/index.html"))
            put("expiresAt", JsonPrimitive(1797032563691L))
        }
        assertEquals(1797032563691L, parseScope(raw)?.expiresAtEpochMillis)
    }

    @Test
    fun aScopeWithoutAUrlIsNotUsable() {
        val raw = buildJsonObject { put("scope", JsonPrimitive("abc")) }
        assertNull(parseScope(raw))
        assertNull(parseScope(null))
    }

    @Test
    fun expiryUsesAClockMargin() {
        val now = 1_000_000L
        assertTrue(scope(expiry = now + 10_000L).isExpired(now))
        assertFalse(scope(expiry = now + 120_000L).isExpired(now))
        assertFalse("an unknown expiry must not be treated as expired", scope(expiry = null).isExpired(now))
    }

    @Test
    fun filesUnderTheCapabilityStayInThePreview() {
        val current = scope()
        assertEquals(
            PreviewNavigation.SCOPED,
            previewNavigation("http://127.0.0.1:8790/v1/od/preview/abc/styles.css", current),
        )
        assertEquals(
            PreviewNavigation.SCOPED,
            previewNavigation("http://127.0.0.1:8790/v1/od/preview/abc/deep/page.html", current),
        )
    }

    @Test
    fun anotherSiteIsHandedToTheBrowser() {
        val current = scope()
        assertEquals(PreviewNavigation.EXTERNAL, previewNavigation("https://example.com/docs", current))
        assertEquals(
            "a different project's capability must not load inside this preview",
            PreviewNavigation.EXTERNAL,
            previewNavigation("http://127.0.0.1:8790/v1/od/preview/other/index.html", current),
        )
    }

    @Test
    fun everyOtherSchemeIsRefused() {
        val current = scope()
        listOf(
            "javascript:alert(1)",
            "file:///data/data/com.opdapk/files/x.html",
            "content://com.opdapk.files/x",
            "intent://scan/#Intent;scheme=zxing;end",
            "data:text/html,<script>alert(1)</script>",
            "",
        ).forEach { target ->
            assertEquals(target, PreviewNavigation.BLOCKED, previewNavigation(target, current))
        }
    }

    @Test
    fun anHtmlPreviewWithNoCapabilityStillRefusesLocalSchemes() {
        assertEquals(PreviewNavigation.BLOCKED, previewNavigation("file:///etc/hosts", null))
        assertEquals(PreviewNavigation.EXTERNAL, previewNavigation("https://example.com", null))
    }
}
