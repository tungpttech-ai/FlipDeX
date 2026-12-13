package dev.flipdex.reports

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReportQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private fun queue(url: String = "https://example.org/v1/reports", fresh: Boolean = true) =
        ReportQueue(temp.root.resolve("reports"), url, fresh)

    @Test fun enabledByDefaultRequiresDisclosureAndBoundToEndpoint() {
        val store = queue()
        assertTrue(store.enabled)
        assertTrue(store.needsDisclosure)
        assertFalse(store.canSend)
        assertNull(store.save(Failure.CRASH, Error(), 5, 35))

        val relaunched = queue(fresh = false)
        assertTrue(relaunched.enabled)
        assertTrue(relaunched.needsDisclosure)
        assertFalse(relaunched.canSend)

        relaunched.acknowledgeDisclosure(true)
        assertTrue(relaunched.enabled)
        assertFalse(relaunched.needsDisclosure)
        assertTrue(relaunched.canSend)

        val file = relaunched.save(Failure.CRASH, Error(), 5, 35)!!
        val reopened = queue(fresh = false)
        assertTrue(reopened.enabled)
        assertFalse(reopened.needsDisclosure)
        assertTrue(reopened.canSend)
        assertEquals(listOf(file), reopened.pending())

        val changed = queue("https://other.example.org/v1/reports", fresh = false)
        assertFalse(changed.enabled)
        assertFalse(changed.needsDisclosure)
        assertFalse(changed.canSend)
        assertFalse(file.exists())
        assertFalse(queue("https://other.example.org/v1/reports", fresh = false).enabled)
    }

    @Test fun disclosureOptOutDisablesAndDeletesPending() {
        val store = queue()
        assertTrue(store.enabled)
        assertTrue(store.needsDisclosure)
        store.acknowledgeDisclosure(false)
        assertFalse(store.enabled)
        assertFalse(store.needsDisclosure)
        assertFalse(store.canSend)
        assertNull(store.save(Failure.CRASH, Error(), 5, 35))
        assertEquals(listOf("endpoint-v2"), temp.root.resolve("reports").list()!!.toList())

        val reopened = queue(fresh = false)
        assertFalse(reopened.enabled)
        assertFalse(reopened.needsDisclosure)
    }

    @Test fun missingUrlCannotEnableReports() {
        val store = queue("")
        assertFalse(store.enabled)
        assertFalse(store.needsDisclosure)
        assertFalse(store.canSend)
        store.setEnabled(true)
        assertFalse(store.enabled)
        assertFalse(store.needsDisclosure)
        assertFalse(store.canSend)
        assertNull(store.save(Failure.CRASH, Error(), 5, 35))
    }

    @Test fun upgradesPreserveLegacySettingsAndRequireDisclosureWhenEnabled() {
        val legacyAbsent = queue(fresh = false)
        assertFalse(legacyAbsent.enabled)
        assertFalse(legacyAbsent.needsDisclosure)

        // Simulate 0.2.2 install with configured reporting enabled and an offline pending file,
        // without the 0.3.0 disclosure marker.
        val dir = temp.root.resolve("reports")
        dir.mkdirs()
        dir.resolve("endpoint-v2").writeText("https://example.org/v1/reports")
        dir.resolve("disclosure-v3").delete()
        val offlinePending = dir.resolve("existing.json").apply { writeText("{}") }

        val upgradedEnabled = queue(fresh = false)
        assertTrue(upgradedEnabled.enabled)
        assertTrue(upgradedEnabled.needsDisclosure)
        assertFalse(upgradedEnabled.canSend)
        assertEquals(listOf(offlinePending), upgradedEnabled.pending())
        assertNull(upgradedEnabled.save(Failure.DISPLAY_CHECK, null, 5, 35))

        upgradedEnabled.acknowledgeDisclosure(true)
        assertTrue(upgradedEnabled.enabled)
        assertFalse(upgradedEnabled.needsDisclosure)
        assertTrue(upgradedEnabled.canSend)
        assertEquals(listOf(offlinePending), upgradedEnabled.pending())

        // Simulate explicit opt-out preserved across upgrade without showing disclosure.
        upgradedEnabled.setEnabled(false)
        assertFalse(offlinePending.exists())
        val upgradedOptOut = queue(fresh = false)
        assertFalse(upgradedOptOut.enabled)
        assertFalse(upgradedOptOut.needsDisclosure)
        assertFalse(upgradedOptOut.canSend)
    }

    @Test fun upgradeDecliningDisclosureDeletesOfflinePendingReports() {
        val dir = temp.root.resolve("reports")
        dir.mkdirs()
        dir.resolve("endpoint-v2").writeText("https://example.org/v1/reports")
        val offlinePending = dir.resolve("existing.json").apply { writeText("{}") }

        val upgraded = queue(fresh = false)
        assertTrue(upgraded.enabled)
        assertTrue(upgraded.needsDisclosure)
        assertEquals(1, upgraded.pending().size)

        upgraded.acknowledgeDisclosure(false)
        assertFalse(upgraded.enabled)
        assertFalse(upgraded.needsDisclosure)
        assertFalse(offlinePending.exists())
        assertEquals(0, upgraded.pending().size)
        assertEquals(listOf("endpoint-v2"), dir.list()!!.toList())
    }

    @Test fun limitsQueueAndDeletesAfterOptOut() {
        val store = queue()
        store.setEnabled(true)
        repeat(24) { store.save(Failure.VIRTUAL_DISPLAY, null, 5, 35) }
        assertEquals(20, store.pending().size)
        store.setEnabled(false)
        assertEquals(listOf("endpoint-v2"), temp.root.resolve("reports").list()!!.toList())
        assertNull(store.save(Failure.CRASH, Error(), 5, 35))
        val reopened = queue(fresh = false)
        assertFalse(reopened.enabled)
        assertFalse(reopened.needsDisclosure)
    }

    @Test fun onlySendsAppFramesWithoutMessagesOrFileNames() {
        val store = queue()
        store.setEnabled(true)
        val error = IllegalStateException("secret").apply {
            stackTrace = arrayOf(
                StackTraceElement("dev.flipdex.App", "start", "secret.kt", 42),
                StackTraceElement("other.secret.App", "run", null, 1)
            )
        }
        val data = store.save(Failure.CRASH, RuntimeException("secret", error), 2, 35)!!.readText()
        assertFalse(data.contains("secret"))
        val json = JSONObject(data)
        assertEquals("java.lang.IllegalStateException", json.getString("exception"))
        assertEquals("dev.flipdex.App.start:42", json.getJSONArray("frames").getString(0))
    }
}
