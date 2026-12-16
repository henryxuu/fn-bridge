package com.yingqiao.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginWindowTest {
    @Test fun compactWindowNeverRequestedDuringRestoreOrAfterSuccessfulRestore() {
        for (hasAccount in listOf(false, true)) {
            assertFalse(compactLoginRequested(true, hasAccount, showingDemo = false, preview = false))
        }
        assertFalse(compactLoginRequested(false, hasAccount = true, showingDemo = false, preview = false))
    }

    @Test fun signedOutLoginKeepsItsCompactSizeExceptDuringLocalDemo() {
        assertTrue(compactLoginRequested(false, hasAccount = false, showingDemo = false, preview = false))
        assertFalse(compactLoginRequested(false, hasAccount = false, showingDemo = true, preview = false))
    }

    @Test fun explicitLoginPreviewDoesNotDependOnAccountRestore() {
        assertTrue(compactLoginRequested(true, hasAccount = false, showingDemo = false, preview = true))
    }
}
