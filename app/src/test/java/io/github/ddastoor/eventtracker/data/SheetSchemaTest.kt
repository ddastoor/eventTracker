package io.github.ddastoor.eventtracker.data

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SheetSchemaTest {
    @Test
    fun `types round trip`() {
        val t = EventType("id1", "Haircut", 0xFFD3455B, "✂️", false, 1234)
        assertEquals(t, SheetSchema.rowToType(SheetSchema.typeToRow(t), 0))
    }

    @Test
    fun `events round trip including attachment`() {
        val e = Event("e1", 1_700_000_000, "t1", "note", Attachment("abcdefghijk123", "r.pdf", "application/pdf"))
        val row = SheetSchema.eventToRow(e)
        assertEquals("https://drive.google.com/file/d/abcdefghijk123/view", (row[4] as JsonPrimitive).content)
        assertEquals(e, SheetSchema.rowToEvent(row, setOf("t1"), emptyMap()))
    }

    @Test
    fun `tolerates hand-edited rows`() {
        // Timestamps as doubles, type by name, attachment only as a link, trailing cells missing.
        val row = listOf(JsonPrimitive("e2"), JsonPrimitive(1.7e9), JsonPrimitive("Haircut"), JsonPrimitive(""),
            JsonPrimitive("https://drive.google.com/file/d/XYZ1234567890/view?usp=sharing"))
        val e = SheetSchema.rowToEvent(row, setOf("t1"), mapOf("haircut" to "t1"))!!
        assertEquals(1_700_000_000L, e.timestamp)
        assertEquals("t1", e.typeId)
        assertEquals("XYZ1234567890", e.attachment?.fileId)
        assertNull(SheetSchema.rowToEvent(listOf(JsonPrimitive(""), JsonPrimitive(1)), emptySet(), emptyMap()))
        assertNull(SheetSchema.rowToEvent(listOf(JsonPrimitive("x"), JsonPrimitive("not a time"), JsonPrimitive("t")), emptySet(), emptyMap()))
    }

    @Test
    fun `type defaults when cells are blank`() {
        val t = SheetSchema.rowToType(listOf(JsonPrimitive("a"), JsonPrimitive("Gym")), 1)!!
        assertEquals(EventType.DEFAULT_COLORS[1], t.color)
        assertEquals(true, t.isPreset)
    }

    @Test
    fun `colors`() {
        assertEquals("#1E5AA8", SheetSchema.colorToHex(0xFF1E5AA8))
        assertEquals(0xFF1E5AA8, SheetSchema.hexToColor("#1e5aa8"))
        assertNull(SheetSchema.hexToColor("blue"))
    }

    @Test
    fun `types round trip with reminderDays and noteTemplate`() {
        val t = EventType(
            id = "id2",
            name = "Oil change",
            color = 0xFFE08A1E,
            emoji = "🚗",
            isPreset = true,
            createdAt = 5678,
            reminderDays = 90,
            noteTemplate = "Odometer:\nCost:",
        )
        val row = SheetSchema.typeToRow(t)
        assertEquals(SheetSchema.TYPE_HEADERS.size, row.size)
        assertEquals("90", (row[6] as JsonPrimitive).content)
        assertEquals("Odometer:\nCost:", (row[7] as JsonPrimitive).content)
        assertEquals(t, SheetSchema.rowToType(row, 0))
    }

    @Test
    fun `legacy 6-column type row parses cleanly with default reminderDays and noteTemplate`() {
        val legacyRow = listOf(
            JsonPrimitive("legacy1"),
            JsonPrimitive("Dentist"),
            JsonPrimitive("#7B4FC9"),
            JsonPrimitive("🦷"),
            JsonPrimitive(true),
            JsonPrimitive(1700000000L),
        )
        val parsed = SheetSchema.rowToType(legacyRow, 0)!!
        assertEquals("legacy1", parsed.id)
        assertEquals("Dentist", parsed.name)
        assertEquals(0xFF7B4FC9, parsed.color)
        assertEquals("🦷", parsed.emoji)
        assertEquals(true, parsed.isPreset)
        assertEquals(1700000000L, parsed.createdAt)
        assertNull(parsed.reminderDays)
        assertEquals("", parsed.noteTemplate)
    }

    @Test
    fun `types round trip 10-column schema with cooldownMinutes and defaultUnit`() {
        val t = EventType(
            id = "id3",
            name = "Car service",
            color = 0xFF2E9E6A,
            emoji = "🔧",
            isPreset = true,
            createdAt = 1_700_000_100L,
            reminderDays = 180,
            noteTemplate = "Odometer:\nNotes:",
            cooldownMinutes = 15,
            defaultUnit = "km",
        )
        val row = SheetSchema.typeToRow(t)
        assertEquals(10, SheetSchema.TYPE_HEADERS.size)
        assertEquals(10, row.size)
        assertEquals("15", (row[8] as JsonPrimitive).content)
        assertEquals("km", (row[9] as JsonPrimitive).content)
        assertEquals(t, SheetSchema.rowToType(row, 0))
    }

    @Test
    fun `events round trip 12-column schema with expiry, starred, value, and unit`() {
        val e = Event(
            id = "e12",
            timestamp = 1_750_000_000L,
            typeId = "t1",
            note = "Annual policy",
            attachment = Attachment("fileId123456789", "policy.pdf", "application/pdf"),
            expiresAt = 1_781_536_000L,
            isStarred = true,
            numericValue = 47_800.5,
            valueUnit = "km",
        )
        val row = SheetSchema.eventToRow(e)
        assertEquals(12, SheetSchema.EVENT_HEADERS.size)
        assertEquals(12, row.size)
        assertEquals("1781536000", (row[8] as JsonPrimitive).content)
        assertEquals("true", (row[9] as JsonPrimitive).content)
        assertEquals("47800.5", (row[10] as JsonPrimitive).content)
        assertEquals("km", (row[11] as JsonPrimitive).content)
        assertEquals(e, SheetSchema.rowToEvent(row, setOf("t1"), emptyMap()))
    }

    @Test
    fun `legacy 6-column types and 8-column events parse with safe defaults for new fields`() {
        val legacyTypeRow = listOf(
            JsonPrimitive("legacy_type"),
            JsonPrimitive("Haircut"),
            JsonPrimitive("#1E5AA8"),
            JsonPrimitive("✂️"),
            JsonPrimitive(true),
            JsonPrimitive(1_700_000_000L),
        )
        val parsedType = SheetSchema.rowToType(legacyTypeRow, 0)!!
        assertNull(parsedType.cooldownMinutes)
        assertEquals("", parsedType.defaultUnit)

        val legacyEventRow = listOf(
            JsonPrimitive("legacy_ev"),
            JsonPrimitive(1_700_000_500L),
            JsonPrimitive("legacy_type"),
            JsonPrimitive("Regular trim"),
            JsonPrimitive("https://drive.google.com/file/d/legacyFile12345/view"),
            JsonPrimitive("legacyFile12345"),
            JsonPrimitive("receipt.jpg"),
            JsonPrimitive("image/jpeg"),
        )
        val parsedEvent = SheetSchema.rowToEvent(legacyEventRow, setOf("legacy_type"), emptyMap())!!
        assertEquals("legacy_ev", parsedEvent.id)
        assertEquals("legacyFile12345", parsedEvent.attachment?.fileId)
        assertNull(parsedEvent.expiresAt)
        assertEquals(false, parsedEvent.isStarred)
        assertNull(parsedEvent.numericValue)
        assertEquals("", parsedEvent.valueUnit)
    }
}
