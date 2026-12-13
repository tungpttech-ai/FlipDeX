package dev.flipdex.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportTicketTest {

    @Test
    fun validTicketSerializesWithExactSchemaKeysAndTypes() {
        val id = SupportTicket.newId()
        val ticket = SupportTicket.create(
            category = SupportCategory.DISPLAY,
            description = "Màn hình ngoài không lên hình khi cắm HDMI",
            version = 4,
            sdk = 34,
            id = id,
        )

        val json = ticket.toJson()
        val obj = JSONObject(json)

        val keys = mutableSetOf<String>()
        val iter = obj.keys()
        while (iter.hasNext()) keys.add(iter.next())

        assertEquals(setOf("schema", "id", "category", "message", "version", "sdk"), keys)
        assertEquals(6, obj.length())
        assertTrue(obj.opt("schema") is Int)
        assertEquals(1, obj.getInt("schema"))
        assertTrue(obj.opt("id") is String)
        assertEquals(id, obj.getString("id"))
        assertTrue(SupportTicket.isCanonicalUuid(obj.getString("id")))
        assertEquals("DISPLAY", obj.getString("category"))
        assertEquals("Màn hình ngoài không lên hình khi cắm HDMI", obj.getString("message"))
        assertTrue(obj.opt("version") is Int)
        assertEquals(4, obj.getInt("version"))
        assertTrue(obj.opt("sdk") is Int)
        assertEquals(34, obj.getInt("sdk"))

        assertEquals(ticket, SupportTicket.parseAndValidate(json))
    }

    @Test
    fun allCategoriesAccepted() {
        val expected = listOf("DISPLAY", "INPUT", "COVER", "SETUP", "OTHER")
        assertEquals(expected, SupportCategory.entries.map { it.name })

        SupportCategory.entries.forEach { category ->
            val ticket = SupportTicket.create(
                category = category,
                description = "Chi tiết cho ${category.name}",
                version = 10,
                sdk = 35,
            )
            val parsed = SupportTicket.parseAndValidate(ticket.toJson())
            assertEquals(category, parsed.category)
        }
    }

    @Test
    fun optionalBlankDescriptionProducesNonEmptyDefaultMessage() {
        val ticket = SupportTicket.create(
            category = SupportCategory.COVER,
            description = "   \n\t  ",
            version = 4,
            sdk = 34,
        )
        assertTrue(ticket.message.isNotBlank())
        assertTrue(ticket.message.length <= SupportTicket.MAX_MESSAGE_LENGTH)
        assertEquals(ticket, SupportTicket.parseAndValidate(ticket.toJson()))
    }

    @Test
    fun messageLengthBoundary500AcceptedAnd501Rejected() {
        val ok = "a".repeat(SupportTicket.MAX_MESSAGE_LENGTH)
        val ticket = SupportTicket.create(
            category = SupportCategory.INPUT,
            description = ok,
            version = 1,
            sdk = 34,
        )
        assertEquals(500, ticket.message.length)
        assertEquals(ticket, SupportTicket.parseAndValidate(ticket.toJson()))

        val tooLong = "a".repeat(SupportTicket.MAX_MESSAGE_LENGTH + 1)
        assertThrowsIllegalArgument {
            SupportTicket.create(
                category = SupportCategory.INPUT,
                description = tooLong,
                version = 1,
                sdk = 34,
            )
        }
    }

    @Test
    fun emptyAndBlankMessagesRejected() {
        assertThrowsIllegalArgument {
            SupportTicket(
                id = SupportTicket.newId(),
                category = SupportCategory.OTHER,
                message = "",
                version = 1,
                sdk = 34,
            )
        }
        assertThrowsIllegalArgument {
            SupportTicket(
                id = SupportTicket.newId(),
                category = SupportCategory.OTHER,
                message = "   ",
                version = 1,
                sdk = 34,
            )
        }
        val blankJson = validJsonObject().put("message", "   ").toString()
        assertThrowsIllegalArgument { SupportTicket.parseAndValidate(blankJson) }
    }

    @Test
    fun invalidSchemaRejected() {
        assertThrowsIllegalArgument {
            SupportTicket(
                schema = 2,
                id = SupportTicket.newId(),
                category = SupportCategory.SETUP,
                message = "ok",
                version = 1,
                sdk = 34,
            )
        }
        val stringSchema = validJsonObject().put("schema", "1").toString()
        assertThrowsIllegalArgument { SupportTicket.parseAndValidate(stringSchema) }

        val wrongSchema = validJsonObject().put("schema", 0).toString()
        assertThrowsIllegalArgument { SupportTicket.parseAndValidate(wrongSchema) }
    }

    @Test
    fun invalidUuidRejected() {
        assertFalse(SupportTicket.isCanonicalUuid("not-a-uuid"))
        assertFalse(SupportTicket.isCanonicalUuid("550E8400-E29B-41D4-A716-446655440000"))
        assertFalse(SupportTicket.isCanonicalUuid("1-2-3-4-5"))

        listOf(
            "not-a-uuid",
            "550E8400-E29B-41D4-A716-446655440000",
            "1-2-3-4-5",
            "",
        ).forEach { badId ->
            assertThrowsIllegalArgument {
                SupportTicket(
                    id = badId,
                    category = SupportCategory.DISPLAY,
                    message = "ok",
                    version = 1,
                    sdk = 34,
                )
            }
            val badJson = validJsonObject().put("id", badId).toString()
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(badJson) }
        }
    }

    @Test
    fun invalidCategoryRejected() {
        listOf("NETWORK", "display", "", "UNKNOWN").forEach { badCategory ->
            val badJson = validJsonObject().put("category", badCategory).toString()
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(badJson) }
        }
    }

    @Test
    fun invalidVersionAndSdkRejected() {
        listOf(0, -1).forEach { badVersion ->
            assertThrowsIllegalArgument {
                SupportTicket(
                    id = SupportTicket.newId(),
                    category = SupportCategory.SETUP,
                    message = "ok",
                    version = badVersion,
                    sdk = 34,
                )
            }
            val badJson = validJsonObject().put("version", badVersion).toString()
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(badJson) }
        }

        val stringVersion = validJsonObject().put("version", "4").toString()
        assertThrowsIllegalArgument { SupportTicket.parseAndValidate(stringVersion) }

        listOf(33, 0, -5).forEach { badSdk ->
            assertThrowsIllegalArgument {
                SupportTicket(
                    id = SupportTicket.newId(),
                    category = SupportCategory.SETUP,
                    message = "ok",
                    version = 4,
                    sdk = badSdk,
                )
            }
            val badJson = validJsonObject().put("sdk", badSdk).toString()
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(badJson) }
        }

        val stringSdk = validJsonObject().put("sdk", "34").toString()
        assertThrowsIllegalArgument { SupportTicket.parseAndValidate(stringSdk) }
    }

    @Test
    fun extraFieldsAndTimestampsRejected() {
        listOf("timestamp", "createdAt", "device", "model", "androidId", "extra").forEach { extraKey ->
            val obj = validJsonObject().put(extraKey, "unexpected")
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(obj.toString()) }
        }
    }

    @Test
    fun missingRequiredFieldsRejected() {
        SupportTicket.EXPECTED_KEYS.forEach { missingKey ->
            val obj = validJsonObject()
            obj.remove(missingKey)
            assertThrowsIllegalArgument { SupportTicket.parseAndValidate(obj.toString()) }
        }
    }

    @Test
    fun newIdGeneratesDistinctCanonicalUuids() {
        val first = SupportTicket.newId()
        val second = SupportTicket.newId()
        assertTrue(SupportTicket.isCanonicalUuid(first))
        assertTrue(SupportTicket.isCanonicalUuid(second))
        assertNotEquals(first, second)
    }

    private fun validJsonObject(): JSONObject = JSONObject().apply {
        put("schema", 1)
        put("id", "550e8400-e29b-41d4-a716-446655440000")
        put("category", "DISPLAY")
        put("message", "Test message")
        put("version", 4)
        put("sdk", 34)
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("Expected IllegalArgumentException")
    }
}
