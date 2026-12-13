package dev.flipdex.reports

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReportQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private fun queue(url: String = "https://example.org/v1/reports") =
        ReportQueue(temp.root.resolve("reports"), url)

    @Test fun consentIsRequiredAndBoundToEndpoint() {
        val store = queue()
        assertNull(store.save(Failure.CRASH, Error(), 2, 35))
        store.setEnabled(true)
        val file = store.save(Failure.CRASH, Error(), 2, 35)!!
        assertEquals(listOf(file), queue().pending())
        assertFalse(queue("https://other.example.org/v1/reports").enabled)
        assertFalse(file.exists())
    }

    @Test fun limitsQueueAndDeletesAfterOptOut() {
        val store = queue()
        store.setEnabled(true)
        repeat(24) { store.save(Failure.VIRTUAL_DISPLAY, null, 2, 35) }
        assertEquals(20, store.pending().size)
        store.setEnabled(false)
        assertFalse(temp.root.resolve("reports").exists())
        assertFalse(queue().enabled)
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
