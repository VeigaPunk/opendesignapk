package com.opdapk.feature.design

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which folder paths the import screen sends: only POSIX absolute paths, the shape the gateway
 * forwards to the design service.
 */
class HostPathTest {

    @Test
    fun aPosixAbsolutePathIsAccepted() {
        assertTrue("/srv/project".isHostAbsolutePath())
        assertTrue("  /srv/project/landing-page  ".isHostAbsolutePath())
    }

    @Test
    fun windowsDrivesAndSharesAreRefused() {
        assertFalse("C:\\designs".isHostAbsolutePath())
        assertFalse("C:/designs".isHostAbsolutePath())
        assertFalse("\\\\server\\share".isHostAbsolutePath())
        assertFalse("//server/share".isHostAbsolutePath())
        assertFalse("/\\server\\share".isHostAbsolutePath())
    }

    @Test
    fun relativeEmptyAndControlPathsAreRefused() {
        assertFalse("relative/x".isHostAbsolutePath())
        assertFalse("".isHostAbsolutePath())
        assertFalse("   ".isHostAbsolutePath())
        assertFalse("/srv/pro\u0000ject".isHostAbsolutePath())
        assertFalse(("/" + "a".repeat(4096)).isHostAbsolutePath())
    }
}
