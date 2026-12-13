package com.opdapk.feature.design

import org.junit.Assert.assertFalse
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
    fun anOrdinaryWebLinkMayGoToTheBrowser() {
        assertTrue(isExternalWebLink("https://www.example.org/docs"))
        assertTrue(isExternalWebLink("http://example.org"))
        assertTrue(isExternalWebLink("  https://example.org/a?b=c  "))
    }

    @Test
    fun aLinkWithEmbeddedCredentialsIsRefused() {
        assertFalse(isExternalWebLink("https://user:secret@example.org/docs"))
        assertFalse(isExternalWebLink("https://user@example.org/docs"))
        assertFalse(isExternalWebLink("http://:secret@example.org/docs"))
    }

    @Test
    fun anotherSchemeOrAHostlessUrlIsRefused() {
        assertFalse(isExternalWebLink("javascript:alert(1)"))
        assertFalse(isExternalWebLink("mailto:someone@example.org"))
        assertFalse(isExternalWebLink("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(isExternalWebLink("ftp://example.org/file"))
        assertFalse(isExternalWebLink(""))
    }
}
