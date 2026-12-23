package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which URLs the feature trusts: a preview capability is only ever the paired gateway's own origin,
 * and a browser link never carries a user name or password.
 */
class UrlPolicyTest {

    @Test
    fun aCapabilityUrlOnThePairedGatewayIsAccepted() {
        assertTrue(
            isOnGatewayOrigin(
                "https://gw.example:8443/v1/od/preview/abc/index.html",
                "https://gw.example:8443/v1/od",
            ),
        )
    }

    @Test
    fun theDefaultPortIsTheSameOriginAsNoPort() {
        assertTrue(isOnGatewayOrigin("https://gw.example/v1/od/preview/abc", "https://gw.example:443"))
        assertTrue(isOnGatewayOrigin("http://127.0.0.1/v1/od/preview/abc", "http://127.0.0.1:80"))
    }

    @Test
    fun aSchemeAndHostAreComparedWithoutCase() {
        assertTrue(isOnGatewayOrigin("HTTPS://GW.EXAMPLE/v1/od/preview/abc", "https://gw.example"))
    }

    @Test
    fun aTrailingDotIsTheSameHostAndNothingElseIs() {
        assertTrue(isOnGatewayOrigin("https://gw.example.:8443/v1/od/preview/abc", "https://gw.example:8443"))
        assertFalse(isOnGatewayOrigin("https://gw.example.evil:8443/v1/od/preview/abc", "https://gw.example:8443"))
    }

    @Test
    fun anotherPortOrSchemeIsAnotherOrigin() {
        assertFalse(isOnGatewayOrigin("https://gw.example:8444/v1/od/preview/abc", "https://gw.example:8443"))
        assertFalse(isOnGatewayOrigin("http://gw.example:8443/v1/od/preview/abc", "https://gw.example:8443"))
        assertFalse(isOnGatewayOrigin("https://other.example/v1/od/preview/abc", "https://gw.example"))
    }

    @Test
    fun aCapabilityUrlCarryingCredentialsIsRefused() {
        assertFalse(isOnGatewayOrigin("https://user:secret@gw.example/v1/od/preview/abc", "https://gw.example"))
        assertFalse(isOnGatewayOrigin("https://user@gw.example/v1/od/preview/abc", "https://gw.example"))
    }

    @Test
    fun aUrlThatIsNotAbsoluteHttpIsNeverAGatewayOrigin() {
        assertFalse(isOnGatewayOrigin("javascript:alert(1)", "https://gw.example"))
        assertFalse(isOnGatewayOrigin("file:///etc/passwd", "https://gw.example"))
        assertFalse(isOnGatewayOrigin("/v1/od/preview/abc", "https://gw.example"))
        assertFalse(isOnGatewayOrigin("https://gw.example/v1/od/preview/abc", "not a gateway"))
    }

    @Test
    fun `the Open Design web app is a link the browser hand-off accepts`() {
        assertEquals(com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL, externalWebLink(com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL))
    }

    @Test
    fun anOrdinaryWebLinkMayGoToTheBrowser() {
        assertEquals("https://www.example.org/docs", externalWebLink("https://www.example.org/docs"))
        assertEquals("https://example.org/a?b=c", externalWebLink("  https://example.org/a?b=c  "))
        assertEquals("http://example.org/", externalWebLink("http://example.org"))
    }

    @Test
    fun aLinkWithEmbeddedCredentialsIsRefused() {
        assertNull(externalWebLink("https://user:secret@example.org/docs"))
        assertNull(externalWebLink("https://user@example.org/docs"))
        assertNull(externalWebLink("http://:secret@example.org/docs"))
        assertNull(externalWebLink("https://gw:443@evil.example/v1/od/preview/abc"))
    }

    @Test
    fun aLinkIsOpenedInTheSameFormThatWasChecked() {
        // The decision and the string handed to the browser come from one parse: a backslash that
        // this reader folds into the path must not turn into another reader's user name.
        assertEquals("http://gw.example/@evil/resource", externalWebLink("http://gw.example\\@evil/resource"))
    }

    @Test
    fun anotherSchemeOrAHostlessUrlIsRefused() {
        assertNull(externalWebLink("javascript:alert(1)"))
        assertNull(externalWebLink("mailto:someone@example.org"))
        assertNull(externalWebLink("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(externalWebLink("ftp://example.org/file"))
        assertNull(externalWebLink(""))
    }
}
