package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardNodesTest {
    private val keys = "KEY_A KEY_Q KEY_Z KEY_SPACE KEY_ENTER KEY_LEFTSHIFT"
    private fun node(id: Int, bus: String, codes: String = keys) =
        "add device $id: /dev/input/event$id\n  bus:      $bus\n  events:\n    KEY (0001): $codes\n"

    @Test fun acceptsUsbAndBluetoothOnly() {
        val info = node(1, "0019") + node(2, "0003") + node(3, "0005") + node(4, "0000")
        assertEquals(listOf("/dev/input/event2", "/dev/input/event3"), KeyboardNodes.external(info))
    }

    @Test fun leavesMouseTouchAndControlInterfacesAlone() {
        val info = node(1, "0003", "$keys REL_X") + node(2, "0003", "$keys ABS_MT_POSITION_X") +
            node(3, "0005", "KEY_VOLUMEUP KEY_A") + node(4, "0003", "KEY_Q KEY_Z KEY_SPACE KEY_ENTER KEY_LEFTSHIFT")
        assertEquals(emptyList<String>(), KeyboardNodes.external(info))
    }
}
