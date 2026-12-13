package com.opdapk.feature.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.FileNotFoundException

/**
 * A picked file that cannot be read must produce a sentence a person can act on, never the
 * provider's own permission-denial text.
 */
class ImportFailureTest {

    @Test
    fun aRefusedProviderOpenNamesTheActionInsteadOfThePermission() {
        val message = importReadFailure(
            SecurityException(
                "Permission Denial: opening provider com.example.provider " +
                    "requires android.permission.READ_EXTERNAL_STORAGE",
            ),
        )
        assertEquals("This app cannot read that file. Pick it again from a folder this app can open.", message)
        assertFalse(message.contains("Permission Denial"))
    }

    @Test
    fun aFileThatIsGoneSaysItMayHaveMoved() {
        val message = importReadFailure(
            FileNotFoundException("open failed: ENOENT (No such file or directory)"),
        )
        assertEquals("That file could not be opened. It may have moved or been deleted.", message)
        assertFalse(message.contains("ENOENT"))
    }

    @Test
    fun everyOtherFailureKeepsItsOwnMessage() {
        assertEquals("boom", importReadFailure(IllegalStateException("boom")))
    }
}
