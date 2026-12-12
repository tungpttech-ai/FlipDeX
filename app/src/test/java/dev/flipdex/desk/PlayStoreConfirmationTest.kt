package dev.flipdex.desk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStoreConfirmationTest {
    @Test fun directHdmiReturnsWhenTheSheetClosesOrFocusChanges() {
        val line = "47 com.android.vending true false 0 0 900 600 5 "
        assertTrue(shouldStayOnHdmi(47, true, line + "true"))
        assertFalse(shouldStayOnHdmi(47, true, line + "false"))
        assertTrue(shouldStayOnHdmi(47, false, line + "false"))
        assertFalse(shouldStayOnHdmi(48, false, line + "true"))
        assertFalse(shouldStayOnHdmi(47, false, null))
        assertFalse(shouldStayOnHdmi(47, false, line.replace("vending", "settings") + "true"))
    }
    private val store = "com.android.vending"
    private val sheet = "com.google.android.finsky.billing.acquire.SheetUiBuilderHostActivity"

    @Test fun onlyMatchesTheStoreConfirmation() {
        assertTrue(isPlayConfirmation(store, store, sheet))
        assertFalse(isPlayConfirmation(store, store, "com.android.vending.AssetBrowserActivity"))
        assertFalse(isPlayConfirmation(store, null, null))
        assertFalse(isPlayConfirmation("another.app", store, sheet))
        assertFalse(isPlayConfirmation(store, "another.app", sheet))
    }
}
